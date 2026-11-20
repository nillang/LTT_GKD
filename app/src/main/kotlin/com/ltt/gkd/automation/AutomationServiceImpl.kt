package com.ltt.gkd.automation

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.ltt.gkd.service.IUiAutomationCallback
import com.ltt.gkd.service.IUiAutomationService
import com.ltt.gkd.util.Logger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * S4：UiAutomation 兜底通道的特权侧实现（Shizuku UserService，shell 身份）。
 *
 * 与 [com.ltt.gkd.service.ShellServiceImpl] 的区别：
 * - 本类常驻（daemon=false，直到客户端显式 unbind(remove=true)），提供持续的事件回传与按需快照；
 * - ShellServiceImpl 是"执行一条命令就自杀"，两者互不影响。
 *
 * 关键实现点（2026-11-20 真机探针结论）：
 * 1. shell uid 进程可直接反射构造 UiAutomation，不需要 hidden API bypass；
 * 2. connect 必须传 `FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES = 0x1`，
 *    传 0x2（FLAG_DONT_USE_ACCESSIBILITY）会"连接成功但永远没有事件"；
 * 3. Android 11+ 构造器为 `(Looper, IUiAutomationConnection)`；更老系统为
 *    `(IAccessibilityServiceClient)`，此处用运行时签名探测 + 动态代理兼容；
 * 4. 事件回调只回传包名/类名/类型，匹配与点击由 app 侧基于快照决策（方案 B）。
 */
class AutomationServiceImpl : IUiAutomationService.Stub() {

    companion object {
        /** 允许在已启用无障碍服务时建立 UiAutomation（不抑制现有服务）。 */
        private const val FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES = 0x1

        /** UiAutomation 连接/构造超时（毫秒）。 */
        private const val CONNECT_TIMEOUT_MS = 5_000L

        /** 点击按下与抬起之间的间隔（毫秒）：太短部分控件不识别，太长会变成长按。 */
        private const val TAP_HOLD_MS = 40L

        /** clickNode 向祖先冒泡的最大层数（广告"跳过"文字节点常不可点，需找可点击容器）。 */
        private const val MAX_CLICK_ANCESTOR_DEPTH = 6
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var automation: UiAutomation? = null

    @Volatile
    private var callback: IUiAutomationCallback? = null

    @Volatile
    private var connected = false

    /** 最近一次快照保留的节点表（clickNode 按下标取用）；下次 snapshot 时整体替换。 */
    private val snapshotNodes = ArrayList<AccessibilityNodeInfo>()

    /** 节点表锁：快照遍历在 binder 线程，点击也在 binder 线程，仍加锁防御并发布。 */
    private val nodeLock = Any()

    /**
     * 建立 UiAutomation 连接并注册事件回调。
     *
     * 同步等待主线程完成构造/连接（binder 调用线程无 Looper）：
     * 成功返回 true 后客户端才认为通道可用，失败时客户端会放弃并回退告警路径。
     */
    override fun start(cb: IUiAutomationCallback?): Boolean {
        callback = cb
        if (connected && automation != null) return true
        // 客户端进程死亡 → 主动断开并退出：否则 UiAutomation 连接会挂在系统里，
        // 后续任何进程再 connect 都会报 "UiAutomationService ... already registered!"。
        runCatching {
            cb?.asBinder()?.linkToDeath({
                Thread({
                    stop()
                    SystemClock.sleep(300L)
                    android.os.Process.killProcess(android.os.Process.myPid())
                }, "automation-client-death").apply { isDaemon = true }.start()
            }, 0)
        }.onFailure { Logger.d("监听客户端 binder 死亡失败（不影响本次连接）", it) }
        var ok = runOnMainBlocking(CONNECT_TIMEOUT_MS) { connectOnMain() } ?: false
        if (!ok) {
            // 自救：历史泄漏的 :automation 进程可能仍占着 UiAutomation 注册，先清理再重试一次
            val killed = killStaleAutomationProcesses()
            if (killed > 0) {
                Logger.w("automation 清理历史泄漏进程 count=$killed，重试连接")
                SystemClock.sleep(600L)
                ok = runOnMainBlocking(CONNECT_TIMEOUT_MS) { connectOnMain() } ?: false
            }
        }
        Logger.i("event=automation_service_start ok=$ok")
        if (!ok) {
            // 失败即自杀：vivo 上 unbindUserService(remove=true) 实测不回收 daemon(false) 进程，
            // 每次重试都会残留一个 :automation（本次真机验证出现 3 个），这里主动退出兜底。
            Thread({
                SystemClock.sleep(500L) // 先让 binder 回包送达客户端
                android.os.Process.killProcess(android.os.Process.myPid())
            }, "automation-exit").apply { isDaemon = true }.start()
        }
        return ok
    }

    /** 断开连接（进程由客户端 unbind 回收）。 */
    override fun stop() {
        callback = null
        runOnMainBlocking(1_000L) {
            disconnectQuietly(automation)
            automation = null
            connected = false
            synchronized(nodeLock) { snapshotNodes.clear() }
            Logger.i("event=automation_service_stop")
        }
        // 客户端已明确 stop：进程不再需要，主动退出（vivo 不回收 daemon(false) 进程，
        // 残留进程会一直占着 UiAutomation 注册，导致下次绑定报 already registered）
        Thread({
            SystemClock.sleep(400L) // 等 binder 回包送达客户端
            android.os.Process.killProcess(android.os.Process.myPid())
        }, "automation-stop-exit").apply { isDaemon = true }.start()
    }

    override fun isConnected(): Boolean = connected && automation != null

    /**
     * 返回当前活动窗口的扁平节点快照（JSON）。
     *
     * 只保留"可见且携带匹配/点击信息"的节点，节点数与深度受
     * [AutomationSnapshot.MAX_NODES]/[AutomationSnapshot.MAX_DEPTH] 限制。
     */
    override fun snapshot(): String {
        val ua = automation
        if (!connected || ua == null) return ""
        val root = runCatching { ua.rootInActiveWindow }.getOrNull() ?: return ""
        return runCatching {
            val bounds = android.graphics.Rect()
            val rootRect = android.graphics.Rect()
            root.getBoundsInScreen(rootRect)
            val kept = ArrayList<AccessibilityNodeInfo>(256)
            val nodes = ArrayList<AutomationNode>(256)
            // 栈元素：节点、深度、最近已保留祖先下标
            val stack = ArrayDeque<Triple<AccessibilityNodeInfo, Int, Int>>()
            stack.addLast(Triple(root, 0, -1))
            while (stack.isNotEmpty() && nodes.size < AutomationSnapshot.MAX_NODES) {
                val (node, depth, parentKept) = stack.removeLast()
                if (depth > AutomationSnapshot.MAX_DEPTH) continue
                val visible = runCatching { node.isVisibleToUser }.getOrDefault(false)
                val text = runCatching { node.text?.toString() }.getOrNull()
                val desc = runCatching { node.contentDescription?.toString() }.getOrNull()
                val viewId = runCatching { node.viewIdResourceName }.getOrNull()
                val clickable = runCatching { node.isClickable }.getOrDefault(false)
                val enabled = runCatching { node.isEnabled }.getOrDefault(true)
                var keptIndex = parentKept
                // 过滤纯容器节点：没有文本/描述/ID 且不可点击的节点对匹配与点击均无价值
                if (visible && (text != null || desc != null || viewId != null || clickable)) {
                    runCatching { node.getBoundsInScreen(bounds) }
                    keptIndex = nodes.size
                    kept.add(node)
                    nodes.add(
                        AutomationNode(
                            index = keptIndex,
                            text = text,
                            desc = desc,
                            className = runCatching { node.className?.toString() }.getOrNull(),
                            viewId = viewId,
                            l = bounds.left,
                            t = bounds.top,
                            r = bounds.right,
                            b = bounds.bottom,
                            clickable = clickable,
                            enabled = enabled,
                            visible = true,
                            parentIndex = parentKept
                        )
                    )
                }
                // 子节点逆序入栈，保证最终输出为 DFS 正序（与 app 侧历史匹配顺序一致）
                val children = runCatching { node.childCount }.getOrDefault(0)
                for (i in children - 1 downTo 0) {
                    val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                    stack.addLast(Triple(child, depth + 1, keptIndex))
                }
            }
            // 发布节点表供 clickNode 使用；旧表直接丢弃（API 33+ recycle 为空操作）
            synchronized(nodeLock) {
                snapshotNodes.clear()
                snapshotNodes.addAll(kept)
            }
            AutomationJson.encode(
                AutomationSnapshot(
                    pkg = root.packageName?.toString().orEmpty(),
                    cls = root.className?.toString().orEmpty(),
                    width = rootRect.right,
                    height = rootRect.bottom,
                    elapsed = SystemClock.elapsedRealtime(),
                    nodes = nodes
                )
            )
        }.onFailure {
            Logger.w("UiAutomation 快照遍历失败", it)
        }.getOrDefault("") ?: ""
    }

    /** 按快照下标点击：优先 ACTION_CLICK（含可点击祖先冒泡），失败回退坐标注入。 */
    override fun clickNode(index: Int): Boolean {
        val node = synchronized(nodeLock) { snapshotNodes.getOrNull(index) } ?: return false
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth <= MAX_CLICK_ANCESTOR_DEPTH) {
            val candidate = current
            val clickable = runCatching { candidate.isClickable }.getOrDefault(false)
            val enabled = runCatching { candidate.isEnabled }.getOrDefault(true)
            if (clickable && enabled) {
                val ok = runCatching {
                    candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }.getOrDefault(false)
                if (ok) return true
            }
            current = runCatching { candidate.parent }.getOrNull()
            depth++
        }
        val bounds = android.graphics.Rect()
        if (!runCatching { node.getBoundsInScreen(bounds) }.isSuccess) return false
        return tap((bounds.left + bounds.right) / 2, (bounds.top + bounds.bottom) / 2)
    }

    /** 坐标注入点击（MotionEvent down/up）。 */
    override fun tap(x: Int, y: Int): Boolean {
        val ua = automation ?: return false
        if (x < 0 || y < 0) return false
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x.toFloat(), y.toFloat(), 0)
        val up = MotionEvent.obtain(downTime, downTime + TAP_HOLD_MS, MotionEvent.ACTION_UP, x.toFloat(), y.toFloat(), 0)
        down.source = InputDevice.SOURCE_TOUCHSCREEN
        up.source = InputDevice.SOURCE_TOUCHSCREEN
        return try {
            val okDown = runCatching { ua.injectInputEvent(down, false) }.getOrDefault(false)
            SystemClock.sleep(TAP_HOLD_MS)
            val okUp = runCatching { ua.injectInputEvent(up, false) }.getOrDefault(false)
            okDown && okUp
        } finally {
            // MotionEvent.recycle 在 API 33+ 已是空操作，且 compileSdk 35 中不可见，交给 GC 即可
        }
    }

    /** 注入返回键（弹窗型广告）。 */
    override fun back(): Boolean {
        val ua = automation ?: return false
        val downTime = SystemClock.uptimeMillis()
        val down = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0)
        val up = KeyEvent(downTime, downTime + TAP_HOLD_MS, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0)
        return try {
            val okDown = runCatching { ua.injectInputEvent(down, false) }.getOrDefault(false)
            SystemClock.sleep(TAP_HOLD_MS)
            val okUp = runCatching { ua.injectInputEvent(up, false) }.getOrDefault(false)
            okDown && okUp
        } finally {
            // 同上：InputEvent.recycle 在 compileSdk 35 中不可见，低频事件交给 GC
        }
    }

    // -------- 内部实现 --------

    /** 主线程上完成构造 + connect + setServiceInfo + 事件监听注册。 */
    private fun connectOnMain(): Boolean {
        if (connected && automation != null) return true
        val ua = runCatching { createAutomation() }
            .onFailure { Logger.w("UiAutomation 构造失败（系统版本不兼容）", it) }
            .getOrNull() ?: return false
        val info = AccessibilityServiceInfo().apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            flags = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            notificationTimeout = 0
            packageNames = null
        }
        // 顺序必须是 connect → setOnAccessibilityEventListener → setServiceInfo：
        // setOnAccessibilityEventListener 内部会 throwIfNotConnectedLocked（真机实测：先注册直接 IllegalStateException）
        val connectOk = runCatching {
            UiAutomation::class.java
                .getDeclaredMethod("connect", Integer.TYPE)
                .apply { isAccessible = true }
                .invoke(ua, FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        }.onFailure {
            Logger.w("UiAutomation connect 失败", it)
        }.isSuccess
        if (!connectOk) {
            disconnectQuietly(ua)
            return false
        }
        val listenerOk = runCatching {
            ua.setOnAccessibilityEventListener { event -> dispatchEvent(event) }
        }.onFailure {
            Logger.w("UiAutomation 事件监听注册失败", it)
        }.isSuccess
        if (!listenerOk) {
            disconnectQuietly(ua)
            return false
        }
        runCatching {
            UiAutomation::class.java
                .getDeclaredMethod("setServiceInfo", AccessibilityServiceInfo::class.java)
                .apply { isAccessible = true }
                .invoke(ua, info)
        }.onFailure { Logger.w("UiAutomation setServiceInfo 失败（事件类型可能不生效）", it) }
        automation = ua
        connected = true
        return true
    }

    /**
     * 运行时按签名构造 UiAutomation。
     *
     * - Android 11+：`(Looper, IUiAutomationConnection)` 或 `(Context, IUiAutomationConnection)`；
     * - Android 8~10：`(IAccessibilityServiceClient)`，用动态代理实现隐藏接口；
     * - `android.app.UiAutomationConnection` 仍是公共无参构造（作为接口实现传入）。
     */
    private fun createAutomation(): UiAutomation {
        val uaClass = UiAutomation::class.java
        val connectionImpl = Class.forName("android.app.UiAutomationConnection")
            .getDeclaredConstructor().newInstance()
        // 现代构造器（Android 11+）：第一个参数是 Looper 或 Context，
        // 第二个参数是 IUiAutomationConnection **接口**（不是 UiAutomationConnection 实现类）。
        // 用 declaredConstructors + isInstance 探测，兼容厂商把参数声明成实现类的变体。
        val modernCtor = uaClass.declaredConstructors.firstOrNull { c ->
            c.parameterTypes.size == 2 &&
                (c.parameterTypes[0] == Looper::class.java ||
                    c.parameterTypes[0] == android.content.Context::class.java) &&
                c.parameterTypes[1].isInstance(connectionImpl)
        }
        if (modernCtor != null) {
            modernCtor.isAccessible = true
            val firstArg: Any = if (modernCtor.parameterTypes[0] == Looper::class.java) {
                Looper.getMainLooper()
            } else {
                systemContext() ?: throw IllegalStateException("UiAutomation(Context, ...) 需要系统 Context，但当前进程取不到")
            }
            return modernCtor.newInstance(firstArg, connectionImpl) as UiAutomation
        }
        // 旧版分支：构造器接收 IAccessibilityServiceClient，由 UiAutomation 内部包装 connection；
        // 此时外部传入的 connection 实例不会被使用，事件通过代理的 onAccessibilityEvent 直达。
        val clientClass = Class.forName("android.accessibilityservice.IAccessibilityServiceClient")
        val legacyCtor = uaClass.declaredConstructors.firstOrNull { c ->
            c.parameterTypes.size == 1 && c.parameterTypes[0] == clientClass
        } ?: throw NoSuchMethodException(
            "UiAutomation 构造器不兼容：" + uaClass.declaredConstructors.joinToString { c ->
                c.parameterTypes.joinToString(prefix = "(", postfix = ")") { it.name }
            }
        )
        val binder = android.os.Binder()
        val client = java.lang.reflect.Proxy.newProxyInstance(
            clientClass.classLoader,
            arrayOf(clientClass)
        ) { proxy, method, args ->
            when (method.name) {
                "asBinder" -> binder
                "onAccessibilityEvent" -> {
                    (args?.firstOrNull() as? AccessibilityEvent)?.let { dispatchEvent(it) }
                    null
                }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                "toString" -> "LttAutomationClient"
                else -> null
            }
        }
        legacyCtor.isAccessible = true
        return legacyCtor.newInstance(client) as UiAutomation
    }

    /** 旧系统 Context 分支用：反射获取系统 Context（取不到则返回 null，由调用方按不兼容处理）。 */
    private fun systemContext(): android.content.Context? = runCatching {
        val activityThread = Class.forName("android.app.ActivityThread")
        val current = activityThread.getMethod("currentActivityThread").invoke(null)
        activityThread.getMethod("getSystemContext").invoke(current) as? android.content.Context
    }.getOrNull()

    /** 事件回传：只抽取包名/类名/类型，匹配一律在 app 侧完成。 */
    private fun dispatchEvent(event: AccessibilityEvent) {
        val cb = callback ?: return
        runCatching {
            val pkg = event.packageName?.toString() ?: return
            cb.onEvent(pkg, event.className?.toString(), event.eventType, SystemClock.elapsedRealtime())
        }.onFailure { Logger.d("UiAutomation 事件回传失败", it) }
    }

    /** UiAutomation.disconnect 在 compileSdk 35 中不可见，统一走反射（失败仅记录）。 */
    private fun disconnectQuietly(ua: UiAutomation?) {
        if (ua == null) return
        runCatching {
            UiAutomation::class.java
                .getDeclaredMethod("disconnect")
                .apply { isAccessible = true }
                .invoke(ua)
        }.onFailure { Logger.d("UiAutomation disconnect 失败（可能已断开）", it) }
    }

    /**
     * 清理历史泄漏的 :automation 特权进程（仅本进程之外的）。
     *
     * 背景（真机实证）：Shizuku 的 unbind(remove=true) 在 vivo 上不回收 daemon(false) 进程，
     * 残留进程会一直持有 UiAutomation 注册，导致新连接报
     * `IllegalStateException: UiAutomationService ... already registered!`。
     * 本方法运行在 shell uid，可直接对同 uid 的残留进程发 SIGKILL。
     *
     * @return 被清理的进程数
     */
    private fun killStaleAutomationProcesses(): Int {
        var killed = 0
        runCatching {
            val process = ProcessBuilder("sh", "-c", "ps -A -o PID,NAME")
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor()
            val self = android.os.Process.myPid()
            output.lineSequence()
                .map { it.trim().split(Regex("\\s+")) }
                .filter { it.size >= 2 && it[1].contains("com.ltt.gkd:automation") }
                .mapNotNull { it[0].toIntOrNull() }
                .filter { it != self }
                .forEach { pid ->
                    runCatching {
                        android.os.Process.sendSignal(pid, 9)
                        killed++
                    }
                }
        }.onFailure { Logger.d("清理历史 automation 进程失败", it) }
        return killed
    }

    /** 在主线程执行并阻塞等待结果（binder 线程无 Looper）；主线程调用时直接执行。 */
    private fun <T> runOnMainBlocking(timeoutMs: Long, block: () -> T): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) return runCatching(block).getOrNull()
        val latch = CountDownLatch(1)
        var result: T? = null
        mainHandler.post {
            result = runCatching(block).getOrNull()
            latch.countDown()
        }
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        return result
    }
}
