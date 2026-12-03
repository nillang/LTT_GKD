package com.ltt.gkd.accessibility.scan

import com.ltt.gkd.data.rule.MatchTarget
import com.ltt.gkd.data.rule.TextMatchGuard
import kotlin.math.abs

/** 纯 JVM 矩形（单测不依赖 android.graphics.Rect）。 */
data class Rect4(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val area: Long get() = (right - left).coerceAtLeast(0).toLong() * (bottom - top).coerceAtLeast(0)
}

/**
 * 节点的只读视图：判定逻辑只看这些字段，与 AccessibilityNodeInfo 解耦。
 *
 * @param viewIdTail viewIdResourceName 中 "/" 之后的部分
 * @param targetBounds 实际点击目标（自身或 2 层内可点击祖先）的区域
 */
data class NodeView(
    val text: String?,
    val desc: String?,
    val viewIdTail: String?,
    val bounds: Rect4,
    val targetBounds: Rect4,
    val visible: Boolean
)

/** 候选类别：A 跳过文案、B 数字倒计时、C 只有描述/ID。 */
enum class Category { A_LABEL, B_COUNTDOWN, C_DESC_OR_ID }

/**
 * 开屏候选判定（方案-跳过引擎重构 §3.3）。原则：宁可漏跳，绝不误点。
 */
object SplashCandidates {
    /** 点击目标面积上限：屏幕 6%（防点到整屏广告卡片）。 */
    private const val MAX_TARGET_AREA_RATIO = 0.06
    /** 四角区域：上/下 22% × 左/右 35%。 */
    private const val CORNER_V_RATIO = 0.22
    private const val CORNER_H_RATIO = 0.35

    private val COUNTDOWN = Regex("^\\d{1,2}\\s*(s|S|秒)?$")

    /** 通用安全闸：可见、中心在屏内、点击目标不过大。 */
    fun passesSafety(v: NodeView, screenW: Int, screenH: Int): Boolean {
        if (!v.visible) return false
        val cx = v.bounds.centerX
        val cy = v.bounds.centerY
        if (cx !in 0 until screenW || cy !in 0 until screenH) return false
        return v.targetBounds.area <= screenW.toLong() * screenH * MAX_TARGET_AREA_RATIO
    }

    /** 节点中心是否位于四角区域。 */
    fun inCorner(v: NodeView, screenW: Int, screenH: Int): Boolean {
        val cx = v.bounds.centerX
        val cy = v.bounds.centerY
        val vertical = cy <= screenH * CORNER_V_RATIO || cy >= screenH * (1 - CORNER_V_RATIO)
        val horizontal = cx <= screenW * CORNER_H_RATIO || cx >= screenW * (1 - CORNER_H_RATIO)
        return vertical && horizontal
    }

    /** A 类：text 或 contentDescription 通过严格按钮文案判定。 */
    fun classifyLabel(v: NodeView, target: MatchTarget): Boolean =
        (v.text != null && TextMatchGuard.matches(v.text, target)) ||
            (v.desc != null && TextMatchGuard.matches(v.desc, target))

    /** C 类 ID 提示：末段含 skip/jump 且不含 close（关闭按钮可能关掉的是别的东西）。 */
    fun isIdHint(v: NodeView): Boolean {
        val id = v.viewIdTail?.lowercase() ?: return false
        return ("skip" in id || "jump" in id) && "close" !in id
    }

    /** B 类：倒计时数字（"5"、"3s"、"4 秒"），text 优先、回退 desc；不是倒计时返回 null。 */
    fun countdownValue(v: NodeView): Int? {
        val raw = (v.text ?: v.desc)?.trim() ?: return null
        if (!COUNTDOWN.matches(raw)) return null
        return raw.takeWhile { it.isDigit() }.toIntOrNull()
    }
}

/**
 * 倒计时递减确认：同一位置（中心 ±24px）先后两次观察，间隔 ≥ 700ms 且数值变小才确认。
 * 静态数字角标不会递减，因此永远不会被确认（落实"不能点错"）。
 */
class CountdownTracker {
    private class Entry(val cx: Int, val cy: Int, var baseValue: Int, var baseAt: Long)

    private val entries = ArrayList<Entry>()

    /** @return 是否已确认为递减中的倒计时 */
    @Synchronized
    fun observe(v: NodeView, value: Int, nowMs: Long): Boolean {
        val cx = v.bounds.centerX
        val cy = v.bounds.centerY
        val e = entries.firstOrNull { abs(it.cx - cx) <= SAME_POS_PX && abs(it.cy - cy) <= SAME_POS_PX }
        if (e == null) {
            entries.add(Entry(cx, cy, value, nowMs))
            return false
        }
        if (value > e.baseValue) { // 数值变大：不是倒计时（或已重新开始），以新值为基准
            e.baseValue = value
            e.baseAt = nowMs
            return false
        }
        return value < e.baseValue && nowMs - e.baseAt >= MIN_INTERVAL_MS
    }

    @Synchronized
    fun reset() = entries.clear()

    private companion object {
        const val SAME_POS_PX = 24
        const val MIN_INTERVAL_MS = 700L
    }
}
