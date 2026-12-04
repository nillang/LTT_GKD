package com.ltt.gkd.accessibility.scan

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.ltt.gkd.util.NodeUtils

/** 查询到的节点及其只读视图（调用方负责回收 [node]）。 */
class QueriedNode(val node: AccessibilityNodeInfo, val view: NodeView)

/**
 * 快速查询（方案-跳过引擎重构 §3.2）：只用系统的应用内查找，不走客户端全树遍历。
 *
 * `findAccessibilityNodeInfosByText` 在目标应用进程内查找（同时覆盖 text 与 contentDescription），
 * 一个关键词只需一次跨进程调用；旧实现未命中时退回全树 DFS，每个子节点一次 IPC，冷启动下单轮 2~6 秒（§5.69）。
 */
object FastQuery {
    /** 本进程累计查询次数（日志用，调用方自行取差值）。 */
    @Volatile
    var queryCount = 0

    /** 每个去重关键词查询一次，结果按"位置 + 文本 + 描述"去重。 */
    fun byTexts(root: AccessibilityNodeInfo, keywords: Collection<String>): List<QueriedNode> =
        collect(keywords) { k -> root.findAccessibilityNodeInfosByText(k) }

    /** 规则里的短 ID（只写名字）补全为"包名:id/短名"；系统查询只认完整 viewId。空白项丢弃。 */
    fun fullViewIds(pkg: String, ids: Collection<String>): List<String> =
        ids.map { it.trim() }.filter { it.isNotEmpty() }.map { if (':' in it) it else "$pkg:id/$it" }

    /** 按完整 viewId 查询（ID 规则；短 ID 先经 [fullViewIds] 补全）。 */
    fun byViewIds(root: AccessibilityNodeInfo, ids: Collection<String>): List<QueriedNode> =
        collect(ids) { id -> root.findAccessibilityNodeInfosByViewId(id) }

    /**
     * 任一关键词存在可见节点即返回 true（广告特征判定），查到的节点全部回收。
     *
     * 系统查询不区分大小写且按子串匹配：英文关键词必须是大小写一致的独立单词
     * （真机："Ad" 命中哔哩哔哩首页的 Download 等文字，误判为有广告）；中文关键词按包含匹配。
     */
    fun anyText(root: AccessibilityNodeInfo, keywords: Collection<String>): Boolean {
        for (k in normalize(keywords)) {
            queryCount++
            val nodes = runCatching { root.findAccessibilityNodeInfosByText(k) }.getOrNull() ?: continue
            val word = if (k.all { it.code < 128 }) Regex("(?<![A-Za-z])${Regex.escape(k)}(?![A-Za-z])") else null
            val hit = nodes.any { n ->
                n.isVisibleToUser && listOfNotNull(n.text, n.contentDescription).any { t ->
                    word?.containsMatchIn(t) ?: t.contains(k)
                }
            }
            nodes.forEach(NodeUtils::safeRecycle)
            if (hit) return true
        }
        return false
    }

    /**
     * 构造只读视图。点击目标取自身或 2 层内首个可点击祖先（最多 2 次 parent 调用），都不可点击则用自身。
     */
    fun toView(node: AccessibilityNodeInfo): NodeView {
        val bounds = boundsOf(node)
        var target = bounds
        if (!node.isClickable) {
            val p1 = node.parent
            if (p1 != null) {
                if (p1.isClickable) {
                    target = boundsOf(p1)
                } else {
                    val p2 = p1.parent
                    if (p2 != null && p2.isClickable) target = boundsOf(p2)
                    NodeUtils.safeRecycle(p2)
                }
                NodeUtils.safeRecycle(p1)
            }
        }
        return NodeView(
            text = node.text?.toString(),
            desc = node.contentDescription?.toString(),
            viewIdTail = idTail(node.viewIdResourceName),
            bounds = bounds,
            targetBounds = target,
            visible = node.isVisibleToUser
        )
    }

    internal fun boundsOf(node: AccessibilityNodeInfo): Rect4 {
        val r = Rect()
        node.getBoundsInScreen(r)
        return Rect4(r.left, r.top, r.right, r.bottom)
    }

    internal fun idTail(id: String?): String? = id?.substringAfterLast('/')

    private fun normalize(keys: Collection<String>) = keys.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    private inline fun collect(
        keys: Collection<String>,
        find: (String) -> List<AccessibilityNodeInfo>?
    ): List<QueriedNode> {
        val result = LinkedHashMap<String, QueriedNode>()
        for (k in normalize(keys)) {
            queryCount++
            val nodes = runCatching { find(k) }.getOrNull() ?: continue
            for (n in nodes) {
                val v = toView(n)
                val key = "${v.bounds}|${v.text}|${v.desc}"
                val existing = result[key]
                if (existing == null) result[key] = QueriedNode(n, v)
                else if (existing.node !== n) NodeUtils.safeRecycle(n) // 同一对象不能回收（已保留）
            }
        }
        return result.values.toList()
    }
}

/**
 * 有预算的广度优先遍历（方案 §3.2 慢路径 / §3.5 漏跳现场）：超时或达到节点上限立即停止。
 * 点击目标由遍历时携带的祖先信息推出，不再对每个节点调用 parent（避免额外 IPC）。
 */
object BudgetedDfs {
    private class Item(val node: AccessibilityNodeInfo, val anc1: Pair<Rect4, Boolean>?, val anc2: Pair<Rect4, Boolean>?)

    /**
     * @param deadlineMs 本次遍历时长上限（相对开始时刻）
     * @param maxNodes 最多访问的节点数
     * @param keep 是否保留该节点（未保留的节点即时回收）
     */
    fun collect(
        root: AccessibilityNodeInfo,
        deadlineMs: Long,
        maxNodes: Int,
        nowMs: () -> Long,
        keep: (NodeView) -> Boolean
    ): List<QueriedNode> {
        val start = nowMs()
        val kept = ArrayList<QueriedNode>()
        val queue = ArrayDeque<Item>()
        queue.add(Item(root, null, null))
        var visited = 0
        while (queue.isNotEmpty()) {
            if (visited >= maxNodes || nowMs() - start >= deadlineMs) break
            val item = queue.removeFirst()
            val node = item.node
            visited++
            val bounds = FastQuery.boundsOf(node)
            val clickable = node.isClickable
            val target = when {
                clickable -> bounds
                item.anc1?.second == true -> item.anc1.first
                item.anc2?.second == true -> item.anc2.first
                else -> bounds
            }
            val view = NodeView(
                text = node.text?.toString(),
                desc = node.contentDescription?.toString(),
                viewIdTail = FastQuery.idTail(node.viewIdResourceName),
                bounds = bounds,
                targetBounds = target,
                visible = node.isVisibleToUser
            )
            for (i in 0 until node.childCount) {
                val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
                queue.add(Item(c, bounds to clickable, item.anc1))
            }
            if (keep(view)) kept.add(QueriedNode(node, view)) else if (node !== root) NodeUtils.safeRecycle(node)
        }
        queue.forEach { if (it.node !== root) NodeUtils.safeRecycle(it.node) } // 未访问的节点回收
        return kept
    }
}
