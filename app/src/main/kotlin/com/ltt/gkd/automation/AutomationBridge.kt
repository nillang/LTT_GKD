package com.ltt.gkd.automation

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import com.ltt.gkd.service.IUiAutomationCallback
import com.ltt.gkd.service.IUiAutomationService
import com.ltt.gkd.service.ShizukuController
import com.ltt.gkd.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import kotlin.coroutines.resume

/** 特权侧回传的一条窗口事件（只含匹配所需的最小字段）。 */
data class AutomationEvent(
    val pkg: String,
    val cls: String?,
    val eventType: Int,
    val elapsedRealtime: Long
)

/**
 * app 侧与特权侧 UiAutomation 服务的桥接（S4）。
 *
 * 职责边界：
 * - 只负责 Shizuku UserService 的绑定/解绑、事件回调转发、快照与点击 RPC；
 * - 不包含任何跳过决策（见 [AutomationSkipController]），也不修改无障碍主链路。
 *
 * 与 [com.ltt.gkd.service.A11yFixer] 的壳命令通道完全独立：
 * 后者是"执行一条命令即自杀"的一次性特权进程，本类绑定的是常驻事件通道。
 */
object AutomationBridge {

    /** UserService 绑定超时（毫秒）：Shizuku 未运行/服务端异常时避免协程永久挂起。 */
    private const val BIND_TIMEOUT_MS = 15_000L

    @Volatile
    private var service: IUiAutomationService? = null

    @Volatile
    private var args: Shizuku.UserServiceArgs? = null

    @Volatile
    private var connection: ServiceConnection? = null

    @Volatile
    private var listener: ((AutomationEvent) -> Unit)? = null

    /** 通道是否已连接并完成 start（事件有效）。 */
    @Volatile
    var isActive: Boolean = false
        private set

    /** 绑定互斥：状态切换与用户手动开关可能并发触发。 */
    private val bindMutex = Mutex()

    /** 特权侧事件回调：oneway，不阻塞 shell 进程的事件分发线程。 */
    private val callback = object : IUiAutomationCallback.Stub() {
        override fun onEvent(pkg: String?, cls: String?, eventType: Int, elapsedRealtime: Long) {
            val l = listener ?: return
            runCatching { l(AutomationEvent(pkg.orEmpty(), cls, eventType, elapsedRealtime)) }
                .onFailure { Logger.d("automation 事件分发失败", it) }
        }
    }

    /**
     * 绑定并启动特权侧 UiAutomation 通道。
     *
     * @param context 任意上下文（内部使用 applicationContext）
     * @param onEvent 事件回调（在 binder 线程调用，实现方需自行切协程）
     * @return true 表示通道可用；false 表示 Shizuku 不可用/绑定或连接失败
     */
    suspend fun bind(context: Context, onEvent: (AutomationEvent) -> Unit): Boolean =
        bindMutex.withLock {
            listener = onEvent
            if (isActive && service != null) return@withLock true
            if (!ShizukuController.hasPermission()) {
                Logger.d("automation 绑定跳过：Shizuku 不可用/未授权")
                return@withLock false
            }
            releaseLocked() // 清理上次半绑定/残留
            val appContext = context.applicationContext
            val result = withTimeoutOrNull(BIND_TIMEOUT_MS) {
                suspendCancellableCoroutine { cont ->
                    val userServiceArgs = Shizuku.UserServiceArgs(
                        ComponentName(appContext, AutomationServiceImpl::class.java)
                    )
                        .daemon(false) // 常驻直到显式 unbind(remove=true)
                        .processNameSuffix("automation") // Shizuku 13 要求非空
                    val conn = object : ServiceConnection {
                        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                            val svc = runCatching { IUiAutomationService.Stub.asInterface(binder) }.getOrNull()
                            if (svc == null) {
                                Logger.w("automation 绑定失败：binder 为空")
                                if (cont.isActive) cont.resume(false)
                                return
                            }
                            service = svc
                            // start 内部要等主线程完成 UiAutomation 连接，不能占用 binder/main 回调线程
                            Thread({
                                val ok = runCatching { svc.start(callback) }.getOrDefault(false)
                                // 绑定可能已被取消/替换：只在当前 service 仍是本次实例时提交状态
                                if (service !== svc) {
                                    if (cont.isActive) cont.resume(false)
                                    return@Thread
                                }
                                isActive = ok
                                if (ok) {
                                    Logger.i("event=automation_bind ok=true")
                                } else {
                                    Logger.w("event=automation_bind ok=false reason=start_failed")
                                    releaseLocked()
                                }
                                if (cont.isActive) cont.resume(ok)
                            }, "automation-start").apply { isDaemon = true }.start()
                        }

                        override fun onServiceDisconnected(name: ComponentName?) {
                            Logger.w("event=automation_disconnected")
                            isActive = false
                            service = null
                        }
                    }
                    args = userServiceArgs
                    connection = conn
                    runCatching { Shizuku.bindUserService(userServiceArgs, conn) }
                        .onFailure {
                            Logger.w("event=automation_bind ok=false reason=bind_exception", it)
                            if (cont.isActive) cont.resume(false)
                        }
                }
            } ?: false
            if (!result) {
                Logger.w("event=automation_bind ok=false reason=timeout_or_failed")
                releaseLocked()
            }
            result
        }

    /** 解绑并停止特权进程（remove=true）；a11y 恢复或开关关闭时调用。 */
    suspend fun unbind() {
        bindMutex.withLock {
            listener = null
            releaseLocked()
        }
    }

    /** 取当前活动窗口快照；通道不可用/解析失败返回 null。 */
    suspend fun snapshot(): AutomationSnapshot? = withContext(Dispatchers.IO) {
        val svc = service
        if (!isActive || svc == null) return@withContext null
        val raw = runCatching { svc.snapshot() }
            .onFailure { Logger.d("automation snapshot 失败", it) }
            .getOrNull()
        AutomationJson.decode(raw)
    }

    /** 按快照下标点击节点。 */
    suspend fun clickNode(index: Int): Boolean = withContext(Dispatchers.IO) {
        val svc = service
        if (!isActive || svc == null) return@withContext false
        runCatching { svc.clickNode(index) }.getOrDefault(false)
    }

    /** 坐标点击。 */
    suspend fun tap(x: Int, y: Int): Boolean = withContext(Dispatchers.IO) {
        val svc = service
        if (!isActive || svc == null) return@withContext false
        runCatching { svc.tap(x, y) }.getOrDefault(false)
    }

    /** 注入返回键。 */
    suspend fun back(): Boolean = withContext(Dispatchers.IO) {
        val svc = service
        if (!isActive || svc == null) return@withContext false
        runCatching { svc.back() }.getOrDefault(false)
    }

    /** 实际解绑（调用方需持有 [bindMutex] 或处于失败清理路径）。 */
    private fun releaseLocked() {
        isActive = false
        val svc = service.also { service = null }
        // 必须先 stop：Service 会 disconnect UiAutomation 并主动退出进程。
        // 只 unbind(remove=true) 在 vivo 上不会回收 daemon(false) 进程，残留进程会一直占着
        // UiAutomation 注册，导致下次绑定报 "already registered"（真机实证）。
        if (svc != null) {
            runCatching { svc.stop() }
                .onFailure { Logger.d("automation stop 失败（进程可能已退出）", it) }
        }
        val a = args.also { args = null }
        val c = connection.also { connection = null }
        if (a != null && c != null) {
            runCatching { Shizuku.unbindUserService(a, c, true) }
                .onFailure { Logger.d("automation 解绑失败（特权进程可能残留）", it) }
            Logger.i("event=automation_unbind")
        }
    }
}
