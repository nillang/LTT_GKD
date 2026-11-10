package com.ltt.gkd.notification.health

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 告警通知上的“立即重绑”按钮：触发一次重绑并在 5 秒后复查。 */
class ListenerRebindReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_REBIND) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                ListenerHealthCoordinator.requestRebindNow(context, "one_click")
                delay(5_000L)
                ListenerHealthCoordinator.check(context, "one_click_verify")
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_REBIND = "com.ltt.gkd.action.LISTENER_REBIND"
    }
}
