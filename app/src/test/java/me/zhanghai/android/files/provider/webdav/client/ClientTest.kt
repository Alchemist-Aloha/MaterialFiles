/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav.client

import at.bitfire.dav4jvm.DavResource
import at.bitfire.dav4jvm.exception.HttpException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class ClientTest {
    /** Handles each request with [handle], which gets the socket after reading the headers. */
    private class TestServer(private val handle: (Socket, String) -> Unit) : Closeable {
        private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val connectionCount = AtomicInteger()
        val resource = DavResource(
            OkHttpClient.Builder().followRedirects(false).build(),
            "http://127.0.0.1:${serverSocket.localPort}/file".toHttpUrl()
        )

        init {
            thread(isDaemon = true) {
                while (true) {
                    val socket = try {
                        serverSocket.accept()
                    } catch (_: SocketException) {
                        break
                    }
                    connectionCount.incrementAndGet()
                    thread(isDaemon = true) {
                        try {
                            while (true) {
                                handle(socket, readHeaders(socket) ?: break)
                            }
                        } catch (_: IOException) {
                            // The connection was closed.
                        }
                    }
                }
            }
        }

        private fun readHeaders(socket: Socket): String? {
            val headers = StringBuilder()
            while (!headers.endsWith("\r\n\r\n")) {
                headers.append(socket.getInputStream().read().takeIf { it != -1 }?.toChar() ?: return null)
            }
            return headers.toString()
        }

        override fun close() {
            serverSocket.close()
        }
    }

    private fun Socket.respond(status: String, body: String = "") {
        getOutputStream().write(
            "HTTP/1.1 $status\r\nContent-Length: ${body.length}\r\n\r\n$body".toByteArray()
        )
    }

    /** The body ends with an empty chunk. */
    private fun Socket.readChunkedBody(): String {
        val body = StringBuilder()
        while (!body.endsWith("0\r\n\r\n")) {
            val byte = getInputStream().read()
            if (byte == -1) {
                throw IOException("Incomplete body")
            }
            body.append(byte.toChar())
        }
        return body.toString()
    }

    @Test(timeout = 20_000)
    fun uploadFailsWhenTheConnectionIsLost() {
        TestServer { socket, _ ->
            socket.getInputStream().read(ByteArray(1000))
            socket.close()
        }.use { server ->
            val outputStream = server.resource.putCompat()
            assertThrows(IOException::class.java) {
                outputStream.use { stream ->
                    repeat(1000) { stream.write(ByteArray(64 * 1024)) }
                }
            }
        }
    }

    @Test(timeout = 20_000)
    fun failedResponsesDoNotLeakConnections() {
        // Some servers ignore the range and send the whole file.
        TestServer { socket, _ -> socket.respond("200 OK", "x".repeat(100_000)) }.use { server ->
            repeat(10) {
                assertThrows(HttpException::class.java) {
                    server.resource.getRangeCompat("*/*", 100, 100, null)
                }
            }
            assertEquals(1, server.connectionCount.get())
        }
    }

    @Test(timeout = 20_000)
    fun uploadsReuseTheConnection() {
        TestServer { socket, _ ->
            assertTrue("hello" in socket.readChunkedBody())
            socket.respond("201 Created")
        }.use { server ->
            repeat(5) {
                server.resource.putCompat().use { stream -> stream.write("hello".toByteArray()) }
            }
            assertEquals(1, server.connectionCount.get())
        }
    }

    @Test(timeout = 20_000)
    fun rejectedUploadReportsTheStatus() {
        TestServer { socket, _ ->
            socket.respond("507 Insufficient Storage")
            socket.shutdownOutput()
            socket.getInputStream().skip(Long.MAX_VALUE)
        }.use { server ->
            val outputStream = server.resource.putCompat()
            val exception = assertThrows(HttpException::class.java) {
                outputStream.use { it.write(ByteArray(1000)) }
            }
            assertEquals(507, exception.code)
        }
    }

    @Test(timeout = 20_000)
    fun cancelledUploadIsNotCompleted() {
        val isReceiving = CountDownLatch(1)
        val bodies = LinkedBlockingQueue<Result<String>>()
        TestServer { socket, _ ->
            isReceiving.countDown()
            bodies += runCatching { socket.readChunkedBody() }
            socket.respond("201 Created")
        }.use { server ->
            val outputStream = server.resource.putCompat()
            outputStream.write(ByteArray(64 * 1024))
            outputStream.flush()
            isReceiving.await()
            Thread.currentThread().interrupt()
            assertThrows(InterruptedIOException::class.java) {
                outputStream.use { stream -> repeat(1000) { stream.write(ByteArray(64 * 1024)) } }
            }
            Thread.interrupted()
            assertTrue(bodies.take().isFailure)
        }
    }

    @Test(timeout = 20_000)
    fun channelWritesSequentiallyWithoutPatchSupport() {
        val bodies = LinkedBlockingQueue<String>()
        TestServer { socket, _ ->
            bodies += socket.readChunkedBody()
            socket.respond("201 Created")
        }.use { server ->
            FileByteChannel(server.resource, PatchSupport.NONE, false).use { channel ->
                for (text in listOf("hello", "world")) {
                    val buffer = ByteBuffer.wrap(text.toByteArray())
                    channel.write(buffer)
                    assertEquals(0, buffer.remaining())
                }
            }
            assertTrue("helloworld" in bodies.take())
        }
    }

    @Test(timeout = 20_000)
    fun channelReportsServerErrorsAsIOException() {
        TestServer { socket, _ ->
            socket.readChunkedBody()
            socket.respond("403 Forbidden")
        }.use { server ->
            val channel = FileByteChannel(server.resource, PatchSupport.NONE, false)
            channel.write(ByteBuffer.wrap(ByteArray(10)))
            assertThrows(IOException::class.java) { channel.close() }
        }
    }
}
