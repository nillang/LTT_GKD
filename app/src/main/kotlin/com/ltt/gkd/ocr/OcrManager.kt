package com.ltt.gkd.ocr // 包声明：本文件属于 OCR 包 com.ltt.gkd.ocr

import android.accessibilityservice.AccessibilityService // 导入 AccessibilityService，作为 service 字段类型
import android.graphics.Bitmap // 导入 Bitmap，图像处理
import android.graphics.Point // 导入 Point，返回命中坐标
import android.hardware.HardwareBuffer // 导入 HardwareBuffer，截图底层资源
import android.os.Build // 导入 Build，判断 SDK 版本
import android.view.Display // 导入 Display，指定主屏
import com.google.mlkit.vision.common.InputImage // 导入 InputImage，MLKit 输入图像
import com.google.mlkit.vision.text.Text // 导入 Text，识别结果
import com.google.mlkit.vision.text.TextRecognition // 导入 TextRecognition，文本识别入口
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions // 导入中文识别器选项
import com.ltt.gkd.gesture.GestureSimulator // 导入 GestureSimulator，OCR 命中后点击
import com.ltt.gkd.data.rule.MatchTarget // 导入 MatchTarget，匹配目标配置
import com.ltt.gkd.data.rule.MatchType // 导入 MatchType，匹配类型
import com.ltt.gkd.data.rule.Rule // 导入 Rule，规则数据类
import com.ltt.gkd.util.Logger // 导入 Logger，日志
import com.ltt.gkd.util.PatternUtils // 导入 PatternUtils，正则编译
import kotlinx.coroutines.suspendCancellableCoroutine // 导入 suspendCancellableCoroutine，回调转挂起
import kotlinx.coroutines.tasks.await // 导入 await，Task 转挂起
import kotlinx.coroutines.withTimeoutOrNull // 导入 withTimeoutOrNull，截图/识别超时上限（§5.38 A1）
import kotlin.coroutines.resume // 导入 resume，恢复协程
import java.util.concurrent.ConcurrentHashMap // 导入 ConcurrentHashMap，按包名节流的时间戳表
import java.util.concurrent.atomic.AtomicBoolean // 导入 AtomicBoolean，OCR in-flight 去重标志

/**
 * OCR 兜底单次尝试结果（供调用方区分"压根没尝试"与"真实尝试后未命中"）。
 *
 * 背景（§5.36）：应用打开记录此前把"存在专属规则"直接标记为"未跳过"，
 * 热启动无广告/广告未填充时也会被误标，造成"有广告没跳过"的假象误导用户。
 * 引入该结果类型后，调用方只有收到 [Executed]（本次真正执行了截图+识别）
 * 且未命中时，才把打开记录升级为"未跳过"；[Throttled]（被节流/in-flight 拦下、
 * 未产生任何截图）保持"无广告"状态不变。
 */
sealed class OcrAttempt { // OCR 尝试结果密封类

    /** 被按包名节流或 in-flight 去重拦下，本次未截图未识别。 */
    object Throttled : OcrAttempt() // 未尝试（节流/进行中）

    /**
     * 真正执行了截图+识别（已通过节流与 in-flight 两道闸）。
     * @param hit 命中并已点击的规则；未命中为 null
     * @param recognizedSample 识别文本样本（未命中时用于日志排查：区分"没广告（识别出首页内容）"
     *                          与"有广告但无'跳过'文字（识别出倒计时角标等）"）；命中或识别为空时为 null
     */
    data class Executed( // 真实执行结果
        val hit: Rule?, // 命中的规则，未命中为 null
        val recognizedSample: String? // 识别文本样本（排查用），无则为 null
    ) : OcrAttempt() // 实现密封类
}

/**
 * OCR 兜底：当控件树中找不到"跳过"等文字时，截图识别文本坐标并点击。
 *
 * 截图方式：
 * - Android 11+（API 30+）：使用 [AccessibilityService.takeScreenshot]
 * - Android 8.x/9.x：不支持（返回 null，调用方自然走兜底失败）
 *
 * 隐私：所有识别均端侧进行，图片不离开设备。
 *
 * @param service 无障碍服务，用于调用系统截图 API
 * @param gesture 手势模拟器，用于在 OCR 命中后执行点击
 */
class OcrManager(
    private val service: AccessibilityService, // 无障碍服务
    private val gesture: GestureSimulator // 手势模拟器
) {

    // MLKit 中文文本识别器（端侧离线模型）
    private val recognizer = TextRecognition.getClient( // 创建识别器
        ChineseTextRecognizerOptions.Builder().build() // 中文识别器选项
    )

    // 按包名节流：记录每个应用上次 OCR 时间，避免同一应用高频截图，不同应用之间互不阻塞
    private val lastOcrTimeByPkg = ConcurrentHashMap<String, Long>() // 包名 → 上次 OCR 时间戳
    private val ocrIntervalMs = 2000L // 同一应用两次 OCR 的最小间隔，避免高频截图耗电
    private val screenshotTimeoutMs = 2000L // 截图超时上限（§5.38 A1：个别 ROM takeScreenshot 不回调导致协程挂死）
    private val recognizeTimeoutMs = 3000L // 识别超时上限（§5.38 A1：MLKit 偶发卡住不返回）
    // in-flight 去重：一次 OCR（截图+识别）未结束时跳过新请求，杜绝重叠 takeScreenshot
    private val inFlight = AtomicBoolean(false) // 是否有 OCR 正在进行

    /**
     * 对候选 OCR 规则尝试匹配+点击。
     *
     * 流程：节流判断 → 截图 → MLKit 识别 → 在文本块中匹配关键词 → 命中后调用 [gesture] 点击。
     *
     * 返回 [OcrAttempt] 区分两种"未命中"：
     * - [OcrAttempt.Throttled]：被节流/in-flight 拦下，本次未截图（调用方不应视为"尝试过"）
     * - [OcrAttempt.Executed]：真正执行了截图+识别（hit 为命中的规则，未命中为 null 并附识别样本）
     *
     * @param rules 待尝试的 OCR 规则列表
     * @param pkg 当前前台包名（用于日志）
     * @param coldLaunch 是否冷启动（§5.38 B2）：冷启动保持 2s 节流命中优先；热启动拉长到 4s 省电，窗口内仍至少一次兜底
     * @return 本次尝试结果（见 [OcrAttempt]）
     */
    suspend fun matchAndClick(rules: List<Rule>, pkg: String, coldLaunch: Boolean = true): OcrAttempt { // 入口：匹配+点击
        if (rules.isEmpty()) return OcrAttempt.Throttled // 无规则直接返回（未尝试）
        val now = System.currentTimeMillis() // 当前时间
        // 按包名节流：同一应用距上次 OCR 不足间隔则跳过，避免高频截图耗电；间隔随冷/热启动自适应（§5.38 B2）
        val interval = if (coldLaunch) ocrIntervalMs else ocrIntervalMs * 2 // 热启动节流翻倍
        if (now - (lastOcrTimeByPkg[pkg] ?: 0L) < interval) { // 距上次不足间隔
            Logger.d("OCR 节流中($pkg)，跳过本次") // 记录 debug
            return OcrAttempt.Throttled // 未尝试，调用方保持原状态
        }
        // in-flight 去重：已有 OCR 进行中则跳过，杜绝重叠 takeScreenshot（系统会限流报错）
        if (!inFlight.compareAndSet(false, true)) { // 抢不到执行权，说明有一次 OCR 未结束
            Logger.d("OCR 进行中，跳过本次($pkg)") // 记录 debug
            return OcrAttempt.Throttled // 未尝试，调用方保持原状态
        }
        lastOcrTimeByPkg[pkg] = now // 记录本次 OCR 时间（按包名）
        try { // 保证无论成功/失败/取消都释放 in-flight 标志
            val bitmap = captureScreen() ?: run { // 截图，失败时
                Logger.w("截图失败（可能 Android <11 不支持无障碍截图）") // 打 warn 日志
                return OcrAttempt.Executed(hit = null, recognizedSample = null) // 已真实尝试（过了两道闸），未命中
            }
            // 注意：必须保证下方 try/finally 中 bitmap 一定被 recycle
            val text: Text? = try { // 识别文本，捕获异常
                recognizeText(bitmap) // 调用 MLKit 识别
            } catch (e: Exception) { // 出现异常
                Logger.w("OCR 识别失败", e) // 打 warn 日志
                null // 标记为 null
            } finally {
                // recognizeText 已完成（或抛异常），不再持有 bitmap
                if (!bitmap.isRecycled) bitmap.recycle() // 未回收则回收
            }
            if (text == null || text.text.isBlank()) return OcrAttempt.Executed(null, null) // 无识别结果（多为黑屏/纯图）视为未命中
            val recognized = text  // smart cast: 此后 recognized 一定非空

            for (rule in rules) { // 遍历候选规则
                val target = rule.match // 取匹配目标
                val point = findKeyword(recognized, target) ?: continue // 查找关键词，无命中跳过
                Logger.i("OCR 命中规则 ${rule.id} 在 $point") // 记录命中
                val ok = gesture.tapAt(point.x.toFloat(), point.y.toFloat()) // 在命中坐标点击
                if (ok) return OcrAttempt.Executed(hit = rule, recognizedSample = null) // 点击成功返回命中的规则
            }
            // 识别成功但所有规则未命中：打印识别文本样本（消除"识别了但没命中"的观测盲区，
            // 用于事后区分"没广告（识别出首页内容）"与"有广告但无'跳过'文字（纯图/倒计时角标）"）。
            // 样本截断 120 字符并压平换行；日志仅存本机私有目录（不上传），隐私风险可控。
            val sample = recognized.text.replace('\n', ' ').take(120) // 识别文本摘要
            Logger.d("OCR 未命中($pkg)，识别文本样本: $sample") // 记录识别样本日志
            return OcrAttempt.Executed(hit = null, recognizedSample = sample) // 真实执行后未命中
        } finally {
            inFlight.set(false) // 释放 in-flight 标志，允许下一次 OCR
        }
    }

    /**
     * 截图：使用无障碍 API（API 30+）。返回可独立使用的 ARGB Bitmap。
     *
     * 资源管理要点：
     * - [AccessibilityService.ScreenshotResult] 持有 [HardwareBuffer] 与 [android.graphics.ColorSpace]。
     * - 通过 [Bitmap.wrapHardwareBuffer] 包装为硬件 Bitmap，再 copy 出一份软 Bitmap（ARGB_8888）。
     * - 使用完毕后关闭 [HardwareBuffer]（AutoCloseable），避免资源泄漏。
     *
     * @return 软 Bitmap；API 低于 30 或截图失败返回 null
     */
    private suspend fun captureScreen(): Bitmap? { // 内部：截图
        // Android 11 以下无障碍服务不支持截图
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null // 低版本直接返回 null
        // §5.38 A1：takeScreenshot 可能不回调（个别 ROM 卡死），加超时上限，避免协程无限挂起
        val result: AccessibilityService.ScreenshotResult? = withTimeoutOrNull(screenshotTimeoutMs) { // 截图超时
            suspendCancellableCoroutine { cont -> // 把异步回调转挂起
                service.takeScreenshot( // 调用系统截图
                    Display.DEFAULT_DISPLAY, // 主屏
                    service.mainExecutor, // 主线程 executor
                    object : AccessibilityService.TakeScreenshotCallback { // 截图回调
                        override fun onSuccess(result: AccessibilityService.ScreenshotResult) { // 成功
                            if (cont.isActive) cont.resume(result) // 协程仍活跃则恢复并返回结果
                        }

                        override fun onFailure(error: Int) { // 失败
                            Logger.w("takeScreenshot 失败 code=$error") // 打 warn 日志
                            if (cont.isActive) cont.resume(null) // 协程仍活跃则恢复并返回 null
                        }
                    }
                )
            }
        }
        result ?: return null // 结果为 null（超时或失败）直接返回

        val hardwareBuffer: HardwareBuffer = result.hardwareBuffer // 取底层 HardwareBuffer
        val colorSpace = result.colorSpace // 取颜色空间
        // 包装为硬件 Bitmap，再 copy 出软 Bitmap 以便脱离 HardwareBuffer 生命周期独立使用
        val hardwareBitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, colorSpace) // 包装为硬件 Bitmap
        val copy: Bitmap? = try { // 复制出软 Bitmap
            hardwareBitmap?.copy(Bitmap.Config.ARGB_8888, false) // ARGB_8888 配置，无 mipmap
        } catch (oom: OutOfMemoryError) { // OOM 异常
            Logger.w("截图 copy OOM", oom) // 打 warn 日志
            null // 置空
        } catch (e: Exception) { // 其他异常
            Logger.w("截图 copy 失败", e) // 打 warn 日志
            null // 置空
        } finally {
            hardwareBitmap?.recycle() // 回收硬件 Bitmap
            hardwareBuffer.close() // HardwareBuffer 必须关闭，否则会泄漏 native 内存
        }
        return copy // 返回软 Bitmap
    }

    /**
     * 调用 MLKit 中文识别（带超时上限，§5.38 A1）。
     *
     * @param bitmap 待识别的图片
     * @return 识别出的 [Text] 结构（含文本块/行/元素及坐标）；超时或失败返回 null
     */
    private suspend fun recognizeText(bitmap: Bitmap): Text? = // 内部：识别文本（超时保护）
        withTimeoutOrNull(recognizeTimeoutMs) { // 识别超时上限
            recognizer.process(InputImage.fromBitmap(bitmap, 0)).await() // 处理图片并等待结果（旋转角 0）
        }

    /**
     * 在 OCR 结果中查找关键词，返回命中文字的中心坐标。
     *
     * 遍历文本块/行，对每个目标字符串编译 Pattern 并在行文本中查找：
     * - 整行命中：直接返回行边界框中心
     * - 部分命中：按命中字符在整行中的比例计算 X 坐标
     *
     * @param text OCR 识别结果
     * @param target 匹配目标配置
     * @return 命中位置 [Point]；未命中返回 null
     */
    private fun findKeyword(text: Text, target: MatchTarget): Point? { // 内部：查找关键词
        val patterns = target.text.map { compilePattern(it, target) } // 编译所有目标字符串为 Pattern
        for (block in text.textBlocks) { // 遍历文本块
            for (line in block.lines) { // 遍历行
                val lineText = line.text // 行文本
                for (p in patterns) { // 遍历每个 Pattern
                    val m = p.matcher(lineText) // 构造 matcher
                    if (m.find()) { // 找到匹配
                        val matchStart = m.start() // 匹配起始索引
                        val matchEnd = m.end() // 匹配结束索引
                        val frame = line.boundingBox ?: continue // 行边界框，无则跳过
                        if (matchStart == 0 && matchEnd == lineText.length) { // 整行命中
                            // 整行命中：使用行边界框中心点
                            return Point(frame.centerX(), frame.centerY()) // 返回行中心
                        }
                        // 部分命中：按命中字符位置在行宽中的比例换算 X 坐标
                        val ratio = (matchStart + matchEnd) / 2f / lineText.length.coerceAtLeast(1) // 计算比例
                        return Point( // 返回换算后的坐标
                            (frame.left + frame.width() * ratio).toInt(), // X 按 ratio 计算
                            frame.centerY() // Y 取行中心
                        )
                    }
                }
            }
        }
        return null // 全部未命中返回 null
    }

    /**
     * 编译单个匹配字符串为 [java.util.regex.Pattern]。
     *
     * @param raw 原始字符串
     * @param target 提供 regex / caseInsensitive 配置
     * @return 编译后的 Pattern
     */
    private fun compilePattern(raw: String, target: MatchTarget) = // 内部：编译 Pattern
        PatternUtils.compile(raw, target) // 委托 PatternUtils

    /**
     * 清空按包名 OCR 节流时间戳。
     *
     * 由 [com.ltt.gkd.accessibility.WindowEventProcessor] 在应用切换（pkg 变更）时调用，
     * 与 [com.ltt.gkd.data.rule.RuleEngine.resetThrottle] 保持对称：避免冷启动/快速切回时
     * 因上一次 OCR 留下的时间戳在 2 秒内被误判为"节流中"，导致开屏广告完全失去 OCR 兜底机会。
     */
    fun resetThrottle() { // 入口：重置 OCR 节流
        lastOcrTimeByPkg.clear() // 清空所有包名的上次 OCR 时间戳
    }

    /**
     * 释放 MLKit TextRecognizer 资源。
     * 由 [com.ltt.gkd.service.SkipAccessibilityService.onUnbind] 调用。
     */
    fun close() { // 入口：关闭资源
        runCatching { recognizer.close() } // 关闭识别器，忽略异常
            .onFailure { Logger.w("TextRecognizer 关闭失败", it) } // 失败时打 warn 日志
    }
}
