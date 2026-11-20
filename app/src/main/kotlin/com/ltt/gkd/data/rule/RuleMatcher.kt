package com.ltt.gkd.data.rule

import android.view.accessibility.AccessibilityNodeInfo
import com.ltt.gkd.util.NodeUtils
import com.ltt.gkd.util.PatternUtils
import java.util.regex.Pattern

/**
 * 在控件树中匹配规则。
 *
 * 匹配逻辑：
 * - [MatchType.TEXT]：节点 text 或 contentDescription 命中关键词或正则
 * - [MatchType.ID]：节点 viewIdResourceName 在 [MatchTarget.ids] 中
 * - [MatchType.DESC]：仅 contentDescription 命中
 * - [MatchType.OCR]：本类不处理，由 [com.ltt.gkd.ocr.OcrManager] 走截图路径
 *
 * 提供两个入口：
 * - [match]：返回第一个命中节点（旧行为，单候选场景）
 * - [matchAll]：返回全部命中节点（§5.42 多候选场景，如开屏广告"双跳过"按钮）
 */
class RuleMatcher {  // 规则匹配器类，在控件树中定位广告按钮

    /**
     * 单条规则匹配，返回命中的第一个节点。
     *
     * 等价于 [matchAll] 取首个结果，行为与历史版本完全一致（供仅需单候选的调用方使用）。
     *
     * @param root 控件树根节点（来自 AccessibilityService 的窗口快照）
     * @param rule 待匹配的规则
     * @return 命中的第一个节点；规则禁用、root 为空或 OCR 路径返回 null
     */
    fun match(root: AccessibilityNodeInfo?, rule: Rule): AccessibilityNodeInfo? {  // 单条规则匹配方法
        return matchAll(root, rule, 1).firstOrNull()  // 多候选收集后取首个（行为兼容历史版本）
    }

    /**
     * 单条规则匹配，返回全部命中节点（§5.42 多候选点击）。
     *
     * 背景：部分开屏广告渲染多个同文案按钮（如小蚕"双跳过"：右上角倒计时环按钮
     * 倒计时结束前点击无效 + 右下角普通按钮立即可点），单取第一个节点可能恰好
     * 取到"点了没反应"的按钮，需要拿到全部候选交由执行层逐个尝试。
     *
     * @param root 控件树根节点（来自 AccessibilityService 的窗口快照）
     * @param rule 待匹配的规则
     * @param maxResults 最多收集的命中节点数（默认 3，防止异常超大节点树失控）
     * @return 命中节点列表（DFS 顺序）；规则禁用、root 为空、无命中或 OCR 路径返回空列表
     */
    fun matchAll(  // 多候选匹配入口
        root: AccessibilityNodeInfo?,  // 控件树根节点
        rule: Rule,  // 待匹配的规则
        maxResults: Int = DEFAULT_MAX_CANDIDATES  // 最多收集数
    ): List<AccessibilityNodeInfo> {  // 返回命中节点列表
        if (root == null || !rule.enabled) return emptyList()  // 根节点为空或规则被禁用，返回空
        val target = rule.match  // 取出规则的匹配目标
        return when (target.type) {  // 按匹配类型分支
            MatchType.TEXT -> matchAllByText(root, target, maxResults)  // 文本匹配（多候选）
            MatchType.DESC -> matchAllByDesc(root, target, maxResults)  // 描述匹配（多候选）
            MatchType.ID -> matchAllById(root, target, maxResults)  // ID 匹配（多候选）
            MatchType.OCR -> emptyList()  // OCR 由 OcrManager 单独处理，本类返回空
        }
    }

    /**
     * 按文本（text 优先，回退 contentDescription）匹配节点，收集全部命中（§5.42）。
     *
     * @param root 控件树根节点
     * @param target 匹配目标（取 [MatchTarget.text] 列表编译为正则/字面量）
     * @param maxResults 最多收集的命中节点数
     * @return 全部文本命中节点（DFS 顺序）；无模式或无命中返回空列表
     */
    private fun matchAllByText(  // 文本匹配方法（多候选）
        root: AccessibilityNodeInfo,  // 控件树根节点
        target: MatchTarget,  // 匹配目标
        maxResults: Int  // 最多收集的命中节点数
    ): List<AccessibilityNodeInfo> {  // 返回命中节点列表
        val patterns = target.text.map { compilePattern(it, target) }  // 将关键词列表编译为正则 Pattern 列表
        if (patterns.isEmpty()) return emptyList()  // 无模式，返回空
        if (target.regex) {  // 正则模式：系统 API 不支持正则，全走 DFS 遍历收集
            return NodeUtils.findAll(root, maxResults) { node ->  // 遍历控件树收集命中节点
                val text = node.text ?: node.contentDescription  // 优先 text，回退 contentDescription
                text != null && textMatches(text, target, patterns)  // 文本非空且通过精度护栏匹配
            }
        }
        // 非正则快路径：text 用系统 findAccessibilityNodeInfosByText 精准粗筛（避免 DFS 全树遍历），
        // 再经 textMatches 护栏精筛（保留长度上限/单字符精确等防误点逻辑），收集全部命中而非取首个
        val quick = ArrayList<AccessibilityNodeInfo>(maxResults)  // 快路径命中收集列表
        // 去重后逐关键词调用：系统 API 没有批量多关键词接口，至少避免同一关键词重复 IPC
        val keywords = target.text.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        for (k in keywords) {
            val nodes = root.findAccessibilityNodeInfosByText(k) ?: continue  // 系统 API 快速定位 text 含关键词的节点
            for ((index, node) in nodes.withIndex()) {  // 遍历候选节点（带下标，便于提前返回时清理剩余节点）
                if (quick.size >= maxResults) {  // 已收集满
                    // 审查 P0-#7：原实现直接 return，当前关键词列表里剩余的节点全部泄漏。
                    // minSdk=26，API 26~29 上 recycle 是真实释放（API 33+ 才是空操作）。
                    for (rest in index until nodes.size) NodeUtils.safeRecycle(nodes[rest])  // 回收剩余候选
                    return quick  // 返回已收集结果
                }
                val text = node.text  // 取节点 text
                val matched = text != null && textMatches(text, target, patterns)  // 经护栏精筛判定
                if (matched) quick.add(node)  // 命中则收集（保留引用，调用方负责回收）
                else NodeUtils.safeRecycle(node)  // 未命中节点回收（Android 11 以下才真正回收）
            }
        }
        if (quick.isNotEmpty()) return quick  // 快路径有命中（含多候选），直接返回
        // 完整 DFS 兜底：text + contentDescription（系统 API 未命中时保证正确性，覆盖 desc 命中与护栏边界）
        return NodeUtils.findAll(root, maxResults) { node ->  // 遍历控件树收集命中节点
            val text = node.text ?: node.contentDescription  // 优先 text，回退 contentDescription
            text != null && textMatches(text, target, patterns)  // 文本非空且通过精度护栏
        }
    }

    /**
     * 仅按 contentDescription 匹配节点，收集全部命中（§5.42）。
     *
     * @param root 控件树根节点
     * @param target 匹配目标
     * @param maxResults 最多收集的命中节点数
     * @return 全部 desc 命中节点；无模式或无命中返回空列表
     */
    private fun matchAllByDesc(  // 描述匹配方法（多候选）
        root: AccessibilityNodeInfo,  // 控件树根节点
        target: MatchTarget,  // 匹配目标
        maxResults: Int  // 最多收集的命中节点数
    ): List<AccessibilityNodeInfo> {  // 返回命中节点列表
        val patterns = target.text.map { compilePattern(it, target) }  // 编译关键词为正则
        if (patterns.isEmpty()) return emptyList()  // 无模式，返回空
        return NodeUtils.findAll(root, maxResults) { node ->  // 遍历控件树收集命中节点
            val desc = node.contentDescription  // 取节点 contentDescription
            desc != null && textMatches(desc, target, patterns)  // desc 非空且通过精度护栏
        }
    }

    /**
     * 文本匹配（带精度护栏），防止误命中：
     * - 正则模式（[MatchTarget.regex]=true）：沿用 `find()` 子串匹配，由规则作者自行负责。
     * - 字面量模式：
     *   1. **长度护栏**：广告按钮文案很短，超过 [MAX_LABEL_LEN] 的一律视为商品标题/正文，直接不匹配
     *      （避免"自营 福临门玉米油6.18L×2, 价格:134.9元"这类长文本被误命中）。
     *   2. **单字符精确**：像"×"这种单字符关键词，要求整段文本恰好等于它，
     *      避免把"国家补贴×超级补贴""6.18L×2"里的乘号当成关闭按钮。
     *   3. 多字符关键词仍用包含匹配（如"跳过广告 5"包含"跳过"）。
     *
     * @param raw 节点文本（text 或 contentDescription）
     * @param target 匹配目标（提供关键词列表、regex、大小写配置）
     * @param patterns 预编译的正则（仅 regex 模式使用）
     * @return 是否命中
     */
    private fun textMatches(raw: CharSequence, target: MatchTarget, patterns: List<Pattern>): Boolean {  // 带护栏的文本匹配
        val s = raw.toString().trim()  // 去空白
        if (s.isEmpty()) return false  // 空文本不匹配
        if (target.regex) return patterns.any { it.matcher(s).find() }  // 正则模式：沿用子串查找
        if (s.length > MAX_LABEL_LEN) return false  // 长度护栏：过长文本非按钮，跳过
        val ignoreCase = target.caseInsensitive  // 是否忽略大小写
        return target.text.any { kw ->  // 遍历关键词
            val k = kw.trim()  // 去空白
            when {  // 按关键词长度分支
                k.isEmpty() -> false  // 空关键词忽略
                k.length == 1 -> s.equals(k, ignoreCase = ignoreCase)  // 单字符：整段精确相等（防乘号误命中）
                else -> s.contains(k, ignoreCase = ignoreCase)  // 多字符：包含匹配
            }
        }
    }

    companion object {  // 静态常量
        /** 字面量匹配时节点文本的最大长度：广告按钮文案很短，超过则视为正文/标题不匹配。 */
        private const val MAX_LABEL_LEN = 16  // 按钮文案长度上限

        /** 多候选匹配的默认收集上限：开屏广告按钮通常不超过 3 个同文案候选。 */
        const val DEFAULT_MAX_CANDIDATES = 3  // 默认最多收集 3 个命中节点
    }

    /**
     * 按 viewIdResourceName 匹配节点，收集全部命中（§5.42）。
     *
     * @param root 控件树根节点
     * @param target 匹配目标（取 [MatchTarget.ids] 列表）
     * @param maxResults 最多收集的命中节点数
     * @return 全部 id 命中节点（全名或短名后缀）；无 id 或无命中返回空列表
     */
    private fun matchAllById(  // ID 匹配方法（多候选）
        root: AccessibilityNodeInfo,  // 控件树根节点
        target: MatchTarget,  // 匹配目标
        maxResults: Int  // 最多收集的命中节点数
    ): List<AccessibilityNodeInfo> {  // 返回命中节点列表
        if (target.ids.isEmpty()) return emptyList()  // 无 id 列表，返回空
        // 完整 viewId（含冒号，如 com.pkg:id/foo）用系统 API 精准查找，避免 DFS 全树遍历
        val quick = ArrayList<AccessibilityNodeInfo>(maxResults)  // 快路径命中收集列表
        for (id in target.ids) {  // 遍历每个 id
            if (id.contains(':')) {  // 完整 viewId
                val nodes = root.findAccessibilityNodeInfosByViewId(id) ?: continue  // 系统 API 精准查找
                for (node in nodes) {  // 遍历候选节点
                    if (quick.size >= maxResults) return quick  // 已收集满，直接返回
                    val vid = node.viewIdResourceName  // 取节点 viewIdResourceName
                    if (vid != null && target.ids.any { it == vid || vid.endsWith(":id/$it") }) quick.add(node)  // 命中则收集
                    else NodeUtils.safeRecycle(node)  // 未命中节点回收
                }
            }
        }
        if (quick.isNotEmpty()) return quick  // 快路径有命中，直接返回
        // 短名（无冒号）或完整 viewId 未命中则回退 DFS 后缀匹配兜底（收集全部）
        return NodeUtils.findAll(root, maxResults) { node ->  // 遍历控件树收集命中节点
            val vid = node.viewIdResourceName  // 取节点 viewIdResourceName
            // 同时支持全名（com.pkg:id/foo）和短名（foo）两种写法
            vid != null && target.ids.any { it == vid || vid.endsWith(":id/$it") }  // id 非空且匹配全名或短名后缀
        }
    }

    /**
     * 将原始模式字符串编译为正则 Pattern（委托 [PatternUtils] 处理大小写与正则开关）。
     *
     * @param raw 原始字符串
     * @param target 提供正则/大小写配置的目标
     */
    private fun compilePattern(raw: String, target: MatchTarget) =  // 编译正则模式方法
        PatternUtils.compile(raw, target)  // 委托 PatternUtils 处理大小写与正则开关
}
