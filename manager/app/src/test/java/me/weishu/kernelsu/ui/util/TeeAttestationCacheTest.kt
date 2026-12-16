package me.weishu.kernelsu.ui.util

import me.weishu.kernelsu.ui.screen.settings.TeeAttestation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
}
