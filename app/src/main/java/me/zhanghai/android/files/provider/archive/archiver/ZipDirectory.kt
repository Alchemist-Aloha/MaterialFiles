/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SeekableByteChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.nio.file.attribute.FileTime
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import me.zhanghai.android.files.file.readFullyAt
import me.zhanghai.android.files.provider.common.PosixFileMode
import me.zhanghai.android.files.provider.common.PosixFileType
import me.zhanghai.android.files.provider.common.PosixGroup
import me.zhanghai.android.files.provider.common.PosixUser

/**
 * Reads ZIP files by their central directory, which takes a few reads to list any number of entries
 * and to open any of them, whereas libarchive reads the local header of every entry up to it.
 *
 * Anything unusual is left for libarchive to handle.
 */
object ZipDirectory {
    /** Where an entry is, or null in [ReadArchive.Entry] if only libarchive can read it. */
    class Location(
        val offset: Long,
        val rawName: ByteArray,
        val isDeflated: Boolean,
        val compressedSize: Long,
        val size: Long,
        val crc32: Long
    )

    private const val LOCAL_HEADER_SIGNATURE = 0x04034B50
    private const val LOCAL_HEADER_SIZE = 30
    private const val CENTRAL_HEADER_SIGNATURE = 0x02014B50
    private const val CENTRAL_HEADER_SIZE = 46
    private const val END_SIGNATURE = 0x06054B50
    private const val END_SIZE = 22
    private const val ZIP64_LOCATOR_SIGNATURE = 0x07064B50
    private const val ZIP64_LOCATOR_SIZE = 20
    private const val ZIP64_END_SIGNATURE = 0x06064B50
    private const val ZIP64_END_SIZE = 56

    private const val DIRECTORY_SIZE_MAX = 64 * 1024 * 1024

    private const val UINT16_MAX = 0xFFFF
    private const val UINT32_MAX = 0xFFFFFFFFL

    private const val FLAG_ENCRYPTED = 1
    private const val FLAG_UTF_8 = 1 shl 11
    private const val FLAG_MASKED = 1 shl 13

    private const val METHOD_STORED = 0
    private const val METHOD_DEFLATED = 8

    private const val SYSTEM_DOS = 0
    private const val SYSTEM_UNIX = 3

    private const val EXTRA_ZIP64 = 0x0001
    private const val EXTRA_TIMESTAMP = 0x5455
    private const val EXTRA_UNIX_OWNER = 0x7875

    private const val MODE_TYPE_MASK = 0xF000
    private const val MODE_DIRECTORY = 0x4000
    private const val MODE_REGULAR_FILE = 0x8000

    /** @return null if this isn't a ZIP file, or needs libarchive. */
    @Throws(IOException::class)
    fun readEntries(channel: SeekableByteChannel, charset: Charset): List<ReadArchive.Entry>? {
        val signature = channel.readAt(0, Int.SIZE_BYTES) ?: return null
        if (signature.int != LOCAL_HEADER_SIGNATURE) {
            return null
        }
        val channelSize = channel.size()
        val tailSize = channelSize.coerceAtMost((END_SIZE + UINT16_MAX).toLong()).toInt()
        val tailPosition = channelSize - tailSize
        val tail = channel.readAt(tailPosition, tailSize) ?: return null
        val end = (tailSize - END_SIZE downTo 0).firstOrNull {
            tail.getInt(it) == END_SIGNATURE && it + END_SIZE + tail.getUInt16(it + 20) == tailSize
        } ?: return null
        var count = tail.getUInt16(end + 10).toLong()
        var size = tail.getUInt32(end + 12)
        var position = tail.getUInt32(end + 16)
        if (tail.getUInt16(end + 4) != 0 && tail.getUInt16(end + 4) != UINT16_MAX) {
            // Split into multiple files.
            return null
        }
        if (count == UINT16_MAX.toLong() || size == UINT32_MAX || position == UINT32_MAX) {
            val locator =
                channel.readAt(tailPosition + end - ZIP64_LOCATOR_SIZE, ZIP64_LOCATOR_SIZE)
            if (locator != null && locator.getInt(0) == ZIP64_LOCATOR_SIGNATURE) {
                val zip64End = channel.readAt(locator.getLong(8), ZIP64_END_SIZE)
                if (zip64End == null || zip64End.getInt(0) != ZIP64_END_SIGNATURE) {
                    return null
                }
                count = zip64End.getLong(32)
                size = zip64End.getLong(40)
                position = zip64End.getLong(48)
            }
        }
        if (size !in 0..DIRECTORY_SIZE_MAX) {
            return null
        }
        val directory = if (position >= tailPosition && position + size <= tailPosition + end) {
            val start = (position - tailPosition).toInt()
            tail.duplicate().apply { position(start).limit(start + size.toInt()) }.slice()
                .order(ByteOrder.LITTLE_ENDIAN)
        } else {
            channel.readAt(position, size.toInt()) ?: return null
        }
        val headers = mutableListOf<Header>()
        while (directory.hasRemaining()) {
            headers += readHeader(directory, charset) ?: return null
        }
        if (headers.size.toLong() != count) {
            return null
        }
        // This is also the order in which libarchive reads them.
        return headers.sortedBy { it.location.offset }.mapIndexed { index, it -> it.toEntry(index) }
    }

    private class Header(
        val name: String,
        val isEncrypted: Boolean,
        val isSupportedMethod: Boolean,
        val lastModifiedTime: FileTime?,
        val mode: Int,
        val uid: Int,
        val gid: Int,
        val location: Location
    ) {
        fun toEntry(index: Int): ReadArchive.Entry =
            ReadArchive.Entry(
                name, isEncrypted, lastModifiedTime, null, null, PosixFileType.fromMode(mode),
                location.size, PosixUser(uid, null), PosixGroup(gid, null),
                PosixFileMode.fromInt(mode), null, index,
                location.takeIf { !isEncrypted && isSupportedMethod }
            )
    }

    /** @return null if this isn't a valid header, or needs libarchive. */
    private fun readHeader(directory: ByteBuffer, charset: Charset): Header? {
        if (directory.remaining() < CENTRAL_HEADER_SIZE) {
            return null
        }
        val header = directory.slice().order(ByteOrder.LITTLE_ENDIAN)
        if (header.getInt(0) != CENTRAL_HEADER_SIGNATURE) {
            return null
        }
        val nameSize = header.getUInt16(28)
        val extraSize = header.getUInt16(30)
        val headerSize = CENTRAL_HEADER_SIZE + nameSize + extraSize + header.getUInt16(32)
        if (header.remaining() < headerSize) {
            return null
        }
        directory.position(directory.position() + headerSize)
        val flags = header.getUInt16(8)
        if (flags and FLAG_MASKED != 0) {
            return null
        }
        val system = header.getUInt16(4) shr 8
        val rawName = ByteArray(nameSize)
        header.position(CENTRAL_HEADER_SIZE)
        header.get(rawName)
        var name = rawName.decodeName(flags and FLAG_UTF_8 != 0, charset)
        if (system == SYSTEM_DOS && '/' !in name) {
            name = name.replace('\\', '/')
        }

        var compressedSize = header.getUInt32(20)
        var size = header.getUInt32(24)
        var offset = header.getUInt32(42)
        var lastModifiedTime = dosToFileTime(header.getUInt16(14), header.getUInt16(12))
        var uid = 0
        var gid = 0
        var hasZip64 = false
        val extraEnd = CENTRAL_HEADER_SIZE + nameSize + extraSize
        while (extraEnd - header.position() >= 4) {
            val id = header.short.toInt() and UINT16_MAX
            val dataSize = header.short.toInt() and UINT16_MAX
            if (dataSize > extraEnd - header.position()) {
                break
            }
            val data = header.slice().order(ByteOrder.LITTLE_ENDIAN)
            data.limit(dataSize)
            header.position(header.position() + dataSize)
            when (id) {
                EXTRA_ZIP64 -> {
                    fun next(value: Long): Long? =
                        when {
                            value != UINT32_MAX -> value
                            data.remaining() >= Long.SIZE_BYTES -> data.long
                            else -> null
                        }
                    size = next(size) ?: return null
                    compressedSize = next(compressedSize) ?: return null
                    offset = next(offset) ?: return null
                    hasZip64 = true
                }
                EXTRA_TIMESTAMP ->
                    if (dataSize >= 5 && data.get(0).toInt() and 1 != 0) {
                        lastModifiedTime =
                            FileTime.from(Instant.ofEpochSecond(data.getInt(1).toLong()))
                    }
                EXTRA_UNIX_OWNER ->
                    if (dataSize == 11 && data.get(1).toInt() == 4 && data.get(6).toInt() == 4) {
                        uid = data.getInt(2)
                        gid = data.getInt(7)
                    }
            }
        }
        if (!hasZip64 && (size == UINT32_MAX || compressedSize == UINT32_MAX
                || offset == UINT32_MAX)) {
            return null
        }
        if (size < 0 || compressedSize < 0 || offset < 0) {
            return null
        }

        val attributes = header.getInt(38)
        var mode = if (system == SYSTEM_UNIX) attributes ushr 16 else 0
        if (name.endsWith('/')) {
            mode = mode and MODE_TYPE_MASK.inv() or MODE_DIRECTORY
        } else if (mode and MODE_TYPE_MASK == 0) {
            val isDosDirectory = system == SYSTEM_DOS && attributes and 0x10 != 0
            mode = mode or if (isDosDirectory) MODE_DIRECTORY else MODE_REGULAR_FILE
        }
        val type = PosixFileType.fromMode(mode)
        if (type != PosixFileType.DIRECTORY && type != PosixFileType.REGULAR_FILE) {
            // The target of a symbolic link is in its content.
            return null
        }
        if (mode and 0x1FF == 0) {
            // 0775 and 0664, same as libarchive.
            mode = mode or if (type == PosixFileType.DIRECTORY) 0x1FD else 0x1B4
        }

        val method = header.getUInt16(10)
        val location = Location(
            offset, rawName, method == METHOD_DEFLATED, compressedSize, size, header.getUInt32(16)
        )
        return Header(
            name, flags and FLAG_ENCRYPTED != 0,
            method == METHOD_DEFLATED || (method == METHOD_STORED && size == compressedSize),
            lastModifiedTime, mode, uid, gid, location
        )
    }

    // Many archivers don't set the flag for UTF-8, and libarchive also tries it first.
    private fun ByteArray.decodeName(isUtf8: Boolean, charset: Charset): String =
        if (isUtf8) {
            toString(StandardCharsets.UTF_8)
        } else {
            try {
                StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(this)).toString()
            } catch (e: CharacterCodingException) {
                toString(charset)
            }
        }

    private fun dosToFileTime(date: Int, time: Int): FileTime? =
        try {
            FileTime.from(
                LocalDateTime.of(
                    1980 + (date shr 9), (date shr 5) and 0xF, date and 0x1F, time shr 11,
                    (time shr 5) and 0x3F, (time and 0x1F) * 2
                ).atZone(ZoneId.systemDefault()).toInstant()
            )
        } catch (e: DateTimeException) {
            null
        }

    /**
     * Closing the stream doesn't close the [channel].
     *
     * @return null if there is something else at the location.
     */
    @Throws(IOException::class)
    fun newInputStream(channel: SeekableByteChannel, location: Location): InputStream? {
        val rawName = location.rawName
        val header = channel.readAt(location.offset, LOCAL_HEADER_SIZE + rawName.size)
            ?: return null
        if (header.getInt(0) != LOCAL_HEADER_SIGNATURE || header.getUInt16(26) != rawName.size
            || !header.array().copyOfRange(LOCAL_HEADER_SIZE, header.limit())
                .contentEquals(rawName)) {
            return null
        }
        val position = location.offset + header.limit() + header.getUInt16(28)
        val data = ChannelInputStream(channel, position, location.compressedSize)
        val inputStream = if (location.isDeflated) RawInflaterInputStream(data) else data
        return VerifyingInputStream(inputStream, location.size, location.crc32)
    }

    private class ChannelInputStream(
        private val channel: SeekableByteChannel,
        private var position: Long,
        private var remaining: Long
    ) : InputStream() {
        @Throws(IOException::class)
        override fun read(): Int {
            val bytes = ByteArray(1)
            return if (read(bytes, 0, 1) == -1) -1 else bytes[0].toInt() and 0xFF
        }

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) {
                return 0
            }
            if (remaining == 0L) {
                return -1
            }
            channel.position(position)
            val size = channel.read(
                ByteBuffer.wrap(b, off, len.toLong().coerceAtMost(remaining).toInt())
            )
            if (size == -1) {
                throw EOFException("Truncated ZIP file")
            }
            position += size
            remaining -= size
            return size
        }
    }

    private class RawInflaterInputStream(
        inputStream: InputStream
    ) : InflaterInputStream(inputStream, Inflater(true), 64 * 1024) {
        private var isClosed = false

        override fun close() {
            if (!isClosed) {
                isClosed = true
                super.close()
                // This isn't done when the inflater is passed in.
                inf.end()
            }
        }
    }

    private class VerifyingInputStream(
        inputStream: InputStream,
        private val size: Long,
        private val expectedCrc32: Long
    ) : FilterInputStream(inputStream) {
        private val crc32 = CRC32()
        private var readSize = 0L

        @Throws(IOException::class)
        override fun read(): Int {
            val bytes = ByteArray(1)
            return if (read(bytes, 0, 1) == -1) -1 else bytes[0].toInt() and 0xFF
        }

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val size = super.read(b, off, len)
            if (size > 0) {
                crc32.update(b, off, size)
                readSize += size
            } else if (size == -1
                && (readSize != this.size || crc32.value != expectedCrc32)) {
                throw IOException("Corrupted ZIP entry")
            }
            return size
        }

        // Skipped data still needs to be verified.
        @Throws(IOException::class)
        override fun skip(n: Long): Long {
            val buffer = ByteArray(n.coerceIn(0, 8192).toInt())
            var skipped = 0L
            while (skipped < n) {
                val size = read(buffer, 0, (n - skipped).coerceAtMost(8192).toInt())
                if (size == -1) {
                    break
                }
                skipped += size
            }
            return skipped
        }

        override fun markSupported(): Boolean = false
    }

    /** @return null if out of bounds. */
    @Throws(IOException::class)
    private fun SeekableByteChannel.readAt(position: Long, size: Int): ByteBuffer? {
        if (position < 0) {
            return null
        }
        val buffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        readFullyAt(position, buffer)
        if (buffer.hasRemaining()) {
            return null
        }
        buffer.flip()
        return buffer
    }

    private fun ByteBuffer.getUInt16(index: Int): Int = getShort(index).toInt() and UINT16_MAX

    private fun ByteBuffer.getUInt32(index: Int): Long = getInt(index).toLong() and UINT32_MAX
}
