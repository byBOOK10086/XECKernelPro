package me.weishu.kernelsu.ui.viewmodel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** Only a waiter for the current request may publish. A late blocking producer cannot write. */
internal class ScanCache<T : Any>(private val scope: CoroutineScope, private val timeoutMs: Long) {
    private var active: Deferred<Result<T>>? = null
    private var cached: T? = null
    val value: T? get() = synchronized(this) { cached }

    fun replace(expected: T, updated: T): Boolean = synchronized(this) {
        if (cached !== expected) return false
        cached = updated
        true
    }

    suspend fun load(useCache: Boolean, usable: (T) -> Boolean, fetch: suspend () -> Result<T>): Result<T> {
        val scan = synchronized(this) {
            if (useCache) cached?.takeIf(usable)?.let { return Result.success(it) }
            active ?: scope.async(start = CoroutineStart.LAZY) {
                try {
                    fetch()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Result.failure(failure)
                }
            }.also { active = it }
        }
        val result = try {
            withTimeoutOrNull(timeoutMs) { scan.await() }
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive() // A caller cancellation must not cancel other waiters.
            null
        }
        synchronized(this) {
            if (active === scan) {
                active = null
                if (result == null) scan.cancel()
                else result.onSuccess { cached = it }
            }
        }
        return result ?: Result.failure(IllegalStateException("app list scan timed out"))
    }
}
