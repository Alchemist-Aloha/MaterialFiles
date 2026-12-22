/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Future
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Reads the content of archive entries, continuing from the last one read when possible.
 *
 * An archive can only be read from start to end, so opening it again for every entry takes quadratic
 * time to extract all of them.
 */
class SequentialEntryReader(
    private val idleTimeoutMillis: Long = 3000,
    private val openArchive: (passwords: List<String>) -> OpenArchive
) {
    interface OpenArchive : Closeable {
        /** Moves to the next entry and returns its name, or null if there are no more entries. */
        @Throws(IOException::class)
        fun nextEntryName(): String?

        @Throws(IOException::class)
        fun newDataInputStream(): InputStream
    }

    private class Reader(
        val archive: OpenArchive,
        val passwords: List<String>,
        val generation: Int
    ) {
        var nextIndex = 0
        var closeFuture: Future<*>? = null
    }

    private val lock = Any()

    private var idleReader: Reader? = null

    private var generation = 0

    /**
     * @param index The position of the first entry with this name in the archive
     * @return null if there is no such entry
     */
    @Throws(IOException::class)
    fun newInputStream(index: Int, name: String, passwords: List<String>): InputStream? {
        val idleReader = synchronized(lock) { takeIdleReaderLocked() }
        if (idleReader != null) {
            if (idleReader.nextIndex <= index && idleReader.passwords == passwords) {
                newInputStream(idleReader, name)?.let { return it }
            } else {
                idleReader.archive.close()
            }
        }
        val generation = synchronized(lock) { generation }
        return newInputStream(Reader(openArchive(passwords), passwords, generation), name)
    }

    @Throws(IOException::class)
    private fun newInputStream(reader: Reader, name: String): InputStream? {
        val archive = reader.archive
        var successful = false
        try {
            while (true) {
                val entryName = archive.nextEntryName() ?: return null
                ++reader.nextIndex
                if (entryName == name) {
                    return EntryInputStream(reader, archive.newDataInputStream())
                        .also { successful = true }
                }
            }
        } finally {
            if (!successful) {
                archive.close()
            }
        }
    }

    /** Stops using what is open now, because the archive may have changed or is no longer needed. */
    fun reset() {
        val reader = synchronized(lock) {
            ++generation
            takeIdleReaderLocked()
        }
        reader?.archive?.close()
    }

    private fun takeIdleReaderLocked(): Reader? =
        idleReader?.also {
            it.closeFuture?.cancel(false)
            idleReader = null
        }

    private fun release(reader: Reader) {
        val unusedReader = synchronized(lock) {
            if (reader.generation != generation) {
                reader
            } else {
                takeIdleReaderLocked().also {
                    idleReader = reader
                    // An open file may prevent others from changing it or unmounting its storage.
                    reader.closeFuture = closeExecutor.schedule(
                        { closeIfIdle(reader) }, idleTimeoutMillis, TimeUnit.MILLISECONDS
                    )
                }
            }
        }
        unusedReader?.archive?.close()
    }

    private fun closeIfIdle(reader: Reader) {
        synchronized(lock) {
            if (idleReader !== reader) {
                return
            }
            idleReader = null
        }
        try {
            reader.archive.close()
        } catch (e: IOException) {
            e.printStackTrace()
        }
    }

    private inner class EntryInputStream(
        private val reader: Reader,
        private val inputStream: InputStream
    ) : InputStream() {
        /** Whether a read is unfinished or failed, so that the archive cannot be read further. */
        private var isBroken = false

        private var isClosed = false

        @Throws(IOException::class)
        override fun read(): Int = read { inputStream.read() }

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            read { inputStream.read(b, off, len) }

        private inline fun read(block: () -> Int): Int {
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
            if (isBroken) {
                reader.archive.close()
            } else {
                release(reader)
            }
        }
    }

    companion object {
        private val closeExecutor = ScheduledThreadPoolExecutor(1) { runnable ->
            Thread(runnable, "SequentialEntryReader").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
    }
}
