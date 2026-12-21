package com.anytypeio.anytype.apibridge.access

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LastUsedLabelTest {

    private val res = ApplicationProvider.getApplicationContext<Context>().resources
    private val zone = ZoneId.of("Europe/Berlin")

    /** 21 Dec 2026, 09:30 in Berlin. */
    private val now = LocalDateTime.of(2026, 12, 21, 9, 30).atZone(zone).toInstant()

    private fun sec(y: Int, m: Int, d: Int, h: Int, min: Int) =
        LocalDateTime.of(y, m, d, h, min).atZone(zone).toEpochSecond()

    private fun label(sec: Long?) = lastUsedLabel(sec, now, zone, res, Locale.US)

    @Test
    fun today() {
        // Just after local midnight, which is still yesterday in UTC.
        assertEquals("Last used today", label(sec(2026, 12, 21, 0, 5)))
        assertEquals("Last used today", label(now.epochSecond))
    }

    @Test
    fun yesterday() {
        assertEquals("Last used yesterday", label(sec(2026, 12, 20, 23, 55)))
        assertEquals("Last used yesterday", label(sec(2026, 12, 20, 0, 1)))
    }

    @Test
    fun older() {
        assertEquals("Last used Dec 19, 2026", label(sec(2026, 12, 19, 23, 59)))
        assertEquals("Last used Nov 14, 2023", label(1_700_000_000))
    }

    @Test
    fun neverUsed() {
        assertEquals("Not used yet", label(0))
    }

    @Test
    fun unknownIsOmitted() {
        assertNull(label(null))
    }

    /** A clock ahead of the device's must not read as a date in the future. */
    @Test
    fun futureReadsAsToday() {
        assertEquals("Last used today", label(now.plusSeconds(3 * 86_400).epochSecond))
    }

    @Test
    fun dateFollowsLocale() {
        assertEquals("Last used 19 déc. 2026", lastUsedLabel(sec(2026, 12, 19, 12, 0), now, zone, res, Locale.FRANCE))
    }
}
