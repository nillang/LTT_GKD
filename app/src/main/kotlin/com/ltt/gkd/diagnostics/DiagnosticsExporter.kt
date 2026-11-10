package com.ltt.gkd.diagnostics

import android.content.Context
import android.os.Build
import com.ltt.gkd.util.Logger
import java.io.BufferedOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 诊断包导出（L6 可运维性）。
 *
 * 现场问题只有"日志 + 设备信息 + 监听健康"三样东西同时在场才可定位，
 * 因此把三者打包成一个 zip，经 FileProvider 分享给开发者，避免用户手工翻目录。
 *
 * 隐私边界：只打包已落盘日志（业务侧已做摘要脱敏）、监听健康 SharedPreferences
 * （仅时间戳/计数/包名，不含通知正文）与只读设备信息；不打包 DataStore 设置与规则内容。
 */
object DiagnosticsExporter {

    private const val DIR_NAME = "diagnostics"
    private const val HEALTH_PREFS = "listener_health"

    /**
     * 生成诊断包。
     *
     * @param context 任意 Context
     * @return 生成的 zip 文件（位于 cacheDir/diagnostics，可被 FileProvider 暴露）
     */
    fun export(context: Context): File {
        val dir = File(context.cacheDir, DIR_NAME).apply { mkdirs() }
        // 只保留最近一份，避免 cache 目录随导出次数膨胀
        dir.listFiles()?.forEach { it.delete() }

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val out = File(dir, "diagnostics_$stamp.zip")
        ZipOutputStream(BufferedOutputStream(out.outputStream())).use { zip ->
            Logger.listLogFiles(context).forEach { file ->
                zip.putNextEntry(ZipEntry("logs/${file.name}"))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("device.txt"))
            zip.write(deviceInfo(context).toByteArray(Charsets.UTF_8))
            zip.closeEntry()

            val health = File(context.dataDir, "shared_prefs/$HEALTH_PREFS.xml")
            if (health.exists()) {
                zip.putNextEntry(ZipEntry("$HEALTH_PREFS.xml"))
                health.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        Logger.i("诊断包已生成：${out.name}，日志文件 ${Logger.listLogFiles(context).size} 个")
        return out
    }

    /** 设备与构建信息：版本、SDK、机型、日志丢弃计数。 */
    private fun deviceInfo(context: Context): String = buildString {
        val pkg = context.packageManager
        val info = pkg.getPackageInfo(context.packageName, 0)
        appendLine("package=${context.packageName}")
        appendLine("versionName=${info.versionName}")
        @Suppress("DEPRECATION") // API 28 以下没有 longVersionCode
        val versionCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        appendLine("versionCode=$versionCode")
        appendLine("sdk=${Build.VERSION.SDK_INT}")
        appendLine("release=${Build.VERSION.RELEASE}")
        appendLine("manufacturer=${Build.MANUFACTURER}")
        appendLine("model=${Build.MODEL}")
        appendLine("logDropped=${Logger.droppedCount()}")
        appendLine("logFiles=${Logger.listLogFiles(context).size}")
        appendLine("exportedAt=${Date()}")
    }
}
