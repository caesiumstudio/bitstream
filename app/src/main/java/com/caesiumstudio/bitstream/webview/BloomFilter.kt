package com.caesiumstudio.bitstream.webview

import java.math.BigInteger
import java.security.MessageDigest

/**
 * Immutable Bloom filter whose membership check is bit-for-bit compatible with the
 * generator in `scripts/build_blocklist.py`.
 *
 * Generator (Python):
 *   h1 = int(md5(domain).hexdigest(), 16)      # full 128-bit digest, big-endian
 *   h2 = int(sha1(domain).hexdigest(), 16)     # full 160-bit digest, big-endian
 *   positions = [(h1 + i*h2) % m for i in range(k)]
 *
 * Any divergence here (digest choice, byte order, modulus) silently breaks domain
 * blocking, so this is covered by BloomFilterTest.
 */
class BloomFilter(
    private val m: Int,          // bit-array size
    private val k: Int,          // number of hash functions
    private val bits: ByteArray  // packed bit array, length ceil(m/8)
) {
    fun mightContain(domain: String): Boolean {
        if (m <= 0 || k <= 0) return false
        val b = domain.toByteArray(Charsets.UTF_8)
        val h1 = BigInteger(1, MessageDigest.getInstance("MD5").digest(b))
        val h2 = BigInteger(1, MessageDigest.getInstance("SHA-1").digest(b))
        val mBig = BigInteger.valueOf(m.toLong())
        for (i in 0 until k) {
            val pos = h1.add(h2.multiply(BigInteger.valueOf(i.toLong())))
                .mod(mBig)
                .toInt()
            if (bits[pos shr 3].toInt() and (1 shl (pos and 7)) == 0) return false
        }
        return true
    }

    companion object {
        /** Build the same bit positions the generator uses, for one domain. */
        fun positionsFor(domain: String, m: Int, k: Int): IntArray {
            val b = domain.toByteArray(Charsets.UTF_8)
            val h1 = BigInteger(1, MessageDigest.getInstance("MD5").digest(b))
            val h2 = BigInteger(1, MessageDigest.getInstance("SHA-1").digest(b))
            val mBig = BigInteger.valueOf(m.toLong())
            return IntArray(k) { i ->
                h1.add(h2.multiply(BigInteger.valueOf(i.toLong()))).mod(mBig).toInt()
            }
        }
    }
}
