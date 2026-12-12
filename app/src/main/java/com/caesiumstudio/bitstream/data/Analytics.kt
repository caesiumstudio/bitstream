package com.caesiumstudio.bitstream.data

import android.content.Context
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Minimal, opt-out usage analytics.
 *
 * Only coarse, non-personal events are sent (screen views, feature usage, visited
 * site *domains*). No account, device identifier, or full URL is transmitted.
 *
 * Call [init] once (e.g. from Application/Activity startup) with a Context so the
 * user's opt-out preference can be honored. Users can disable this entirely via the
 * Settings screen; when disabled, [track] becomes a no-op.
 */
object Analytics {

    private const val ENDPOINT = "https://apporb.net/api/v1/track"
    private const val APP_ID = "bitstream"
    // Public submission token for this app's analytics bucket. This is not a secret
    // (any client ships it); it only namespaces events, it does not authorize reads.
    private const val CODE = "1c34dd8d1eb69c3c66d5824ac7207983317e29b00f6ed7d810801558e0774957"

    private const val PREFS_NAME = "bitstream_analytics"
    private const val KEY_ENABLED = "enabled"

    private val executor = Executors.newSingleThreadExecutor()

    @Volatile
    private var enabled: Boolean = true

    /** Read the persisted opt-out preference. Safe to call multiple times. */
    fun init(context: Context) {
        enabled = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)
    }

    fun isEnabled(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, value: Boolean) {
        enabled = value
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, value).apply()
    }

    /**
     * Fire-and-forget analytics event. No-op when the user has opted out.
     * @param event  snake_case event name
     * @param data   optional primary dimension (plain string)
     * @param param  optional secondary dimension (plain string)
     */
    fun track(event: String, data: String? = null, param: String? = null) {
        if (!enabled) return
        executor.execute {
            try {
                val json = JSONObject().apply {
                    put("appid", APP_ID)
                    put("code", CODE)
                    put("event", event)
                    if (data != null) put("data", data)
                    if (param != null) put("param", param)
                }
                val body = json.toString().toByteArray(Charsets.UTF_8)
                val url = java.net.URL(ENDPOINT)
                val conn = url.openConnection() as java.net.HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.connectTimeout = 8_000
                conn.readTimeout = 8_000
                conn.doOutput = true
                conn.outputStream.use { it.write(body) }
                conn.responseCode // consume response
                conn.disconnect()
            } catch (_: Exception) {
                // fire-and-forget: never surface errors
            }
        }
    }
}
