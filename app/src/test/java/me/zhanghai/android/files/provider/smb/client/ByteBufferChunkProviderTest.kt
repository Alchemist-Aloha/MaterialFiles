/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.smb.client

import com.hierynomus.protocol.commons.buffer.Buffer
import com.hierynomus.protocol.commons.buffer.Endian
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ByteBufferChunkProviderTest {
    @Test
    fun respectsNegotiatedWriteLimitsAcrossNonMultipleSizes() {
        val limits = listOf(1, 7, 4096, 65535, 65536, 65537, 100000, 131072)
        val payload = ByteArray(256 * 1024) { (it * 23).toByte() }
        for (limit in limits) {
            val provider = ByteBufferChunkProvider(ByteBuffer.wrap(payload), 0L)
            val collected = ByteArrayOutputStream(payload.size)
            while (provider.isAvailable) {
                val expected = minOf(limit, provider.bytesLeft())
                val credits = (expected + 65535) / 65536 + 1
                provider.prepareWrite(limit)
                val buffer = Buffer.PlainBuffer(Endian.LE)
                provider.writeChunks(buffer, credits)
                assertEquals("limit=$limit", expected, provider.lastWriteSize)
                collected.write(buffer.array(), buffer.rpos(), buffer.available())
            }
            assertFalse(provider.isAvailable)
            assertEquals(payload.size.toLong(), provider.offset)
            assertArrayEquals(payload, collected.toByteArray())
        }
    }
}
