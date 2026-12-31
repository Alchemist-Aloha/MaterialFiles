/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import me.zhanghai.android.files.provider.webdav.client.AccessTokenAuthentication
import me.zhanghai.android.files.provider.webdav.client.NoneAuthentication
import me.zhanghai.android.files.provider.webdav.client.Protocol
import me.zhanghai.android.files.storage.FtpServer
import me.zhanghai.android.files.storage.SftpServer
import me.zhanghai.android.files.storage.SmbServer
import me.zhanghai.android.files.storage.WebDavServer
import org.junit.Assert.assertEquals
import org.junit.Test
import me.zhanghai.android.files.provider.ftp.client.Authority as FtpAuthority
import me.zhanghai.android.files.provider.ftp.client.Mode as FtpMode
import me.zhanghai.android.files.provider.ftp.client.Protocol as FtpProtocol
import me.zhanghai.android.files.provider.sftp.client.Authority as SftpAuthority
import me.zhanghai.android.files.provider.sftp.client.PasswordAuthentication as SftpPasswordAuthentication
import me.zhanghai.android.files.provider.sftp.client.PublicKeyAuthentication as SftpPublicKeyAuthentication
import me.zhanghai.android.files.provider.smb.client.Authority as SmbAuthority
import me.zhanghai.android.files.provider.webdav.client.Authority as WebDavAuthority
import me.zhanghai.android.files.provider.webdav.client.PasswordAuthentication as WebDavPasswordAuthentication

class SettingsBackupTest {
    @Test
    fun removesFtpAndSmbPasswords() {
        val ftpAuthority =
            FtpAuthority(FtpProtocol.FTP, "host", 21, "user", FtpMode.PASSIVE, "UTF-8")
        val ftp = FtpServer(1L, "name", ftpAuthority, "secret", "path").withoutSecrets()
            as FtpServer
        assertEquals("", ftp.password)
        assertEquals(
            listOf(1L, "name", ftpAuthority, "path"),
            listOf(ftp.id, ftp.customName, ftp.authority, ftp.relativePath)
        )
        val smbAuthority = SmbAuthority("host", 445, "user", "domain")
        val smb = SmbServer(2L, "name", smbAuthority, "secret", "path").withoutSecrets()
            as SmbServer
        assertEquals("", smb.password)
        assertEquals(
            listOf(2L, "name", smbAuthority, "path"),
            listOf(smb.id, smb.customName, smb.authority, smb.relativePath)
        )
    }

    @Test
    fun removesSftpSecretsAndKeepsAuthenticationType() {
        val authority = SftpAuthority("host", 22, "user")
        for ((authentication, expected) in listOf(
            SftpPasswordAuthentication("secret") to SftpPasswordAuthentication(""),
            SftpPublicKeyAuthentication("secret", "secret") to SftpPublicKeyAuthentication("", null)
        )) {
            val server = SftpServer(1L, "name", authority, authentication, "path").withoutSecrets()
                as SftpServer
            assertEquals(expected, server.authentication)
            assertEquals(
                listOf(1L, "name", authority, "path"),
                listOf(server.id, server.customName, server.authority, server.relativePath)
            )
        }
    }

    @Test
    fun removesWebDavSecretsAndKeepsAuthenticationType() {
        val authority = WebDavAuthority(Protocol.DAVS, "host", 443, "user")
        for ((authentication, expected) in listOf(
            NoneAuthentication to NoneAuthentication,
            WebDavPasswordAuthentication("secret") to WebDavPasswordAuthentication(""),
            AccessTokenAuthentication("secret") to AccessTokenAuthentication("")
        )) {
            val server = WebDavServer(1L, "name", authority, authentication, "path")
                .withoutSecrets() as WebDavServer
            assertEquals(expected, server.authentication)
            assertEquals(
                listOf(1L, "name", authority, "path"),
                listOf(server.id, server.customName, server.authority, server.relativePath)
            )
        }
    }
}
