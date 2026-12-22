/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import com.hierynomus.sshj.transport.cipher.BlockCiphers
import com.hierynomus.sshj.transport.cipher.GcmCipher
import com.hierynomus.sshj.transport.cipher.GcmCiphers
import net.schmizz.keepalive.KeepAliveProvider
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SecurityProfile
import net.schmizz.sshj.common.Factory
import net.schmizz.sshj.common.SSHRuntimeException
import net.schmizz.sshj.common.SecurityUtils
import net.schmizz.sshj.transport.cipher.BlockCipher
import net.schmizz.sshj.transport.cipher.Cipher
import net.schmizz.sshj.transport.mac.MAC
import java.security.GeneralSecurityException
import javax.crypto.Mac
import javax.crypto.ShortBufferException
import javax.crypto.spec.SecretKeySpec

/**
 * SSHJ configuration that prefers the platform default JCE provider (Conscrypt/BoringSSL on
 * Android, SunJCE on JVM) for AES-GCM/AES-CTR/AES-CBC ciphers and SHA-1/SHA-2 HMACs so SSH
 * transport uses hardware acceleration instead of pure-Java BouncyCastle.
 *
 * BouncyCastle remains registered for KEX, host keys, and key file parsing.
 *
 * Legacy algorithms remain enabled because many NAS devices and routers support nothing better.
 */
class SftpSshConfig : DefaultConfig(SecurityProfile.LEGACY) {
    init {
        // Unlike the default heartbeat, this detects when the server is gone.
        keepAliveProvider = KeepAliveProvider.KEEP_ALIVE
    }

    override fun initCipherFactories() {
        setCipherFactories(cachedCipherFactories)
    }

    override fun initMACFactories() {
        setMACFactories(cachedMacFactories)
    }

    private class NativeGcmCipher(
        ivSize: Int,
        authSize: Int,
        keySize: Int,
        algorithm: String,
        private val cipherTransformation: String
    ) : GcmCipher(ivSize, authSize, keySize, algorithm, cipherTransformation) {
        override fun init(mode: Cipher.Mode, key: ByteArray, iv: ByteArray) {
            val resizedKey = resize(key, blockSize)
            val resizedIv = resize(iv, ivSize)
            try {
                val instance = javax.crypto.Cipher.getInstance(cipherTransformation)
                cipher = instance
                initCipher(instance, mode, resizedKey, resizedIv)
                return
            } catch (_: GeneralSecurityException) {
                // Fall back to SSHJ's configured provider (BouncyCastle).
            }
            try {
                val instance = SecurityUtils.getCipher(cipherTransformation)
                cipher = instance
                initCipher(instance, mode, resizedKey, resizedIv)
            } catch (e: GeneralSecurityException) {
                cipher = null
                throw SSHRuntimeException(e)
            }
        }
    }

    private class NativeBlockCipher(
        ivSize: Int,
        keySize: Int,
        algorithm: String,
        private val cipherTransformation: String
    ) : BlockCipher(ivSize, keySize, algorithm, cipherTransformation) {
        override fun init(mode: Cipher.Mode, key: ByteArray, iv: ByteArray) {
            val resizedKey = resize(key, blockSize)
            val resizedIv = resize(iv, ivSize)
            try {
                val instance = javax.crypto.Cipher.getInstance(cipherTransformation)
                cipher = instance
                initCipher(instance, mode, resizedKey, resizedIv)
                return
            } catch (_: GeneralSecurityException) {
                // Fall back to SSHJ's configured provider (BouncyCastle).
            }
            try {
                val instance = SecurityUtils.getCipher(cipherTransformation)
                cipher = instance
                initCipher(instance, mode, resizedKey, resizedIv)
            } catch (e: GeneralSecurityException) {
                cipher = null
                throw SSHRuntimeException(e)
            }
        }
    }

    private class NativeGcmCipherFactory(
        private val name: String,
        private val ivSize: Int,
        private val authSize: Int,
        private val keySizeBits: Int,
        private val algorithm: String,
        private val mode: String
    ) : Factory.Named<Cipher> {
        override fun create(): Cipher =
            NativeGcmCipher(ivSize, authSize, keySizeBits / 8, algorithm, "$algorithm/$mode/NoPadding")

        override fun getName(): String = name

        override fun toString(): String = name
    }

    private class NativeBlockCipherFactory(
        private val name: String,
        private val ivSize: Int,
        private val keySizeBits: Int,
        private val algorithm: String,
        private val mode: String
    ) : Factory.Named<Cipher> {
        override fun create(): Cipher =
            NativeBlockCipher(ivSize, keySizeBits / 8, algorithm, "$algorithm/$mode/NoPadding")

        override fun getName(): String = name

        override fun toString(): String = name
    }

    private class NativeMac(
        private val algorithm: String,
        private val bsize: Int,
        private val defbsize: Int,
        private val etm: Boolean
    ) : MAC {
        private val tmp = ByteArray(defbsize)
        private lateinit var mac: Mac

        override fun init(key: ByteArray) {
            val trimmedKey = if (key.size > defbsize) key.copyOf(defbsize) else key
            val secretKey = SecretKeySpec(trimmedKey, algorithm)
            try {
                val instance = Mac.getInstance(algorithm)
                instance.init(secretKey)
                mac = instance
                return
            } catch (_: GeneralSecurityException) {
                // Fall back to SSHJ's configured provider (BouncyCastle).
            }
            try {
                val instance = SecurityUtils.getMAC(algorithm)
                instance.init(secretKey)
                mac = instance
            } catch (e: GeneralSecurityException) {
                throw SSHRuntimeException(e)
            }
        }

        override fun getBlockSize(): Int = bsize

        override fun isEtm(): Boolean = etm

        override fun update(i: Long) {
            tmp[0] = (i ushr 24).toByte()
            tmp[1] = (i ushr 16).toByte()
            tmp[2] = (i ushr 8).toByte()
            tmp[3] = i.toByte()
            update(tmp, 0, 4)
        }

        override fun update(foo: ByteArray) {
            mac.update(foo, 0, foo.size)
        }

        override fun update(foo: ByteArray, s: Int, l: Int) {
            mac.update(foo, s, l)
        }

        override fun doFinal(): ByteArray = resizeToHashSize(mac.doFinal())

        override fun doFinal(input: ByteArray): ByteArray = resizeToHashSize(mac.doFinal(input))

        override fun doFinal(buf: ByteArray, offset: Int) {
            try {
                if (bsize != defbsize) {
                    mac.doFinal(tmp, 0)
                    System.arraycopy(tmp, 0, buf, offset, bsize)
                } else {
                    mac.doFinal(buf, offset)
                }
            } catch (e: ShortBufferException) {
                throw SSHRuntimeException(e)
            }
        }

        private fun resizeToHashSize(buf: ByteArray): ByteArray =
            if (bsize == defbsize) buf else buf.copyOf(bsize)
    }

    private class NativeMacFactory(
        private val name: String,
        private val algorithm: String,
        private val bsize: Int,
        private val defbsize: Int,
        private val etm: Boolean
    ) : Factory.Named<MAC> {
        override fun create(): MAC = NativeMac(algorithm, bsize, defbsize, etm)

        override fun getName(): String = name

        override fun toString(): String = name
    }

    companion object {
        private val cachedCipherFactories: List<Factory.Named<Cipher>> by lazy {
            val preferred = listOf<Factory.Named<Cipher>>(
                NativeGcmCipherFactory(
                    "aes128-gcm@openssh.com", 12, 16, 128, "AES", GcmCiphers.GALOIS_COUNTER_MODE
                ),
                NativeGcmCipherFactory(
                    "aes256-gcm@openssh.com", 12, 16, 256, "AES", GcmCiphers.GALOIS_COUNTER_MODE
                ),
                NativeBlockCipherFactory(
                    "aes128-ctr", 16, 128, "AES", BlockCiphers.COUNTER_MODE
                ),
                NativeBlockCipherFactory(
                    "aes256-ctr", 16, 256, "AES", BlockCiphers.COUNTER_MODE
                ),
                NativeBlockCipherFactory(
                    "aes192-ctr", 16, 192, "AES", BlockCiphers.COUNTER_MODE
                ),
                NativeBlockCipherFactory(
                    "aes128-cbc", 16, 128, "AES", BlockCiphers.CIPHER_BLOCK_CHAINING_MODE
                ),
                NativeBlockCipherFactory(
                    "aes256-cbc", 16, 256, "AES", BlockCiphers.CIPHER_BLOCK_CHAINING_MODE
                ),
                NativeBlockCipherFactory(
                    "aes192-cbc", 16, 192, "AES", BlockCiphers.CIPHER_BLOCK_CHAINING_MODE
                )
            ).filter(::testCipherFactory)
            val preferredNames = preferred.mapTo(mutableSetOf()) { it.name }
            val fallback = DefaultConfig(SecurityProfile.LEGACY).cipherFactories.filter { it.name !in preferredNames }
            preferred + fallback
        }

        private val cachedMacFactories: List<Factory.Named<MAC>> by lazy {
            val preferred = listOf<Factory.Named<MAC>>(
                NativeMacFactory("hmac-sha2-256-etm@openssh.com", "HmacSHA256", 32, 32, true),
                NativeMacFactory("hmac-sha2-512-etm@openssh.com", "HmacSHA512", 64, 64, true),
                NativeMacFactory("hmac-sha2-256", "HmacSHA256", 32, 32, false),
                NativeMacFactory("hmac-sha2-512", "HmacSHA512", 64, 64, false),
                NativeMacFactory("hmac-sha1-etm@openssh.com", "HmacSHA1", 20, 20, true),
                NativeMacFactory("hmac-sha1", "HmacSHA1", 20, 20, false)
            ).filter(::testMacFactory)
            val preferredNames = preferred.mapTo(mutableSetOf()) { it.name }
            val fallback = DefaultConfig(SecurityProfile.LEGACY).macFactories.filter { it.name !in preferredNames }
            preferred + fallback
        }

        private fun resize(data: ByteArray, size: Int): ByteArray =
            if (data.size > size) data.copyOf(size) else data

        private fun testCipherFactory(factory: Factory.Named<Cipher>): Boolean {
            return try {
                val enc = factory.create()
                val dec = factory.create()
                val key = ByteArray(enc.blockSize) { it.toByte() }
                val iv = ByteArray(enc.ivSize) { (it + 1).toByte() }
                enc.init(Cipher.Mode.Encrypt, key, iv)
                dec.init(Cipher.Mode.Decrypt, key, iv)
                val tagSize = enc.authenticationTagSize
                if (tagSize > 0) {
                    // Run two consecutive AEAD packets to verify counter increment and re-init.
                    for (seq in 0..1) {
                        val plaintext = ByteArray(16) { (seq * 31 + it).toByte() }
                        val packet = ByteArray(4 + plaintext.size + tagSize)
                        packet[3] = plaintext.size.toByte()
                        System.arraycopy(plaintext, 0, packet, 4, plaintext.size)
                        enc.updateAAD(packet, 0, 4)
                        enc.update(packet, 4, plaintext.size)
                        dec.updateAAD(packet, 0, 4)
                        dec.update(packet, 4, plaintext.size)
                        val decrypted = packet.copyOfRange(4, 4 + plaintext.size)
                        if (!decrypted.contentEquals(plaintext)) {
                            return false
                        }
                    }
                } else {
                    val plaintext = ByteArray(32) { it.toByte() }
                    val buf = plaintext.copyOf()
                    enc.update(buf, 0, buf.size)
                    dec.update(buf, 0, buf.size)
                    if (!buf.contentEquals(plaintext)) {
                        return false
                    }
                }
                true
            } catch (_: Exception) {
                false
            }
        }

        private fun testMacFactory(factory: Factory.Named<MAC>): Boolean {
            return try {
                val mac = factory.create()
                mac.init(ByteArray(mac.blockSize) { it.toByte() })
                mac.update(1L)
                mac.update(ByteArray(16) { it.toByte() })
                mac.doFinal().size == mac.blockSize
            } catch (_: Exception) {
                false
            }
        }
    }
}
