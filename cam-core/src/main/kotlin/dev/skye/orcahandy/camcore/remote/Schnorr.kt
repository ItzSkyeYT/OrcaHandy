package dev.skye.orcahandy.camcore.remote

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * BIP-340 Schnorr signatures over secp256k1, which Nostr relays require on every event. Plain
 * Kotlin on BigInteger: a few signatures a minute need nothing faster, and no native library.
 *
 * Keys here are throwaway: OrcaHandy and Cam make a new one per session. Who may talk is decided
 * by the encryption with the pairing secret ([RemoteRoom]), not by these keys.
 */
object Schnorr {
    private val P = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F", 16)
    private val N = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141", 16)
    private val G = Point(
        BigInteger("79BE667EF9DCBBAC55A06295CE870B07029BFCDB2DCE28D959F2815B16F81798", 16),
        BigInteger("483ADA7726A3C4655DA4FBFC0E1108A8FD17B448A68554199C47D08FFB10D4B8", 16),
    )
    private val TWO = BigInteger.valueOf(2)
    private val THREE = BigInteger.valueOf(3)
    private val SEVEN = BigInteger.valueOf(7)
    private val random = SecureRandom()

    private data class Point(val x: BigInteger, val y: BigInteger)

    private fun add(a: Point?, b: Point?): Point? {
        if (a == null) return b
        if (b == null) return a
        if (a.x == b.x && a.y != b.y) return null
        val lambda = if (a == b) {
            THREE.multiply(a.x.pow(2)).multiply(TWO.multiply(a.y).modInverse(P)).mod(P)
        } else {
            b.y.subtract(a.y).multiply(b.x.subtract(a.x).modInverse(P)).mod(P)
        }
        val x = lambda.pow(2).subtract(a.x).subtract(b.x).mod(P)
        return Point(x, lambda.multiply(a.x.subtract(x)).subtract(a.y).mod(P))
    }

    private fun multiply(point: Point, scalar: BigInteger): Point? {
        var result: Point? = null
        var addend: Point? = point
        for (i in 0 until scalar.bitLength()) {
            if (scalar.testBit(i)) result = add(result, addend)
            addend = add(addend, addend)
        }
        return result
    }

    private fun liftX(x: BigInteger): Point? {
        if (x >= P) return null
        val c = x.pow(3).add(SEVEN).mod(P)
        val y = c.modPow(P.add(BigInteger.ONE).divide(BigInteger.valueOf(4)), P)
        if (y.modPow(TWO, P) != c) return null
        return Point(x, if (y.testBit(0)) P.subtract(y) else y)
    }

    private fun bytes32(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        return when {
            raw.size == 32 -> raw
            raw.size > 32 -> raw.copyOfRange(raw.size - 32, raw.size)
            else -> ByteArray(32 - raw.size) + raw
        }
    }

    private fun int(bytes: ByteArray) = BigInteger(1, bytes)

    private fun taggedHash(tag: String, vararg parts: ByteArray): ByteArray {
        val tagHash = MessageDigest.getInstance("SHA-256").digest(tag.toByteArray())
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(tagHash)
        digest.update(tagHash)
        parts.forEach(digest::update)
        return digest.digest()
    }

    /** A new secret key (32 bytes). */
    fun newSecretKey(): ByteArray {
        while (true) {
            val key = ByteArray(32).also(random::nextBytes)
            val d = int(key)
            if (d.signum() > 0 && d < N) return key
        }
    }

    /** The x-only public key (32 bytes) of [secretKey]. */
    fun publicKey(secretKey: ByteArray): ByteArray {
        val d = int(secretKey)
        require(d.signum() > 0 && d < N) { "not a secret key" }
        return bytes32(multiply(G, d)!!.x)
    }

    /** Signs a 32-byte [message]; [auxRand] is fresh randomness (tests pass the BIP's own). */
    fun sign(message: ByteArray, secretKey: ByteArray, auxRand: ByteArray = ByteArray(32).also(random::nextBytes)): ByteArray {
        require(message.size == 32 && auxRand.size == 32)
        val d0 = int(secretKey)
        require(d0.signum() > 0 && d0 < N) { "not a secret key" }
        val p = multiply(G, d0)!!
        val d = if (p.y.testBit(0)) N.subtract(d0) else d0
        val t = bytes32(d).zip(taggedHash("BIP0340/aux", auxRand).toList()) { a, b -> (a.toInt() xor b.toInt()).toByte() }.toByteArray()
        val px = bytes32(p.x)
        val k0 = int(taggedHash("BIP0340/nonce", t, px, message)).mod(N)
        require(k0.signum() != 0)
        val r = multiply(G, k0)!!
        val k = if (r.y.testBit(0)) N.subtract(k0) else k0
        val rx = bytes32(r.x)
        val e = int(taggedHash("BIP0340/challenge", rx, px, message)).mod(N)
        return rx + bytes32(k.add(e.multiply(d)).mod(N))
    }

    /** True when [signature] is [publicKey]'s signature of [message]. */
    fun verify(message: ByteArray, publicKey: ByteArray, signature: ByteArray): Boolean {
        if (message.size != 32 || publicKey.size != 32 || signature.size != 64) return false
        val p = liftX(int(publicKey)) ?: return false
        val r = int(signature.copyOfRange(0, 32))
        val s = int(signature.copyOfRange(32, 64))
        if (r >= P || s >= N) return false
        val e = int(taggedHash("BIP0340/challenge", signature.copyOfRange(0, 32), publicKey, message)).mod(N)
        val point = add(multiply(G, s), multiply(p, N.subtract(e))) ?: return false
        return !point.y.testBit(0) && point.x == r
    }
}
