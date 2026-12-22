/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java.nio.ByteBuffer

/**
 * The most recently received parts of a remote file.
 *
 * Players read the audio and the video of a movie separately, so they keep alternating between two
 * nearby positions. Keeping what was received in between avoids requesting it again.
 *
 * This isn't thread-safe.
 */
internal class RecentChunks {
    private val chunks = ArrayDeque<Chunk>()
    private var size = 0

    /** The buffer is kept until it is evicted, so it must not be changed afterwards. */
    fun add(position: Long, buffer: ByteBuffer) {
        val chunk = Chunk(position, buffer.slice())
        chunks.addLast(chunk)
        size += chunk.size
        while (size > MAX_SIZE && chunks.size > 1) {
            size -= chunks.removeFirst().size
        }
    }

    /** @return The size read, or 0 if there's no data at [position]. */
    fun read(position: Long, destination: ByteBuffer): Int {
        val chunk = chunks.lastOrNull {
            position >= it.position && position < it.position + it.size
        } ?: return 0
        val source = chunk.buffer.duplicate()
        source.position((position - chunk.position).toInt())
        source.limit(source.position() + minOf(source.remaining(), destination.remaining()))
        return source.remaining().also { destination.put(source) }
    }

    /** Whether reading at [position] continues an earlier read. */
    fun endsAt(position: Long): Boolean = chunks.any { it.position + it.size == position }

    fun clear() {
        chunks.clear()
        size = 0
    }

    private class Chunk(val position: Long, val buffer: ByteBuffer) {
        val size = buffer.remaining()
    }

    companion object {
        private const val MAX_SIZE = 4 * 1024 * 1024

        /**
         * How far apart alternating reads may be for everything in between to be read ahead. This
         * has to be less than [MAX_SIZE] so that it is still there for the trailing one.
         */
        const val MAX_NEARBY_DISTANCE = 2L * 1024 * 1024
    }
}
