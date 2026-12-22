/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.channels.SeekableByteChannel
import java8.nio.file.AccessDeniedException
import java8.nio.file.NoSuchFileException
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.NonWritableChannelException
import me.zhanghai.android.files.util.closeSafe

/**
 * A read-only channel that calls [reopen] and retries once when an operation fails, so that a lost
 * connection doesn't end a long-lived stream. Reopening is attempted for [reopenTimeoutMillis],
 * because the network may need a while to come back, e.g. when switching between access points.
 *
 * [reopen] should throw [FileChangedException] if the file has changed.
 */
internal class ReopeningByteChannel(
    private var channel: SeekableByteChannel,
    private val reopenTimeoutMillis: Long = REOPEN_TIMEOUT_MILLIS,
    private val reopen: () -> SeekableByteChannel
) : SeekableByteChannel {
    private var position = 0L
    private var isOpen = true
    // The size can't change because reopening would fail, and players ask for it repeatedly.
    private var size = -1L

    @Synchronized
    @Throws(IOException::class)
    override fun read(destination: ByteBuffer): Int {
        val destinationPosition = destination.position()
        val size = withReopen {
            destination.position(destinationPosition)
            it.position(position)
            it.read(destination)
        }
        if (size > 0) {
            position += size
        }
        return size
    }

    @Synchronized
    @Throws(IOException::class)
    override fun size(): Long {
        ensureOpen()
        if (size == -1L) {
            size = withReopen { it.size() }
        }
        return size
    }

    @Throws(IOException::class)
    private fun <T> withReopen(block: (SeekableByteChannel) -> T): T {
        ensureOpen()
        return try {
            block(channel)
        } catch (e: IOException) {
            if (Thread.currentThread().isInterrupted) {
                throw e
            }
            e.printStackTrace()
            channel.closeSafe()
            // If this fails, the channel stays closed and the next operation will try again.
            channel = try {
                reopenWithRetry()
            } catch (e2: IOException) {
                e2.addSuppressed(e)
                throw e2
            }
            block(channel)
        }
    }

    @Throws(IOException::class)
    private fun reopenWithRetry(): SeekableByteChannel {
        val startNanos = System.nanoTime()
        var delayMillis = MIN_REOPEN_DELAY_MILLIS
        while (true) {
            try {
                return reopen()
            } catch (e: IOException) {
                val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000
                if (e is FileChangedException || e is NoSuchFileException
                    || e is AccessDeniedException || Thread.currentThread().isInterrupted
                    || elapsedMillis + delayMillis > reopenTimeoutMillis) {
                    throw e
                }
                e.printStackTrace()
            }
            try {
                Thread.sleep(delayMillis)
            } catch (e: InterruptedException) {
                throw InterruptedIOException().apply { initCause(e) }
            }
            delayMillis *= 2
        }
    }

    @Synchronized
    @Throws(IOException::class)
    override fun position(): Long {
        ensureOpen()
        return position
    }

    @Synchronized
    @Throws(IOException::class)
    override fun position(newPosition: Long): SeekableByteChannel {
        ensureOpen()
        require(newPosition >= 0) { "Negative position: $newPosition" }
        position = newPosition
        return this
    }

    override fun write(source: ByteBuffer): Int = throw NonWritableChannelException()

    override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()

    @Synchronized
    override fun isOpen(): Boolean = isOpen

    @Synchronized
    @Throws(IOException::class)
    override fun close() {
        if (!isOpen) {
            return
        }
        isOpen = false
        channel.close()
    }

    private fun ensureOpen() {
        if (!isOpen) {
            throw ClosedChannelException()
        }
    }

    class FileChangedException(message: String) : IOException(message)

    companion object {
        private const val REOPEN_TIMEOUT_MILLIS = 20_000L
        private const val MIN_REOPEN_DELAY_MILLIS = 500L
    }
}
