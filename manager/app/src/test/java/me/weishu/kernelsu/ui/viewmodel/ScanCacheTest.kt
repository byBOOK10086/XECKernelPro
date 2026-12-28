package me.weishu.kernelsu.ui.viewmodel

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanCacheTest {
    @Test fun timedOutBlockingResultCannotReplaceRetry() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val scan = ScanCache<String>(scope, 350)
        val release = CountDownLatch(1)
        val finished = CompletableDeferred<Unit>()
        try {
            val old = scan.load(false, { true }) {
                release.await(5, TimeUnit.SECONDS)
                finished.complete(Unit)
                Result.success("old")
            }
            assertTrue(old.isFailure)
            assertEquals("new", scan.load(false, { true }) { Result.success("new") }.getOrThrow())
            release.countDown()
            kotlinx.coroutines.withTimeout(3000) { finished.await() }
            assertEquals("new", scan.value)
            assertFalse(scan.replace("old", "stale"))
            assertEquals("new", scan.load(true, { true }) { error("unexpected fetch") }.getOrThrow())
        } finally {
            release.countDown()
            scope.cancel()
        }
    }

    @Test fun overlappingCallersShareWork() = runBlocking {
        val scan = ScanCache<Int>(this, 3000)
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val jobs = List(2) {
            async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                scan.load(false, { true }) { calls++; gate.await(); Result.success(8) }
            }
        }
        gate.complete(Unit)
        jobs.forEach { assertEquals(8, it.await().getOrThrow()) }
        assertEquals(1, calls)
    }
}
