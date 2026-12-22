/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SftpWindowControllerTest {
    private class SimClock : SftpWindowController.Clock {
        var now = 0L
        override fun nanoTime(): Long = now
    }

    @Test
    fun slowStartGrowsWindowAndTracksRtt() {
        val clock = SimClock()
        val controller = SftpWindowController.create(
            initialWindow = SftpWindowController.INITIAL_READ_WINDOW,
            chunkSize = 64 * 1024,
            cap = null,
            timeoutMillis = 30_000L,
            clock = clock
        )
        assertEquals(2, controller.window)
        assertTrue(controller.slowStart)
        val start = clock.now
        clock.now += 20_000_000L
        controller.onReply(start, 64 * 1024, waited = true, chunkSize = 64 * 1024)
        assertEquals(3, controller.window)
        assertEquals(20_000_000L, controller.minRttNs)
        assertEquals(20_000_000L, controller.srttNs)

        repeat(4) {
            val sent = clock.now
            clock.now += 20_000_000L
            controller.onReply(sent, 64 * 1024, waited = true, chunkSize = 64 * 1024)
        }
        assertEquals(7, controller.window)
        assertTrue(controller.samples >= SftpWindowController.MIN_SAMPLES_FOR_TIMEOUT)
        assertEquals(SftpWindowController.MIN_TIMEOUT_MILLIS, controller.timeoutMillis())
    }

    @Test
    fun backsOffOnQueueInflationAndKeepsBdpEstimate() {
        val clock = SimClock()
        val controller = SftpWindowController.create(
            initialWindow = 2,
            chunkSize = 64 * 1024,
            cap = 32,
            timeoutMillis = 30_000L,
            clock = clock
        )
        repeat(10) {
            val sent = clock.now
            clock.now += 20_000_000L
            controller.onReply(sent, 64 * 1024, waited = true, chunkSize = 64 * 1024)
        }
        val peakWindow = controller.window
        assertTrue("Expected window > 8, got $peakWindow", peakWindow > 8)

        repeat(12) {
            val sent = clock.now
            clock.now += 80_000_000L
            controller.onReply(sent, 64 * 1024, waited = true, chunkSize = 64 * 1024)
        }
        assertFalse(controller.slowStart)
        assertTrue(
            "Expected window to back off below $peakWindow, got ${controller.window}",
            controller.window < peakWindow
        )
    }

    @Test
    fun ignoresUnwaitedRepliesForRtt() {
        val clock = SimClock()
        val controller = SftpWindowController.create(
            initialWindow = 2,
            chunkSize = 64 * 1024,
            cap = 16,
            timeoutMillis = 30_000L,
            clock = clock
        )
        val sent = clock.now
        clock.now += 50_000_000L
        controller.onReply(sent, 64 * 1024, waited = false, chunkSize = 64 * 1024)
        assertEquals(0, controller.samples)
        assertEquals(-1L, controller.srttNs)
        assertEquals(2, controller.window)
    }

    @Test
    fun backToBackUnwaitedBurstAdvancesSlowStartAfterFirstRttSample() {
        val clock = SimClock()
        val controller = SftpWindowController.create(
            initialWindow = 2,
            chunkSize = 64 * 1024,
            cap = 16,
            timeoutMillis = 30_000L,
            clock = clock
        )
        val sent = clock.now
        clock.now += 20_000_000L
        controller.onReply(sent, 64 * 1024, waited = true, chunkSize = 64 * 1024)
        assertEquals(1, controller.samples)
        assertEquals(20_000_000L, controller.srttNs)
        assertEquals(3, controller.window)

        repeat(3) {
            clock.now += 1_000_000L
            controller.onReply(sent, 64 * 1024, waited = false, chunkSize = 64 * 1024)
        }
        assertEquals(1, controller.samples)
        assertEquals(20_000_000L, controller.srttNs)
        assertEquals(6, controller.window)
    }

    @Test
    fun resetsForSeekWhileRetainingRttAndRecomputesCeilingOnChunkChange() {
        val clock = SimClock()
        val controller = SftpWindowController.create(
            initialWindow = 2,
            chunkSize = 256 * 1024,
            cap = null,
            timeoutMillis = 30_000L,
            maxBytes = 4 * 1024 * 1024,
            clock = clock
        )
        assertEquals(16, controller.maxWindow)
        repeat(8) {
            val sent = clock.now
            clock.now += 15_000_000L
            controller.onReply(sent, 256 * 1024, waited = true, chunkSize = 256 * 1024)
        }
        assertTrue(controller.window > 4)
        val measuredMinRtt = controller.minRttNs

        controller.resetForSeek()
        assertEquals(2, controller.window)
        assertTrue(controller.slowStart)
        assertEquals(measuredMinRtt, controller.minRttNs)

        controller.onChunkSizeChanged(256 * 1024, 64 * 1024)
        assertEquals(64, controller.maxWindow)
    }
}
