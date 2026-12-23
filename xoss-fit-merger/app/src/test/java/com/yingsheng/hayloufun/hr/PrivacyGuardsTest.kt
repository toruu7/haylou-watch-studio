package com.yingsheng.hayloufun.hr

import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyGuardsTest {

    private fun newKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun savedLoginsAreEncryptedAndTamperEvident() {
        val key = newKey()
        val sealed = SecretStore.seal(key, "refresh_token", "my-token-é")
        assertTrue(sealed.startsWith(SecretStore.PREFIX))
        assertFalse(sealed.contains("my-token"))
        assertEquals("my-token-é", SecretStore.open(key, "refresh_token", sealed))
        assertNotEquals(sealed, SecretStore.seal(key, "refresh_token", "my-token-é"))

        val i = sealed.length - 6
        val changed = sealed.substring(0, i) + (if (sealed[i] == 'A') 'B' else 'A') + sealed.substring(i + 1)
        for ((k, name, value) in listOf(
            Triple(key, "refresh_token", changed),
            Triple(key, "access_token", sealed),
            Triple(newKey(), "refresh_token", sealed),
            Triple(key, "refresh_token", SecretStore.PREFIX + "abc"),
            Triple(key, "refresh_token", SecretStore.PREFIX + "!!")
        )) {
            assertThrows(GeneralSecurityException::class.java) { SecretStore.open(k, name, value) }
        }
    }

    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L

    private fun accept(
        start: Long = now - 2 * hour, end: Long = now - hour, duration: Int = 3600,
        type: Int = 18, interval: Int = 5, hr: String? = "[120, 121, 0, 255, 130]"
    ) = HrExportGuard.accept(start, end, duration, type, interval, hr, now)

    @Test
    fun realWorkoutsAreAccepted() {
        assertEquals(5, accept().heartrate.size)
        accept(end = 0L)
        accept(start = now + 8 * hour, end = now + 9 * hour) // China-time timestamps from Haylou Fun
        accept(start = now - 30 * 24 * hour, end = now - 30 * 24 * hour + hour)
        accept(hr = IntArray(HrExportGuard.MAX_SAMPLES) { 150 }.contentToString())
        assertEquals(0, accept(hr = "[120, -5, 9999]").heartrate[2])
    }

    @Test
    fun implausibleBroadcastsAreRefused() {
        val bad = listOf<() -> Any>(
            { accept(start = 0L) },
            { accept(start = Long.MIN_VALUE) },
            { accept(start = Long.MAX_VALUE) },
            { accept(start = now + 48 * hour, end = 0L) },
            { accept(start = now - 200 * 24 * hour, end = 0L) },
            { accept(end = now - 3 * hour) },
            { accept(end = now + 60 * hour) },
            { accept(duration = -1) },
            { accept(duration = Int.MAX_VALUE) },
            { accept(type = -1) },
            { accept(interval = 100_000) },
            { accept(hr = null) },
            { accept(hr = "[]") },
            { accept(hr = "[0, 0, 0]") },
            { accept(hr = "9".repeat(HrExportGuard.MAX_CHARS + 1)) },
            { accept(hr = IntArray(HrExportGuard.MAX_SAMPLES + 1) { 99 }.contentToString()) }
        )
        bad.forEachIndexed { i, f ->
            assertThrows("case $i", IllegalArgumentException::class.java) { f() }
        }
    }

    @Test
    fun aBroadcastCannotReplaceAWorkoutWithLessData() {
        val stored = accept(hr = "[120, 121, 122]")
        assertTrue(HrExportGuard.mayReplace(null, stored))
        assertTrue(HrExportGuard.mayReplace(stored, accept(hr = "[120, 121, 122, 123]")))
        assertFalse(HrExportGuard.mayReplace(stored, accept(hr = "[90, 90, 90]")))
        assertFalse(HrExportGuard.mayReplace(stored, accept(hr = "[120]")))
    }
}
