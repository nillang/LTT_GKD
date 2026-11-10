package com.ltt.gkd.accessibility

import com.ltt.gkd.data.launch.AdSignalDetector
import com.ltt.gkd.data.rule.MatchType
import com.ltt.gkd.data.rule.Rule
import com.ltt.gkd.ocr.SplashGate

/**
 * 跳过决策的纯逻辑（R-M11）。
 *
 * 从 [WindowEventProcessor] 中抽出"是否忽略事件、是否仍处开屏窗口、哪些规则生效、
 * 是否值得 OCR、本次打开如何归类、多候选胜负如何验证"等判断。
 * 这里不触碰 Android 节点树、不读磁盘、不 delay，可在 JVM 单测中覆盖全部分支。
 */
object SkipOrchestrator {

    /** 事件被忽略的原因。 */
    enum class IgnoreReason {
        /** 需要处理。 */
        NONE,
        /** 本应用自身窗口（防自点死循环）。 */
        SELF,
        /** 系统界面（桌面/设置/系统 UI）。 */
        SYSTEM_UI,
        /** 用户白名单。 */
        WHITELIST
    }

    /** OCR 执行档位。 */
    enum class OcrPlan {
        /** 不做 OCR。 */
        NONE,
        /** 只允许角部小图（内容密集页面）。 */
        CORNER_ONLY,
        /** 允许全屏兜底。 */
        FULL_SCREEN
    }

    /** 本次打开的归类结论。 */
    enum class LaunchClassification {
        /** 有广告特征但未跳过。 */
        NOT_SKIPPED,
        /** 确认无广告。 */
        NO_AD,
        /** 无法判断（控件树无信号）。 */
        UNKNOWN
    }

    /** 多候选点击策略。 */
    enum class AttemptMode {
        /** 单候选：点一次即结束。 */
        SINGLE,
        /** 多候选：逐个尝试并复查。 */
        MULTI
    }

    /**
     * 事件是否应被忽略。
     *
     * @param selfPackage 本应用包名
     * @param systemUi 是否系统界面（由调用方按前缀表判断）
     * @param whitelisted 是否在白名单
     */
    fun ignoreReason(
        pkg: String,
        selfPackage: String,
        systemUi: Boolean,
        whitelisted: Boolean
    ): IgnoreReason = when {
        pkg == selfPackage -> IgnoreReason.SELF
        systemUi -> IgnoreReason.SYSTEM_UI
        whitelisted -> IgnoreReason.WHITELIST
        else -> IgnoreReason.NONE
    }

    /**
     * 是否为"空闲重入"（息屏/锁屏后回到前台）。
     *
     * 只信任窗口切换事件（onResume 必产生）；contentChanged 高频且不代表回前台，
     * 复扫事件同样不会满足时长条件。
     */
    fun isIdleReentry(
        pkg: String,
        lastPkg: String?,
        fromWindowState: Boolean,
        now: Long,
        foregroundAt: Long,
        thresholdMs: Long
    ): Boolean = pkg == lastPkg && fromWindowState && (now - foregroundAt) > thresholdMs

    /** 是否仍处于开屏窗口（窗口内且本次未成功跳过）。 */
    fun isInSplashWindow(now: Long, foregroundAt: Long, skipped: Boolean, windowMs: Long): Boolean =
        (now - foregroundAt) <= windowMs && !skipped

    /**
     * 过滤本次事件真正可执行的规则。
     *
     * 关键词规则（TEXT/DESC/OCR）只在开屏窗口内生效，避免应用内页误点；
     * 精确 ID 规则不受时间窗限制。
     */
    fun effectiveCandidates(candidates: List<Rule>, inSplashWindow: Boolean): List<Rule> =
        candidates.filter { it.match.type == MatchType.ID || inSplashWindow }

    /**
     * 根据结构预判结果决定 OCR 档位。
     *
     * [SplashGate.Decision.SKIP] → 不做 OCR；[SplashGate.Decision.SKIP_FULL_SCREEN]
     * 只允许角部小图；[SplashGate.Decision.OCR] 允许全屏。
     */
    fun ocrPlan(gate: SplashGate.Decision): OcrPlan = when (gate) {
        SplashGate.Decision.SKIP -> OcrPlan.NONE
        SplashGate.Decision.SKIP_FULL_SCREEN -> OcrPlan.CORNER_ONLY
        SplashGate.Decision.OCR -> OcrPlan.FULL_SCREEN
    }

    /** 按控件树广告信号把本次打开归类。 */
    fun classification(signal: AdSignalDetector.Signal): LaunchClassification = when (signal) {
        AdSignalDetector.Signal.PRESENT -> LaunchClassification.NOT_SKIPPED
        AdSignalDetector.Signal.ABSENT -> LaunchClassification.NO_AD
        AdSignalDetector.Signal.UNKNOWN -> LaunchClassification.UNKNOWN
    }

    /** 候选节点数量决定单点还是多候选逐个验证。 */
    fun attemptMode(hitCount: Int): AttemptMode =
        if (hitCount <= 1) AttemptMode.SINGLE else AttemptMode.MULTI

    /**
     * 点击候选后是否需要复查。
     *
     * 规则：只有多候选且当前不是最后一个候选时才等待复查；单候选不引入额外延迟。
     */
    fun shouldVerifyAfterClick(index: Int, hitCount: Int): Boolean {
        if (hitCount <= 1) return false
        if (index < 0 || index >= hitCount) return false
        return index != hitCount - 1
    }
}
