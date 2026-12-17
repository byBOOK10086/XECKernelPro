package me.weishu.kernelsu.ui.util

import me.weishu.kernelsu.ui.screen.settings.TeeAttestation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TeeAttestationCacheTest {
    private fun result(ok: Boolean = true) = TeeAttestation.Result(
        ok = ok,
        backend = "TEE",
        securityLevel = TeeAttestation.Level.TEE,
        keymasterLevel = TeeAttestation.Level.TEE,
        verifiedBootState = TeeAttestation.BootState.VERIFIED,
        deviceLocked = true,
        osVersion = 35,
        osPatchLevel = 202612,
        chainSize = 3,
        chainSubjects = emptyList(),
        googleRoot = true,
        error = null,
    )

    @Test fun emptyCacheMisses() {
        val cache = TeeAttestation.AttestationCache()
        assertNull(cache.get(1_000L))
    }

    @Test fun hitWithinTtlAndMissAfterExpiry() {
        val cache = TeeAttestation.AttestationCache(ttlMs = 90_000L)
        val value = result()
        cache.put(10_000L, value)
        assertEquals(value, cache.get(10_000L))
        assertEquals(value, cache.get(10_000L + 90_000L))
        assertNull(cache.get(10_000L + 90_001L))
    }

    @Test fun clockRollbackIsTreatedAsMissInsteadOfStaleHit() {
        val cache = TeeAttestation.AttestationCache(ttlMs = 90_000L)
        cache.put(50_000L, result())
        assertNull(cache.get(49_999L))
    }

    @Test fun clearForgetsPreviousProof() {
        val cache = TeeAttestation.AttestationCache()
        cache.put(1L, result())
        assertNotNull(cache.get(2L))
        cache.clear()
        assertNull(cache.get(2L))
    }

    @Test fun failedProbeIsCachedTooSoHomeDoesNotSpamKeyStore() {
        // 失败结果同样缓存 90s：否则每次 Home 刷新都会重新打 KeyStore/StrongBox。
        val cache = TeeAttestation.AttestationCache(ttlMs = 60_000L)
        val failed = result(ok = false)
        cache.put(1_000L, failed)
        assertEquals(failed, cache.get(30_000L))
        assertNull(cache.get(61_001L))
    }

    @Test fun clearInvalidatesAnInFlightProbeResult() {
        // L-3: 修复/换箱发生在一次在途探测中途时，旧探测结果不能把刚清掉的缓存写回去。
        val cache = TeeAttestation.AttestationCache(ttlMs = 90_000L)
        val generation = cache.generation()
        cache.clear() // 例如 repairEngine/refreshKeybox 在探测期间成功
        assertFalse(cache.putIfGeneration(5_000L, result(), generation))
        assertNull(cache.get(6_000L))
        // 同代写入正常生效；时间戳可查询。
        assertTrue(cache.putIfGeneration(5_000L, result(), cache.generation()))
        assertEquals(5_000L, cache.timestampMs())
        assertNotNull(cache.get(6_000L))
        cache.clear()
        assertNull(cache.timestampMs())
    }

    @Test fun cacheTimestampReportsLastWriteForDiagnostics() {
        val cache = TeeAttestation.AttestationCache()
        assertNull(cache.timestampMs())
        cache.put(42_000L, result())
        assertEquals(42_000L, cache.timestampMs())
    }
}
