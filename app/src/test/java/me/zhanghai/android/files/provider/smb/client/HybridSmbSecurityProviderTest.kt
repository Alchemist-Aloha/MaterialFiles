/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.smb.client

import com.hierynomus.security.bc.BCAEADCipherFactory
import com.hierynomus.security.jce.JceAEADCipher
import com.hierynomus.security.jce.JceMac
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridSmbSecurityProviderTest {
    @Test
    fun prefersJceForAcceleratedAlgorithmsAndFallsBackToBcWhenMissing() {
        val provider = HybridSmbSecurityProvider()

        val gcm = provider.getAEADBlockCipher("AES/GCM/NoPadding")
        assertTrue("Expected JceAEADCipher, got ${gcm.javaClass.name}", gcm is JceAEADCipher)

        val hmacSha256 = provider.getMac("HMACSHA256")
        assertTrue("Expected JceMac, got ${hmacSha256.javaClass.name}", hmacSha256 is JceMac)

        for (digestName in listOf("MD4", "MD5", "SHA256", "SHA-256", "SHA-512")) {
            val digest = provider.getDigest(digestName)
            assertNotNull(digest)
            assertTrue("Digest length should be > 0 for $digestName", digest.digestLength > 0)
        }

        assertNotNull(provider.getMac("HMACMD5"))
        assertNotNull(provider.getMac("AESCMAC"))

        val ccm = provider.getAEADBlockCipher("AES/CCM/NoPadding")
        assertNotNull(ccm)
        assertTrue(
            "Expected JCE or BC AEAD cipher for CCM, got ${ccm.javaClass.name}",
            ccm is JceAEADCipher || ccm.javaClass.name.startsWith(BCAEADCipherFactory::class.java.name)
        )

        assertNotNull(provider.getCipher("DES/ECB/NoPadding"))
        assertNotNull(provider.getCipher("RC4"))
        assertNotNull(provider.getDerivationFunction("KDF/Counter/HMACSHA256"))
    }
}
