/*
 * Copyright (c) 2024 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.channels.SeekableByteChannel
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import me.zhanghai.android.files.util.closeSafe
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.NonReadableChannelException
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

abstract class AbstractFileByteChannel(
    private val isAppend: Boolean,
    private val shouldCancelRead: Boolean = true,
    private val joinCancelledRead: Boolean = false
) : ForceableChannel, SeekableByteChannel {
    /** The largest read that the server can answer in full. */
    protected open val maxReadSize: Int
        get() = BUFFER_SIZE

    protected open val readTimeoutMillis: Long
        get() = TIMEOUT_MILLIS

    private var position = 0L
    private val readBuffer = ReadBuffer()
    private val ioLock = Any()

    private var isOpen = true
    private val closeLock = Any()

    @Throws(IOException::class)
    final override fun read(destination: ByteBuffer): Int {
        ensureOpen()
        if (isAppend) {
            throw NonReadableChannelException()
        }
        val remaining = destination.remaining()
        if (remaining == 0) {
            return 0
        }
        return synchronized(ioLock) {
            readBuffer.read(destination).also {
                if (it != -1) {
                    position += it
                }
            }
        }
    }

    protected open fun onReadAsync(
        position: Long,
        size: Int,
        timeoutMillis: Long
    ): Future<ByteBuffer> =
        @OptIn(DelicateCoroutinesApi::class)
        GlobalScope.async(Dispatchers.IO) {
            withTimeout(timeoutMillis) {
                runInterruptible {
                    onRead(position, size)
                }
            }
        }
            .asFuture()

    @Throws(IOException::class)
    protected open fun onRead(position: Long, size: Int): ByteBuffer {
        throw NotImplementedError()
    }

    @Throws(IOException::class)
    final override fun write(source: ByteBuffer): Int {
        ensureOpen()
        val remaining = source.remaining()
        if (remaining == 0) {
            return 0
        }
        synchronized(ioLock) {
            if (isAppend) {
                onAppend(source)
                position = onSize()
            } else {
                onWrite(position, source)
                position += remaining - source.remaining()
            }
            return remaining
        }
    }

    @Throws(IOException::class)
    protected abstract fun onWrite(position: Long, source: ByteBuffer)

    @Throws(IOException::class)
    protected open fun onAppend(source: ByteBuffer) {
        val position = onSize()
        onWrite(position, source)
    }

    @Throws(IOException::class)
    final override fun position(): Long {
        ensureOpen()
        synchronized(ioLock) {
            if (isAppend) {
                position = onSize()
            }
            return position
        }
    }

    final override fun position(newPosition: Long): SeekableByteChannel {
        ensureOpen()
        if (isAppend) {
            // Ignored.
            return this
        }
        synchronized(ioLock) {
            readBuffer.reposition(position, newPosition)
            position = newPosition
        }
        return this
    }

    @Throws(IOException::class)
    final override fun size(): Long {
        ensureOpen()
        return onSize()
    }

    @Throws(IOException::class)
    final override fun truncate(size: Long): SeekableByteChannel {
        ensureOpen()
        require(size >= 0)
        synchronized(ioLock) {
            val currentSize = onSize()
            if (size >= currentSize) {
                return this
            }
            onTruncate(size)
            position = position.coerceAtMost(size)
        }
        return this
    }

    @Throws(IOException::class)
    protected abstract fun onTruncate(size: Long)

    @Throws(IOException::class)
    protected abstract fun onSize(): Long

    @Throws(IOException::class)
    final override fun force(metaData: Boolean) {
        ensureOpen()
        synchronized(ioLock) {
            onForce(metaData)
        }
    }

    @Throws(IOException::class)
    protected open fun onForce(metaData: Boolean) {}

    @Throws(ClosedChannelException::class)
    private fun ensureOpen() {
        synchronized(closeLock) {
            if (!isOpen) {
                throw ClosedChannelException()
            }
        }
    }

    final override fun isOpen(): Boolean = synchronized(closeLock) { isOpen }

    @Throws(IOException::class)
    final override fun close() {
        synchronized(closeLock) {
            if (!isOpen) {
                return
            }
            isOpen = false
            synchronized(ioLock) {
                readBuffer.closeSafe()
                onClose()
            }
        }
    }

    protected fun setClosed() {
        synchronized(closeLock) {
            isOpen = false
        }
    }

    @Throws(IOException::class)
    protected open fun onClose() {}

    private inner class ReadBuffer : Closeable {
        private val buffer = ByteBuffer.allocate(BUFFER_SIZE).apply { limit(0) }
        private var nextReadPosition = 0L

        // Bytes to request ahead: grows while access is sequential, and drops to 0 upon a seek so
        // that random access doesn't download megabytes of unused data.
        private var readAheadSize = MIN_READ_AHEAD_SIZE
        private var sizeSinceSeek = 0L

        private val pendingReads = ArrayDeque<PendingRead>()
        private val pendingReadLock = Any()

        @Throws(IOException::class)
        fun read(destination: ByteBuffer): Int {
            if (!buffer.hasRemaining()) {
                readIntoBuffer()
                if (!buffer.hasRemaining()) {
                    return -1
                }
            }
            val length = destination.remaining().coerceAtMost(buffer.remaining())
            val bufferLimit = buffer.limit()
            buffer.limit(buffer.position() + length)
            destination.put(buffer)
            buffer.limit(bufferLimit)
            return length
        }

        @Throws(IOException::class)
        private fun readIntoBuffer() {
            val (position, size, future) = synchronized(pendingReadLock) {
                // The buffer is only non-empty here if we've just read through all of it.
                if (buffer.limit() > 0
                    && (readAheadSize > 0 || sizeSinceSeek >= MIN_READ_SIZE)) {
                    readAheadSize = (readAheadSize * 2)
                        .coerceIn(MIN_READ_AHEAD_SIZE, MAX_READ_AHEAD_SIZE)
                }
                if (pendingReads.isEmpty()) {
                    readIntoBufferAsync()
                } else {
                    pendingReads.removeFirst()
                }
            }
            val newBuffer = try {
                future.get(readTimeoutMillis, TimeUnit.MILLISECONDS)
            } catch (e: CancellationException) {
                failPendingReads(position)
                throw InterruptedIOException().apply { initCause(e) }
            } catch (e: InterruptedException) {
                failPendingReads(position)
                throw InterruptedIOException().apply { initCause(e) }
            } catch (e: TimeoutException) {
                failPendingReads(position)
                throw IOException(e)
            } catch (e: ExecutionException) {
                failPendingReads(position)
                val exception = e.cause ?: e
                if (exception is IOException) {
                    throw exception
                } else {
                    throw IOException(exception)
                }
            }
            buffer.clear()
            buffer.put(newBuffer)
            buffer.flip()
            if (!buffer.hasRemaining()) {
                return
            }
            synchronized(pendingReadLock) {
                sizeSinceSeek += buffer.remaining()
                if (buffer.remaining() < size) {
                    // A short read makes the positions of queued reads stale.
                    cancelPendingReadsLocked()
                    nextReadPosition = position + buffer.remaining()
                }
                val maxPendingSize = if (readAheadSize > 0) {
                    readAheadSize.toLong()
                } else {
                    // Servers may need more than one request for even the smallest read.
                    MIN_READ_SIZE - sizeSinceSeek
                }
                while (pendingReads.size < MAX_PENDING_READS
                    && pendingReads.sumOf { it.size } + nextReadSize <= maxPendingSize) {
                    val pendingRead = try {
                        readIntoBufferAsync()
                    } catch (e: IOException) {
                        // We already have data to return, so let the next read report the error.
                        e.printStackTrace()
                        break
                    }
                    pendingReads.addLast(pendingRead)
                }
            }
        }

        private val nextReadSize: Int
            get() = (readAheadSize / 2).coerceIn(MIN_READ_SIZE, BUFFER_SIZE)
                .coerceAtMost(maxReadSize)

        @Throws(IOException::class)
        private fun readIntoBufferAsync(): PendingRead {
            val position = nextReadPosition
            val size = nextReadSize
            val future = onReadAsync(position, size, readTimeoutMillis)
            nextReadPosition += size
            return PendingRead(position, size, future)
        }

        private fun failPendingReads(position: Long) {
            synchronized(pendingReadLock) {
                cancelPendingReadsLocked()
                nextReadPosition = position
            }
        }

        fun reposition(oldPosition: Long, newPosition: Long) {
            if (newPosition == oldPosition) {
                return
            }
            val newBufferPosition = buffer.position() + (newPosition - oldPosition)
            if (newBufferPosition in 0..buffer.limit()) {
                buffer.position(newBufferPosition.toInt())
            } else {
                synchronized(pendingReadLock) {
                    cancelPendingReadsLocked()
                    buffer.limit(0)
                    nextReadPosition = newPosition
                    readAheadSize = 0
                    sizeSinceSeek = 0
                }
            }
        }

        override fun close() {
            synchronized(pendingReadLock) {
                cancelPendingReadsLocked()
            }
        }

        private fun cancelPendingReadsLocked() {
            while (pendingReads.isNotEmpty()) {
                val future = pendingReads.removeFirst().future
                if (shouldCancelRead) {
                    future.cancel(true)
                    if (joinCancelledRead) {
                        try {
                            future.get()
                        } catch (e: Exception) {
                            // Ignored
                        }
                    }
                }
            }
        }
    }

    private data class PendingRead(
        val position: Long,
        val size: Int,
        val future: Future<ByteBuffer>
    )

    companion object {
        private const val BUFFER_SIZE = 1024 * 1024
        // The largest read from FUSE, i.e. from another app reading through FileProvider.
        private const val MIN_READ_SIZE = 128 * 1024
        private const val MIN_READ_AHEAD_SIZE = 2 * MIN_READ_SIZE
        private const val MAX_READ_AHEAD_SIZE = 3 * BUFFER_SIZE
        private const val MAX_PENDING_READS = 8
        private const val TIMEOUT_MILLIS = 60_000L
    }
}
