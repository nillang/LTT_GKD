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

    /** 外部副本保留份数：每份含全量日志，不限份数会随自动导出持续膨胀。 */
    private const val EXTERNAL_KEEP = 3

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

    /**
     * 生成诊断包并额外落一份到 adb 可直读的应用专属外部目录。
     *
     * 为什么需要这个副本：日常装机产物是 release 包，`run-as` 不可用
     * （package not debuggable）、`/data/data/...` 直读被拒，而 [Logger] 只落内部存储，
     * 结果是排查现场必须依赖用户在 App 内手工点"导出诊断包"再分享——故障往往
     * 发生在用户不在电脑前时，等人工介入时日志现场可能已被覆盖或清理。
     *
     * 落盘位置 `getExternalFilesDir` 是应用专属外部目录：卸载即清、无需存储权限、
     * adb（shell 具备 ext_data_rw 组权限）可直接 `adb pull` 读取。
     *
     * 不把日志目录本身搬过去的原因：需要一次性迁移（失败即丢历史日志），且外部存储
     * 不可用时回退内部目录会形成两处并存，而 7 天清理只作用于当前目录，另一处将永久泄漏。
     *
     * @return 外部副本路径；外部存储不可用或写入失败时返回 null（调用方按"无副本"处理）
     */
    fun exportWithExternalCopy(context: Context): Pair<File, File?> {
        val primary = export(context)
        val external = runCatching { copyToExternal(context, primary) }
            .onFailure { Logger.w("诊断包外部副本写入失败", it) }
            .getOrNull()
        if (external != null) {
            Logger.i("诊断包外部副本：${external.name}（adb 可直接 pull）")
        }
        return primary to external
    }

    /** 复制一份到应用专属外部目录，并只保留最近 [EXTERNAL_KEEP] 份。 */
    private fun copyToExternal(context: Context, source: File): File? {
        val root = context.getExternalFilesDir(null) ?: return null  // 外部存储不可用
        val dir = File(root, DIR_NAME).apply { mkdirs() }
        val target = File(dir, source.name)
        source.inputStream().use { input ->
            BufferedOutputStream(target.outputStream()).use { output -> input.copyTo(output) }
        }
        // 只保留最近 N 份：按文件名时间戳倒序（diagnostics_yyyyMMdd_HHmmss.zip 字典序即时间序）
        dir.listFiles { f -> f.name.startsWith("diagnostics_") && f.name.endsWith(".zip") }
            ?.sortedByDescending { it.name }
            ?.drop(EXTERNAL_KEEP)
            ?.forEach { it.delete() }
        return target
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
