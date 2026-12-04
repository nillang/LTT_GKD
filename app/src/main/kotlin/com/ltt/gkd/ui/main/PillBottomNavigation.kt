package com.ltt.gkd.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// 胶囊形底部导航（2026-12-04 自 MainActivity.kt 拆出，行为不变）

/**
 * 底部导航项数据类。
 *
 * @param icon 图标矢量。
 * @param label 标签文字。
 */
internal data class BottomNavItem( // 底部导航项
    val icon: androidx.compose.ui.graphics.vector.ImageVector, // 图标
    val label: String // 标签
)

/**
 * 自定义底部导航栏：胶囊形选中指示器。
 *
 * 选中项使用 primaryContainer 色胶囊背景包裹图标+文字，
 * 未选中项为灰色 outline 色，整体风格更柔和现代。
 *
 * @param selectedTab 当前选中 Tab 索引。
 * @param onTabSelected Tab 选中回调，参数为索引。
 * @param items 导航项列表。
 */
@androidx.compose.runtime.Composable // 标记为 Composable
internal fun PillBottomNavigation( // 胶囊形底部导航
    selectedTab: Int, // 选中 Tab 索引
    onTabSelected: (Int) -> Unit, // 选中回调
    items: List<BottomNavItem> // 导航项列表
) {
    val scheme = MaterialTheme.colorScheme // 取当前颜色方案
    Surface( // 导航栏容器
        color = scheme.surface, // 背景色
        shadowElevation = 4.dp // 顶部阴影
    ) {
        Row( // 横向布局
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), // 项间距
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEachIndexed { index, item -> // 遍历每个导航项
                val selected = selectedTab == index // 是否选中
                Box( // 单项容器
                    modifier = Modifier
                        .weight(1f) // 平均分配宽度（高度由内容自然撑开，禁止 fillMaxHeight——Scaffold bottomBar 槽位最大高度约束为整屏，会把导航栏撑满全屏）
                        .then( // 条件修饰符
                            if (selected) Modifier.background( // 选中时胶囊背景
                                color = scheme.primaryContainer, // 主容器色
                                shape = RoundedCornerShape(24.dp) // 大圆角胶囊形
                            ) else Modifier // 未选中无背景
                        )
                        .clickable { onTabSelected(index) } // 点击切换
                        .padding(vertical = 8.dp), // 垂直内边距
                    contentAlignment = Alignment.Center // 内容居中
                ) {
                    Column( // 纵向排列图标+文字
                        horizontalAlignment = Alignment.CenterHorizontally, // 水平居中
                        verticalArrangement = Arrangement.spacedBy(2.dp) // 垂直间距
                    ) {
                        Icon( // 图标
                            item.icon, contentDescription = item.label, // 图标与描述
                            tint = if (selected) scheme.primary else scheme.outline, // 选中主色，未选中灰色
                            modifier = Modifier.size(24.dp) // 图标尺寸
                        )
                        Text( // 标签文字
                            item.label,
                            fontSize = 10.sp, // 字号（§5.48：缩小与 24dp 图标视觉协调）
                            color = if (selected) scheme.primary else scheme.outline, // 选中主色，未选中灰色
                            fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.SemiBold // 选中半粗
                            else androidx.compose.ui.text.font.FontWeight.Normal // 未选中常规
                        )
                    }
                }
            }
        }
    }
}
