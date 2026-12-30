/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.SeekableByteChannel
import java.util.concurrent.Future
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import me.zhanghai.android.files.util.closeSafe

/**
 * Reads the content of ZIP entries in any order and concurrently, while keeping a few channels open
 * for a short time because opening one can be slow for remote files.
 */
class ZipEntryReader(
    private val idleTimeoutMillis: Long = 3000,
    private val openChannel: () -> SeekableByteChannel
) {
    private class IdleChannel(val channel: SeekableByteChannel) {
        lateinit var closeFuture: Future<*>
    }

    private val lock = Any()

    private val idleChannels = ArrayDeque<IdleChannel>()

    private var generation = 0

    /** @return null if there is something else at the location. */
    @Throws(IOException::class)
    fun newInputStream(location: ZipDirectory.Location): InputStream? {
        val (idleChannel, generation) = synchronized(lock) {
            idleChannels.removeLastOrNull()?.also { it.closeFuture.cancel(false) } to generation
        }
        if (idleChannel != null) {
            try {
                return newInputStream(idleChannel.channel, generation, location)
            } catch (e: InterruptedIOException) {
                throw e
            } catch (e: ClosedByInterruptException) {
                throw e
            } catch (e: IOException) {
                // The connection may have been lost while it was idle.
                e.printStackTrace()
            }
        }
        return newInputStream(openChannel(), generation, location)
    }

    @Throws(IOException::class)
    private fun newInputStream(
        channel: SeekableByteChannel,
        generation: Int,
        location: ZipDirectory.Location
    ): InputStream? {
        var inputStream: InputStream? = null
        try {
            inputStream = ZipDirectory.newInputStream(channel, location)
        } finally {
            if (inputStream == null) {
                channel.closeSafe()
            }
        }
        return inputStream?.let { EntryInputStream(it, channel, generation) }
    }

    /** Stops using what is open now, because the archive may have changed or is no longer needed. */
    fun reset() {
        val channels = synchronized(lock) {
            ++generation
            idleChannels.toList().also { idleChannels.clear() }
        }
        channels.forEach {
            it.closeFuture.cancel(false)
            it.channel.closeSafe()
        }
    }

    private fun release(channel: SeekableByteChannel, generation: Int) {
        synchronized(lock) {
            if (generation == this.generation && idleChannels.size < IDLE_CHANNEL_COUNT_MAX) {
                val idleChannel = IdleChannel(channel)
                idleChannels += idleChannel
                idleChannel.closeFuture = closeExecutor.schedule(
                    { closeIfIdle(idleChannel) }, idleTimeoutMillis, TimeUnit.MILLISECONDS
                )
                return
            }
        }
        channel.closeSafe()
    }

    private fun closeIfIdle(idleChannel: IdleChannel) {
        if (synchronized(lock) { idleChannels.remove(idleChannel) }) {
            idleChannel.channel.closeSafe()
        }
    }

    private inner class EntryInputStream(
        inputStream: InputStream,
        private val channel: SeekableByteChannel,
        private val generation: Int
    ) : FilterInputStream(inputStream) {
        /** Whether a read is unfinished or failed, so that the channel may be unusable. */
        private var isBroken = false

        private var isClosed = false

        @Throws(IOException::class)
        override fun read(): Int = read { super.read() }

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int = read { super.read(b, off, len) }

        @Throws(IOException::class)
        override fun skip(n: Long): Long = read { super.skip(n) }

        private inline fun <T> read(block: () -> T): T {
            if (isClosed) {
                throw IOException("Stream closed")
            }
            isBroken = true
            return block().also { isBroken = false }
        }

        @Throws(IOException::class)
        override fun close() {
            if (isClosed) {
                return
            }
            isClosed = true
            super.close()
            if (isBroken) {
                channel.closeSafe()
            } else {
                release(channel, generation)
            }
        }
    }

    companion object {
        private const val IDLE_CHANNEL_COUNT_MAX = 4

        private val closeExecutor = ScheduledThreadPoolExecutor(1) { runnable ->
            Thread(runnable, "ZipEntryReader").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
    }
}
