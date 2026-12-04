package com.ltt.gkd.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 开屏会话（新版开屏判定）：只有真的换 App 才重开 6 秒窗口。
 */
class SplashSessionTest {

    private val aweme = "com.ss.android.ugc.aweme"
    private val launcher = "com.bbk.launcher2"

    @Test
    fun `首次进入应用开启窗口`() {
        val s = SplashSession()
        assertTrue(s.onEvent(aweme, fromWindowState = true, transient = false, now = 0))
        assertTrue(s.inWindow(5_000))
        assertFalse(s.inWindow(6_001))
    }

    @Test
    fun `同一应用内换页面不重开窗口（无论停留多久）`() {
        val s = SplashSession()
        s.onEvent(aweme, true, false, 0)
        assertFalse(s.onEvent(aweme, true, false, 155_000)) // 真机：停留 155s 后进搜索页
        assertFalse(s.inWindow(155_000))
    }

    @Test
    fun `输入法等临时浮层不算切换`() {
        val s = SplashSession()
        s.onEvent(aweme, true, false, 0)
        assertFalse(s.onEvent("com.baidu.input_vivo", true, transient = true, now = 20_000))
        assertFalse(s.onEvent(aweme, true, false, 21_000))
        assertFalse(s.inWindow(21_000))
    }

    @Test
    fun `回桌面再回来重开窗口（热启动开屏）`() {
        val s = SplashSession()
        s.onEvent(aweme, true, false, 0)
        assertTrue(s.onEvent(launcher, true, false, 60_000))
        assertTrue(s.onEvent(aweme, true, false, 70_000))
        assertTrue(s.inWindow(71_000))
    }

    @Test
    fun `已有前台时其他应用的内容变化事件不算切换`() {
        val s = SplashSession()
        s.onEvent(aweme, true, false, 0)
        assertFalse(s.onEvent("com.some.floating", fromWindowState = false, transient = false, now = 30_000))
        assertEquals(aweme, s.currentPkg)
    }

    @Test
    fun `尚无前台时任意事件都能建立会话`() {
        val s = SplashSession()
        assertTrue(s.onEvent(aweme, fromWindowState = false, transient = false, now = 0))
    }

    @Test
    fun `跳过成功后关闭窗口，亮屏后重开`() {
        val s = SplashSession()
        s.onEvent(aweme, true, false, 0)
        s.markSkipped()
        assertFalse(s.inWindow(1_000))
        val gen = s.generation
        s.onScreenOn()
        assertTrue(s.generation > gen)
        assertTrue(s.onEvent(aweme, true, false, 100_000))
        assertTrue(s.inWindow(100_500))
    }

    @Test
    fun `每次切换代数递增`() {
        val s = SplashSession()
        s.onEvent(aweme, true, false, 0)
        val g = s.generation
        s.onEvent(launcher, true, false, 1)
        assertEquals(g + 1, s.generation)
    }

    // ---------- 解锁重入（2026-12-04 审查：不依赖亮屏广播，ColorOS 会拦截该广播） ----------

    @Test
    fun `锁屏后回到同一应用视为重新进入`() {
        val s = SplashSession()
        s.onEvent(aweme, true, false, 0)
        s.noteKeyguard(locked = true) // 看到锁屏界面
        assertTrue(s.consumeUnlock(locked = false)) // 解锁后第一次回到应用窗口
        assertTrue(s.onEvent(aweme, true, false, 60_000)) // 同一应用重开开屏窗口
    }

    @Test
    fun `没见过锁屏不算重新进入`() {
        val s = SplashSession()
        s.onEvent(aweme, true, false, 0)
        assertFalse(s.consumeUnlock(locked = false))
        assertFalse(s.onEvent(aweme, true, false, 60_000))
    }

    @Test
    fun `仍在锁屏时不消费标记`() {
        val s = SplashSession()
        s.onEvent(aweme, true, false, 0)
        s.noteKeyguard(locked = true)
        assertFalse(s.consumeUnlock(locked = true)) // 锁屏上的通知/来电窗口
        assertTrue(s.consumeUnlock(locked = false)) // 真正解锁后才消费
        assertFalse(s.consumeUnlock(locked = false)) // 只消费一次
    }

    // ---------- 跨品牌临时浮层（2026-12-04）：没有桌面图标且不是桌面程序 = 系统浮层 ----------

    @Test
    fun `无桌面图标的系统组件按浮层处理`() {
        // 小米控制中心、华为指纹浮层等，包名各不相同，但都没有桌面入口
        assertTrue(SplashSession.transientBy("com.miui.controlcenter", emptySet(), hasLauncher = false, isHome = false))
    }

    @Test
    fun `桌面程序与普通应用不按浮层处理`() {
        assertFalse(SplashSession.transientBy(launcher, emptySet(), hasLauncher = false, isHome = true))
        assertFalse(SplashSession.transientBy(aweme, emptySet(), hasLauncher = true, isHome = false))
    }

    @Test
    fun `前缀与输入法始终按浮层处理`() {
        assertTrue(SplashSession.transientBy("com.vivo.faceui", emptySet(), hasLauncher = true, isHome = false))
        assertTrue(SplashSession.transientBy("com.sohu.inputmethod", setOf("com.sohu.inputmethod"), hasLauncher = true, isHome = false))
    }
}
