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
import com.ltt.gkd.util.NodeUtils // 导入 NodeUtils，安全回收无障碍节点（点击前核对前台用）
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
    // §5.39 B1：角部优先识别的裁剪比例——跳过按钮最常见于右上角，先裁小图识别更快更准，
    // 未命中再回退全屏；比例取"右侧 25% 宽 × 顶部 35% 高"覆盖绝大多数角标位置
    private val cornerWidthRatio = 0.25f // 角部宽度占全屏宽比例
    private val cornerHeightRatio = 0.35f // 角部高度占全屏高比例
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
            try { // 保证全屏 bitmap 在 finally 中被统一回收
                // ---------- §5.39 B1：两级识别（角部优先 → 全屏回退） ----------
                // 第一级：裁右上角小图识别（跳过按钮最常见位置；小图识别快、文字占比大、干扰少）
                var hit: Pair<Rule, Point>? = null // 命中的 (规则, 全屏坐标)
                val corner = cropTopRight(bitmap) // 裁出右上角小图
                if (corner != null) { // 裁剪成功
                    try { // 保证角部小图被回收
                        val cornerText = try { // 识别角部小图，捕获异常
                            recognizeText(corner) // MLKit 识别
                        } catch (e: Exception) { // 出现异常
                            Logger.w("OCR 角部识别失败", e) // 打 warn 日志
                            null // 标记为 null
                        }
                        val cornerHit = cornerText?.let { firstHit(it, rules) } // 在角部文字中找关键词
                        if (cornerHit != null) { // 角部直接命中
                            val (rule, p) = cornerHit // 解构角部命中结果（坐标相对角部小图）
                            // 关键：角部小图坐标 → 全屏坐标平移（X 加左侧被裁掉宽度；顶部未裁 Y 无偏移）
                            hit = rule to Point(p.x + (bitmap.width - corner.width), p.y) // 平移到全屏屏幕坐标
                            Logger.d("OCR 角部优先命中") // 记录角部命中路径
                        }
                    } finally {
                        if (!corner.isRecycled) corner.recycle() // 回收角部小图
                    }
                }
                // 第二级：角部未命中 → 回退全屏识别（原路径）
                var fullText: Text? = null // 全屏识别结果（用于样本日志）
                if (hit == null) { // 角部未命中才做全屏
                    if (corner != null) Logger.d("OCR 角部未命中，回退全屏识别") // 记录回退
                    fullText = try { // 识别全屏，捕获异常
                        recognizeText(bitmap) // MLKit 识别
                    } catch (e: Exception) { // 出现异常
                        Logger.w("OCR 识别失败", e) // 打 warn 日志
                        null // 标记为 null
                    }
                    hit = fullText?.let { firstHit(it, rules) } // 在全屏文字中找关键词
                }
                if (hit == null) { // 两级均未命中
                    // 识别成功但所有规则未命中：打印识别文本样本（消除"识别了但没命中"的观测盲区，
                    // 用于事后区分"没广告（识别出首页内容）"与"有广告但无'跳过'文字（纯图/倒计时角标）"）。
                    // 样本截断 120 字符并压平换行；日志仅存本机私有目录（不上传），隐私风险可控。
                    val sample = fullText?.text?.replace('\n', ' ')?.take(120) // 识别文本摘要（仅全屏路径有样本）
                    if (sample != null) Logger.d("OCR 未命中($pkg)，识别文本样本: $sample") // 记录识别样本日志
                    return OcrAttempt.Executed(hit = null, recognizedSample = sample) // 真实执行后未命中
                }
                val (hitRule, point) = hit!! // 解构命中结果（此处 hit 必非空）
                Logger.i("OCR 命中规则 ${hitRule.id} 在 $point") // 记录命中
                // ---------- §5.39 D1-lite：点击前核对前台窗口仍是目标应用 ----------
                // 截图/识别耗时可达数百毫秒，期间用户可能已切走应用；
                // 不核对就把"跳过"点击落到新应用上（跨窗口误点）。核对失败视为未命中。
                val fgRoot = service.rootInActiveWindow // 取当前活动窗口根节点
                val fgPkg = fgRoot?.packageName?.toString() // 当前窗口真实包名
                NodeUtils.safeRecycle(fgRoot) // 立即回收根节点（只读包名，用完即弃）
                if (fgPkg != pkg) { // 前台已切走
                    Logger.d("OCR 命中但前台已切走($pkg -> $fgPkg)，放弃点击") // 记录放弃原因
                    return OcrAttempt.Executed(hit = null, recognizedSample = null) // 视为未命中（不点击）
                }
                val ok = gesture.tapAt(point.x.toFloat(), point.y.toFloat()) // 在命中坐标点击
                if (ok) return OcrAttempt.Executed(hit = hitRule, recognizedSample = null) // 点击成功返回命中的规则
                // 点击失败：保留全屏样本便于排查（角部路径无全屏样本则传 null）
                Logger.w("OCR 命中但点击失败(${hitRule.id})") // 记录点击失败
                return OcrAttempt.Executed(hit = null, recognizedSample = fullText?.text?.replace('\n', ' ')?.take(120)) // 未命中
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle() // 统一回收全屏图（两级识别均结束）
            }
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
     * 在识别结果中按规则优先级找第一个关键词命中（§5.39 B1）。
     *
     * 与逐规则循环等价，抽出便于角部/全屏两级识别复用。
     *
     * @param text OCR 识别结果
     * @param rules 候选规则列表（调用方已按优先级排序）
     * @return 命中的 (规则, 命中坐标)；全部未命中返回 null。注意坐标相对传入的识别图
     */
    private fun firstHit(text: Text, rules: List<Rule>): Pair<Rule, Point>? { // 内部：按规则序找首个命中
        for (rule in rules) { // 遍历候选规则
            val target = rule.match // 取匹配目标
            val point = findKeyword(text, target) ?: continue // 查找关键词，无命中跳过
            return rule to point // 返回首个命中的规则与坐标
        }
        return null // 全部未命中返回 null
    }

    /**
     * 裁剪全屏截图的右上角区域（§5.39 B1）。
     *
     * 跳过按钮最常见于右上角；裁出小图优先识别：小图识别更快，且"跳过"文字
     * 在小图中占比更大、干扰文字更少。调用方负责回收返回的 Bitmap。
     *
     * @return 右上角小图（宽 [cornerWidthRatio] × 高 [cornerHeightRatio]）；
     *         全屏尺寸异常或裁剪失败返回 null（调用方自然回退全屏识别）
     */
    private fun cropTopRight(full: Bitmap): Bitmap? { // 内部：裁剪右上角
        val w = full.width // 全屏宽
        val h = full.height // 全屏高
        if (w <= 0 || h <= 0) return null // 尺寸异常直接返回 null
        val cw = (w * cornerWidthRatio).toInt().coerceIn(1, w) // 角部宽（至少 1px，不超屏宽）
        val ch = (h * cornerHeightRatio).toInt().coerceIn(1, h) // 角部高（至少 1px，不超屏高）
        return try { // 裁剪并捕获异常
            Bitmap.createBitmap(full, w - cw, 0, cw, ch) // 从右上角（x=w-cw, y=0）裁出
        } catch (e: Exception) { // 裁剪失败（含 OOM 等）
            Logger.w("OCR 角部裁剪失败", e) // 打 warn 日志
            null // 返回 null，调用方回退全屏识别
        }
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
