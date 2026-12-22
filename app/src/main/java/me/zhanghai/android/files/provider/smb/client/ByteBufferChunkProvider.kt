/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.smb.client

import com.hierynomus.smbj.io.ByteChunkProvider
import java.nio.ByteBuffer

internal class ByteBufferChunkProvider(
    private val buffer: ByteBuffer,
    offset: Long
) : ByteChunkProvider() {
    private var writeRemaining = 0

    init {
        this.offset = offset
    }

    override fun isAvailable(): Boolean = buffer.hasRemaining()

    override fun bytesLeft(): Int = buffer.remaining()

    override fun prepareWrite(maxBytesToPrepare: Int) {
        // Respect the negotiated write size even when it is not a multiple of the 64 KiB credit size.
        writeRemaining = maxBytesToPrepare
    }

    override fun getChunk(chunk: ByteArray): Int {
        val length = minOf(chunk.size, buffer.remaining(), writeRemaining)
        buffer.get(chunk, 0, length)
        writeRemaining -= length
        return length
    }
}
