package com.ltt.gkd.notification.health

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.ltt.gkd.notification.service.FoxNotificationListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 服务健康页按钮动作回归测试。
 *
 * 「立即重绑」与「打开通知使用权设置」都是无返回值/无 UI 反馈的操作，
 * 一旦回调没接上或品牌定制系统不认详情页，用户只会看到"点了没反应"。
 * 这里固化：重绑必须落一次尝试记录；跳转 Intent 必须指向本应用监听器组件。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ListenerHealthActionTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `立即重绑必须记录一次尝试并回填结果`() {
        val store = ListenerHealthStore.of(context)
        val before = store.snapshot().rebindAttempts
        val requested = ListenerHealthCoordinator.requestRebindNow(context, "unit_test")
        assertTrue("请求不应抛异常逃逸到 Compose 点击回调", requested)
        val after = store.snapshot()
        assertEquals("重绑次数必须 +1，页面才有可见反馈", before + 1, after.rebindAttempts)
        assertTrue(
            "重绑结果必须回填 requested/request_failed",
            after.lastRebindResult == "requested" || after.lastRebindResult == "request_failed"
        )
    }

    @Test
    fun `通知使用权跳转必须指向本应用监听器组件`() {
        val intent = ListenerSettingsIntent.create(context)
        assertEquals(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS, intent.action)
        assertEquals(
            ComponentName(context, FoxNotificationListener::class.java).flattenToString(),
            intent.getStringExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME)
        )
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }
}
