/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.smb.client

import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.common.SMBRuntimeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

class ClientTest {
    @Test
    fun idleConnectionIsNotClosedBySocketTimeout() {
        assertEquals(0, Client.config.soTimeout)
    }

    @Test(timeout = 20_000)
    fun unresponsiveServerDoesNotBlockOtherServers() {
        Client.authenticator = object : Authenticator {
            override fun getPassword(authority: Authority): String = "password"
        }
        val localhost = InetAddress.getByName("127.0.0.1")
        val closedPort = ServerSocket(0, 1, localhost).use { it.localPort }
        ServerSocket(0, 1, localhost).use { server ->
            val blocked = thread(isDaemon = true) {
                try {
                    Client.getPathInformation(TestPath(server.localPort), false)
                } catch (_: ClientException) {
                    // Expected once the socket is closed.
                }
            }
            // Accept the connection, but never answer.
            server.accept().use {
                it.getInputStream().read()
                val startMillis = System.currentTimeMillis()
                assertThrows(ClientException::class.java) {
                    Client.getPathInformation(TestPath(closedPort), false)
                }
                assertTrue(System.currentTimeMillis() - startMillis < 10_000)
                assertTrue(blocked.isAlive)
            }
        }
    }

    @Test
    fun onlyConnectionFailuresDropTheSession() {
        fun apiException(status: NtStatus) =
            SMBApiException(status.value, SMB2MessageCommandCode.SMB2_READ, null)
        assertTrue(SMBRuntimeException("DiskShare has already been closed").isConnectionFailure)
        assertTrue(SMBRuntimeException(TimeoutException()).isConnectionFailure)
        assertTrue(apiException(NtStatus.STATUS_USER_SESSION_DELETED).isConnectionFailure)
        assertFalse(apiException(NtStatus.STATUS_ACCESS_DENIED).isConnectionFailure)
    }

    private class TestPath(port: Int) : Client.Path {
        override val authority = Authority("127.0.0.1", port, "user", null)
        override val sharePath = Client.Path.SharePath("share", "file")
        override fun resolve(other: String): Client.Path = throw UnsupportedOperationException()
    }
}
