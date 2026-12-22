/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AbstractFileByteChannelTest {
    private class TestChannel(
        private val data: ByteArray,
        private val maxChunkBytes: Int = 1024 * 1024,
        override val maxReadSize: Int = 1024 * 1024
    ) : AbstractFileByteChannel(isAppend = false, shouldCancelRead = true) {
        val requestedOffsets = mutableListOf<Long>()
        val cancelledOffsets = mutableListOf<Long>()
        var requestedBytes = 0L
        var maxRequestSize = 0

        override fun onReadAsync(position: Long, size: Int, timeoutMillis: Long): Future<ByteBuffer> {
            synchronized(requestedOffsets) {
                requestedOffsets += position
                requestedBytes += size
                maxRequestSize = maxOf(maxRequestSize, size)
            }
            val start = position.toInt()
            val end = if (start >= data.size) start else minOf(data.size, start + minOf(size, maxChunkBytes))
            val slice = if (end > start) data.copyOfRange(start, end) else ByteArray(0)
            val future = CompletableFuture.completedFuture(ByteBuffer.wrap(slice))
            return object : Future<ByteBuffer> by future {
                override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
                    synchronized(cancelledOffsets) {
                        cancelledOffsets += position
                    }
                    return future.cancel(mayInterruptIfRunning)
                }
            }
        }

        override fun onWrite(position: Long, source: ByteBuffer) = throw UnsupportedOperationException()
        override fun onTruncate(size: Long) = throw UnsupportedOperationException()
        override fun onSize(): Long = data.size.toLong()
    }

    private fun TestChannel.readAt(position: Long, size: Int): ByteArray {
        position(position)
        val buffer = ByteBuffer.allocate(size)
        while (buffer.hasRemaining() && read(buffer) != -1) {
            // Continue.
        }
        return buffer.array()
    }

    @Test
    fun readAheadGrowsToThreeMebibytesWhenSequential() {
        val data = ByteArray(16 * MIB) { (it * 13).toByte() }
        TestChannel(data).use { channel ->
            channel.read(ByteBuffer.allocate(16))
            assertTrue(channel.requestedBytes <= 384 * 1024)
            assertArrayEquals(data.copyOf(8 * MIB), channel.readAt(0, 8 * MIB))
            assertEquals(MIB, channel.maxRequestSize)
            assertTrue(channel.requestedBytes >= 10 * MIB)
            assertTrue(channel.cancelledOffsets.isEmpty())
        }
    }

    @Test
    fun randomAccessOnlyRequestsWhatIsRead() {
        val data = ByteArray(16 * MIB) { (it * 31).toByte() }
        for (limit in listOf(1024 * 1024, 64 * 1024)) {
            TestChannel(data, maxReadSize = limit).use { testRandomAccess(data, it) }
        }
    }

    private fun testRandomAccess(data: ByteArray, channel: TestChannel) {
        val size = 128 * 1024
        channel.read(ByteBuffer.allocate(1))
        channel.requestedBytes = 0
        // Two tracks stored far apart, as in a video that isn't interleaved.
        for (i in 0 until 32) {
            for (track in 0..1) {
                val position = track * 8 * MIB + MIB + i * size
                assertArrayEquals(
                    data.copyOfRange(position, position + size),
                    channel.readAt(position.toLong(), size)
                )
            }
        }
        assertEquals(64L * size, channel.requestedBytes)
    }

    @Test
    fun respectsServerReadLimitWithoutDiscardingReads() {
        val limit = 64 * 1024
        val data = ByteArray(4 * MIB) { (it * 3).toByte() }
        TestChannel(data, maxChunkBytes = limit, maxReadSize = limit).use { channel ->
            assertArrayEquals(data, channel.readAt(0, data.size))
            assertEquals(limit, channel.maxRequestSize)
            assertTrue(channel.cancelledOffsets.isEmpty())
        }
    }

    @Test(timeout = 10_000)
    fun unansweredReadTimesOutAndCanBeRetried() {
        var isAnswering = false
        val channel = object : AbstractFileByteChannel(isAppend = false) {
            override val readTimeoutMillis = 100L
            override fun onReadAsync(position: Long, size: Int, timeoutMillis: Long) =
                if (isAnswering) {
                    CompletableFuture.completedFuture(ByteBuffer.wrap(byteArrayOf(position.toByte())))
                } else {
                    CompletableFuture<ByteBuffer>()
                }
            override fun onWrite(position: Long, source: ByteBuffer) = throw UnsupportedOperationException()
            override fun onTruncate(size: Long) = throw UnsupportedOperationException()
            override fun onSize(): Long = 1
        }
        channel.position(42)
        assertThrows(IOException::class.java) { channel.read(ByteBuffer.allocate(1)) }
        isAnswering = true
        val buffer = ByteBuffer.allocate(1)
        assertEquals(1, channel.read(buffer))
        assertEquals(42.toByte(), buffer.array()[0])
    }

    @Test(timeout = 10_000)
    fun deferredFutureTimesOut() {
        assertThrows(TimeoutException::class.java) {
            CompletableDeferred<Unit>().asFuture().get(50, TimeUnit.MILLISECONDS)
        }
    }

    @Test
    fun correctsOffsetsAfterShortRead() {
        val mib = 1024 * 1024
        val data = ByteArray(2 * mib) { (it * 7).toByte() }
        TestChannel(data, maxChunkBytes = mib / 2).use { channel ->
            val out = ByteArray(data.size)
            val buf = ByteBuffer.wrap(out)
            while (buf.hasRemaining()) {
                val read = channel.read(buf)
                if (read == -1) break
            }
            assertArrayEquals(data, out)
            assertTrue(channel.cancelledOffsets.isNotEmpty())
        }
    }

    @Test
    fun seekOutsideBufferCancelsQueuedReadsAndReadsTargetOffset() {
        val mib = 1024 * 1024
        val data = ByteArray(4 * mib) { (it * 29).toByte() }
        TestChannel(data).use { channel ->
            val first = ByteBuffer.allocate(64)
            assertEquals(64, channel.read(first))
            val target = 3 * mib + 123
            channel.position(target.toLong())
            val out = ByteBuffer.allocate(64)
            assertEquals(64, channel.read(out))
            assertArrayEquals(data.copyOfRange(target, target + 64), out.array())
            assertTrue(channel.cancelledOffsets.isNotEmpty())
        }
    }

    companion object {
        private const val MIB = 1024 * 1024
    }
}
