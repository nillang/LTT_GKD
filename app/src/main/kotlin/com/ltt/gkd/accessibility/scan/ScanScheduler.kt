package com.ltt.gkd.accessibility.scan

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 一次扫描请求。
 *
 * @param trigger 触发来源（ws / content / beat），只用于日志
 * @param generation 发出请求时的开屏代数：执行前与当前代数不一致即作废
 */
data class ScanRequest(val pkg: String, val cls: String?, val trigger: String, val generation: Long)

/**
 * 合并式扫描调度（方案-跳过引擎重构 §3.1）。
 *
 * 取代旧的"处理中直接丢弃事件"：执行中到达的请求只保留最新一个，本轮结束后间隔
 * [MIN_GAP_MS] 立即补扫；同时按开屏节拍主动扫描，覆盖"按钮出现却不产生事件"的应用。
 *
 * @param run 执行一轮扫描；实现方负责捕获并记录自身异常
 */
class ScanScheduler(
    private val scope: CoroutineScope,
    private val currentGeneration: () -> Long,
    private val run: suspend (ScanRequest) -> Unit
) {
    private val lock = Any()
    private var running = false
    private var pending: ScanRequest? = null

    /** 被合并（未单独执行）的请求数，供日志观察事件风暴。 */
    @Volatile
    var coalescedCount = 0
        private set

    /** 提交请求：空闲立即执行；执行中则替换待执行请求（最新者胜）。 */
    fun request(r: ScanRequest) {
        synchronized(lock) {
            if (running) {
                if (pending != null) coalescedCount++
                pending = r
                return
            }
            running = true
            pending = r
        }
        scope.launch { drain() }
    }

    /**
     * 按开屏节拍（相对 [foregroundAt]）排程主动扫描；已过去的节拍不补发，代数变化后整组作废。
     */
    fun armBeats(pkg: String, cls: String?, generation: Long, foregroundAt: Long, nowMs: () -> Long) {
        scope.launch {
            for (offset in BEATS_MS) {
                val wait = foregroundAt + offset - nowMs()
                if (wait < 0) continue
                delay(wait)
                if (generation != currentGeneration()) return@launch
                request(ScanRequest(pkg, cls, "beat", generation))
            }
        }
    }

    private suspend fun drain() {
        var normalExit = false
        try {
            while (true) {
                val cur = synchronized(lock) {
                    val p = pending
                    pending = null
                    if (p == null) running = false // 与 request() 同锁：不会漏掉刚到达的请求
                    p
                } ?: break
                if (cur.generation == currentGeneration()) {
                    try {
                        run(cur)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // run 自行记录异常；这里只保证调度循环不因单轮失败而停摆
                    }
                }
                val hasNext = synchronized(lock) { pending != null }
                if (hasNext) delay(MIN_GAP_MS) // 补扫间隔：防事件风暴形成忙循环
            }
            normalExit = true
        } finally {
            if (!normalExit) synchronized(lock) { running = false; pending = null } // 取消时释放，避免永久占用
        }
    }

    companion object {
        /** 补扫最小间隔。 */
        const val MIN_GAP_MS = 120L
        /** 开屏主动扫描节拍（相对进入前台时刻）。 */
        val BEATS_MS = longArrayOf(300L, 800L, 1500L, 2500L, 4000L)
    }
}
