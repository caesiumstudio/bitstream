package com.caesiumstudio.bitstream.webview

import android.content.Context
import android.webkit.WebResourceResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.DataInputStream

object AdBlocker {

    @Volatile private var loaded = false

    // Bloom filter loaded from blocklist.bin (null until loaded / on failure)
    private var filter: BloomFilter? = null

    // URL substring patterns — fast pre-filter before domain lookup
    private val blockedUrlPatterns = listOf(
        "/ads/", "/ad/", "/adserv", "/adserver", "/adservice",
        "/advertisement", "/advertisements", "/advert/",
        "/banner/", "/banners/", "/popup/", "/popups/",
        "/track/", "/tracker/", "/tracking/",
        "/pixel/", "/beacon/",
        "/sponsored/", "/promo/", "/promotion/",
        "doubleclick.net", "googleadservices.com", "googlesyndication.com",
        "googletagservices.com", "google-analytics.com",
        "adnxs.com", "adsrvr.org", "adform.net",
        "moatads.com", "scorecardresearch.com",
        "rubiconproject.com", "pubmatic.com", "openx.net",
        "taboola.com", "outbrain.com", "revcontent.com",
        "zergnet.com", "mgid.com", "criteo.com",
        "advertising.com", "adobedtm.com",
        "amazon-adsystem.com", "media.net",
        "yieldmanager.com", "yieldmo.com",
        "mopub.com", "chartboost.com", "applovin.com", "ironsrc.com",
        "vungle.com", "inmobi.com", "unity3d.com/ads",
        "?utm_", "&utm_", "?fbclid=", "&fbclid=",
        "?gclid=", "&gclid=", "?dclid=", "&dclid=",
        "wherewindsmeetgame.com",
    )

    suspend fun initialize(context: Context) = withContext(Dispatchers.IO) {
        if (loaded) return@withContext
        try {
            context.assets.open("blocklist.bin").use { input ->
                val dis = DataInputStream(input)
                val m = dis.readInt()
                val k = dis.readInt()
                val byteCount = (m + 7) / 8
                val bits = ByteArray(byteCount)
                dis.readFully(bits)
                filter = BloomFilter(m, k, bits)
            }
            loaded = true
        } catch (e: Exception) {
            // Fall back gracefully — pattern list still works
            filter = null
            loaded = true
        }
    }

    fun shouldBlock(url: String): Boolean {
        if (!loaded) return false
        return try {
            val lower = url.lowercase()

            // 1. Fast substring pattern check
            if (blockedUrlPatterns.any { lower.contains(it) }) return true

            // 2. Bloom filter domain check — walk up hierarchy
            val f = filter
            if (f != null) {
                val host = android.net.Uri.parse(url).host?.lowercase() ?: return false
                val parts = host.split(".")
                for (i in 0 until parts.size - 1) {
                    val domain = parts.drop(i).joinToString(".")
                    if (f.mightContain(domain)) return true
                }
            }
            false
        } catch (e: Exception) {
            false
        }
    }

    fun emptyResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
}
