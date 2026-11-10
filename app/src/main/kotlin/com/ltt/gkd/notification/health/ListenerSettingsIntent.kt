package com.ltt.gkd.notification.health

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import com.ltt.gkd.notification.service.FoxNotificationListener

/**
 * 通知使用权设置页跳转。
 *
 * API 30+ 直达本应用的详情页（用户只需切换一个开关，ColorOS 实测这是唯一能恢复绑定的操作）；
 * 低版本没有详情页，退回整页列表。两个调用点（告警通知、健康页按钮）共用，避免文案/行为漂移。
 */
object ListenerSettingsIntent {

    fun create(context: Context): Intent {
        val component = ComponentName(context, FoxNotificationListener::class.java).flattenToString()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
