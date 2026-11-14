package com.ltt.gkd.ocr

/**
 * OCR 角部裁剪区域计算（纯几何，可 JVM 单测）。
 *
 * 背景（§5.61）：旧实现只裁右上角，于是右上角的"跳过"按钮每次 OCR 都有机会被识别，
 * 而右下角（同样是很常见的开屏广告位）必须依赖"每次打开仅一次"的全屏识别——
 * 一旦那次全屏扫在广告渲染完成之前，右下角就彻底失去机会（vivo 商城实测漏跳）。
 * 现在扩展为 右上 + 右下 双角，两者共享同样的多次尝试机会。
 *
 * 坐标约定：左上角为原点，[Region.left]/[Region.top] 为相对全屏截图的偏移。
 */
object OcrRegions {

    /** 裁剪区域（左上角原点坐标 + 宽高）。 */
    data class Region(val left: Int, val top: Int, val width: Int, val height: Int)

    /** 角部宽度占全屏宽比例（沿用 §5.39 B1 实测值）。 */
    const val WIDTH_RATIO = 0.25f

    /** 角部高度占全屏高比例（沿用 §5.39 B1 实测值）。 */
    const val HEIGHT_RATIO = 0.35f

    /**
     * 计算需要优先识别的角部区域。
     *
     * 顺序为 右上 → 右下：与开屏广告"跳过"按钮的出现频率一致，
     * 命中即提前返回，命中率高的角先试可减少一次小图识别开销。
     *
     * 边界处理：比例裁剪结果至少 1px 且不超过全屏尺寸；全屏尺寸非法时返回空列表
     * （调用方自然退化为只做全屏识别）。
     *
     * @param fullWidth 全屏截图宽（像素）
     * @param fullHeight 全屏截图高（像素）
     * @param widthRatio 角部宽占全屏宽比例
     * @param heightRatio 角部高占全屏高比例
     * @return 角部区域列表（右上、右下）；尺寸非法时为空
     */
    fun corners(
        fullWidth: Int,
        fullHeight: Int,
        widthRatio: Float = WIDTH_RATIO,
        heightRatio: Float = HEIGHT_RATIO
    ): List<Region> {
        if (fullWidth <= 0 || fullHeight <= 0) return emptyList() // 尺寸非法不做裁剪
        if (widthRatio <= 0f || heightRatio <= 0f) return emptyList() // 比例非法不做裁剪
        val cw = (fullWidth * widthRatio).toInt().coerceIn(1, fullWidth) // 角部宽
        val ch = (fullHeight * heightRatio).toInt().coerceIn(1, fullHeight) // 角部高
        val left = fullWidth - cw // 贴右边缘：两个角共用同一 left
        return listOf(
            Region(left, 0, cw, ch), // 右上角
            Region(left, fullHeight - ch, cw, ch) // 右下角
        )
    }
}
