/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import me.zhanghai.android.files.provider.common.PosixFileType
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ZipDirectoryTest {
    private val file = Files.createTempFile("ZipDirectoryTest", ".zip")

    private val channels = mutableListOf<SeekableByteChannel>()

    private val gbk = Charset.forName("GBK")

    @After
    fun tearDown() {
        Files.delete(file)
    }

    private fun writeZip(charset: Charset = Charsets.UTF_8, block: ZipOutputStream.() -> Unit) {
        ZipOutputStream(Files.newOutputStream(file), charset).use { it.block() }
    }

    private fun ZipOutputStream.add(name: String, content: ByteArray, stored: Boolean = false) {
        putNextEntry(ZipEntry(name).apply {
            time = MODIFIED_TIME
            if (stored) {
                method = ZipEntry.STORED
                size = content.size.toLong()
                crc = CRC32().apply { update(content) }.value
            }
        })
        write(content)
        closeEntry()
    }

    private fun openChannel(): SeekableByteChannel = FileChannel.open(file).also { channels += it }

    private fun readEntries(): List<ReadArchive.Entry>? =
        openChannel().use { ZipDirectory.readEntries(it, gbk) }

    private fun newReader() = ZipEntryReader(60_000) { openChannel() }

    private fun ZipEntryReader.read(entry: ReadArchive.Entry): ByteArray =
        newInputStream(entry.zipLocation!!)!!.use { it.readBytes() }

    @Test
    fun readsEntriesInAnyOrderWithOneChannel() {
        val contents = List(50) { index -> ByteArray(index * 1000) { (it * index).toByte() } }
        writeZip {
            putNextEntry(ZipEntry("directory/"))
            contents.forEachIndexed { index, it -> add("directory/$index", it, index % 2 == 0) }
        }
        val entries = readEntries()!!
        assertEquals(listOf("directory/") + List(50) { "directory/$it" }, entries.map { it.name })
        assertEquals(entries.indices.toList(), entries.map { it.index })
        assertEquals(PosixFileType.DIRECTORY, entries[0].type)
        assertEquals(PosixFileType.REGULAR_FILE, entries[1].type)
        assertEquals(FileTime.fromMillis(MODIFIED_TIME), entries[1].lastModifiedTime)
        channels.clear()
        val reader = newReader()
        for (index in contents.indices.reversed()) {
            assertEquals(contents[index].size.toLong(), entries[index + 1].size)
            assertArrayEquals(contents[index], reader.read(entries[index + 1]))
        }
        assertEquals(1, channels.size)
        reader.reset()
        assertFalse(channels.single().isOpen)
    }

    @Test
    fun readsConcurrentEntriesWithSeparateChannels() {
        writeZip { repeat(2) { add("$it", ByteArray(100_000) { index -> (index * it).toByte() }) } }
        val entries = readEntries()!!
        channels.clear()
        val reader = newReader()
        val streams = entries.map { reader.newInputStream(it.zipLocation!!)!! }
        assertEquals(2, channels.size)
        streams.reversed().forEach { assertEquals(100_000, it.readBytes().size) }
        streams.forEach { it.close() }
        reader.reset()
        assertTrue(channels.none { it.isOpen })
    }

    @Test
    fun opensAnotherChannelIfTheIdleOneIsLost() {
        writeZip { add("a", ByteArray(10)) }
        val entry = readEntries()!!.single()
        channels.clear()
        val reader = newReader()
        reader.read(entry)
        channels.single().close()
        assertArrayEquals(ByteArray(10), reader.read(entry))
        assertEquals(2, channels.size)
    }

    @Test
    fun decodesNames() {
        // Java sets the flag for UTF-8 only.
        writeZip(gbk) { add("漫画.png", ByteArray(1)) }
        assertEquals("漫画.png", readEntries()!!.single().name)
        writeZip { add("漫画.png", ByteArray(1)) }
        assertEquals("漫画.png", readEntries()!!.single().name)
    }

    @Test
    fun readsZip64Directory() {
        writeZip { repeat(70_000) { putNextEntry(ZipEntry("$it")) } }
        assertEquals(70_000, readEntries()!!.size)
    }

    @Test
    fun readsDirectoryWithComment() {
        writeZip {
            setComment("comment".repeat(9000))
            add("a", ByteArray(1))
        }
        assertEquals("a", readEntries()!!.single().name)
    }

    @Test
    fun failsForCorruptedContent() {
        writeZip { add("a", ByteArray(1000) { it.toByte() }, true) }
        val entry = readEntries()!!.single()
        val bytes = Files.readAllBytes(file)
        bytes[500] = (bytes[500] + 1).toByte()
        Files.write(file, bytes)
        assertThrows(IOException::class.java) { newReader().read(entry) }
        Files.write(file, bytes.copyOf(500))
        assertThrows(IOException::class.java) { newReader().read(entry) }
    }

    @Test
    fun leavesOthersToLibarchive() {
        writeZip { add("a", ByteArray(1000)) }
        val entry = readEntries()!!.single()
        val bytes = Files.readAllBytes(file)
        // Truncated.
        Files.write(file, bytes.copyOf(bytes.size - 1))
        assertNull(readEntries())
        // Prepended with something.
        Files.write(file, ByteArray(10) + bytes)
        assertNull(readEntries())
        assertNull(newReader().newInputStream(entry.zipLocation!!))
        // Encrypted.
        val encryptedBytes = bytes.clone()
        val directory = encryptedBytes.indexOf(byteArrayOf(0x50, 0x4B, 0x01, 0x02))
        encryptedBytes[directory + 8] = (encryptedBytes[directory + 8].toInt() or 1).toByte()
        Files.write(file, encryptedBytes)
        val encryptedEntry = readEntries()!!.single()
        assertTrue(encryptedEntry.isEncrypted)
        assertNull(encryptedEntry.zipLocation)
        // Symbolic link.
        val linkBytes = bytes.clone()
        linkBytes[directory + 5] = 3
        linkBytes[directory + 41] = 0xA1.toByte()
        Files.write(file, linkBytes)
        assertNull(readEntries())
        Files.write(file, bytes)
        assertNotNull(readEntries())
    }

    private fun ByteArray.indexOf(bytes: ByteArray): Int =
        indices.first { copyOfRange(it, it + bytes.size).contentEquals(bytes) }

    companion object {
        private const val MODIFIED_TIME = 1_600_000_000_000
    }
}
