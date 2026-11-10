package com.ltt.gkd

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * AppContainer 构造单测（R-M9）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AppContainerTest {

    @Test
    fun `容器可独立构造且组件非空`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        assertNotNull(container.settings)
        assertNotNull(container.repo)
        assertNotNull(container.history)
        assertNotNull(container.launchHistory)
        assertNotNull(container.notificationModes)
    }

    @Test
    fun `同一容器内仓库实例稳定`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        assertSame(container.repo, container.repo)
    }

    @Test
    fun `不同容器之间互不复用`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val a = AppContainer(context)
        val b = AppContainer(context)
        assertNotSame(a.repo, b.repo)
    }
}
