package com.ltt.gkd.util

import kotlinx.coroutines.CancellationException

/**
 * `runCatching` 的协程安全版本。
 *
 * Kotlin 标准库的 `runCatching` 会捕获 `CancellationException`，导致父作用域取消后
 * 子任务仍继续执行或把取消记为业务失败。挂起上下文中的异常兜底应使用本函数，
 * 让取消继续向上传播。
 */
inline fun <T> runCatchingCancellable(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}
