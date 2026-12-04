package com.ltt.gkd.accessibility

import android.content.Context
import android.view.inputmethod.InputMethodManager
import com.ltt.gkd.util.PackageTraits

/**
 * 开屏会话（新版开屏判定，2026-12-03）。
 *
 * 背景（真机日志）：抖音搜索页"新电脑为什么要跳过联网"被反复点击。旧逻辑的 6 秒开屏窗口会被
 * 错误重开：① 同一应用停留 30 秒后换页面被当成"重新进入"；② 无障碍断线重连后状态归零；
 * ③ 输入法等浮层的事件改写了"上一个包名"；④ S4 每次激活都重置。
 *
 * 新规则（参考 GKD 按"应用切换"而非"页面变化"重置匹配）：
 * - 只有前台真的换了应用才重开窗口；桌面/白名单/自身也算"前台"，所以从桌面回来仍会重开（热启动开屏）；
 * - 输入法、状态栏等临时浮层不算切换；
 * - 已有前台时，只认 TYPE_WINDOW_STATE_CHANGED 的切换，其他应用的内容变化事件（悬浮窗等）不算；
 * - 进程级共享实例 [shared]：无障碍重连、S4 接手都沿用同一会话。
 *
 * 旧逻辑已归档：archive/legacy-splash-2026-12-03.zip。
 */
class SplashSession(private val windowMs: Long = SPLASH_WINDOW_MS) {

    @Volatile var currentPkg: String? = null
        private set
    @Volatile var foregroundAt: Long = 0L
        private set
    @Volatile var skipped: Boolean = false
        private set
    /** 切换代数：动作/OCR 提交前校验，防止旧事件把结果写到新一次启动上。 */
    @Volatile var generation: Long = 0L
        private set

    /**
     * 处理一个事件，返回是否发生了应用切换（即开启了新的开屏窗口）。
     *
     * @param transient 是否临时浮层（输入法/状态栏等），由 [isTransient] 判定
     */
    @Synchronized
    fun onEvent(pkg: String, fromWindowState: Boolean, transient: Boolean, now: Long): Boolean {
        if (transient) return false
        if (pkg == currentPkg) return false
        if (currentPkg != null && !fromWindowState) return false
        currentPkg = pkg
        foregroundAt = now
        skipped = false
        generation++
        return true
    }

    fun inWindow(now: Long): Boolean = currentPkg != null && now - foregroundAt <= windowMs && !skipped

    fun markSkipped() {
        skipped = true
    }

    /** 是否见过锁屏界面、且尚未回到应用（解锁重入标记）。 */
    @Volatile private var keyguardSeen = false

    /**
     * 记录窗口事件时的锁屏状态（2026-12-04 审查）：亮屏广播在 ColorOS 上会被拦截，
     * 只靠广播会让"锁屏后回到同一应用"的热启动开屏漏判；锁屏界面本身会产生窗口事件，可作为不依赖广播的信号。
     */
    fun noteKeyguard(locked: Boolean) {
        if (locked) keyguardSeen = true
    }

    /**
     * 应用窗口事件到达时调用：见过锁屏且现已解锁 → 视为重新进入（等同 [onScreenOn]），只消费一次。
     *
     * @return 是否触发了重新进入
     */
    @Synchronized
    fun consumeUnlock(locked: Boolean): Boolean {
        if (!keyguardSeen || locked) return false
        keyguardSeen = false
        onScreenOn()
        return true
    }

    /** 亮屏/解锁：下一个事件视为重新进入（保留原有"解锁后重新检测开屏"语义）。 */
    @Synchronized
    fun onScreenOn() {
        currentPkg = null
        foregroundAt = 0L
        skipped = false
        generation++
    }

    companion object {
        const val SPLASH_WINDOW_MS = 6000L

        /** 进程级共享会话（新模式下无障碍通道与 S4 通道共用）。 */
        val shared = SplashSession()

        /** 临时浮层包名前缀：出现在应用之上、不代表用户离开了当前应用。 */
        private val TRANSIENT_PREFIXES = listOf(
            "com.android.systemui", // 状态栏/通知栏/音量条
            "com.vivo.systemuiplugin", // vivo 控制中心
            "com.vivo.upslide", // vivo 上滑手势
            "com.vivo.smartmultiwindow", // vivo 智能侧边栏/小窗（2026-12-03 真机：会被误记为切换）
            "com.vivo.faceui", // 人脸解锁浮层
            "com.vivo.fingerprintui", // 指纹浮层
        )

        @Volatile private var imePackages: Set<String>? = null

        /**
         * 是否临时浮层：系统浮层前缀 + 当前已安装的所有输入法；
         * 再加跨品牌通用判定（2026-12-04）：没有桌面图标且不是桌面程序。
         */
        fun isTransient(context: Context, pkg: String): Boolean {
            val imes = imePackages ?: loadImePackages(context).also { imePackages = it }
            // 前缀/输入法命中时不查包信息；通用判定才需要 PackageManager（有缓存）
            if (transientBy(pkg, imes, hasLauncher = true, isHome = false)) return true
            return transientBy(
                pkg, imes,
                hasLauncher = PackageTraits.hasLauncherEntry(context, pkg),
                isHome = PackageTraits.isHome(context, pkg)
            )
        }

        /** 纯函数判定（单测覆盖）。 */
        internal fun transientBy(pkg: String, imes: Set<String>, hasLauncher: Boolean, isHome: Boolean): Boolean {
            if (TRANSIENT_PREFIXES.any { pkg == it || pkg.startsWith("$it.") }) return true
            if (pkg in imes) return true
            return !hasLauncher && !isHome
        }

        private fun loadImePackages(context: Context): Set<String> = runCatching {
            context.getSystemService(InputMethodManager::class.java)
                ?.inputMethodList?.map { it.packageName }?.toSet()
        }.getOrNull() ?: emptySet()
    }
}
