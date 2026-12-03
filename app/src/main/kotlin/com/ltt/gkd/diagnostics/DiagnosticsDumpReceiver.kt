package com.ltt.gkd.diagnostics

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.ltt.gkd.util.Logger
import kotlin.concurrent.thread

/**
 * adb 触发诊断包导出（2026-12-03）。
 *
 * 背景：vivo 上本应用进程的 logcat 会被整体静音（同一天 6 个进程里 3 个一行都看不到），
 * 真机排查不能再依赖 logcat。本接收器把诊断包写到应用专属外部目录，adb 可直接 pull：
 *
 * ```
 * adb shell am broadcast -a com.ltt.gkd.action.DUMP_DIAGNOSTICS -n com.ltt.gkd/.diagnostics.DiagnosticsDumpReceiver
 * adb pull /sdcard/Android/data/com.ltt.gkd/files/diagnostics/
 * ```
 *
 * 安全：Manifest 中要求发送方持有 android.permission.DUMP（adb shell 具备，普通应用拿不到），
 * 且产物只写入本应用专属目录。
 */
class DiagnosticsDumpReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val pending = goAsync() // 打包含文件 IO，不能占用主线程
        val appContext = context.applicationContext
        thread(name = "diag-dump") {
            try {
                val (_, external) = DiagnosticsExporter.exportWithExternalCopy(appContext)
                Logger.i("adb 诊断包导出完成：${external?.absolutePath ?: "外部存储不可用"}")
            } catch (t: Throwable) {
                Logger.w("adb 诊断包导出失败", t)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION = "com.ltt.gkd.action.DUMP_DIAGNOSTICS"
    }
}
