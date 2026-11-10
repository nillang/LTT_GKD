package com.ltt.gkd.ui.launch

import com.ltt.gkd.data.launch.AppLaunchRecord
import com.ltt.gkd.data.launch.AppLaunchStore
import kotlinx.coroutines.flow.StateFlow

/**
 * 应用打开记录页状态（R-M10）。
 *
 * 只暴露记录流与清空动作，Compose 侧不再直接持有存储对象。
 *
 * @param store 打开记录存储
 */
class AppLaunchViewModel(
    private val store: AppLaunchStore
) {

    /** 记录流（最新在前）。 */
    val records: StateFlow<List<AppLaunchRecord>> = store.records

    /** 清空全部打开记录。 */
    fun clearRecords() {
        store.clear()
    }
}
