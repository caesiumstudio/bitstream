package com.caesiumstudio.bitstream.webview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.MessageDigest

/**
 * Guards against the (previously real) bug where the Kotlin Bloom filter read hashes
 * differently from the Python generator, so domain blocking silently never matched.
 *
 * This test re-creates a filter exactly the way scripts/build_blocklist.py does, then
 * confirms [BloomFilter.mightContain] finds every inserted domain.
 */
class BloomFilterTest {

    /** Mirror of build_blocklist.py get_hashes(). */
    private fun pythonPositions(domain: String, m: Int, k: Int): IntArray {
        val b = domain.toByteArray(Charsets.UTF_8)
        val h1 = BigInteger(1, MessageDigest.getInstance("MD5").digest(b))
        val h2 = BigInteger(1, MessageDigest.getInstance("SHA-1").digest(b))
        val mBig = BigInteger.valueOf(m.toLong())
        return IntArray(k) { i ->
            h1.add(h2.multiply(BigInteger.valueOf(i.toLong()))).mod(mBig).toInt()
        }
    }

    private fun buildFilter(domains: List<String>, m: Int, k: Int): BloomFilter {
        val bits = ByteArray((m + 7) / 8)
        for (domain in domains) {
            for (pos in pythonPositions(domain, m, k)) {
                bits[pos shr 3] = (bits[pos shr 3].toInt() or (1 shl (pos and 7))).toByte()
            }
        }
        return BloomFilter(m, k, bits)
    }

    @Test
    fun insertedDomainsAreFound() {
        val m = 1_000_003 // prime-ish, like a real filter
        val k = 7
        val blocked = listOf(
            "doubleclick.net",
            "googlesyndication.com",
            "ads.example.com",
            "tracker.evil.test",
            "taboola.com"
        )
        val filter = buildFilter(blocked, m, k)
        for (d in blocked) {
            assertTrue("expected $d to be in the filter", filter.mightContain(d))
        }
    }

    @Test
    fun kotlinPositionsMatchGeneratorPositions() {
        // The real regression: the app's lookup must compute the SAME bit positions
        // the generator wrote. Compare them directly for a sample domain.
        val m = 2_400_000
        val k = 7
        val domain = "googlesyndication.com"
        val expected = pythonPositions(domain, m, k).toList()
        val actual = BloomFilter.positionsFor(domain, m, k).toList()
        assertEquals(expected, actual)
    }

    @Test
    fun unrelatedDomainsAreMostlyNotFound() {
        val m = 1_000_003
        val k = 7
        val filter = buildFilter(listOf("doubleclick.net", "taboola.com"), m, k)
        // With a near-empty filter the false-positive rate is effectively zero.
        assertFalse(filter.mightContain("wikipedia.org"))
        assertFalse(filter.mightContain("github.com"))
    }

    @Test
    fun emptyFilterBlocksNothing() {
        val filter = BloomFilter(0, 0, ByteArray(0))
        assertFalse(filter.mightContain("doubleclick.net"))
    }
}
