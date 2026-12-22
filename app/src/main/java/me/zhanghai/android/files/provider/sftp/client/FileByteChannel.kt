/*
 * Copyright (c) 2021 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import java8.nio.channels.SeekableByteChannel
import me.zhanghai.android.files.provider.common.ForceableChannel
import me.zhanghai.android.files.provider.common.RecentChunks
import me.zhanghai.android.files.util.closeSafe
import me.zhanghai.android.files.util.findCauseByClass
import net.schmizz.concurrent.Promise
import net.schmizz.sshj.sftp.PacketType
import net.schmizz.sshj.sftp.RemoteFile
import net.schmizz.sshj.sftp.RemoteFileAccessor
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.AsynchronousCloseException
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.ClosedChannelException
import java.nio.channels.NonReadableChannelException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Pipelined SeekableByteChannel over SSHJ RemoteFile.
 *
 * Keeps multiple SSH_FXP_READ / SSH_FXP_WRITE requests in flight to saturate high-BDP links,
 * adapts automatically to server max-read caps without polluting the connection-level cache on
 * small-file EOF tails, avoids extra FSTAT round trips on read-only channels, and supports
 * zero-copy intra-chunk seeks.
 */
class FileByteChannel(
    private val file: RemoteFile,
    private val isAppend: Boolean,
    private val isWritable: Boolean = true,
    initialChunkSize: Int = DEFAULT_READ_CHUNK_SIZE,
    chunkSizeKnown: Boolean = false,
    private val maxWriteChunkSize: Int = DEFAULT_WRITE_CHUNK_SIZE,
    private val writeChunkSizeKnown: Boolean = false,
    private val onServerMaxReadLength: ((Int) -> Unit)? = null
) : ForceableChannel, SeekableByteChannel {
    private val ioLock = Any()
    private val closeLock = Any()

    private var isOpen = true
    private var position = 0L
    private var cachedSize = -1L

    // Read pipeline state (guarded by ioLock).
    private val recentChunks = RecentChunks()
    private val pendingReads = ArrayDeque<PendingRead>()
    private var nextRequestOffset = 0L
    // Everything before this is requested regardless of the window.
    private var minRequestEndOffset = 0L
    private var inFlightReadBytes = 0
    private var readChunkSize = initialChunkSize.coerceIn(MIN_CHUNK_SIZE, MAX_READ_CHUNK_SIZE)
    private var isServerMaxReadConfirmed = chunkSizeKnown
    private val readWindow = SftpWindowController.create(
        initialWindow = if (chunkSizeKnown) SftpWindowController.INITIAL_READ_WINDOW else 1,
        chunkSize = readChunkSize,
        cap = null,
        maxBytes = MAX_IN_FLIGHT_READ_BYTES
    )
    private var eofOffset = Long.MAX_VALUE
    private var tentativeShortReadSize = 0
    private var chunkSizeBeforeShortRead = 0
    // Only request what's likely needed until access turns out to be sequential after a seek.
    private var isAfterSeek = false

    // Write pipeline state (guarded by ioLock).
    private val pendingWrites = ArrayDeque<PendingWrite>()
    private var pendingWriteBytes = 0
    private val effectiveWriteChunkSize =
        if (writeChunkSizeKnown) {
            maxWriteChunkSize.coerceIn(MIN_CHUNK_SIZE, MAX_WRITE_CHUNK_SIZE)
        } else {
            (maxWriteChunkSize - file.outgoingPacketOverhead)
                .coerceIn(MIN_CHUNK_SIZE, MAX_WRITE_CHUNK_SIZE)
        }
    private val writeWindow = SftpWindowController.create(
        initialWindow = SftpWindowController.adaptiveCeiling(
            effectiveWriteChunkSize, MAX_IN_FLIGHT_WRITE_BYTES
        ),
        chunkSize = effectiveWriteChunkSize,
        cap = null,
        maxBytes = MAX_IN_FLIGHT_WRITE_BYTES
    )

    @Throws(IOException::class)
    override fun read(destination: ByteBuffer): Int {
        ensureOpen()
        if (isAppend) {
            throw NonReadableChannelException()
        }
        if (!destination.hasRemaining()) {
            return 0
        }
        synchronized(ioLock) {
            ensureOpen()
            if (pendingWrites.isNotEmpty()) {
                flushPendingWritesLocked()
            }
            var totalRead = 0
            while (destination.hasRemaining()) {
                val size = recentChunks.read(position, destination)
                if (size > 0) {
                    totalRead += size
                    position += size
                    continue
                }
                val hasChunk = try {
                    prepareForPositionLocked()
                    if (totalRead > 0 && pendingReads.firstOrNull()?.promise?.isDelivered != true) {
                        fillReadPipelineLocked()
                        false
                    } else {
                        fetchNextChunkLocked()
                    }
                } catch (e: IOException) {
                    // Requests queued after the failed one no longer match our position.
                    resetReadStateLocked(position)
                    if (totalRead > 0 && isOpen()) {
                        // Don't lose what we've already read, the next read will retry.
                        break
                    }
                    throw e
                }
                if (!hasChunk) {
                    break
                }
            }
            return if (totalRead == 0) -1 else totalRead
        }
    }

    @Throws(IOException::class)
    override fun write(source: ByteBuffer): Int {
        ensureOpen()
        val remaining = source.remaining()
        if (remaining == 0) {
            return 0
        }
        synchronized(ioLock) {
            ensureOpen()
            recentChunks.clear()
            resetReadStateLocked(position)
            cachedSize = -1L
            val writeStartPosition = if (isAppend) {
                if (pendingWrites.isNotEmpty()) {
                    flushPendingWritesLocked()
                }
                fetchLengthLocked()
            } else {
                position
            }
            var currentOffset = writeStartPosition
            while (source.hasRemaining()) {
                drainDeliveredWritesLocked()
                while (
                    pendingWrites.size >= writeWindow.window ||
                    pendingWrites.size >= MAX_IN_FLIGHT_WRITE_REQUESTS ||
                    pendingWriteBytes >= MAX_IN_FLIGHT_WRITE_BYTES
                ) {
                    awaitOldestWriteLocked()
                }
                val chunkLen = minOf(source.remaining(), effectiveWriteChunkSize)
                val sentAtNs = writeWindow.nowNs()
                val promise = try {
                    if (source.hasArray()) {
                        val arrayOffset = source.arrayOffset() + source.position()
                        val sent = RemoteFileAccessor.asyncWrite(
                            file, currentOffset, source.array(), arrayOffset, chunkLen
                        )
                        source.position(source.position() + chunkLen)
                        sent
                    } else {
                        val temp = ByteArray(chunkLen)
                        source.get(temp, 0, chunkLen)
                        RemoteFileAccessor.asyncWrite(file, currentOffset, temp, 0, chunkLen)
                    }
                } catch (e: IOException) {
                    throw e.maybeToSpecificException()
                }
                pendingWrites.addLast(PendingWrite(chunkLen, sentAtNs, promise))
                pendingWriteBytes += chunkLen
                currentOffset += chunkLen
            }
            position = currentOffset
            nextRequestOffset = currentOffset
            return remaining
        }
    }

    @Throws(IOException::class)
    override fun position(): Long {
        ensureOpen()
        synchronized(ioLock) {
            ensureOpen()
            if (isAppend) {
                if (pendingWrites.isNotEmpty()) {
                    flushPendingWritesLocked()
                }
                position = fetchLengthLocked()
            }
            return position
        }
    }

    override fun position(newPosition: Long): SeekableByteChannel {
        ensureOpen()
        require(newPosition >= 0L) { "Negative position: $newPosition" }
        if (isAppend) {
            return this
        }
        synchronized(ioLock) {
            ensureOpen()
            position = newPosition
        }
        return this
    }

    @Throws(IOException::class)
    override fun size(): Long {
        ensureOpen()
        synchronized(ioLock) {
            ensureOpen()
            if (!isWritable && cachedSize >= 0L) {
                return cachedSize
            }
            if (pendingWrites.isNotEmpty()) {
                flushPendingWritesLocked()
            }
            val length = fetchLengthLocked()
            if (!isWritable) {
                cachedSize = length
            }
            return length
        }
    }

    @Throws(IOException::class)
    override fun truncate(size: Long): SeekableByteChannel {
        ensureOpen()
        require(size >= 0L) { "Negative size: $size" }
        synchronized(ioLock) {
            ensureOpen()
            if (pendingWrites.isNotEmpty()) {
                flushPendingWritesLocked()
            }
            val currentSize = fetchLengthLocked()
            if (size >= currentSize) {
                return this
            }
            try {
                file.setLength(size)
            } catch (e: IOException) {
                throw e.maybeToSpecificException()
            }
            cachedSize = -1L
            position = position.coerceAtMost(size)
            recentChunks.clear()
            resetReadStateLocked(position)
        }
        return this
    }

    @Throws(IOException::class)
    override fun force(metaData: Boolean) {
        ensureOpen()
        synchronized(ioLock) {
            ensureOpen()
            flushPendingWritesLocked()
        }
    }

    override fun isOpen(): Boolean = synchronized(closeLock) { isOpen }

    @Throws(IOException::class)
    override fun close() {
        synchronized(closeLock) {
            if (!isOpen) {
                return
            }
            isOpen = false
        }
        synchronized(ioLock) {
            var primaryException: IOException? = null
            try {
                flushPendingWritesLocked()
            } catch (e: IOException) {
                primaryException = e
            } finally {
                recentChunks.clear()
                pendingReads.clear()
                inFlightReadBytes = 0
                pendingWrites.clear()
                pendingWriteBytes = 0
                try {
                    onCloseFile()
                } catch (e: IOException) {
                    if (primaryException == null) {
                        primaryException = e
                    } else {
                        primaryException.addSuppressed(e)
                    }
                }
            }
            if (primaryException != null) {
                throw primaryException
            }
        }
    }

    private fun setClosed() {
        synchronized(closeLock) {
            isOpen = false
        }
    }

    @Throws(ClosedChannelException::class)
    private fun ensureOpen() {
        synchronized(closeLock) {
            if (!isOpen) {
                throw ClosedChannelException()
            }
        }
    }

    @Throws(IOException::class)
    private fun fillReadPipelineLocked() {
        while (
            nextRequestOffset < eofOffset &&
            (pendingReads.size < (if (isAfterSeek) 1 else readWindow.window)
                || nextRequestOffset < minRequestEndOffset) &&
            pendingReads.size < MAX_IN_FLIGHT_READ_REQUESTS &&
            inFlightReadBytes < MAX_IN_FLIGHT_READ_BYTES
        ) {
            val reqLen = if (isAfterSeek) {
                readChunkSize.coerceAtMost(SEEK_READ_SIZE)
            } else {
                readChunkSize
            }
            val offset = nextRequestOffset
            val sentAtNs = readWindow.nowNs()
            val promise = try {
                RemoteFileAccessor.asyncRead(file, offset, reqLen)
            } catch (e: IOException) {
                throw e.maybeToSpecificException()
            }
            pendingReads.addLast(PendingRead(offset, reqLen, sentAtNs, promise))
            nextRequestOffset += reqLen
            inFlightReadBytes += reqLen
        }
    }

    @Throws(IOException::class)
    private fun fetchNextChunkLocked(): Boolean {
        if (pendingReads.isEmpty()) {
            if (nextRequestOffset >= eofOffset) {
                return false
            }
            fillReadPipelineLocked()
            if (pendingReads.isEmpty()) {
                return false
            }
        }
        val pending = pendingReads.removeFirst()
        inFlightReadBytes -= pending.requestedLength
        val waited = !pending.promise.isDelivered
        val response = try {
            retrieve(pending.promise)
        } catch (e: IOException) {
            throw e.maybeToSpecificException()
        }
        when (response.type) {
            PacketType.STATUS -> {
                try {
                    response.ensureStatusIs(Response.StatusCode.EOF)
                } catch (e: IOException) {
                    throw e.maybeToSpecificException()
                }
                onEofLocked(pending.offset)
                return false
            }
            PacketType.DATA -> {
                val dataLength = try {
                    response.readUInt32AsInt()
                } catch (e: IOException) {
                    throw e.maybeToSpecificException()
                }
                if (dataLength < 0 || dataLength > response.available()) {
                    throw SFTPException(
                        "Invalid SFTP data length $dataLength (available ${response.available()})"
                    )
                }
                if (dataLength == 0) {
                    onEofLocked(pending.offset)
                    return false
                }
                // Any DATA response after a previous short read confirms the previous short read
                // was a server-enforced read limit rather than an EOF tail.
                if (tentativeShortReadSize > 0) {
                    val confirmedSize = tentativeShortReadSize
                    tentativeShortReadSize = 0
                    isServerMaxReadConfirmed = true
                    onServerMaxReadLength?.invoke(confirmedSize)
                }
                val length = minOf(dataLength, pending.requestedLength)
                readWindow.onReply(pending.sentAtNs, length, waited, readChunkSize)
                recentChunks.add(
                    pending.offset, ByteBuffer.wrap(response.array(), response.rpos(), length)
                )
                if (length < pending.requestedLength) {
                    // Discard requests queued past the gap and restart cleanly at offset + length.
                    pendingReads.clear()
                    inFlightReadBytes = 0
                    nextRequestOffset = pending.offset + length
                    if (!isServerMaxReadConfirmed && length >= MIN_CHUNK_SIZE) {
                        val oldChunkSize = readChunkSize
                        chunkSizeBeforeShortRead = oldChunkSize
                        readChunkSize = length
                        tentativeShortReadSize = length
                        readWindow.onChunkSizeChanged(oldChunkSize, length)
                    }
                    readWindow.resetForSeek()
                }
                if (!isAfterSeek) {
                    fillReadPipelineLocked()
                }
                return true
            }
            else -> throw SFTPException("Unexpected packet type ${response.type}")
        }
    }

    /** Makes the next chunk either contain the current position or lead to it. */
    private fun prepareForPositionLocked() {
        val nextChunkOffset = pendingReads.firstOrNull()?.offset ?: nextRequestOffset
        val isContinuation = recentChunks.endsAt(position)
        val skippedSize = position - nextChunkOffset
        when {
            // What's skipped was already requested, and is often read afterwards.
            position <= nextRequestOffset
                && skippedSize in 0..RecentChunks.MAX_NEARBY_DISTANCE ->
                if (isContinuation || skippedSize > 0) {
                    isAfterSeek = false
                }
            else -> {
                val previousRequestOffset = nextRequestOffset
                resetReadStateLocked(position)
                if (isContinuation && previousRequestOffset - position in
                    1..RecentChunks.MAX_NEARBY_DISTANCE) {
                    // Reads are alternating with the position ahead, so read up to there.
                    isAfterSeek = false
                    minRequestEndOffset = previousRequestOffset
                }
            }
        }
    }

    private fun onEofLocked(offset: Long) {
        eofOffset = minOf(eofOffset, offset)
        nextRequestOffset = offset
        pendingReads.clear()
        inFlightReadBytes = 0
        discardTentativeShortReadLocked()
    }

    private fun resetReadStateLocked(offset: Long) {
        minRequestEndOffset = 0L
        pendingReads.clear()
        inFlightReadBytes = 0
        nextRequestOffset = offset
        eofOffset = Long.MAX_VALUE
        isAfterSeek = true
        discardTentativeShortReadLocked()
        readWindow.resetForSeek()
    }

    // The short read was (or may have been) merely the end of the file and not a server limit.
    private fun discardTentativeShortReadLocked() {
        if (tentativeShortReadSize > 0) {
            readWindow.onChunkSizeChanged(readChunkSize, chunkSizeBeforeShortRead)
            readChunkSize = chunkSizeBeforeShortRead
            tentativeShortReadSize = 0
        }
    }

    @Throws(IOException::class)
    private fun drainDeliveredWritesLocked() {
        while (pendingWrites.firstOrNull()?.promise?.isDelivered == true) {
            awaitOldestWriteLocked()
        }
    }

    @Throws(IOException::class)
    private fun flushPendingWritesLocked() {
        var firstError: IOException? = null
        while (pendingWrites.isNotEmpty()) {
            try {
                awaitOldestWriteLocked()
            } catch (e: IOException) {
                if (firstError == null) {
                    firstError = e
                } else {
                    firstError.addSuppressed(e)
                }
            }
        }
        if (firstError != null) {
            throw firstError
        }
    }

    @Throws(IOException::class)
    private fun awaitOldestWriteLocked() {
        val pending = pendingWrites.removeFirst()
        pendingWriteBytes -= pending.length
        val waited = !pending.promise.isDelivered
        try {
            retrieve(pending.promise).ensureStatusPacketIsOK()
            writeWindow.onReply(pending.sentAtNs, pending.length, waited, effectiveWriteChunkSize)
        } catch (e: IOException) {
            throw e.maybeToSpecificException()
        }
    }

    @Throws(IOException::class)
    private fun retrieve(promise: Promise<Response, SFTPException>): Response =
        try {
            promise.retrieve(IO_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
        } catch (e: IOException) {
            if (e.findCauseByClass<TimeoutException>() != null) {
                // Drop the unresponsive connection, so that reopening the file gets a new one and
                // we don't wait again for everything else that is pending.
                (file as? SenderEngine.File)?.engine?.disconnect()
            }
            throw e
        }

    @Throws(IOException::class)
    private fun fetchLengthLocked(): Long =
        try {
            file.length()
        } catch (e: IOException) {
            throw e.maybeToSpecificException()
        }

    private fun IOException.maybeToSpecificException(): IOException =
        when {
            this is SFTPException && statusCode == Response.StatusCode.INVALID_HANDLE -> {
                setClosed()
                AsynchronousCloseException().apply { initCause(this@maybeToSpecificException) }
            }
            findCauseByClass<InterruptedException>() != null -> {
                closeSafe()
                ClosedByInterruptException().apply { initCause(this@maybeToSpecificException) }
            }
            else -> this
        }

    @Throws(IOException::class)
    private fun onCloseFile() {
        try {
            file.close()
        } catch (e: SFTPException) {
            // NO_SUCH_FILE is returned when canceling an in-progress copy to SFTP server.
            if (e.statusCode != Response.StatusCode.NO_SUCH_FILE) {
                throw e
            }
        }
    }

    private class PendingRead(
        val offset: Long,
        val requestedLength: Int,
        val sentAtNs: Long,
        val promise: Promise<Response, SFTPException>
    )

    private class PendingWrite(
        val length: Int,
        val sentAtNs: Long,
        val promise: Promise<Response, SFTPException>
    )

    companion object {
        internal const val MIN_CHUNK_SIZE = 4 * 1024
        internal const val DEFAULT_READ_CHUNK_SIZE = 64 * 1024
        internal const val MAX_READ_CHUNK_SIZE = 256 * 1024
        // The largest read from FUSE, i.e. from another app reading through FileProvider.
        private const val SEEK_READ_SIZE = 128 * 1024
        private const val MAX_IN_FLIGHT_READ_BYTES = 4 * 1024 * 1024
        private const val MAX_IN_FLIGHT_READ_REQUESTS = 64

        internal const val DEFAULT_WRITE_CHUNK_SIZE = 32 * 1024
        internal const val MAX_WRITE_CHUNK_SIZE = 128 * 1024
        private const val MAX_IN_FLIGHT_WRITE_BYTES = 2 * 1024 * 1024
        private const val MAX_IN_FLIGHT_WRITE_REQUESTS = 64

        private const val IO_TIMEOUT_MILLIS = 30_000L
    }
}
