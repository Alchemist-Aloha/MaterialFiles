/*
 * Copyright (c) 2024 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.channels.SeekableByteChannel
import kotlinx.coroutines.CoroutineDispatcher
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

    protected open val readDispatcher: CoroutineDispatcher
        get() = Dispatchers.IO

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
        GlobalScope.async(readDispatcher) {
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
                try {
                    onWrite(position, source)
                } finally {
                    position += remaining - source.remaining()
                    readBuffer.invalidate(position)
                }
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
            try {
                onTruncate(size)
                position = position.coerceAtMost(size)
            } finally {
                readBuffer.invalidate(position)
            }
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
        }
        // This can't be nested in closeLock, because setClosed() may be called with ioLock held.
        synchronized(ioLock) {
            readBuffer.closeSafe()
            onClose()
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
        private val recentChunks = RecentChunks()
        private var nextReadPosition = 0L

        // Bytes to request ahead: grows while access is sequential, and drops to 0 upon a seek so
        // that random access doesn't download megabytes of unused data.
        private var readAheadSize = MIN_READ_AHEAD_SIZE
        private var sizeSinceSeek = 0L

        private val pendingReads = ArrayDeque<PendingRead>()
        private val pendingReadLock = Any()

        @Throws(IOException::class)
        fun read(destination: ByteBuffer): Int {
            while (true) {
                val size = recentChunks.read(position, destination)
                if (size > 0) {
                    return size
                }
                if (!readNextChunk()) {
                    return -1
                }
            }
        }

        /** @return Whether there's more to read. */
        @Throws(IOException::class)
        private fun readNextChunk(): Boolean {
            val (chunkPosition, size, future) = synchronized(pendingReadLock) {
                prepareForPositionLocked()
                if (pendingReads.isEmpty()) {
                    readIntoBufferAsync()
                } else {
                    pendingReads.removeFirst()
                }
            }
            val buffer = try {
                future.get(readTimeoutMillis, TimeUnit.MILLISECONDS)
            } catch (e: CancellationException) {
                failPendingReads(chunkPosition)
                throw InterruptedIOException().apply { initCause(e) }
            } catch (e: InterruptedException) {
                failPendingReads(chunkPosition)
                throw InterruptedIOException().apply { initCause(e) }
            } catch (e: TimeoutException) {
                failPendingReads(chunkPosition)
                throw IOException(e)
            } catch (e: ExecutionException) {
                failPendingReads(chunkPosition)
                val exception = e.cause ?: e
                if (exception is IOException) {
                    throw exception
                } else {
                    throw IOException(exception)
                }
            }
            if (!buffer.hasRemaining()) {
                failPendingReads(chunkPosition)
                return false
            }
            recentChunks.add(chunkPosition, buffer)
            synchronized(pendingReadLock) {
                sizeSinceSeek += buffer.remaining()
                if (buffer.remaining() < size) {
                    // A short read makes the positions of queued reads stale.
                    cancelPendingReadsLocked()
                    nextReadPosition = chunkPosition + buffer.remaining()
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
            return true
        }

        /** Makes the next chunk either contain the current position or lead to it. */
        private fun prepareForPositionLocked() {
            val nextChunkPosition = pendingReads.firstOrNull()?.position ?: nextReadPosition
            val isContinuation = recentChunks.endsAt(position)
            val skippedSize = position - nextChunkPosition
            when {
                // What's skipped was already requested, and is often read afterwards.
                position <= nextReadPosition
                    && skippedSize in 0..RecentChunks.MAX_NEARBY_DISTANCE ->
                    if ((isContinuation || skippedSize > 0)
                        && (readAheadSize > 0 || sizeSinceSeek >= MIN_READ_SIZE)) {
                        readAheadSize = (readAheadSize * 2)
                            .coerceIn(MIN_READ_AHEAD_SIZE, MAX_READ_AHEAD_SIZE)
                    }
                else -> {
                    cancelPendingReadsLocked()
                    val distance = nextReadPosition - position
                    readAheadSize = if (isContinuation
                        && distance in 1..RecentChunks.MAX_NEARBY_DISTANCE) {
                        // Reads are alternating with the position ahead, so read up to there.
                        distance.toInt().coerceAtLeast(MIN_READ_AHEAD_SIZE)
                    } else {
                        0
                    }
                    nextReadPosition = position
                    sizeSinceSeek = 0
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

        /** Discards everything that was read before the file was changed. */
        fun invalidate(position: Long) {
            synchronized(pendingReadLock) {
                cancelPendingReadsLocked()
                recentChunks.clear()
                nextReadPosition = position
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
