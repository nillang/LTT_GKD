package com.ltt.gkd.service

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.ltt.gkd.data.prefs.SettingsStore
import com.ltt.gkd.util.Logger
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

/**
 * 订阅自动更新调度器：根据"自动更新开关 + 间隔小时数"排程或取消 [SubscriptionUpdateWorker]。
 *
 * 用法：开关变化、间隔变化、应用启动时调用 [reschedule]。内部用唯一任务名 +
 * [ExistingPeriodicWorkPolicy.UPDATE]，保证重复调用只保留一份最新排程。
 *
 * 归属说明（R-M9）：本对象从 `data.subscription` 迁到 `service`，因为它依赖
 * `service.SubscriptionUpdateWorker`。数据层不得反向依赖服务层，设置通过参数注入，
 * 不再使用 `App.get()` 隐式定位。
 */
object SubscriptionScheduler {  // 订阅调度器对象

    /** 唯一周期任务名（用于 enqueueUnique / cancelUnique）。 */
    const val WORK_NAME = "subscription_auto_update"  // 唯一任务名常量

    /**
     * 依据当前设置重新排程（或取消）自动更新。
     *
     * - 自动更新关闭：取消唯一任务。
     * - 自动更新开启：以用户设置的间隔（clamp 到 1~168 小时）排程周期任务，约束为"有网络"。
     *
     * @param context 上下文（用于取 WorkManager）
     * @param settings 设置存储（由调用方注入，避免数据层/调度器隐式依赖 App 单例）
     */
    suspend fun reschedule(context: Context, settings: SettingsStore) {  // 重新排程方法（挂起，需读设置 Flow）
        val enabled = settings.subscriptionEnabled.first()  // 读自动更新开关
        val wm = WorkManager.getInstance(context)  // 取 WorkManager 实例
        if (!enabled) {  // 关闭
            wm.cancelUniqueWork(WORK_NAME)  // 取消唯一任务
            Logger.i("订阅自动更新已取消")  // 记录日志
            return  // 结束
        }
        val hours = settings.subscriptionIntervalHours.first().coerceIn(1, 168).toLong()  // 间隔小时，clamp 1~168
        val constraints = Constraints.Builder()  // 约束构造器
            .setRequiredNetworkType(NetworkType.CONNECTED)  // 需要网络连接
            .build()  // 构建约束
        val request = PeriodicWorkRequestBuilder<SubscriptionUpdateWorker>(hours, TimeUnit.HOURS)  // 周期任务请求
            .setConstraints(constraints)  // 附加约束
            .build()  // 构建请求
        wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)  // 排程（更新已有）
        Logger.i("订阅自动更新已排程：每 $hours 小时")  // 记录日志
    }
}
