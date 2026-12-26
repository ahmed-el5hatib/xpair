package com.el5hatib.xpair

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * HMAC-SHA256 for pairing, HKDF for session keys, AES-CTR for the video stream and
 * AES-GCM for control frames. See PROTOCOL.md.
 */
object Crypto {
    private val rng = SecureRandom()

    fun random(n: Int): ByteArray = ByteArray(n).also { rng.nextBytes(it) }

    fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        for (p in parts) mac.update(p)
        return mac.doFinal()
    }

    fun hkdf(secret: ByteArray, salt: ByteArray, info: String, len: Int = 32): ByteArray {
        val prk = hmac(salt, secret)
        val out = ByteArray(len)
        var block = ByteArray(0)
        var pos = 0
        var counter = 1
        while (pos < len) {
            block = hmac(prk, block, info.toByteArray(Charsets.UTF_8), byteArrayOf(counter.toByte()))
            val n = minOf(block.size, len - pos)
            System.arraycopy(block, 0, out, pos, n)
            pos += n
            counter++
        }
        return out
    }

    private fun ctrIv(counter: Long): ByteArray {
        val iv = ByteArray(16)
        for (i in 0 until 8) iv[8 + i] = ((counter ushr (56 - 8 * i)) and 0xFF).toByte()
        return iv
    }

    fun ctr(key: ByteArray, counter: Long, data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/CTR/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ctrIv(counter)))
        return c.doFinal(data)
    }

    fun gcmSeal(key: ByteArray, plain: ByteArray): ByteArray {
        val nonce = random(12)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        return nonce + c.doFinal(plain)
    }

    fun gcmOpen(key: ByteArray, sealed: ByteArray): ByteArray? = try {
        if (sealed.size < 28) {
            null
        } else {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, 12))
            c.doFinal(sealed, 12, sealed.size - 12)
        }
    } catch (e: Exception) {
        null
    }

    fun hex(b: ByteArray): String {
        val sb = StringBuilder(b.size * 2)
        for (x in b) sb.append("%02x".format(x))
        return sb.toString()
    }

    fun unhex(s: String): ByteArray {
        val out = ByteArray(s.length / 2)
        for (i in out.indices) out[i] = s.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        return out
    }
}
