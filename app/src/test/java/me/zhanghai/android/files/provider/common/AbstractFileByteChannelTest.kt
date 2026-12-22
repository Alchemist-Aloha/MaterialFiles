/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread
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
        val seekCount: Int
            get() = requestedOffsets.zipWithNext().count { (previous, next) -> next <= previous }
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
    fun alternatingBetweenNearbyPositionsReadsAheadOnlyOnce() {
        val data = ByteArray(24 * MIB) { (it * 31 + it / 256).toByte() }
        TestChannel(data).use { channel ->
            // Video is read half a mebibyte at a time, with audio being ahead of it.
            for (start in 0 until 16 * MIB step MIB / 2) {
                for ((position, size) in listOf(
                    start to MIB * 3 / 8, start + MIB + MIB * 3 / 8 to MIB / 8
                )) {
                    assertArrayEquals(
                        data.copyOfRange(position, position + size),
                        channel.readAt(position.toLong(), size)
                    )
                }
            }
            // At most the first few reads may have been wasted.
            assertTrue("${channel.requestedBytes}", channel.requestedBytes <= 22 * MIB)
            assertTrue(channel.requestedOffsets.toString(), channel.seekCount <= 4)
        }
    }

    @Test
    fun skippingAheadUsesWhatWasAlreadyRequested() {
        val data = ByteArray(16 * MIB) { (it * 31 + it / 256).toByte() }
        TestChannel(data).use { channel ->
            assertArrayEquals(data.copyOf(6 * MIB), channel.readAt(0, 6 * MIB))
            channel.requestedOffsets.clear()
            val position = 7 * MIB + 5
            assertArrayEquals(
                data.copyOfRange(position, position + 1000), channel.readAt(position.toLong(), 1000)
            )
            assertTrue(channel.requestedOffsets.none { it < position })
            assertTrue(channel.cancelledOffsets.isEmpty())
        }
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

    @Test
    fun writesAndTruncationsAreVisibleToLaterReads() {
        var data = ByteArray(MIB) { (it / 100).toByte() }
        val channel = object : AbstractFileByteChannel(isAppend = false) {
            override fun onReadAsync(position: Long, size: Int, timeoutMillis: Long) =
                CompletableFuture.completedFuture(
                    ByteBuffer.wrap(data.drop(position.toInt()).take(size).toByteArray())
                )
            override fun onWrite(position: Long, source: ByteBuffer) {
                source.get(data, position.toInt(), source.remaining())
            }
            override fun onTruncate(size: Long) {
                data = data.copyOf(size.toInt())
            }
            override fun onSize(): Long = data.size.toLong()
        }
        channel.use {
            // The first read also requests the data that is changed below.
            channel.read(ByteBuffer.allocate(100))
            channel.write(ByteBuffer.wrap(ByteArray(100) { 42 }))
            val buffer = ByteBuffer.allocate(200)
            channel.read(buffer)
            assertArrayEquals(data.copyOfRange(200, 400), buffer.array())
            buffer.clear()
            channel.position(50)
            channel.read(buffer)
            assertArrayEquals(data.copyOfRange(50, 250), buffer.array())
            assertEquals(42.toByte(), buffer.array()[50])
            channel.position(10)
            channel.truncate(20)
            assertEquals(10, channel.read(ByteBuffer.allocate(100)))
            assertEquals(-1, channel.read(ByteBuffer.allocate(100)))
        }
    }

    @Test(timeout = 10_000)
    fun closingWhileAnOperationFindsTheFileClosedDoesNotDeadlock() {
        val isWriting = CountDownLatch(1)
        val channel = object : AbstractFileByteChannel(isAppend = false) {
            override fun onWrite(position: Long, source: ByteBuffer) {
                isWriting.countDown()
                // Let close() run up to waiting for this operation.
                Thread.sleep(200)
                setClosed()
            }
            override fun onTruncate(size: Long) = throw UnsupportedOperationException()
            override fun onSize(): Long = 0
        }
        val writer = thread(isDaemon = true) { channel.write(ByteBuffer.allocate(1)) }
        isWriting.await()
        val closer = thread(isDaemon = true) { channel.close() }
        writer.join()
        closer.join()
    }

    companion object {
        private const val MIB = 1024 * 1024
    }
}
