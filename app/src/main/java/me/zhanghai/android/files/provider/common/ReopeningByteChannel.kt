/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.channels.SeekableByteChannel
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.NonWritableChannelException
import me.zhanghai.android.files.util.closeSafe

/**
 * A read-only channel that calls [reopen] and retries once when an operation fails, so that a lost
 * connection doesn't end a long-lived stream. [reopen] should fail if the file has changed.
 */
internal class ReopeningByteChannel(
    private var channel: SeekableByteChannel,
    private val reopen: () -> SeekableByteChannel
) : SeekableByteChannel {
    private var position = 0L
    private var isOpen = true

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
    override fun size(): Long = withReopen { it.size() }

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
                reopen()
            } catch (e2: IOException) {
                e2.addSuppressed(e)
                throw e2
            }
            block(channel)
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
}
