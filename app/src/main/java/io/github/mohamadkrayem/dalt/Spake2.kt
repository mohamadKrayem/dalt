package io.github.mohamadkrayem.dalt

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Proves to the phone's debugging service that we know the pairing code, without sending it.
 * This is SPAKE2 on edwards25519, exactly as in BoringSSL's spake25519.cc, which Android uses.
 */
class Spake2(private val client: Boolean, password: ByteArray) {
    private val passwordHash = sha512(password)
    private val passwordScalar = littleEndian(passwordHash).mod(L).let { s ->
        // Makes it a multiple of eight, like BoringSSL does.
        (0..2).fold(s) { sum, bit -> if (sum.testBit(bit)) sum + L.shiftLeft(bit) else sum }
    }
    private val secret = BigInteger(512, SecureRandom()).mod(L).shiftLeft(3)

    val message: ByteArray = (BASE * secret + (if (client) M else N) * passwordScalar).encode()

    /** The key both sides share, or null if [theirs] makes no sense. */
    fun key(theirs: ByteArray): ByteArray? {
        val point = Point.decode(theirs) ?: return null
        val shared = ((point + -((if (client) N else M) * passwordScalar)) * secret).encode()
        val names = if (client) listOf(CLIENT, SERVER, message, theirs) else listOf(CLIENT, SERVER, theirs, message)
        val sha = MessageDigest.getInstance("SHA-512")
        for (part in names + listOf(shared, passwordHash)) {
            sha.update(ByteArray(8) { i -> (part.size.toLong() shr 8 * i).toByte() })
            sha.update(part)
        }
        return sha.digest()
    }

    /** A point in extended coordinates: x = X/Z, y = Y/Z, xy = T/Z. */
    class Point(private val x: BigInteger, private val y: BigInteger, private val z: BigInteger, private val t: BigInteger) {
        operator fun plus(o: Point): Point {
            val a = ((y - x) * (o.y - o.x)).mod(P)
            val b = ((y + x) * (o.y + o.x)).mod(P)
            val c = (t * D2 * o.t).mod(P)
            val d = (z * o.z).shiftLeft(1).mod(P)
            val (e, f, g) = Triple(b - a, d - c, d + c)
            val h = b + a
            return Point((e * f).mod(P), (g * h).mod(P), (f * g).mod(P), (e * h).mod(P))
        }

        operator fun unaryMinus() = Point(x.negate().mod(P), y, z, t.negate().mod(P))

        operator fun times(n: BigInteger): Point {
            var sum = affine(BigInteger.ZERO, BigInteger.ONE)
            for (bit in n.bitLength() - 1 downTo 0) {
                sum += sum
                if (n.testBit(bit)) sum += this
            }
            return sum
        }

        fun encode(): ByteArray {
            val inverse = z.modInverse(P)
            val (ax, ay) = (x * inverse).mod(P) to (y * inverse).mod(P)
            val n = if (ax.testBit(0)) ay.setBit(255) else ay
            return ByteArray(32) { n.shiftRight(8 * it).toByte() }
        }

        companion object {
            fun affine(x: BigInteger, y: BigInteger) = Point(x, y, BigInteger.ONE, (x * y).mod(P))

            fun decode(bytes: ByteArray): Point? {
                if (bytes.size != 32) return null
                val n = littleEndian(bytes)
                val y = n.clearBit(255).mod(P)
                val y2 = (y * y).mod(P)
                val x2 = ((y2 - BigInteger.ONE) * (D * y2 + BigInteger.ONE).modInverse(P)).mod(P)
                var x = x2.modPow((P + BigInteger.valueOf(3)).shiftRight(3), P)
                if ((x * x).mod(P) != x2) x = (x * ROOT).mod(P)
                if ((x * x).mod(P) != x2) return null
                return affine(if (x.testBit(0) == n.testBit(255)) x else x.negate().mod(P), y)
            }
        }
    }

    companion object {
        private val CLIENT = "adb pair client\u0000".toByteArray()
        private val SERVER = "adb pair server\u0000".toByteArray()

        private val P = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
        /** The number of points that [BASE] generates. */
        private val L = BigInteger.ONE.shiftLeft(252) + BigInteger("27742317777372353535851937790883648493")
        private val D = (BigInteger.valueOf(-121665) * BigInteger.valueOf(121666).modInverse(P)).mod(P)
        private val D2 = D.shiftLeft(1).mod(P)
        /** A square root of -1. */
        private val ROOT = BigInteger.valueOf(2).modPow((P - BigInteger.ONE).shiftRight(2), P)

        val BASE = Point.decode(ByteArray(32) { if (it == 0) 0x58 else 0x66 })!!
        private val N = Point.affine(
            BigInteger("6e5d004dea6d1a8ac201d18f13c844f59fbf3faeb3731e4410711743b3c51b20", 16),
            BigInteger("78c73b69119a32710d68af06bddcbd3d107246b474feb5997a8e7de30adfe310", 16),
        )
        private val M = Point.affine(
            BigInteger("456f78a904bd9c111e3b32bdd3a72c756c326f25ee4262ab40eef197c563a6c8", 16),
            BigInteger("2ed1ee881b44cfcf538f47a347e3a1515c6b1c13326d62b6add9ddf64b7eda5a", 16),
        )

        private fun sha512(data: ByteArray) = MessageDigest.getInstance("SHA-512").digest(data)
        private fun littleEndian(bytes: ByteArray) = BigInteger(1, bytes.reversedArray())
    }
}
