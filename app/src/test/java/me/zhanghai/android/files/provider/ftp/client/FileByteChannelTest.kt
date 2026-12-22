/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import java8.nio.channels.SeekableByteChannel
import me.zhanghai.android.files.provider.ftp.FtpFileSystemProvider
import org.apache.ftpserver.FtpServer
import org.apache.ftpserver.FtpServerFactory
import org.apache.ftpserver.ftplet.DefaultFtplet
import org.apache.ftpserver.ftplet.Ftplet
import org.apache.ftpserver.ftplet.FtpRequest
import org.apache.ftpserver.ftplet.FtpSession
import org.apache.ftpserver.ftplet.FtpletResult
import org.apache.ftpserver.listener.Listener
import org.apache.ftpserver.listener.ListenerFactory
import org.apache.ftpserver.usermanager.impl.BaseUser
import org.apache.ftpserver.usermanager.impl.WritePermission
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.Collections
import kotlin.concurrent.thread
import kotlin.random.Random

class FileByteChannelTest {
    private val directory = Files.createTempDirectory("materialfiles-ftp-test-")
    private val commands = Collections.synchronizedList(mutableListOf<String>())
    private lateinit var server: FtpServer
    private lateinit var listener: Listener
    private lateinit var authority: Authority

    @Before
    fun startServer() {
        listener = ListenerFactory().apply {
            port = 0
            serverAddress = "127.0.0.1"
        }.createListener()
        server = FtpServerFactory().apply {
            addListener("default", listener)
            userManager.save(
                BaseUser().apply {
                    name = "user"
                    password = "password"
                    homeDirectory = directory.toString()
                    authorities = listOf(WritePermission())
                }
            )
            ftplets = mutableMapOf<String, Ftplet>(
                "recorder" to object : DefaultFtplet() {
                    override fun beforeCommand(
                        session: FtpSession,
                        request: FtpRequest
                    ): FtpletResult {
                        commands += request.command
                        return FtpletResult.DEFAULT
                    }
                }
            )
        }.createServer()
        server.start()
        Client.authenticator = object : Authenticator {
            override fun getPassword(authority: Authority): String = "password"
        }
        authority = Authority(
            Protocol.FTP, "127.0.0.1", listener.port, "user", Mode.PASSIVE, "UTF-8"
        )
    }

    @After
    fun stopServer() {
        server.stop()
        directory.toFile().deleteRecursively()
    }

    private fun path(name: String): Client.Path =
        FtpFileSystemProvider.getOrNewFileSystem(authority).getPath("/$name")

    private fun SeekableByteChannel.readAt(position: Long, size: Int): ByteArray {
        position(position)
        val buffer = ByteBuffer.allocate(size)
        while (buffer.hasRemaining() && read(buffer) != -1) {
            // Keep reading.
        }
        return buffer.array().copyOf(buffer.position())
    }

    @Test(timeout = 20_000)
    fun sequentialReadUsesOneTransferAndSeeksStayCorrect() {
        val data = Random(1).nextBytes(20 * 1024 * 1024 + 123)
        Files.write(directory.resolve("file"), data)
        Client.openByteChannel(path("file"), false).use { channel ->
            assertArrayEquals(data, channel.readAt(0, data.size + 1))
            val retrieveCount = commands.count { it == "RETR" }
            println("FTP sequential read of 20 MiB: $retrieveCount RETR commands")
            assertTrue("$retrieveCount transfers", retrieveCount <= 2)
            for (position in listOf(5_000_000, 100, 19_000_000, 19_200_000, 3)) {
                assertArrayEquals(
                    data.copyOfRange(position, position + 300_000),
                    channel.readAt(position.toLong(), 300_000)
                )
            }
            assertEquals(data.size.toLong(), channel.size())
            assertArrayEquals(data.copyOfRange(7, 1007), channel.readAt(7, 1000))
        }
        // The connection has to be usable by the next operation.
        assertEquals(listOf("file"), Client.listDirectory(path("")).map { it.toString().trim('/') })
        assertEquals(1, commands.count { it == "USER" })
    }

    @Test(timeout = 20_000)
    fun writeAfterReadIsVisibleToLaterReads() {
        Files.write(directory.resolve("file"), ByteArray(30) { it.toByte() })
        Client.openByteChannel(path("file"), false).use { channel ->
            channel.readAt(0, 10)
            channel.write(ByteBuffer.wrap(ByteArray(20) { 99 }))
            assertEquals(-1, channel.read(ByteBuffer.allocate(5)))
            assertArrayEquals(byteArrayOf(9, 99, 99), channel.readAt(9, 3))
        }
    }

    @Test(timeout = 20_000)
    fun consecutiveOperationsDoNotProbeTheConnection() {
        repeat(5) { Client.createDirectory(path("directory$it")) }
        assertEquals(0, commands.count { it == "NOOP" })
        assertEquals(1, commands.count { it == "USER" })
    }

    @Test(timeout = 20_000)
    fun readsContinueAfterTheConnectionIsLost() {
        val data = Random(2).nextBytes(20 * 1024 * 1024)
        Files.write(directory.resolve("file"), data)
        Client.openByteChannel(path("file"), false).use { channel ->
            assertArrayEquals(data.copyOf(1000), channel.readAt(0, 1000))
            listener.activeSessions.forEach { it.close(true) }
            assertArrayEquals(data, channel.readAt(0, data.size))
        }
        assertEquals(2, commands.count { it == "USER" })
    }

    @Test(timeout = 20_000)
    fun closingAStreamTwiceDoesNotShareItsConnection() {
        Files.write(directory.resolve("file"), ByteArray(1000) { 1 })
        val stream = Client.retrieveFile(path("file"))
        stream.close()
        stream.close()
        Client.storeFile(path("other")).apply { close() }.close()
        val streams = List(3) { Client.retrieveFile(path("file")) }
        streams.forEach { assertArrayEquals(ByteArray(1000) { 1 }, it.use { it.readBytes() }) }
    }

    @Test(timeout = 20_000)
    fun aTransferAbortedByTheServerIsNotTakenAsTheWholeFile() {
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { controlServer ->
            thread(isDaemon = true) {
                val dataServer = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
                controlServer.accept().use { control ->
                    fun reply(line: String) = control.getOutputStream().write("$line\r\n".toByteArray())
                    reply("220 Ready")
                    control.getInputStream().bufferedReader().forEachLine { line ->
                        when (line.substringBefore(' ')) {
                            "PASV" -> dataServer.localPort.let {
                                reply("227 Passive (127,0,0,1,${it / 256},${it % 256})")
                            }
                            "RETR" -> {
                                reply("150 Opening")
                                dataServer.accept().use { it.getOutputStream().write(ByteArray(1000)) }
                                reply("426 Transfer aborted")
                            }
                            "USER" -> reply("230 Logged in")
                            else -> reply("200 OK")
                        }
                    }
                }
            }
            authority = authority.copy(port = controlServer.localPort)
            assertThrows(NegativeReplyCodeException::class.java) {
                Client.retrieveFile(path("file")).use { it.readBytes() }
            }
        }
    }
}
