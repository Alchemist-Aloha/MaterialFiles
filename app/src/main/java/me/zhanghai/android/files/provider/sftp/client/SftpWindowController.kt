/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/**
 * Adaptive congestion-style window controller for pipelined SFTP reads and writes.
 *
 * Estimates RTT via RFC 6298 (SRTT/RTTVAR), tracks a windowed minimum RTT and delivery rate to
 * estimate bandwidth-delay product (B x minRtt), ramps up in slow start without overshooting into
 * deep queues, backs off when RTT inflates, and resets cleanly on seeks while retaining learned
 * path measurements.
 */
class SftpWindowController internal constructor(
    private val initialWindow: Int,
    minWindow: Int,
    maxWindow: Int,
    private val maxBytes: Int,
    private val timeoutCapMillis: Long,
    private val adaptive: Boolean,
    private val clock: Clock
) {
    fun interface Clock {
        fun nanoTime(): Long

        companion object {
            val SYSTEM = Clock { System.nanoTime() }
        }
    }

    private var automaticCeiling = false

    var maxWindow: Int = maxWindow.coerceAtLeast(1)
        private set
    val minWindow: Int = minWindow.coerceIn(1, this.maxWindow)
    private var cwnd: Double = initialWindow.coerceIn(this.minWindow, this.maxWindow).toDouble()

    /** Requests that may be outstanding now. */
    val window: Int
        get() = cwnd.toInt().coerceIn(minWindow, maxWindow)

    /** Smoothed round trip, -1 until measured. */
    var srttNs = -1L
        private set
    var rttVarNs = 0L
        private set

    /** Smallest round trip of the last [MIN_RTT_WINDOW_NS], -1 until measured. */
    var minRttNs = -1L
        private set
    private var minRttStampNs = 0L

    /** Round trips measured, for [timeoutMillis]. */
    var samples = 0
        private set

    var slowStart = true
        private set
    private var lastBackoffNs = Long.MIN_VALUE
    private var probing = false
    private var probeEndNs = 0L
    private var probeMinNs = 0L
    private var cwndBeforeProbe = 0.0

    private var deliveredBytes = 0L
    private var intervalStartNs = UNSET
    private var intervalStartBytes = 0L

    /** Largest delivery rate of the last [MIN_RTT_WINDOW_NS], in bytes per second. */
    var maxRateBytesPerSecond = 0.0
        private set
    private var maxRateStampNs = 0L

    fun nowNs(): Long = clock.nanoTime()

    /**
     * Requests needed to fill the pipe at the measured rate and smallest round trip:
     * `ceil(B x minRtt / chunkSize)`, 0 until both are known.
     */
    fun bdpChunks(chunkSize: Int): Int {
        if (minRttNs <= 0 || maxRateBytesPerSecond <= 0.0 || chunkSize <= 0) return 0
        val bytes = maxRateBytesPerSecond * minRttNs / NANOS_PER_SECOND
        return ceil(bytes / chunkSize).coerceAtMost(Int.MAX_VALUE.toDouble()).toInt()
    }

    /**
     * A reply of [bytes] arrived for a request sent at [sentAtNs]. [waited] tells whether the
     * stream had to wait for it, so that now is when it arrived.
     */
    fun onReply(sentAtNs: Long, bytes: Int, waited: Boolean, chunkSize: Int) {
        val now = clock.nanoTime()
        if (bytes > 0) deliveredBytes += bytes
        if (!waited) {
            if (adaptive && !probing && srttNs >= 0 && minRttNs > 0
                && srttNs * GROW_RTT_DEN <= minRttNs * GROW_RTT_NUM) {
                cwnd = (cwnd + if (slowStart) 1.0 else 1.0 / cwnd)
                    .coerceIn(minWindow.toDouble(), maxWindow.toDouble())
            }
            return
        }
        val elapsed = now - sentAtNs
        if (elapsed < 0) return
        val rtt = max(elapsed, MIN_RTT_SAMPLE_NS)
        updateRtt(rtt)
        if (!adaptive) return
        updateRate(now)
        if (probing) {
            probeMinNs = minOf(probeMinNs, rtt)
            if (now - probeEndNs >= 0) {
                probing = false
                minRttNs = probeMinNs
                minRttStampNs = now
                cwnd = cwndBeforeProbe.coerceIn(minWindow.toDouble(), maxWindow.toDouble())
            }
            return
        }
        if (minRttNs < 0 || rtt <= minRttNs) {
            minRttNs = rtt
            minRttStampNs = now
        } else if (now - minRttStampNs > MIN_RTT_WINDOW_NS) {
            if (cwnd > minWindow) {
                probing = true
                probeMinNs = rtt
                probeEndNs = now + max(PROBE_RTT_NS, srttNs)
                cwndBeforeProbe = cwnd
                cwnd = minWindow.toDouble()
                return
            }
            minRttNs = rtt
            minRttStampNs = now
        }
        adjustWindow(now, chunkSize)
    }

    private fun updateRtt(rtt: Long) {
        if (srttNs < 0) {
            srttNs = rtt
            rttVarNs = rtt / 2
        } else {
            rttVarNs += (abs(srttNs - rtt) - rttVarNs) / 4
            srttNs += (rtt - srttNs) / 8
        }
        samples++
    }

    private fun updateRate(now: Long) {
        if (intervalStartNs == UNSET) {
            intervalStartNs = now
            intervalStartBytes = deliveredBytes
            return
        }
        val elapsed = now - intervalStartNs
        if (elapsed < max(srttNs, MIN_RATE_INTERVAL_NS)) return
        val rate = (deliveredBytes - intervalStartBytes).toDouble() * NANOS_PER_SECOND / elapsed
        if (rate >= maxRateBytesPerSecond || now - maxRateStampNs > MIN_RTT_WINDOW_NS) {
            maxRateBytesPerSecond = rate
            maxRateStampNs = now
        }
        intervalStartNs = now
        intervalStartBytes = deliveredBytes
    }

    private fun adjustWindow(now: Long, chunkSize: Int) {
        val srtt = srttNs
        val minRtt = minRttNs
        when {
            srtt * GROW_RTT_DEN <= minRtt * GROW_RTT_NUM -> {
                cwnd += if (slowStart) 1.0 else 1.0 / cwnd
            }
            srtt * BACKOFF_RTT_DEN > minRtt * BACKOFF_RTT_NUM -> {
                slowStart = false
                if (now - lastBackoffNs >= srtt || lastBackoffNs == Long.MIN_VALUE) {
                    val floor = max(
                        minWindow.toDouble(),
                        ceil(bdpChunks(chunkSize) * GROW_RTT_NUM.toDouble() / GROW_RTT_DEN)
                    )
                    val factor = (GROW_RTT_RATIO * minRtt / srtt)
                        .coerceIn(MAX_BACKOFF_FACTOR, BACKOFF_FACTOR)
                    cwnd = max(floor, cwnd * factor).coerceAtMost(cwnd)
                    lastBackoffNs = now
                }
            }
            else -> slowStart = false
        }
        cwnd = cwnd.coerceIn(minWindow.toDouble(), maxWindow.toDouble())
    }

    /**
     * Adjusts the automatic request ceiling when the server's max chunk size changes, keeping the
     * byte budget bounded by [maxBytes].
     */
    fun onChunkSizeChanged(oldChunkSize: Int, newChunkSize: Int) {
        if (!adaptive || oldChunkSize <= 0 || newChunkSize <= 0 || oldChunkSize == newChunkSize) {
            return
        }
        if (automaticCeiling) {
            maxWindow = adaptiveCeiling(newChunkSize, maxBytes)
        }
        cwnd = cwnd.coerceIn(minWindow.toDouble(), maxWindow.toDouble())
        cwndBeforeProbe = cwndBeforeProbe.coerceIn(minWindow.toDouble(), maxWindow.toDouble())
    }

    /**
     * Starts small again after a seek (or short read) so random access does not trigger megabytes
     * of speculative readahead, while keeping measured RTT/rate estimates.
     */
    fun resetForSeek() {
        cwnd = initialWindow.coerceIn(minWindow, maxWindow).toDouble()
        slowStart = true
        probing = false
    }

    /** How long to wait for one reply: `clamp(SRTT + 4*RTTVAR, MIN_TIMEOUT_MILLIS, cap)`. */
    fun timeoutMillis(): Long {
        if (!adaptive || samples < MIN_SAMPLES_FOR_TIMEOUT) return timeoutCapMillis
        val floor = minOf(MIN_TIMEOUT_MILLIS, timeoutCapMillis)
        val rtoMillis = (srttNs + 4 * rttVarNs + NANOS_PER_MILLI - 1) / NANOS_PER_MILLI
        return rtoMillis.coerceIn(floor, timeoutCapMillis)
    }

    companion object {
        const val INITIAL_READ_WINDOW = 2
        const val INITIAL_WRITE_WINDOW = 4
        const val MIN_WINDOW = 2
        const val ADAPTIVE_WINDOW_BYTES = 4 * 1024 * 1024
        const val MAX_ADAPTIVE_REQUESTS = 64

        private const val GROW_RTT_NUM = 5L
        private const val GROW_RTT_DEN = 4L
        private const val BACKOFF_RTT_NUM = 7L
        private const val BACKOFF_RTT_DEN = 4L
        const val GROW_RTT_RATIO = GROW_RTT_NUM.toDouble() / GROW_RTT_DEN
        const val BACKOFF_RTT_RATIO = BACKOFF_RTT_NUM.toDouble() / BACKOFF_RTT_DEN
        const val BACKOFF_FACTOR = 0.85
        const val MAX_BACKOFF_FACTOR = 0.5

        const val MIN_RTT_WINDOW_NS = 10_000_000_000L
        const val PROBE_RTT_NS = 200_000_000L
        const val MIN_TIMEOUT_MILLIS = 10_000L
        const val MIN_SAMPLES_FOR_TIMEOUT = 4

        private const val MIN_RTT_SAMPLE_NS = 1_000L
        private const val MIN_RATE_INTERVAL_NS = 1_000_000L
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val NANOS_PER_SECOND = 1_000_000_000.0
        private const val UNSET = Long.MIN_VALUE

        fun adaptiveCeiling(chunkSize: Int, maxBytes: Int = ADAPTIVE_WINDOW_BYTES): Int =
            (maxBytes / chunkSize.coerceAtLeast(1)).coerceIn(1, MAX_ADAPTIVE_REQUESTS)

        fun create(
            initialWindow: Int,
            chunkSize: Int,
            cap: Int?,
            timeoutMillis: Long,
            maxBytes: Int = ADAPTIVE_WINDOW_BYTES,
            clock: Clock = Clock.SYSTEM
        ): SftpWindowController {
            val maxWindow = cap?.coerceAtLeast(1) ?: adaptiveCeiling(chunkSize, maxBytes)
            val minWindow = minOf(MIN_WINDOW, initialWindow.coerceAtLeast(1))
            return SftpWindowController(
                initialWindow = initialWindow,
                minWindow = minWindow,
                maxWindow = maxWindow,
                maxBytes = maxBytes,
                timeoutCapMillis = timeoutMillis,
                adaptive = true,
                clock = clock
            ).also { it.automaticCeiling = cap == null }
        }

        fun fixed(
            window: Int,
            timeoutMillis: Long,
            clock: Clock = Clock.SYSTEM
        ): SftpWindowController = SftpWindowController(
            initialWindow = window,
            minWindow = window,
            maxWindow = window,
            maxBytes = ADAPTIVE_WINDOW_BYTES,
            timeoutCapMillis = timeoutMillis,
            adaptive = false,
            clock = clock
        )
    }
}
