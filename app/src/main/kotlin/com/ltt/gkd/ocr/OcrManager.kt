package com.ltt.gkd.ocr

import android.annotation.SuppressLint

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Point
import android.hardware.HardwareBuffer
import android.os.Build
import android.view.Display
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.ltt.gkd.gesture.GestureSimulator
import com.ltt.gkd.data.rule.MatchTarget
import com.ltt.gkd.data.rule.MatchType
import com.ltt.gkd.data.rule.Rule
import com.ltt.gkd.util.Logger
import com.ltt.gkd.util.PrivacyRedaction
import com.ltt.gkd.util.NodeUtils
import com.ltt.gkd.util.PatternUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel // 导入 cancel 扩展（§5.59 P1-2 空闲释放作用域关闭）
import kotlinx.coroutines.launch // 导入 launch 扩展（§5.59 P1-2 空闲释放延时任务）
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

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
     * 设备/服务不具备截图能力，整条 OCR 链路不可用（审查 P0-#6）。
     *
     * 与 [Throttled] 分开：后者是"这次没试，可能是节流"，本类型是"永远试不了"。
     * 调用方不得据此写"未跳过"统计——截图都拿不到，等于没有 OCR 证据。
     */
    object Unavailable : OcrAttempt() // 无截图能力（整条链路不可用）

    /**
     * 真正执行了截图+识别（已通过节流与 in-flight 两道闸）。
     * @param hit 命中并已点击的规则；未命中为 null
     * @param recognizedSample 识别文本**摘要**（长度+哈希，不含原文）；命中或识别为空时为 null
     */
    data class Executed( // 真实执行结果
        val hit: Rule?, // 命中的规则，未命中为 null
        val recognizedSample: String? // 识别文本摘要（排查用，不含原文）
    ) : OcrAttempt() // 实现密封类
}

/**
 * 截图结果：把失败原因带回调用方与日志。
 *
 * 旧实现只返回 null，日志误写成"可能 Android <11"，在 Android 16 的
 * 超时路径上会误导排查。现在区分 unsupported_sdk / timeout / callback_error / oom。
 */
sealed class CaptureOutcome {
    data class Success(val bitmap: Bitmap) : CaptureOutcome()
    data class Failure(val reason: String, val code: Int? = null) : CaptureOutcome()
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
    // §5.59 P1-2：改为懒加载 + 空闲释放——识别器常驻时 ML Kit 原生分配是
    // RSS 238MB 的主要来源（vivo 实证被 LOW_MEMORY 击杀），空闲 10 分钟自动
    // close 释放，下次使用按需重建（重建代价数百毫秒，开屏场景可接受）。
    @Volatile private var recognizer: com.google.mlkit.vision.text.TextRecognizer? = null // 识别器引用（懒加载，空闲释放后为 null）
    private val recognizerLock = Any() // 识别器创建/释放的互斥锁（多协程并发安全）
    private val idleScope = kotlinx.coroutines.CoroutineScope( // 空闲释放专用作用域
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default // 监督 + 默认调度器
    )
    private var idleReleaseJob: kotlinx.coroutines.Job? = null // 空闲释放延时任务（每次使用重置）
    private val idleReleaseMs = 10 * 60 * 1000L // 空闲释放阈值：10 分钟未使用即释放

    // 按包名节流：记录每个应用上次 OCR 时间，避免同一应用高频截图，不同应用之间互不阻塞
    private val lastOcrTimeByPkg = ConcurrentHashMap<String, Long>() // 包名 → 上次 OCR 时间戳
    private val ocrIntervalMs = 2000L // 同一应用两次 OCR 的最小间隔，避免高频截图耗电
    private val screenshotTimeoutMs = 2000L // 截图超时上限（§5.38 A1：个别 ROM takeScreenshot 不回调导致协程挂死）
    private val recognizeTimeoutMs = 3000L // 识别超时上限（§5.38 A1：MLKit 偶发卡住不返回）
    // §5.39 B1 + §5.61：角部优先识别的裁剪比例——右上/右下两个角都裁小图优先识别，
    // 未命中再回退全屏；比例取"右侧 25% 宽 × 上/下 35% 高"覆盖绝大多数角标位置
    private val cornerWidthRatio = 0.25f // 角部宽度占全屏宽比例
    private val cornerHeightRatio = 0.35f // 角部高度占全屏高比例
    // in-flight 去重：一次 OCR（截图+识别）未结束时跳过新请求，杜绝重叠 takeScreenshot
    private val inFlight = AtomicBoolean(false) // 是否有 OCR 正在进行
    // §5.61：全屏识别配额从 1 次放宽到 2 次——旧实现"每次打开仅一次"，
    // 若第一次扫在广告渲染完成之前（实测广告常延迟 3-4 秒出现），右下角等
    // 角部覆盖不到的位置就彻底失去机会（vivo 商城实测漏跳）。
    // 配额 2 次既给了"补扫"机会，又把每次开屏的额外全屏开销限制在最多一次。
    private val maxFullScreenPerLaunch = 2 // 每次打开最多全屏识别次数
    private val fullScreenUsedInLaunch = AtomicInteger(0) // 本次打开已用的全屏配额
    private val triggerCount = AtomicInteger(0) // OCR 触发次数（含角部路径）
    private val fullScreenCount = AtomicInteger(0) // 全屏识别次数
    private val hitCount = AtomicInteger(0) // 命中次数
    private val unsupportedLogged = AtomicBoolean(false) // 低版本不支持截图只提示一次

    // ---------- §5.63 OCR 自适应降级 ----------
    // 实测 5 天：触发 439 次，命中仅 3 次（0.68%），全屏回退 307 次——对这些包继续 OCR 纯属耗电。
    /** 直接禁用 OCR 的前缀：命中率过低且开屏结构稳定，靠控件树规则已足够。 */
    private val ocrBannedPrefixes = setOf(
        "tv.danmaku.bili", // 哔哩哔哩（114 次触发 0 命中）
        "com.taobao.taobao", // 淘宝（61 次触发 0 命中）
        "com.deepseek" // DeepSeek（28 次触发 0 命中）
    )
    /** 包名 → 连续未命中次数。 */
    private val missStreakByPkg = ConcurrentHashMap<String, Int>() // 连续 miss 计数
    /** 包名 → OCR 冷却截止时间：连续 miss 达阈值后 24 小时内不再截图。 */
    private val ocrCooldownUntilByPkg = ConcurrentHashMap<String, Long>() // 冷却截止时间
    private val missStreakLimit = 5 // 连续未命中阈值
    private val missCooldownMs = 24 * 60 * 60 * 1000L // 冷却 24 小时

    /** OCR 运行计数快照（服务启动以来累计），供日志/诊断包与真机复验对比。 */
    data class Stats(val triggers: Int, val fullScreens: Int, val hits: Int)

    fun stats(): Stats = Stats(triggerCount.get(), fullScreenCount.get(), hitCount.get())

    /**
     * 对候选 OCR 规则尝试匹配+点击。
     *
     * 流程：节流判断 → 截图 → MLKit 识别 → 在文本块中匹配关键词 → 命中后调用 [gesture] 点击。
     *
     * 返回 [OcrAttempt] 区分三种"未命中"：
     * - [OcrAttempt.Throttled]：被节流/in-flight 拦下，本次未截图（调用方不应视为"尝试过"）
     * - [OcrAttempt.Unavailable]：服务未声明 canTakeScreenshot，整条链路不可用（不得污染统计）
     * - [OcrAttempt.Executed]：真正执行了截图+识别（hit 为命中的规则，未命中为 null 并附识别样本）
     *
     * @param rules 待尝试的 OCR 规则列表
     * @param pkg 当前前台包名（用于日志）
     * @param coldLaunch 是否冷启动（§5.38 B2）：冷启动保持 2s 节流命中优先；热启动拉长到 4s 省电，窗口内仍至少一次兜底
     * @param allowFullScreen 是否允许回退全屏识别（由开屏窗口预判决定，避免首页误触发全屏 OCR）
     * @return 本次尝试结果（见 [OcrAttempt]）
     */
    suspend fun matchAndClick(
        rules: List<Rule>,
        pkg: String,
        coldLaunch: Boolean = true,
        allowFullScreen: Boolean = true
    ): OcrAttempt { // 入口：匹配+点击
        if (rules.isEmpty()) return OcrAttempt.Throttled // 无规则直接返回（未尝试）
        // 审查 P0-#6：服务已不声明 canTakeScreenshot（真机二分实证该能力是掉绑触发点），
        // 整条 OCR 链路 100% 空转——11-20 全天 17 次 ocr_trigger 全部 no_capability。
        // 提前短路：不计触发、不刷 WARN、不把"截图失败"记成"识别不到"污染未跳过统计。
        if (!hasScreenshotCapability()) { // 无截图能力
            Logger.sampled(
                "ocr_no_capability",
                10 * 60 * 1000L,
                "OCR 已短路：无障碍服务未声明 canTakeScreenshot（恢复能力前整条链路不可用）"
            )
            return OcrAttempt.Unavailable // 不算尝试
        }
        val now = System.currentTimeMillis() // 当前时间
        if (isOcrBanned(pkg)) { // 固定禁 OCR 包：命中率为 0，直接不做截图
            Logger.sampled("ocr_banned:$pkg", 5 * 60 * 1000L, "OCR 已禁用($pkg)：该包实测命中率过低")
            return OcrAttempt.Throttled // 未尝试
        }
        val cooldownUntil = ocrCooldownUntilByPkg[pkg] ?: 0L // 自适应冷却截止时间
        if (now < cooldownUntil) { // 连续未命中后的冷却期
            Logger.sampled(
                "ocr_cooldown:$pkg",
                60_000L,
                "OCR 冷却中($pkg，剩 ${(cooldownUntil - now) / 60_000} 分钟)"
            )
            return OcrAttempt.Throttled // 未尝试
        }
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
        triggerCount.incrementAndGet() // 计数：一次真实 OCR 触发
        Logger.event(Logger.Level.I, "ocr_trigger", "pkg" to pkg, "cold" to coldLaunch, "allow_full" to allowFullScreen) // 结构化事件
        try { // 保证无论成功/失败/取消都释放 in-flight 标志
            val capture = captureScreen() // 截图
            if (capture is CaptureOutcome.Failure) { // 截图失败：带原因码，不再误诊为 Android <11
                when (capture.reason) { // 按原因分级
                    "unsupported_sdk" -> if (unsupportedLogged.compareAndSet(false, true)) {
                        Logger.w("截图不可用：${capture.reason}（设备低于 Android 11）")
                    } // 低版本只提示一次
                    "timeout" -> Logger.w("截图失败：等待系统回调超时（${screenshotTimeoutMs}ms）")
                    else -> Logger.event(
                        Logger.Level.W,
                        "ocr_capture_failed",
                        "reason" to capture.reason,
                        "code" to capture.code,
                        "pkg" to pkg
                    ) // 结构化记录真实原因码
                }
                return OcrAttempt.Executed(hit = null, recognizedSample = null) // 已真实尝试，未命中
            }
            val bitmap = (capture as CaptureOutcome.Success).bitmap // 成功截图
            try { // 保证全屏 bitmap 在 finally 中被统一回收
                // ---------- §5.39 B1 + §5.61：三级识别（右上 → 右下 → 全屏回退） ----------
                // 第一/二级：依次裁右上、右下两个角部小图识别（跳过按钮最常见位置；
                // 小图识别快、文字占比大、干扰少）。双角设计让右下角广告获得与右上
                // 相同的多次尝试机会，不再只依赖"每次打开一次"的全屏识别。
                var hit: Pair<Rule, Point>? = null // 命中的 (规则, 全屏坐标)
                var cornerTried = false // 本次是否成功裁剪并识别过任一角部（用于回退日志）
                var cornerTextSeen = false // 角部是否识别出任何文字（§5.63 全屏回退前置条件）
                for (region in OcrRegions.corners(bitmap.width, bitmap.height, cornerWidthRatio, cornerHeightRatio)) {
                    val corner = cropRegion(bitmap, region) ?: continue // 裁剪失败跳过该角
                    cornerTried = true // 至少尝试过一次角部识别
                    try { // 保证角部小图被回收
                        val cornerText = try { // 识别角部小图，捕获异常
                            recognizeText(corner) // MLKit 识别
                        } catch (e: CancellationException) { // 协程取消
                            throw e // 取消不是识别失败，继续上抛
                        } catch (e: Exception) { // 出现异常
                            Logger.w("OCR 角部识别失败", e) // 打 warn 日志
                            null // 标记为 null
                        }
                        val cornerHit = cornerText?.let { firstHit(it, rules) } // 在角部文字中找关键词
                        if (cornerText != null) cornerTextSeen = true // 记录角部确实识别出了文字
                        if (cornerHit != null) { // 角部直接命中
                            val (rule, p) = cornerHit // 解构角部命中结果（坐标相对角部小图）
                            // 角部小图坐标 → 全屏坐标平移：X 加左侧被裁宽度，Y 加上方被裁高度
                            // （右上角 top=0，右下角 top=fullHeight-ch，公式对两者通用）
                            hit = rule to Point(p.x + region.left, p.y + region.top) // 平移到全屏屏幕坐标
                            Logger.d("OCR 角部优先命中（left=${region.left}, top=${region.top}）") // 记录命中角
                        }
                    } finally {
                        if (!corner.isRecycled) corner.recycle() // 回收角部小图
                    }
                    if (hit != null) break // 命中即停止后续角部识别
                }
                // 第三级：角部未命中 → 回退全屏识别（§5.61 每次打开最多 maxFullScreenPerLaunch 次）
                var fullText: Text? = null // 全屏识别结果（用于样本摘要）
                // §5.63：角部已成功裁剪并识别、却一个字都没识别出来 → 当前页面大概率不是广告，
                // 直接放弃全屏（全屏开销是角部的 4 倍以上）；裁剪本身失败时仍保留全屏兜底
                val canFallback = !cornerTried || cornerTextSeen // 是否允许全屏回退
                if (hit == null && allowFullScreen && !canFallback) { // 角部无文字 → 不开全屏
                    Logger.sampled(
                        "ocr_no_corner_text:$pkg",
                        60_000L,
                        "OCR 角部无文字结果，跳过全屏回退($pkg)"
                    ) // 采样记录放弃原因
                }
                val used = if (hit == null && allowFullScreen && canFallback) {
                    fullScreenUsedInLaunch.incrementAndGet() // 占用一次全屏配额
                } else {
                    Int.MAX_VALUE // 不占用
                }
                if (hit == null && allowFullScreen && canFallback && used <= maxFullScreenPerLaunch) { // 配额内且允许全屏
                    if (cornerTried) Logger.d("OCR 角部未命中，回退全屏识别（第 $used 次）") // 记录回退
                    fullScreenCount.incrementAndGet() // 计数：全屏识别
                    val scaled = scaleForOcr(bitmap) // 按最大宽度降采样
                    try { // 保证缩略图回收
                        fullText = try { // 识别全屏，捕获异常
                            recognizeText(scaled.bitmap) // MLKit 识别
                        } catch (e: CancellationException) { // 协程取消
                            throw e // 取消不是识别失败，继续上抛
                        } catch (e: Exception) { // 出现异常
                            Logger.w("OCR 识别失败", e) // 打 warn 日志
                            null // 标记为 null
                        }
                        // 缩略图坐标需按缩放比例还原为屏幕坐标
                        hit = fullText?.let { firstHit(it, rules) }?.let { (rule, p) ->
                            rule to Point(
                                (p.x / scaled.scale).roundToInt(),
                                (p.y / scaled.scale).roundToInt()
                            )
                        }
                    } finally {
                        if (scaled.owned && !scaled.bitmap.isRecycled) scaled.bitmap.recycle() // 只回收自建缩略图
                    }
                } else if (hit == null && allowFullScreen && canFallback) {
                    // 配额已用完：记录剩余机会，便于排查"扫早了"导致的漏跳
                    Logger.d("OCR 本次打开全屏配额已用完（$maxFullScreenPerLaunch 次），跳过重复全屏") // §5.61
                }
                if (hit == null) { // 两级均未命中
                    val sample = PrivacyRedaction.summary(fullText?.text) // 只记长度+哈希，不落识别原文
                    noteMiss(pkg) // §5.63：累计连续未命中，达阈值后 24 小时不再 OCR
                    Logger.event(Logger.Level.D, "ocr_miss", "pkg" to pkg, "text" to sample) // 结构化未命中事件
                    return OcrAttempt.Executed(hit = null, recognizedSample = sample) // 真实执行后未命中
                }
                val found = hit // 上一分支已排除 null，smart cast 为非空；不再使用 !! 避免遗漏路径崩溃
                missStreakByPkg.remove(pkg) // 识别到关键词即清零连续未命中计数
                val (hitRule, point) = found // 解构命中结果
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
                if (ok) { // 点击成功
                    hitCount.incrementAndGet() // 计数：命中
                    Logger.event(Logger.Level.I, "ocr_hit", "pkg" to pkg, "rule" to hitRule.id) // 结构化命中事件
                    return OcrAttempt.Executed(hit = hitRule, recognizedSample = null) // 点击成功返回命中的规则
                }
                // 点击失败：保留文本摘要便于排查（角部路径无全屏样本则传 null）
                Logger.w("OCR 命中但点击失败(${hitRule.id})") // 记录点击失败
                return OcrAttempt.Executed(hit = null, recognizedSample = PrivacyRedaction.summary(fullText?.text)) // 未命中
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle() // 统一回收全屏图（两级识别均结束）
            }
        } finally {
            inFlight.set(false) // 释放 in-flight 标志，允许下一次 OCR
        }
    }

    @SuppressLint("NewApi") // 首行已做 SDK_INT < R 的运行时守卫，lint 无法跨越 suspend 提前返回识别
    private fun hasScreenshotCapability(): Boolean { // 内部：截图能力判定
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false // Android 11 以下不支持
        val caps = runCatching { service.serviceInfo?.capabilities ?: 0 }.getOrDefault(0) // 读取能力位
        return caps and android.accessibilityservice.AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT != 0
    }

    /**
     * 截图：使用无障碍 API（API 30+）。返回可独立使用的 ARGB Bitmap。
     *
     * 资源管理要点：
     * - [AccessibilityService.ScreenshotResult] 持有 [HardwareBuffer] 与 [android.graphics.ColorSpace]。
     * - 通过 [Bitmap.wrapHardwareBuffer] 包装为硬件 Bitmap，再 copy 出一份软 Bitmap（ARGB_8888）。
     * - 使用完毕后关闭 [HardwareBuffer]（AutoCloseable），避免资源泄漏。
     *
     * @return 截图成功返回 [CaptureOutcome.Success]；失败返回带原因码的 [CaptureOutcome.Failure]
     */
    @SuppressLint("NewApi") // 首行已做 SDK_INT < R 的运行时守卫，lint 无法跨越 suspend 提前返回识别
    private suspend fun captureScreen(): CaptureOutcome { // 内部：截图（返回原因码）
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return CaptureOutcome.Failure("unsupported_sdk") // Android 11 以下不支持
        // 能力守卫（2026-11-19）：为规避 vivo 在微信/银行等敏感界面强制关闭无障碍，
        // 服务已不再声明 canTakeScreenshot（真机二分实证该能力是掉绑触发点之一）。
        // 未声明时调用 takeScreenshot 会被系统拒绝，这里提前返回，避免异常与无谓开销。
        val caps = runCatching { service.serviceInfo?.capabilities ?: 0 }.getOrDefault(0)
        if (caps and android.accessibilityservice.AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT == 0) {
            return CaptureOutcome.Failure("no_capability")
        }
        var failureCode: Int? = null // 系统回调的错误码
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
                            failureCode = error // 记录系统错误码
                            if (cont.isActive) cont.resume(null) // 协程仍活跃则恢复并返回 null
                        }
                    }
                )
            }
        }
        if (result == null) { // 超时或回调失败
            return if (failureCode != null) {
                CaptureOutcome.Failure("callback_error", failureCode) // 系统回调明确报错
            } else {
                CaptureOutcome.Failure("timeout") // 超时：不带错误码
            }
        }

        val hardwareBuffer: HardwareBuffer = result.hardwareBuffer // 取底层 HardwareBuffer
        val colorSpace = result.colorSpace // 取颜色空间
        try {
            val hardwareBitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, colorSpace) // 包装为硬件 Bitmap
                ?: return CaptureOutcome.Failure("wrap_null") // 包装失败
            val copy: Bitmap? = try { // 复制出软 Bitmap
                hardwareBitmap.copy(Bitmap.Config.ARGB_8888, false) // ARGB_8888 配置，无 mipmap
            } catch (oom: OutOfMemoryError) { // OOM
                Logger.w("截图 copy OOM", oom) // 打 warn 日志
                null
            } catch (e: Exception) { // 其他异常
                Logger.w("截图 copy 失败", e) // 打 warn 日志
                null
            } finally {
                hardwareBitmap.recycle() // 回收硬件 Bitmap
            }
            return if (copy != null) CaptureOutcome.Success(copy) else CaptureOutcome.Failure("copy_failed") // 返回结果
        } finally {
            hardwareBuffer.close() // HardwareBuffer 必须关闭，否则泄漏 native 内存
        }
    }

    /**
     * 全屏识别降采样：宽度超过 [maxWidth] 时按比例缩小，坐标用 [ScaledBitmap.scale] 还原。
     *
     * 为什么降采样：全屏 1080×2400 原图进入 MLKit 的耗时与内存约为 720 宽的 2.25 倍；
     * 开屏文字通常字号较大，720 宽仍可识别。
     */
    private data class ScaledBitmap(val bitmap: Bitmap, val scale: Float, val owned: Boolean)

    private fun scaleForOcr(full: Bitmap): ScaledBitmap {
        val maxWidth = 720
        if (full.width <= maxWidth) return ScaledBitmap(full, 1f, false) // 无需缩放
        val scale = maxWidth.toFloat() / full.width
        return try {
            val bitmap = Bitmap.createScaledBitmap(
                full,
                maxWidth,
                (full.height * scale).roundToInt().coerceAtLeast(1),
                true
            )
            ScaledBitmap(bitmap, scale, true)
        } catch (e: Exception) {
            Logger.w("OCR 降采样失败，回退原图", e)
            ScaledBitmap(full, 1f, false)
        }
    }

    /**
     * 调用 MLKit 中文识别（带超时上限，§5.38 A1）。
     *
     * @param bitmap 待识别的图片
     * @return 识别出的 [Text] 结构（含文本块/行/元素及坐标）；超时或失败返回 null
     */
    private suspend fun recognizeText(bitmap: Bitmap): Text? = // 内部：识别文本（超时保护）
        withTimeoutOrNull(recognizeTimeoutMs) { // 识别超时上限
            ensureRecognizer().process(InputImage.fromBitmap(bitmap, 0)).await() // 懒加载识别器后处理图片（旋转角 0）
        }

    /**
     * 取（或重建）识别器并重置空闲释放计时（§5.59 P1-2）。
     *
     * 每次 OCR 使用都会重置 10 分钟释放计时：持续无 OCR 需求时识别器被 close，
     * 释放 ML Kit 原生内存；下次使用按需重建。
     */
    private fun ensureRecognizer(): com.google.mlkit.vision.text.TextRecognizer { // 懒加载入口
        synchronized(recognizerLock) { // 创建互斥
            val existing = recognizer ?: TextRecognition.getClient( // 无实例则创建
                ChineseTextRecognizerOptions.Builder().build() // 中文识别器选项
            ).also { recognizer = it } // 缓存引用
            // 重置空闲释放计时（每次使用推迟释放 10 分钟）
            idleReleaseJob?.cancel() // 取消旧计时
            idleReleaseJob = idleScope.launch { // 新计时
                kotlinx.coroutines.delay(idleReleaseMs) // 等待空闲阈值
                synchronized(recognizerLock) { // 释放互斥
                    runCatching { recognizer?.close() } // 关闭识别器（忽略异常）
                    recognizer = null // 置空引用
                    Logger.d("OCR 识别器空闲释放（${idleReleaseMs / 60000} 分钟未使用），下次按需重建") // 记录释放
                }
            }
            return existing // 返回实例
        }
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
     * 按区域裁剪全屏截图（§5.39 B1 → §5.61 支持右上/右下双角）。
     *
     * 裁出小图优先识别：小图识别更快，且"跳过"文字在小图中占比更大、干扰文字更少。
     * 调用方负责回收返回的 Bitmap。
     *
     * @param full 全屏截图
     * @param region 目标区域（由 [OcrRegions.corners] 计算，坐标相对全屏）
     * @return 区域小图；裁剪失败（含 OOM）返回 null（调用方自然跳过该区域）
     */
    private fun cropRegion(full: Bitmap, region: OcrRegions.Region): Bitmap? { // 内部：按区域裁剪
        return try { // 裁剪并捕获异常
            Bitmap.createBitmap(full, region.left, region.top, region.width, region.height) // 按区域裁出
        } catch (e: Exception) { // 裁剪失败（含 OOM 等）
            Logger.w("OCR 角部裁剪失败（left=${region.left}, top=${region.top}）", e) // 打 warn 日志
            null // 返回 null，调用方跳过该区域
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
        fullScreenUsedInLaunch.set(0) // 新一次打开重置全屏配额（§5.61：每次打开最多 2 次）
    }

    /** 是否属于固定禁 OCR 的包（前缀匹配覆盖子包）。 */
    private fun isOcrBanned(pkg: String): Boolean =
        ocrBannedPrefixes.any { pkg == it || pkg.startsWith("$it.") } // 精确或子包

    /**
     * 记录一次"真实执行但未命中"（§5.63 自适应降级）。
     *
     * 连续 [missStreakLimit] 次未命中说明该包的开屏页对 OCR 不友好（WebView 渲染、
     * 图片化按钮），继续每次截图只会耗电；冷却 [missCooldownMs] 后自动恢复尝试。
     */
    private fun noteMiss(pkg: String) {
        val streak = missStreakByPkg.merge(pkg, 1, Int::plus) ?: 1 // 累加连续未命中
        if (streak < missStreakLimit) return // 未达阈值
        val until = System.currentTimeMillis() + missCooldownMs // 冷却截止时间
        if ((ocrCooldownUntilByPkg[pkg] ?: 0L) >= until) return // 已在更长的冷却期内
        ocrCooldownUntilByPkg[pkg] = until // 写入冷却
        missStreakByPkg[pkg] = 0 // 清零，冷却结束后重新累计
        Logger.w("OCR 连续 $streak 次未命中($pkg)，暂停 ${missCooldownMs / 3_600_000} 小时 OCR")
    }

    /**
     * 提前释放识别器（§5.63 内存治理）：onTrimMemory 等内存压力信号到来时调用，
     * 不等 10 分钟空闲计时。下次 OCR 会按需重建。
     */
    fun releaseIdleRecognizer(reason: String) {
        synchronized(recognizerLock) { // 释放互斥
            val current = recognizer ?: return // 未创建则无需释放
            idleReleaseJob?.cancel() // 取消空闲计时
            idleReleaseJob = null // 清空任务引用
            runCatching { current.close() } // 关闭识别器（忽略异常）
                .onFailure { Logger.w("TextRecognizer 提前释放失败", it) } // 失败记 warn
            recognizer = null // 置空引用
            Logger.i("OCR 识别器提前释放（$reason），下次按需重建") // 记录释放原因
        }
    }

    /**
     * 释放 MLKit TextRecognizer 资源。
     * 由 [com.ltt.gkd.service.SkipAccessibilityService.onUnbind] 调用。
     */
    fun close() { // 入口：关闭资源
        idleReleaseJob?.cancel() // §5.59 P1-2：取消空闲释放计时
        idleScope.cancel() // 取消空闲释放作用域（服务解绑后不再需要）
        synchronized(recognizerLock) { // 释放互斥
            runCatching { recognizer?.close() } // 关闭识别器，忽略异常
                .onFailure { Logger.w("TextRecognizer 关闭失败", it) } // 失败时打 warn 日志
            recognizer = null // 置空引用
        }
    }
}
