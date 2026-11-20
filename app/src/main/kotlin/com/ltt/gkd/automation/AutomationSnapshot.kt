package com.ltt.gkd.automation

import com.ltt.gkd.util.globalAdapter
import com.squareup.moshi.JsonClass

/**
 * 特权侧（shell 进程）回传的窗口快照。
 *
 * 设计约束（方案 B：快照 RPC）：
 * - shell 进程的 [android.view.accessibility.AccessibilityNodeInfo] 不能跨进程使用，
 *   因此只回传匹配与点击所需的扁平字段，app 侧在快照上跑现有纯逻辑护栏；
 * - 节点数/深度由特权侧限制（[MAX_NODES]/[MAX_DEPTH]），避免 binder 事务过大。
 *
 * @param pkg 活动窗口包名
 * @param cls 活动窗口类名
 * @param width 屏幕宽（像素）
 * @param height 屏幕高（像素）
 * @param elapsed 快照时刻（elapsedRealtime）
 * @param nodes 可见且携带有效信息的节点（DFS 顺序，index 与特权侧节点表对齐）
 */
@JsonClass(generateAdapter = true)
data class AutomationSnapshot(
    val pkg: String = "",
    val cls: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val elapsed: Long = 0L,
    val nodes: List<AutomationNode> = emptyList()
) {
    companion object {
        /** 单次快照最多回传节点数（约 100KB 上限，远低于 binder 1MB 事务限制）。 */
        const val MAX_NODES = 1200
        /** 节点树最大遍历深度（防异常层级递归/超深列表）。 */
        const val MAX_DEPTH = 40
    }
}

/**
 * 快照中的单个节点。
 *
 * @param index 节点在特权侧快照表中的下标（clickNode 使用）
 * @param text 节点 text
 * @param desc 节点 contentDescription
 * @param className 节点类名
 * @param viewId viewIdResourceName（需 FLAG_REPORT_VIEW_IDS）
 * @param l 左边界
 * @param t 上边界
 * @param r 右边界
 * @param b 下边界
 * @param clickable 节点自身是否可点击
 * @param enabled 节点是否可用
 * @param visible 是否对用户可见（快照只保留可见节点）
 * @param parentIndex 最近的已保留祖先下标（-1 表示无）
 */
@JsonClass(generateAdapter = true)
data class AutomationNode(
    val index: Int = 0,
    val text: String? = null,
    val desc: String? = null,
    val className: String? = null,
    val viewId: String? = null,
    val l: Int = 0,
    val t: Int = 0,
    val r: Int = 0,
    val b: Int = 0,
    val clickable: Boolean = false,
    val enabled: Boolean = true,
    val visible: Boolean = false,
    val parentIndex: Int = -1
) {
    /** 节点宽（像素）。 */
    val width: Int get() = (r - l).coerceAtLeast(0)
    /** 节点高（像素）。 */
    val height: Int get() = (b - t).coerceAtLeast(0)
    /** 中心 X（点击坐标）。 */
    val centerX: Int get() = (l + r) / 2
    /** 中心 Y（点击坐标）。 */
    val centerY: Int get() = (t + b) / 2
}

/** 快照 JSON 编解码（特权侧与 app 侧共用；失败一律返回 null，不抛给调用方）。 */
object AutomationJson {

    private val adapter = globalAdapter<AutomationSnapshot>()

    /** 序列化快照。 */
    fun encode(snapshot: AutomationSnapshot): String? =
        runCatching { adapter.toJson(snapshot) }.getOrNull()

    /** 反序列化快照；空串/非法 JSON 返回 null。 */
    fun decode(raw: String?): AutomationSnapshot? {
        if (raw.isNullOrEmpty()) return null
        return runCatching { adapter.fromJson(raw) }.getOrNull()
    }
}
