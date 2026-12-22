/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AbstractFileByteChannelTest {
    private class TestChannel(
        private val data: ByteArray,
        private val maxChunkBytes: Int = 1024 * 1024
    ) : AbstractFileByteChannel(isAppend = false, shouldCancelRead = true) {
        val requestedOffsets = mutableListOf<Long>()
        val cancelledOffsets = mutableListOf<Long>()

        override fun onReadAsync(position: Long, size: Int, timeoutMillis: Long): Future<ByteBuffer> {
            synchronized(requestedOffsets) {
                requestedOffsets += position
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

    @Test
    fun prefetchesThreeChunksAhead() {
        val data = ByteArray(5 * 1024 * 1024) { (it * 13).toByte() }
        TestChannel(data).use { channel ->
            val buf = ByteBuffer.allocate(16)
            assertEquals(16, channel.read(buf))
            assertEquals(
                listOf(0L, 1024L * 1024L, 2L * 1024L * 1024L, 3L * 1024L * 1024L),
                channel.requestedOffsets
            )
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
            assertTrue(channel.cancelledOffsets.contains(mib.toLong()))
        }
    }
}
