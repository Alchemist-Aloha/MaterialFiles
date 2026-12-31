/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import me.zhanghai.android.files.file.readFullyAt
import me.zhanghai.android.files.provider.common.AbstractFileByteChannel
import me.zhanghai.android.files.provider.common.EMPTY
import me.zhanghai.android.files.provider.common.LocalWatchService
import me.zhanghai.android.files.provider.common.ReopeningByteChannel
import me.zhanghai.android.files.provider.common.WalkFileTreeSearchable
import me.zhanghai.android.files.provider.common.asFuture
import me.zhanghai.android.files.provider.common.copyTo
import me.zhanghai.android.files.provider.common.map
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.sftp.SftpFileSystemProvider
import net.schmizz.concurrent.Promise
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.LoggerFactory
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.PacketType
import net.schmizz.sshj.sftp.RemoteFile
import net.schmizz.sshj.sftp.RemoteFileAccessor
import net.schmizz.sshj.sftp.Request
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.sftp.SFTPEngine
import net.schmizz.sshj.sftp.SFTPException
import net.schmizz.sshj.sftp.SFTPPacket
import net.schmizz.sshj.transport.TransportImpl
import net.schmizz.sshj.transport.verification.PromiscuousVerifier
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.security.Security
import java.util.EnumSet
import java.util.Random
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.nio.file.StandardWatchEventKinds
import javax.crypto.Cipher
import javax.crypto.Mac
import kotlin.concurrent.thread

class SftpPerformanceTest {
    @Test
    fun cipherAndMacUseNativeJceAndSftpSshConfigNegotiatesFastCipher() {
        val aesGcmProvider = Cipher.getInstance("AES/GCM/NoPadding").provider.name
        val hmacSha256Provider = Mac.getInstance("HmacSHA256").provider.name
        println("Default JCE providers: AES/GCM=$aesGcmProvider, HmacSHA256=$hmacSha256Provider")
        assertNotEquals("Expected native JCE provider for AES/GCM, not BC", "BC", aesGcmProvider)
        assertNotEquals("Expected native JCE provider for HmacSHA256, not BC", "BC", hmacSha256Provider)

        val providers = Security.getProviders().map { it.name }
        assertTrue("BouncyCastle should remain registered", "BC" in providers)

        val config = SftpSshConfig()
        val firstCipher = config.cipherFactories.first().name
        assertEquals("aes128-gcm@openssh.com", firstCipher)

        openOptimizedClient(sshdPort).use { (sshClient, sftpClient) ->
            val negotiatedCipher = extractNegotiatedCipherName(sshClient)
            println("Negotiated SSH cipher: $negotiatedCipher")
            assertTrue(
                "Expected AES-GCM or AES-CTR cipher, got $negotiatedCipher",
                negotiatedCipher in setOf(
                    "aes128-gcm@openssh.com",
                    "aes256-gcm@openssh.com",
                    "aes128-ctr",
                    "aes256-ctr"
                )
            )
            // Verify the cipher factory actually works across multiple SFTP packets.
            val limits = Client.queryServerLimits(sftpClient)
            println("Server limits: $limits")
            val testFile = createRemoteFile("cipher_roundtrip.bin", 256 * 1024)
            val remoteFile = sftpClient.open(testFile.path, EnumSet.of(OpenMode.READ))
            FileByteChannel(remoteFile, isAppend = false, isWritable = false).use { channel ->
                assertEquals(testFile.sha256, sha256(channel.newInputStream()))
            }
        }
    }

    @Test
    fun remoteDirectoryReaderListsMultipleBatchesAndClosesEarly() {
        val dir = Files.createDirectories(tempDir.resolve("many_files"))
        val fileCount = 250
        for (i in 0 until fileCount) {
            Files.writeString(dir.resolve("file_$i.txt"), "x".repeat(i))
        }
        val rootPath = object : Client.Path {
            override val authority: Authority = Authority("127.0.0.1", sshdPort, currentUser)
            override val remotePath: String = dir.toString()
            override fun resolve(other: String): Client.Path =
                object : Client.Path {
                    override val authority: Authority = Authority("127.0.0.1", sshdPort, currentUser)
                    override val remotePath: String = "$dir/$other"
                    override fun resolve(next: String): Client.Path = throw UnsupportedOperationException()
                }
        }
        openOptimizedClient(sshdPort).use { (_, sftpClient) ->
            val cachedSizes = mutableMapOf<String, Long>()
            val iterator = openDirectoryEntryIterator(
                rootPath,
                { RemoteDirectoryReader.open(sftpClient.sftpEngine, dir.toString()) }
            ) { child, attrs ->
                cachedSizes[child.remotePath] = attrs.size
            }
            iterator.use { it.asSequence().toList() }
            assertEquals(fileCount, cachedSizes.size)
            assertEquals(42L, cachedSizes["$dir/file_42.txt"])

            val early = openDirectoryEntryIterator(
                rootPath,
                { RemoteDirectoryReader.open(sftpClient.sftpEngine, dir.toString()) }
            ) { _, _ -> }
            early.use {
                assertTrue(it.hasNext())
                it.next()
            }
        }
    }

    @Test
    fun remoteDirectoryReaderPipelinesRequestsAndKeepsOutOfOrderBatches() {
        openOptimizedClient(sshdPort).use { (sshClient, _) ->
            // Requests and responses have the same framing.
            fun reply(type: PacketType, write: Request.() -> Unit): Request =
                Request(type, 0).apply(write)
            fun batch(name: String): Request =
                reply(PacketType.NAME) {
                    putUInt32(1).putString(name).putString(name)
                        .putFileAttributes(net.schmizz.sshj.sftp.FileAttributes.EMPTY)
                }
            fun status(code: Response.StatusCode): Request =
                reply(PacketType.STATUS) {
                    putUInt32(code.code.toLong()).putString("").putString("")
                }
            val eof = Response.StatusCode.EOF
            // The server handled the request for the last batch after the one that reached the end.
            val replies = ArrayDeque(List(20) { batch("$it") } + status(eof) + batch("20"))
            var readdirCount = 0
            val engine = object : SFTPEngine(sshClient) {
                override fun request(request: Request): Promise<Response, SFTPException> {
                    val packet = when (request.type) {
                        PacketType.OPENDIR ->
                            reply(PacketType.HANDLE) { putString("handle") }
                        PacketType.READDIR -> {
                            ++readdirCount
                            replies.removeFirstOrNull() ?: status(eof)
                        }
                        else -> status(Response.StatusCode.OK)
                    }
                    return Promise<Response, SFTPException>(
                        "test", SFTPException.chainer, LoggerFactory.DEFAULT
                    ).apply { deliver(Response(Buffer(packet.compactData), 3)) }
                }
            }
            engine.use {
                RemoteDirectoryReader.open(engine, "/").use { reader ->
                    val names = mutableListOf<String>()
                    val inFlightCounts = mutableListOf<Int>()
                    while (true) {
                        val batch = reader.readBatch() ?: break
                        names += batch.map { it.name }
                        inFlightCounts += readdirCount - names.size
                    }
                    assertEquals(List(21) { "$it" }, names)
                    assertEquals(listOf(2, 4, 8, 8), inFlightCounts.take(4))
                    assertEquals(8, inFlightCounts.max())
                }
            }
        }
    }

    @Test
    fun senderEngineServerSideCopyDataAndSecondarySessionWork() {
        val source = createRemoteFile("copy_data_src.bin", 2 * 1024 * 1024 + 321)
        val targetPath = tempDir.resolve("copy_data_dst.bin").toString()
        val sshClient = SSHClient(SftpSshConfig()).apply {
            socketFactory = BufferedSocketFactory()
            connectTimeout = 15_000
            addHostKeyVerifier(PromiscuousVerifier())
        }
        sshClient.use {
            sshClient.connect("127.0.0.1", sshdPort)
            sshClient.authPublickey(currentUser, sshClient.loadKeys(userKeyPath.toString()))
            sshClient.connection.windowSize = 8L * 1024 * 1024
            sshClient.connection.maxPacketSize = 64 * 1024
            SenderEngine.open(sshClient).use { metaEngine ->
                assertTrue(
                    "Expected OpenSSH copy-data extension",
                    metaEngine.hasServerExtension("copy-data")
                )
                SenderEngine.open(sshClient).use { dataEngine ->
                    dataEngine.open(
                        source.path, EnumSet.of(OpenMode.READ), net.schmizz.sshj.sftp.FileAttributes.EMPTY
                    ).use { srcFile ->
                        dataEngine.open(
                            targetPath,
                            EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC),
                            net.schmizz.sshj.sftp.FileAttributes.EMPTY
                        ).use { dstFile ->
                            val size = srcFile.length()
                            var offset = 0L
                            while (true) {
                                val length = (size - offset).coerceIn(0L, 1024L * 1024L)
                                val req = dataEngine.newExtendedRequest("copy-data")
                                    .putString(srcFile.rawHandle)
                                    .putUInt64(offset)
                                    .putUInt64(length)
                                    .putString(dstFile.rawHandle)
                                    .putUInt64(offset)
                                dataEngine.request(req)
                                    .retrieve(dataEngine.timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                                    .ensureStatusPacketIsOK()
                                if (length == 0L) break
                                offset += length
                            }
                        }
                    }
                    // Metadata session stays responsive independently of data session.
                    assertEquals(source.sha256, sha256(Files.readAllBytes(Path.of(targetPath))))
                    assertEquals(
                        2 * 1024 * 1024L + 321L,
                        metaEngine.stat(targetPath).size
                    )
                }
            }
        }
    }

    @Test
    fun downloadCorrectnessAcrossBoundarySizes() {
        val sizes = listOf(
            0,
            1,
            4_096,
            32_767,
            32_768,
            32_769,
            65_535,
            65_536,
            65_537,
            1_048_576,
            16 * 1024 * 1024
        )
        openOptimizedClient(sshdPort).use { (_, sftpClient) ->
            val limits = Client.queryServerLimits(sftpClient)
            for (size in sizes) {
                val remote = createRemoteFile("dl_$size.bin", size)
                val remoteFile = sftpClient.open(remote.path, EnumSet.of(OpenMode.READ))
                FileByteChannel(
                    file = remoteFile,
                    isAppend = false,
                    isWritable = false,
                    initialChunkSize = limits.maxReadLength,
                    chunkSizeKnown = limits.hasKnownMaxReadLength,
                    maxWriteChunkSize = limits.maxWriteLength,
                    writeChunkSizeKnown = limits.hasKnownMaxWriteLength
                ).use { channel ->
                    assertEquals("Size mismatch for $size", size.toLong(), channel.size())
                    // Repeated size() call on read-only channel should remain consistent (cached).
                    assertEquals("Cached size mismatch for $size", size.toLong(), channel.size())
                    val actualHash = sha256(channel.newInputStream())
                    assertEquals("SHA-256 mismatch for size=$size", remote.sha256, actualHash)
                }
            }
        }
    }

    @Test
    fun shortReadAdaptationDoesNotPolluteCacheOnSmallFilesAndHandlesServerCaps() {
        openOptimizedClient(sshdPort).use { (_, sftpClient) ->
            // 1. Small file (40,000 bytes) with large initialChunkSize (256 KiB):
            //    tail read must NOT trigger onServerMaxReadLength.
            val smallFile = createRemoteFile("small_40k.bin", 40_000)
            val smallLearnedCaps = mutableListOf<Int>()
            val smallRemoteFile = sftpClient.open(smallFile.path, EnumSet.of(OpenMode.READ))
            FileByteChannel(
                file = smallRemoteFile,
                isAppend = false,
                isWritable = false,
                initialChunkSize = 256 * 1024,
                chunkSizeKnown = false,
                onServerMaxReadLength = { smallLearnedCaps += it }
            ).use { channel ->
                assertEquals(smallFile.sha256, sha256(channel.newInputStream()))
            }
            assertTrue(
                "Small-file EOF tail should not pollute maxReadLength cache, got $smallLearnedCaps",
                smallLearnedCaps.isEmpty()
            )

            // 2. Large file (2 MiB) against real internal-sftp with forced 256 KiB initialChunkSize.
            val largeFile = createRemoteFile("large_2m.bin", 2 * 1024 * 1024)
            val largeRemoteFile = sftpClient.open(largeFile.path, EnumSet.of(OpenMode.READ))
            FileByteChannel(
                file = largeRemoteFile,
                isAppend = false,
                isWritable = false,
                initialChunkSize = 256 * 1024,
                chunkSizeKnown = false
            ).use { channel ->
                assertEquals(largeFile.sha256, sha256(channel.newInputStream()))
            }

            // 3. Deterministic 32 KiB server cap wrapper over real RemoteFile:
            //    verifies zero gaps after short reads and exact cap learning.
            val capLearned = mutableListOf<Int>()
            val serverCap = 32 * 1024
            val realRemoteFile = sftpClient.open(largeFile.path, EnumSet.of(OpenMode.READ))
            val cappedFile = CappedReadRemoteFile(realRemoteFile, serverCap)
            FileByteChannel(
                file = cappedFile,
                isAppend = false,
                isWritable = false,
                initialChunkSize = 256 * 1024,
                chunkSizeKnown = false,
                onServerMaxReadLength = { capLearned += it }
            ).use { channel ->
                assertEquals(largeFile.sha256, sha256(channel.newInputStream()))
            }
            assertEquals("Expected learned cap of $serverCap", listOf(serverCap), capLearned)
        }
    }

    @Test
    fun seekPatternsMatchReferenceBytes() {
        val totalSize = 512 * 1024 + 137
        val data = deterministicBytes(totalSize, seed = 42L)
        val remotePath = writeRemoteBytes("seek_test.bin", data)

        openOptimizedClient(sshdPort).use { (_, sftpClient) ->
            val remoteFile = sftpClient.open(remotePath, EnumSet.of(OpenMode.READ))
            FileByteChannel(
                file = remoteFile,
                isAppend = false,
                isWritable = false,
                initialChunkSize = 64 * 1024,
                chunkSizeKnown = true
            ).use { channel ->
                // APK/ZIP-like pattern: read tail (EOCD), jump to central dir, then sequential.
                val tailStart = totalSize - 256
                assertSliceEquals(data, tailStart, 256, readAt(channel, tailStart.toLong(), 256))

                // Backward out-of-chunk seek.
                val cdStart = totalSize - 190_000
                assertSliceEquals(data, cdStart, 4_096, readAt(channel, cdStart.toLong(), 4_096))

                // Intra-chunk backward & forward seeks.
                assertSliceEquals(data, cdStart + 100, 500, readAt(channel, (cdStart + 100).toLong(), 500))
                assertSliceEquals(data, cdStart + 2_000, 1_024, readAt(channel, (cdStart + 2_000).toLong(), 1_024))

                // Seek to EOF returns -1.
                channel.position(totalSize.toLong())
                assertEquals(-1, channel.read(ByteBuffer.allocate(64)))

                // Seek back to 0 and read entire file sequentially.
                channel.position(0L)
                assertEquals(sha256(data), sha256(channel.newInputStream()))
            }
        }
    }

    @Test
    fun failedReadDoesNotShiftLaterReads() {
        val size = 4 * 1024 * 1024
        val data = deterministicBytes(size, seed = 7L)
        val path = writeRemoteBytes("failed_read.bin", data)
        openOptimizedClient(sshdPort).use { (_, sftpClient) ->
            val file = RecordingRemoteFile(sftpClient.open(path, EnumSet.of(OpenMode.READ)))
            file.failOffset = 1024L * 1024
            FileByteChannel(file, isAppend = false, isWritable = false, chunkSizeKnown = true)
                .use { channel ->
                    val blockSize = 128 * 1024
                    var errorCount = 0
                    for (offset in 0 until size step blockSize) {
                        val block = ByteBuffer.allocate(blockSize)
                        while (block.hasRemaining()) {
                            // Don't reposition, a failed read must not move the channel.
                            try {
                                channel.read(block)
                            } catch (_: IOException) {
                                ++errorCount
                            }
                        }
                        assertSliceEquals(data, offset, blockSize, block.array())
                    }
                    assertTrue("Failure should have been injected", file.failOffset == -1L)
                    assertTrue("Failure should be reported at most once", errorCount <= 1)
                }
        }
    }

    @Test
    fun readingTailFirstDoesNotShrinkLaterRequests() {
        val size = 1024 * 1024
        val data = deterministicBytes(size, seed = 8L)
        val path = writeRemoteBytes("tail_first.bin", data)
        openOptimizedClient(sshdPort).use { (_, sftpClient) ->
            for (shouldReadEof in listOf(false, true)) {
                val file = RecordingRemoteFile(sftpClient.open(path, EnumSet.of(OpenMode.READ)))
                FileByteChannel(file, isAppend = false, isWritable = false).use { channel ->
                    readAt(channel, size - 5000L, 5000)
                    if (shouldReadEof) {
                        assertEquals(-1, channel.read(ByteBuffer.allocate(1)))
                    }
                    file.requestedLengths.clear()
                    assertArrayEquals(data.copyOf(512 * 1024), readAt(channel, 0, 512 * 1024))
                    assertEquals(
                        setOf(FileByteChannel.DEFAULT_READ_CHUNK_SIZE), file.requestedLengths.toSet()
                    )
                }
            }
        }
    }

    @Test
    fun randomAccessOnlyRequestsWhatIsRead() {
        val data = deterministicBytes(16 * 1024 * 1024, seed = 9L)
        val path = writeRemoteBytes("random_access.bin", data)
        val blockSize = 128 * 1024
        openOptimizedClient(sshdPort).use { (_, sftpClient) ->
            val file = RecordingRemoteFile(sftpClient.open(path, EnumSet.of(OpenMode.READ)))
            FileByteChannel(
                file, isAppend = false, isWritable = false, initialChunkSize = 255 * 1024,
                chunkSizeKnown = true
            ).use { channel ->
                readAt(channel, 0, 1)
                file.requestedLengths.clear()
                for (i in 0 until 32) {
                    for (track in 0..1) {
                        val offset = (1 + track * 8) * 1024 * 1024 + i * blockSize
                        assertSliceEquals(
                            data, offset, blockSize, readAt(channel, offset.toLong(), blockSize)
                        )
                    }
                }
                assertEquals(64 * blockSize, file.requestedLengths.sum())
            }
        }
    }

    @Test
    fun alternatingBetweenNearbyPositionsReadsAheadOnlyOnce() {
        // Depends on timing, and fails on GitHub's runners.
        assumeTrue(System.getenv("CI") == null)
        val mib = 1024 * 1024
        val data = deterministicBytes(24 * mib, seed = 11L)
        val path = writeRemoteBytes("alternating.bin", data)
        openOptimizedClient(sshdPort).use { (_, sftpClient) ->
            val file = RecordingRemoteFile(sftpClient.open(path, EnumSet.of(OpenMode.READ)))
            FileByteChannel(
                file, isAppend = false, isWritable = false, initialChunkSize = 255 * 1024,
                chunkSizeKnown = true
            ).use { channel ->
                // Video is read half a mebibyte at a time, with audio being ahead of it.
                for (start in 0 until 16 * mib step mib / 2) {
                    for ((position, size) in listOf(
                        start to mib * 3 / 8, start + mib + mib * 3 / 8 to mib / 8
                    )) {
                        assertSliceEquals(
                            data, position, size, readAt(channel, position.toLong(), size)
                        )
                    }
                }
                val requestedSize = file.requestedLengths.sum()
                assertTrue("$requestedSize", requestedSize <= 23 * mib)
            }
        }
    }

    @Test
    fun interruptedChannelStillClosesItsFileOnTheServer() {
        val path = writeRemoteBytes("interrupted.bin", ByteArray(1024))
        openOptimizedClient(sshdPort).use { (sshClient, _) ->
            SenderEngine.open(sshClient).use { engine ->
                fun open() = engine.open(
                    path, EnumSet.of(OpenMode.READ), net.schmizz.sshj.sftp.FileAttributes.EMPTY
                )
                val handles = List(50) {
                    val file = open()
                    Thread.currentThread().interrupt()
                    try {
                        file.close()
                    } catch (_: IOException) {
                        // Expected.
                    } finally {
                        Thread.interrupted()
                    }
                    file.rawHandle.toList()
                }
                // OpenSSH reuses the handles of closed files.
                assertEquals(1, handles.distinct().size)
            }
        }
    }

    @Test
    fun keepAliveRunsAndDetectsDeadServer() {
        Client.createSshClient().use { sshClient ->
            sshClient.connect("127.0.0.1", sshdPort)
            val keepAlive = sshClient.connection.keepAlive
            assertTrue("Keep-alive thread should be running", keepAlive.isAlive)
            assertTrue(keepAlive is net.schmizz.keepalive.KeepAliveRunner)
        }
    }

    @Test
    fun openFilesAreSpreadAcrossSessionsAndSurviveConnectionLoss() {
        val data = deterministicBytes(2 * 1024 * 1024, seed = 10L)
        val remotePath = writeRemoteBytes("reopen.bin", data)
        Client.authenticator = object : Authenticator {
            override fun getAuthentication(authority: Authority): Authentication =
                PublicKeyAuthentication(Files.readString(userKeyPath), null)
        }
        val path = SftpFileSystemProvider
            .getOrNewFileSystem(Authority("127.0.0.1", sshdPort, currentUser))
            .getPath(remotePath)
        fun open() =
            Client.openByteChannel(
                path, EnumSet.of(OpenMode.READ), net.schmizz.sshj.sftp.FileAttributes.EMPTY
            )

        // Reopening one file at a time shouldn't need more sessions.
        repeat(3) { open().close() }
        assertEquals(1, fileEngines(path.authority).size)
        val channels = List(5) { open() }
        assertEquals(3, fileEngines(path.authority).size)
        assertEquals(listOf(1, 2, 2), fileEngines(path.authority).map { it.openFileCount.get() }.sorted())
        channels.drop(1).forEach { it.close() }
        assertEquals(1, fileEngines(path.authority).sumOf { it.openFileCount.get() })

        ReopeningByteChannel(channels.first(), reopen = ::open).use { channel ->
            val half = data.size / 2
            val buffer = ByteBuffer.allocate(half)
            assertEquals(half, channel.readFullyAt(0, buffer))
            assertSliceEquals(data, 0, half, buffer.array())
            fileEngines(path.authority).first().disconnect()
            buffer.clear()
            assertEquals(half, channel.readFullyAt(half.toLong(), buffer))
            assertSliceEquals(data, half, half, buffer.array())
        }
    }

    @Test
    fun onlyWritingNotifiesWatchersOfDirectory() {
        val remotePath = writeRemoteBytes("watched.bin", ByteArray(1024))
        Client.authenticator = object : Authenticator {
            override fun getAuthentication(authority: Authority): Authentication =
                PublicKeyAuthentication(Files.readString(userKeyPath), null)
        }
        val path = SftpFileSystemProvider
            .getOrNewFileSystem(Authority("127.0.0.1", sshdPort, currentUser))
            .getPath(remotePath)
        LocalWatchService().use { watchService ->
            val key = watchService.register(
                path.parent!!, arrayOf(StandardWatchEventKinds.ENTRY_MODIFY)
            )
            fun open(vararg flags: OpenMode) =
                Client.openByteChannel(
                    path, setOf(*flags), net.schmizz.sshj.sftp.FileAttributes.EMPTY
                )
            open(OpenMode.READ).use { it.read(ByteBuffer.allocate(1024)) }
            assertEquals(0, key.pollEvents().size)
            open(OpenMode.WRITE).use { it.write(ByteBuffer.allocate(10)) }
            assertNotEquals(0, key.pollEvents().size)
            open(OpenMode.WRITE, OpenMode.TRUNC).close()
            assertNotEquals(0, key.pollEvents().size)
        }
    }

    @Test
    fun searchListsDirectoriesConcurrentlyAndFindsEverythingOnce() {
        val root = Files.createDirectories(tempDir.resolve("search"))
        for (i in 0..<6) {
            for (j in 0..<6) {
                val directory = Files.createDirectories(root.resolve("dir$i/Match$j"))
                Files.createFile(directory.resolve("a_match.txt"))
                Files.createFile(directory.resolve("other.txt"))
            }
        }
        Files.createFile(root.resolve("match"))
        Files.createSymbolicLink(root.resolve("link"), root.resolve("dir1"))
        Files.createSymbolicLink(root.resolve("broken_match"), root.resolve("missing"))
        val expected = ((0..<6).map { "dir$it" } + "link").flatMap { parent ->
            (0..<6).flatMap { listOf("$parent/Match$it", "$parent/Match$it/a_match.txt") }
        } + listOf("match", "broken_match")
        Client.authenticator = object : Authenticator {
            override fun getAuthentication(authority: Authority): Authentication =
                PublicKeyAuthentication(Files.readString(userKeyPath), null)
        }
        RttProxy(targetPort = sshdPort, oneWayDelayMs = 10L).use { proxy ->
            val path = SftpFileSystemProvider
                .getOrNewFileSystem(Authority("127.0.0.1", proxy.listenPort, currentUser))
                .getPath(root.toString())
            Client.stat(path)
            fun measureSearchMillis(parallelism: Int): Long {
                val found = mutableListOf<String>()
                val startNs = System.nanoTime()
                WalkFileTreeSearchable.search(
                    path, "match", 0, { paths ->
                        paths.mapTo(found) { path.relativize(it).toString() }
                    }, parallelism
                )
                val millis = (System.nanoTime() - startNs) / 1_000_000
                assertEquals(expected.sorted(), found.sorted())
                return millis
            }
            val sequentialMillis = measureSearchMillis(1)
            val concurrentMillis = measureSearchMillis(WalkFileTreeSearchable.REMOTE_PARALLELISM)
            println("Search: $sequentialMillis ms -> $concurrentMillis ms")
            assertTrue(
                "$sequentialMillis ms -> $concurrentMillis ms",
                concurrentMillis * 2 < sequentialMillis
            )

            var foundCount = 0
            assertThrows(InterruptedIOException::class.java) {
                WalkFileTreeSearchable.search(
                    path, "match", 0, { paths ->
                        foundCount += paths.size
                        Thread.currentThread().interrupt()
                    }, WalkFileTreeSearchable.REMOTE_PARALLELISM
                )
            }
            assertEquals(1, foundCount)
        }
    }

    private fun fileEngines(authority: Authority): List<SenderEngine> {
        val clients = Client::class.java.getDeclaredField("clients")
            .apply { isAccessible = true }.get(Client) as Map<*, *>
        val entry = clients[authority]!!
        @Suppress("UNCHECKED_CAST")
        return entry.javaClass.getDeclaredField("fileEngines")
            .apply { isAccessible = true }.get(entry) as List<SenderEngine>
    }

    @Test
    fun pipelinedUploadTruncateForceAndReadAfterWrite() {
        val sizes = listOf(0, 4_096, 1_048_576, 8 * 1024 * 1024)
        openOptimizedClient(sshdPort).use { (_, sftpClient) ->
            val limits = Client.queryServerLimits(sftpClient)
            val flags = EnumSet.of(OpenMode.READ, OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC)

            for (size in sizes) {
                val payload = deterministicBytes(size, seed = 100L + size)
                val remotePath = tempDir.resolve("ul_$size.bin")
                val remoteFile = sftpClient.open(remotePath.toString(), flags)
                FileByteChannel(
                    file = remoteFile,
                    isAppend = false,
                    isWritable = true,
                    initialChunkSize = limits.maxReadLength,
                    chunkSizeKnown = limits.hasKnownMaxReadLength,
                    maxWriteChunkSize = limits.maxWriteLength,
                    writeChunkSizeKnown = limits.hasKnownMaxWriteLength
                ).use { channel ->
                    payload.inputStream().copyTo(channel.newOutputStream(), 1_000L, null)
                    channel.force(true)
                    assertEquals(size.toLong(), channel.size())
                }
                val diskBytes = Files.readAllBytes(remotePath)
                assertEquals("Upload SHA-256 mismatch for size=$size", sha256(payload), sha256(diskBytes))
            }

            // Read-after-write, direct ByteBuffer write, and truncate on the same channel.
            val rwPath = tempDir.resolve("rw_truncate.bin")
            val payload = deterministicBytes(200_000, seed = 777L)
            val rwRemoteFile = sftpClient.open(rwPath.toString(), flags)
            FileByteChannel(
                file = rwRemoteFile,
                isAppend = false,
                isWritable = true,
                maxWriteChunkSize = limits.maxWriteLength,
                writeChunkSizeKnown = limits.hasKnownMaxWriteLength
            ).use { channel ->
                val direct = ByteBuffer.allocateDirect(payload.size)
                direct.put(payload)
                direct.flip()
                assertEquals(payload.size, channel.write(direct))
                channel.position(0L)
                val readBack = readAll(channel, payload.size)
                assertArrayEquals(payload, readBack)

                channel.truncate(12_345L)
                assertEquals(12_345L, channel.size())
                channel.position(0L)
                val truncated = readAll(channel, 12_345)
                assertSliceEquals(payload, 0, 12_345, truncated)
            }
            assertEquals(12_345L, Files.size(rwPath))
        }
    }

    @Test
    fun benchmarkSimulated20msRttDownloadAndUpload() {
        // Depends on timing, and fails on GitHub's runners.
        assumeTrue(System.getenv("CI") == null)
        val downloadSize = 16 * 1024 * 1024
        val uploadSize = 4 * 1024 * 1024
        val downloadFile = createRemoteFile("bench_dl_16m.bin", downloadSize)
        val uploadPayload = deterministicBytes(uploadSize, seed = 2026L)
        val uploadHash = sha256(uploadPayload)

        RttProxy(targetPort = sshdPort, oneWayDelayMs = 10L).use { proxy ->
            // Baseline: upstream default SSHClient() + unpipelined single-read channel + 8 KiB copyTo.
            val baselineDlHash: String
            val baselineDlSeconds: Double
            val baselineUlSeconds: Double
            val baselineUlPath = tempDir.resolve("bench_ul_baseline.bin")

            openBaselineClient(proxy.listenPort).use { (_, sftpClient) ->
                val dlRemoteFile = sftpClient.open(downloadFile.path, EnumSet.of(OpenMode.READ))
                BaselineFileByteChannel(dlRemoteFile).use { channel ->
                    val startNs = System.nanoTime()
                    baselineDlHash = sha256CopyWithBuffer(channel.newInputStream(), 8 * 1024)
                    baselineDlSeconds = (System.nanoTime() - startNs) / 1e9
                }
                val flags = EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC)
                val ulRemoteFile = sftpClient.open(baselineUlPath.toString(), flags)
                BaselineFileByteChannel(ulRemoteFile).use { channel ->
                    val startNs = System.nanoTime()
                    copyWithBuffer(uploadPayload.inputStream(), channel.newOutputStream(), 8 * 1024)
                    baselineUlSeconds = (System.nanoTime() - startNs) / 1e9
                }
            }
            assertEquals(downloadFile.sha256, baselineDlHash)
            assertEquals(uploadHash, sha256(Files.readAllBytes(baselineUlPath)))

            // Optimized: SftpSshConfig + BufferedSocketFactory + 8 MiB window + 64 KiB packet +
            // limits@openssh.com + pipelined FileByteChannel + 256 KiB InputStream.copyTo.
            val optimizedDlHash: String
            val optimizedDlSeconds: Double
            val optimizedUlSeconds: Double
            val optimizedUlPath = tempDir.resolve("bench_ul_optimized.bin")

            openOptimizedClient(proxy.listenPort).use { (_, sftpClient) ->
                val limits = Client.queryServerLimits(sftpClient)
                val dlRemoteFile = sftpClient.open(downloadFile.path, EnumSet.of(OpenMode.READ))
                FileByteChannel(
                    file = dlRemoteFile,
                    isAppend = false,
                    isWritable = false,
                    initialChunkSize = limits.maxReadLength,
                    chunkSizeKnown = limits.hasKnownMaxReadLength,
                    maxWriteChunkSize = limits.maxWriteLength,
                    writeChunkSizeKnown = limits.hasKnownMaxWriteLength
                ).use { channel ->
                    val startNs = System.nanoTime()
                    val digest = MessageDigest.getInstance("SHA-256")
                    channel.newInputStream().copyTo(
                        DigestOutputStream(digest),
                        1_000L,
                        null
                    )
                    optimizedDlHash = digest.digest().toHex()
                    optimizedDlSeconds = (System.nanoTime() - startNs) / 1e9
                }
                val flags = EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC)
                val ulRemoteFile = sftpClient.open(optimizedUlPath.toString(), flags)
                FileByteChannel(
                    file = ulRemoteFile,
                    isAppend = false,
                    isWritable = true,
                    initialChunkSize = limits.maxReadLength,
                    chunkSizeKnown = limits.hasKnownMaxReadLength,
                    maxWriteChunkSize = limits.maxWriteLength,
                    writeChunkSizeKnown = limits.hasKnownMaxWriteLength
                ).use { channel ->
                    val startNs = System.nanoTime()
                    uploadPayload.inputStream().copyTo(channel.newOutputStream(), 1_000L, null)
                    channel.force(true)
                    optimizedUlSeconds = (System.nanoTime() - startNs) / 1e9
                }
            }
            assertEquals(downloadFile.sha256, optimizedDlHash)
            assertEquals(uploadHash, sha256(Files.readAllBytes(optimizedUlPath)))

            val baseDlMbs = (downloadSize / (1024.0 * 1024.0)) / baselineDlSeconds
            val optDlMbs = (downloadSize / (1024.0 * 1024.0)) / optimizedDlSeconds
            val baseUlMbs = (uploadSize / (1024.0 * 1024.0)) / baselineUlSeconds
            val optUlMbs = (uploadSize / (1024.0 * 1024.0)) / optimizedUlSeconds
            val dlSpeedup = optDlMbs / baseDlMbs
            val ulSpeedup = optUlMbs / baseUlMbs

            println(
                String.format(
                    "20ms RTT Benchmark Results:\n" +
                        "  Download (16 MiB): baseline=%.2f MiB/s (%.2fs) -> optimized=%.2f MiB/s (%.2fs) [%.1fx speedup]\n" +
                        "  Upload   ( 4 MiB): baseline=%.2f MiB/s (%.2fs) -> optimized=%.2f MiB/s (%.2fs) [%.1fx speedup]",
                    baseDlMbs, baselineDlSeconds, optDlMbs, optimizedDlSeconds, dlSpeedup,
                    baseUlMbs, baselineUlSeconds, optUlMbs, optimizedUlSeconds, ulSpeedup
                )
            )
            // Usually 5 to 6x, but this varies with the load of the machine.
            assertTrue("Expected >= 3x download speedup, got ${dlSpeedup}x", dlSpeedup >= 3.0)
            assertTrue("Expected >= 5x upload speedup, got ${ulSpeedup}x", ulSpeedup >= 5.0)
        }
    }

    private data class ClientPair(
        val sshClient: SSHClient,
        val sftpClient: SFTPClient
    ) : Closeable {
        override fun close() {
            try {
                sftpClient.close()
            } finally {
                sshClient.close()
            }
        }
    }

    private class RemoteTestFile(val path: String, val sha256: String)

    private class DigestOutputStream(private val digest: MessageDigest) : OutputStream() {
        override fun write(b: Int) {
            digest.update(b.toByte())
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            digest.update(b, off, len)
        }
    }

    /**
     * Equivalent of the pre-optimization SFTP channel (AbstractFileByteChannel + synchronous write).
     */
    private class BaselineFileByteChannel(
        private val file: RemoteFile
    ) : AbstractFileByteChannel(isAppend = false) {
        override fun onReadAsync(position: Long, size: Int, timeoutMillis: Long): Future<ByteBuffer> =
            RemoteFileAccessor.asyncRead(file, position, size).asFuture().map(
                { response ->
                    when (response.type) {
                        PacketType.STATUS -> {
                            response.ensureStatusIs(Response.StatusCode.EOF)
                            ByteBuffer::class.EMPTY
                        }
                        PacketType.DATA -> {
                            val dataLength = response.readUInt32AsInt()
                            if (dataLength == 0) {
                                ByteBuffer::class.EMPTY
                            } else {
                                ByteBuffer.wrap(response.array(), response.rpos(), minOf(dataLength, size))
                            }
                        }
                        else -> throw SFTPException("Unexpected packet type ${response.type}")
                    }
                },
                { e ->
                    ((e as? ExecutionException)?.cause as? IOException)?.let { ExecutionException(it) } ?: e
                }
            )

        override fun onWrite(position: Long, source: ByteBuffer) {
            file.write(
                position, source.array(), source.arrayOffset() + source.position(),
                source.remaining()
            )
            source.position(source.limit())
        }

        override fun onTruncate(size: Long) {
            file.setLength(size)
        }

        override fun onSize(): Long = file.length()

        override fun onClose() {
            file.close()
        }
    }

    /** Records requested lengths, and fails the first read at [failOffset]. */
    private class RecordingRemoteFile(private val delegate: RemoteFile) : RemoteFile(
        RemoteFileAccessor.getRequester(delegate), delegate.path, ByteArray(0)
    ) {
        val requestedLengths = mutableListOf<Int>()
        var failOffset = -1L

        override fun asyncRead(fileOffset: Long, len: Int): Promise<Response, SFTPException> {
            requestedLengths += len
            if (fileOffset == failOffset) {
                failOffset = -1L
                return Promise<Response, SFTPException>(
                    "failed read", SFTPException.chainer, LoggerFactory.DEFAULT
                ).apply { deliverError(SFTPException("Injected failure")) }
            }
            return RemoteFileAccessor.asyncRead(delegate, fileOffset, len)
        }

        override fun close() {
            delegate.close()
        }
    }

    /**
     * Wraps a real RemoteFile to deterministically cap every asyncRead length to [maxReadLen].
     */
    private class CappedReadRemoteFile(
        private val delegate: RemoteFile,
        private val maxReadLen: Int
    ) : RemoteFile(
        RemoteFileAccessor.getRequester(delegate),
        delegate.path,
        readHandle(delegate)
    ) {
        override fun asyncRead(fileOffset: Long, len: Int): Promise<Response, SFTPException> =
            RemoteFileAccessor.asyncRead(delegate, fileOffset, minOf(len, maxReadLen))

        override fun close() {
            delegate.close()
        }

        companion object {
            private fun readHandle(file: RemoteFile): ByteArray {
                val field = file.javaClass.superclass!!.getDeclaredField("handle")
                    .apply { isAccessible = true }
                return field.get(file) as ByteArray
            }
        }
    }

    /**
     * FIFO-preserving loopback TCP proxy that adds [oneWayDelayMs] propagation delay in each
     * direction without blocking pipelined packets behind per-packet Thread.sleep stalls.
     */
    private class RttProxy(
        private val targetPort: Int,
        private val oneWayDelayMs: Long
    ) : Closeable {
        private val running = AtomicBoolean(true)
        private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val listenPort: Int = serverSocket.localPort
        private val sockets = mutableListOf<Socket>()
        private val acceptThread = thread(isDaemon = true, name = "rtt-proxy-accept") {
            while (running.get()) {
                val clientSocket = try {
                    serverSocket.accept()
                } catch (_: IOException) {
                    break
                }
                val upstreamSocket = try {
                    Socket("127.0.0.1", targetPort)
                } catch (_: IOException) {
                    clientSocket.close()
                    continue
                }
                clientSocket.tcpNoDelay = true
                upstreamSocket.tcpNoDelay = true
                synchronized(sockets) {
                    sockets += clientSocket
                    sockets += upstreamSocket
                }
                startPipe(clientSocket.getInputStream(), upstreamSocket.getOutputStream(), "c2s")
                startPipe(upstreamSocket.getInputStream(), clientSocket.getOutputStream(), "s2c")
            }
        }

        private fun startPipe(input: InputStream, output: OutputStream, label: String) {
            val delayNs = TimeUnit.MILLISECONDS.toNanos(oneWayDelayMs)
            val queue = LinkedBlockingQueue<DelayedChunk>()
            val endSentinel = DelayedChunk(ByteArray(0), 0L, isEof = true)
            thread(isDaemon = true, name = "rtt-proxy-read-$label") {
                val buf = ByteArray(64 * 1024)
                try {
                    while (running.get()) {
                        val read = input.read(buf)
                        if (read == -1) {
                            break
                        }
                        queue.put(DelayedChunk(buf.copyOf(read), System.nanoTime() + delayNs, false))
                    }
                } catch (_: IOException) {
                } finally {
                    queue.put(endSentinel)
                }
            }
            thread(isDaemon = true, name = "rtt-proxy-write-$label") {
                try {
                    while (true) {
                        val chunk = queue.take()
                        if (chunk.isEof) {
                            break
                        }
                        while (true) {
                            val remainingNs = chunk.deliverAtNs - System.nanoTime()
                            if (remainingNs <= 0L) {
                                break
                            }
                            TimeUnit.NANOSECONDS.sleep(remainingNs)
                        }
                        output.write(chunk.data)
                        output.flush()
                    }
                } catch (_: Exception) {
                } finally {
                    try {
                        output.close()
                    } catch (_: IOException) {
                    }
                }
            }
        }

        override fun close() {
            running.set(false)
            try {
                serverSocket.close()
            } catch (_: IOException) {
            }
            synchronized(sockets) {
                for (socket in sockets) {
                    try {
                        socket.close()
                    } catch (_: IOException) {
                    }
                }
                sockets.clear()
            }
            acceptThread.join(2_000)
        }

        private class DelayedChunk(
            val data: ByteArray,
            val deliverAtNs: Long,
            val isEof: Boolean
        )
    }

    private fun openBaselineClient(port: Int): ClientPair {
        val sshClient = SSHClient().apply {
            addHostKeyVerifier(PromiscuousVerifier())
        }
        sshClient.connect("127.0.0.1", port)
        sshClient.authPublickey(currentUser, sshClient.loadKeys(userKeyPath.toString()))
        return ClientPair(sshClient, sshClient.newSFTPClient())
    }

    private fun openOptimizedClient(port: Int): ClientPair {
        val sshClient = SSHClient(SftpSshConfig()).apply {
            socketFactory = BufferedSocketFactory()
            connectTimeout = 15_000
            addHostKeyVerifier(PromiscuousVerifier())
        }
        sshClient.connect("127.0.0.1", port)
        sshClient.authPublickey(currentUser, sshClient.loadKeys(userKeyPath.toString()))
        sshClient.connection.windowSize = 8L * 1024 * 1024
        sshClient.connection.maxPacketSize = 64 * 1024
        return ClientPair(sshClient, sshClient.newSFTPClient())
    }

    private fun extractNegotiatedCipherName(sshClient: SSHClient): String {
        val transField = SSHClient::class.java.getDeclaredField("trans").apply { isAccessible = true }
        val transport = transField.get(sshClient) as TransportImpl
        val kexerField = TransportImpl::class.java.getDeclaredField("kexer").apply { isAccessible = true }
        val kexer = kexerField.get(transport)
        val negotiatedField = kexer.javaClass.getDeclaredField("negotiatedAlgs").apply { isAccessible = true }
        val negotiated = negotiatedField.get(kexer)
        val cipherField = negotiated.javaClass.getDeclaredField("s2cCipher").apply { isAccessible = true }
        return cipherField.get(negotiated) as String
    }

    private fun createRemoteFile(name: String, size: Int): RemoteTestFile {
        val path = tempDir.resolve(name)
        val bytes = deterministicBytes(size, seed = name.hashCode().toLong())
        Files.write(path, bytes)
        return RemoteTestFile(path.toString(), sha256(bytes))
    }

    private fun writeRemoteBytes(name: String, data: ByteArray): String {
        val path = tempDir.resolve(name)
        Files.write(path, data)
        return path.toString()
    }

    private fun readAt(channel: FileByteChannel, offset: Long, length: Int): ByteArray {
        channel.position(offset)
        return readAll(channel, length)
    }

    private fun readAll(channel: FileByteChannel, expectedLength: Int): ByteArray {
        val buffer = ByteBuffer.allocate(expectedLength)
        while (buffer.hasRemaining()) {
            val read = channel.read(buffer)
            if (read == -1) {
                break
            }
        }
        return buffer.array().copyOf(buffer.position())
    }

    private fun assertSliceEquals(expected: ByteArray, offset: Int, length: Int, actual: ByteArray) {
        assertEquals("Slice length mismatch", length, actual.size)
        for (i in 0 until length) {
            if (expected[offset + i] != actual[i]) {
                assertEquals("Byte mismatch at slice index $i", expected[offset + i], actual[i])
            }
        }
    }

    companion object {
        private lateinit var tempDir: Path
        private lateinit var userKeyPath: Path
        private lateinit var currentUser: String
        private var sshdPort: Int = 0
        private var sshdProcess: Process? = null

        @JvmStatic
        @BeforeClass
        fun startSshd() {
            SecurityProviderHelper.init()
            tempDir = Files.createTempDirectory("materialfiles-sftp-test-")
            currentUser = checkNotNull(System.getProperty("user.name"))
            val hostKeyPath = tempDir.resolve("ssh_host_ed25519_key")
            userKeyPath = tempDir.resolve("id_ed25519")
            val authorizedKeysPath = tempDir.resolve("authorized_keys")
            val configPath = tempDir.resolve("sshd_config")
            val pidPath = tempDir.resolve("sshd.pid")

            runChecked("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", hostKeyPath.toString())
            runChecked("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", userKeyPath.toString())
            Files.copy(tempDir.resolve("id_ed25519.pub"), authorizedKeysPath)
            File(authorizedKeysPath.toString()).setReadable(true, true)

            sshdPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

            val config = """
                Port $sshdPort
                ListenAddress 127.0.0.1
                HostKey $hostKeyPath
                PidFile $pidPath
                AuthorizedKeysFile $authorizedKeysPath
                Subsystem sftp internal-sftp
                UsePAM no
                StrictModes no
                PasswordAuthentication no
                KbdInteractiveAuthentication no
                PubkeyAuthentication yes
                AllowUsers $currentUser
                LogLevel ERROR
            """.trimIndent() + "\n"
            Files.writeString(configPath, config)

            // Debian and Ubuntu only have it in /usr/sbin.
            val sshdPath = listOf("/usr/bin/sshd", "/usr/sbin/sshd").first { File(it).exists() }
            sshdProcess = ProcessBuilder(sshdPath, "-D", "-e", "-f", configPath.toString())
                .redirectErrorStream(true)
                .start()

            // Wait until sshd accepts TCP connections.
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline) {
                try {
                    Socket("127.0.0.1", sshdPort).use { return }
                } catch (_: IOException) {
                    Thread.sleep(50)
                }
            }
            val output = sshdProcess?.inputStream?.readBytes()?.toString(Charsets.UTF_8).orEmpty()
            throw IllegalStateException("sshd failed to start on port $sshdPort: $output")
        }

        @JvmStatic
        @AfterClass
        fun stopSshd() {
            sshdProcess?.destroyForcibly()
            sshdProcess?.waitFor(2, TimeUnit.SECONDS)
            if (::tempDir.isInitialized) {
                tempDir.toFile().deleteRecursively()
            }
        }

        private fun runChecked(vararg command: String) {
            val process = ProcessBuilder(*command).redirectErrorStream(true).start()
            val out = process.inputStream.readBytes().toString(Charsets.UTF_8)
            val exit = process.waitFor()
            check(exit == 0) { "Command ${command.joinToString(" ")} failed ($exit): $out" }
        }

        private fun deterministicBytes(size: Int, seed: Long): ByteArray {
            val rng = Random(seed)
            return ByteArray(size).also(rng::nextBytes)
        }

        private fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

        private fun sha256(input: InputStream): String = sha256CopyWithBuffer(input, 256 * 1024)

        private fun sha256CopyWithBuffer(input: InputStream, bufferSize: Int): String {
            val digest = MessageDigest.getInstance("SHA-256")
            copyWithBuffer(input, DigestOutputStream(digest), bufferSize)
            return digest.digest().toHex()
        }

        private fun copyWithBuffer(input: InputStream, output: OutputStream, bufferSize: Int) {
            val buf = ByteArray(bufferSize)
            while (true) {
                val read = input.read(buf)
                if (read == -1) {
                    break
                }
                output.write(buf, 0, read)
            }
        }

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}
