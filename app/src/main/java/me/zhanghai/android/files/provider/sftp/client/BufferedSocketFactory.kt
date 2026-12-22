/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.nio.channels.SocketChannel
import javax.net.SocketFactory

/**
 * SocketFactory that tunes TCP options (TCP_NODELAY, larger send/receive buffers) and buffers
 * reads to avoid per-header recv() syscalls in SSHJ's Reader loop.
 */
internal class BufferedSocketFactory(
    private val delegate: SocketFactory = getDefault()
) : SocketFactory() {
    override fun createSocket(): Socket = TunedSocket(delegate.createSocket())

    override fun createSocket(host: String, port: Int): Socket =
        TunedSocket(delegate.createSocket(host, port))

    override fun createSocket(
        host: String,
        port: Int,
        localHost: InetAddress,
        localPort: Int
    ): Socket = TunedSocket(delegate.createSocket(host, port, localHost, localPort))

    override fun createSocket(host: InetAddress, port: Int): Socket =
        TunedSocket(delegate.createSocket(host, port))

    override fun createSocket(
        address: InetAddress,
        port: Int,
        localAddress: InetAddress,
        localPort: Int
    ): Socket = TunedSocket(delegate.createSocket(address, port, localAddress, localPort))

    private class TunedSocket(
        private val delegate: Socket
    ) : Socket() {
        private val streamLock = Any()
        private var bufferedInputStream: InputStream? = null

        init {
            applySocketOptions()
        }

        private fun applySocketOptions() {
            try {
                delegate.tcpNoDelay = true
            } catch (_: SocketException) {
            }
            try {
                delegate.receiveBufferSize = SOCKET_BUFFER_SIZE
            } catch (_: SocketException) {
            }
            try {
                delegate.sendBufferSize = SOCKET_BUFFER_SIZE
            } catch (_: SocketException) {
            }
        }

        private fun applyNoDelay() {
            try {
                delegate.tcpNoDelay = true
            } catch (_: SocketException) {
            }
        }

        @Throws(IOException::class)
        override fun connect(endpoint: SocketAddress) {
            applySocketOptions()
            delegate.connect(endpoint)
            applyNoDelay()
        }

        @Throws(IOException::class)
        override fun connect(endpoint: SocketAddress, timeout: Int) {
            applySocketOptions()
            delegate.connect(endpoint, timeout)
            applyNoDelay()
        }

        @Throws(IOException::class)
        override fun bind(bindpoint: SocketAddress?) {
            delegate.bind(bindpoint)
        }

        @Throws(IOException::class)
        override fun getInputStream(): InputStream =
            synchronized(streamLock) {
                bufferedInputStream
                    ?: BufferedInputStream(delegate.getInputStream(), INPUT_BUFFER_SIZE)
                        .also { bufferedInputStream = it }
            }

        @Throws(IOException::class)
        override fun getOutputStream(): OutputStream = delegate.getOutputStream()

        @Throws(IOException::class)
        override fun close() {
            delegate.close()
        }

        @Throws(IOException::class)
        override fun shutdownInput() {
            delegate.shutdownInput()
        }

        @Throws(IOException::class)
        override fun shutdownOutput() {
            delegate.shutdownOutput()
        }

        override fun getInetAddress(): InetAddress? = delegate.inetAddress

        override fun getLocalAddress(): InetAddress = delegate.localAddress

        override fun getPort(): Int = delegate.port

        override fun getLocalPort(): Int = delegate.localPort

        override fun getRemoteSocketAddress(): SocketAddress? = delegate.remoteSocketAddress

        override fun getLocalSocketAddress(): SocketAddress? = delegate.localSocketAddress

        override fun getChannel(): SocketChannel? = delegate.channel

        @Throws(SocketException::class)
        override fun setTcpNoDelay(on: Boolean) {
            delegate.tcpNoDelay = on
        }

        @Throws(SocketException::class)
        override fun getTcpNoDelay(): Boolean = delegate.tcpNoDelay

        @Throws(SocketException::class)
        override fun setSoLinger(on: Boolean, linger: Int) {
            delegate.setSoLinger(on, linger)
        }

        @Throws(SocketException::class)
        override fun getSoLinger(): Int = delegate.soLinger

        @Throws(IOException::class)
        override fun sendUrgentData(data: Int) {
            delegate.sendUrgentData(data)
        }

        @Throws(SocketException::class)
        override fun setOOBInline(on: Boolean) {
            delegate.oobInline = on
        }

        @Throws(SocketException::class)
        override fun getOOBInline(): Boolean = delegate.oobInline

        @Throws(SocketException::class)
        override fun setSoTimeout(timeout: Int) {
            delegate.soTimeout = timeout
        }

        @Throws(SocketException::class)
        override fun getSoTimeout(): Int = delegate.soTimeout

        @Throws(SocketException::class)
        override fun setSendBufferSize(size: Int) {
            delegate.sendBufferSize = size
        }

        @Throws(SocketException::class)
        override fun getSendBufferSize(): Int = delegate.sendBufferSize

        @Throws(SocketException::class)
        override fun setReceiveBufferSize(size: Int) {
            delegate.receiveBufferSize = size
        }

        @Throws(SocketException::class)
        override fun getReceiveBufferSize(): Int = delegate.receiveBufferSize

        @Throws(SocketException::class)
        override fun setKeepAlive(on: Boolean) {
            delegate.keepAlive = on
        }

        @Throws(SocketException::class)
        override fun getKeepAlive(): Boolean = delegate.keepAlive

        @Throws(SocketException::class)
        override fun setTrafficClass(tc: Int) {
            delegate.trafficClass = tc
        }

        @Throws(SocketException::class)
        override fun getTrafficClass(): Int = delegate.trafficClass

        @Throws(SocketException::class)
        override fun setReuseAddress(on: Boolean) {
            delegate.reuseAddress = on
        }

        @Throws(SocketException::class)
        override fun getReuseAddress(): Boolean = delegate.reuseAddress

        override fun isConnected(): Boolean = delegate.isConnected

        override fun isBound(): Boolean = delegate.isBound

        override fun isClosed(): Boolean = delegate.isClosed

        override fun isInputShutdown(): Boolean = delegate.isInputShutdown

        override fun isOutputShutdown(): Boolean = delegate.isOutputShutdown

        override fun setPerformancePreferences(connectionTime: Int, latency: Int, bandwidth: Int) {
            delegate.setPerformancePreferences(connectionTime, latency, bandwidth)
        }

        override fun toString(): String = delegate.toString()
    }

    companion object {
        private const val SOCKET_BUFFER_SIZE = 1024 * 1024
        private const val INPUT_BUFFER_SIZE = 256 * 1024
    }
}
