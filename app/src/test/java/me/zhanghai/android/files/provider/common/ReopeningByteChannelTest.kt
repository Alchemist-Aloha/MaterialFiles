/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.channels.SeekableByteChannel
import java8.nio.file.NoSuchFileException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import me.zhanghai.android.files.file.readFullyAt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ReopeningByteChannelTest {
    private val data = ByteArray(1000) { it.toByte() }

    private inner class FakeChannel(var readsUntilFailure: Int = Int.MAX_VALUE) :
        SeekableByteChannel {
        private var position = 0
        private var isOpen = true

        override fun read(destination: ByteBuffer): Int {
            if (!isOpen) {
                throw ClosedChannelException()
            }
            val size = minOf(100, destination.remaining(), data.size - position)
            if (readsUntilFailure-- == 0) {
                // Leave everything in a bad state upon failure.
                destination.put(ByteArray(size) { -1 })
                position += size
                throw IOException("Connection lost")
            }
            if (size == 0) {
                return -1
            }
            destination.put(data, position, size)
            position += size
            return size
        }

        override fun position(): Long = position.toLong()
        override fun position(newPosition: Long) = apply { position = newPosition.toInt() }
        override fun size(): Long = data.size.toLong()
        override fun isOpen(): Boolean = isOpen
        override fun close() {
            isOpen = false
        }
        override fun write(source: ByteBuffer): Int = throw UnsupportedOperationException()
        override fun truncate(size: Long) = throw UnsupportedOperationException()
    }

    @Test
    fun continuesAtSamePositionAfterConnectionIsLost() {
        val first = FakeChannel(readsUntilFailure = 3)
        var reopenCount = 0
        val channel = ReopeningByteChannel(first) {
            ++reopenCount
            FakeChannel()
        }
        val buffer = ByteBuffer.allocate(data.size)
        assertEquals(data.size, channel.readFullyAt(0, buffer))
        assertArrayEquals(data, buffer.array())
        assertEquals(1, reopenCount)
        assertTrue(!first.isOpen)
        assertEquals(-1, channel.read(ByteBuffer.allocate(1)))
    }

    @Test
    fun recoversOnceReopeningWorksAgain() {
        var isOnline = false
        val channel = ReopeningByteChannel(
            FakeChannel(readsUntilFailure = 0), reopenTimeoutMillis = 0
        ) {
            if (isOnline) FakeChannel() else throw IOException("Offline")
        }
        repeat(2) {
            assertThrows(IOException::class.java) {
                channel.readFullyAt(500, ByteBuffer.allocate(10))
            }
        }
        isOnline = true
        val buffer = ByteBuffer.allocate(10)
        assertEquals(10, channel.readFullyAt(500, buffer))
        assertArrayEquals(data.copyOfRange(500, 510), buffer.array())
    }

    @Test(timeout = 10_000)
    fun waitsForTheNetworkToComeBack() {
        var reopenCount = 0
        val channel = ReopeningByteChannel(FakeChannel(readsUntilFailure = 0)) {
            if (++reopenCount < 3) throw IOException("Offline") else FakeChannel()
        }
        val buffer = ByteBuffer.allocate(10)
        assertEquals(10, channel.readFullyAt(500, buffer))
        assertArrayEquals(data.copyOfRange(500, 510), buffer.array())
    }

    @Test(timeout = 10_000)
    fun failsAtOnceIfTheFileIsNotTheSameAnyMore() {
        for (exception in listOf(
            ReopeningByteChannel.FileChangedException("Changed"), NoSuchFileException("file")
        )) {
            var reopenCount = 0
            val channel = ReopeningByteChannel(FakeChannel(readsUntilFailure = 0)) {
                ++reopenCount
                throw exception
            }
            assertThrows(exception.javaClass) { channel.read(ByteBuffer.allocate(1)) }
            assertEquals(1, reopenCount)
        }
    }

    @Test
    fun doesNotReopenAfterCloseOrInterrupt() {
        val closed = ReopeningByteChannel(FakeChannel()) { throw AssertionError() }
        closed.close()
        assertThrows(ClosedChannelException::class.java) { closed.read(ByteBuffer.allocate(1)) }

        val interrupted = ReopeningByteChannel(FakeChannel(readsUntilFailure = 0)) {
            throw AssertionError()
        }
        Thread.currentThread().interrupt()
        try {
            assertThrows(IOException::class.java) { interrupted.read(ByteBuffer.allocate(1)) }
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun readFullyAtIgnoresWhereAFailedReadLeftTheChannel() {
        val channel = FakeChannel(readsUntilFailure = 1)
        assertThrows(IOException::class.java) { channel.readFullyAt(0, ByteBuffer.allocate(300)) }
        val buffer = ByteBuffer.allocate(300)
        assertEquals(300, channel.readFullyAt(0, buffer))
        assertArrayEquals(data.copyOf(300), buffer.array())
    }
}
