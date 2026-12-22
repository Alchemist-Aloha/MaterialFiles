/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.smb.client

import com.hierynomus.security.AEADBlockCipher
import com.hierynomus.security.Cipher
import com.hierynomus.security.DerivationFunction
import com.hierynomus.security.Mac
import com.hierynomus.security.MessageDigest
import com.hierynomus.security.SecurityException
import com.hierynomus.security.SecurityProvider
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.security.jce.JceSecurityProvider

/**
 * Prefers the platform JCE provider (Conscrypt/OpenSSL on Android, SunJCE on JVM) for
 * hardware-accelerated SMB signing and encryption, falling back to BouncyCastle for algorithms
 * missing from the platform provider (such as AESCMAC or AES/CCM on older Android releases).
 */
internal class HybridSmbSecurityProvider(
    private val primary: SecurityProvider = JceSecurityProvider(),
    private val fallback: SecurityProvider = BCSecurityProvider()
) : SecurityProvider {
    override fun getDigest(name: String): MessageDigest =
        try {
            primary.getDigest(name)
        } catch (_: SecurityException) {
            fallback.getDigest(name)
        }

    override fun getMac(name: String): Mac =
        try {
            primary.getMac(name)
        } catch (_: SecurityException) {
            fallback.getMac(name)
        }

    override fun getCipher(name: String): Cipher =
        try {
            primary.getCipher(name)
        } catch (_: SecurityException) {
            fallback.getCipher(name)
        }

    override fun getAEADBlockCipher(name: String): AEADBlockCipher =
        try {
            primary.getAEADBlockCipher(name)
        } catch (_: SecurityException) {
            fallback.getAEADBlockCipher(name)
        }

    override fun getDerivationFunction(name: String): DerivationFunction =
        try {
            primary.getDerivationFunction(name)
        } catch (_: SecurityException) {
            fallback.getDerivationFunction(name)
        }
}
