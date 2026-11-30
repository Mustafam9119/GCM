package com.aes.gcm.source

import com.aes.gcm.data.Reading
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray

/**
 * Reads past readings from JugglucoNG's local web server (Nightscout-style API on this phone).
 * In JugglucoNG: Settings > Web server > turn on (port 17580, no SSL, no secret needed locally).
 * Blocking; call it off the main thread.
 */
object JugglucoHistory {

    const val DEFAULT_URL = "http://127.0.0.1:17580"

    /** Fetches up to [count] readings, newest first from the server, returned oldest first. */
    fun fetch(baseUrl: String = DEFAULT_URL, count: Int = 1500): Result<List<Reading>> = runCatching {
        val conn = URL("$baseUrl/api/v1/entries.json?count=$count").openConnection() as HttpURLConnection
        conn.connectTimeout = 3_000
        conn.readTimeout = 10_000
        try {
            val code = conn.responseCode
            if (code != 200) error("JugglucoNG web server answered HTTP $code")
            parse(conn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }

    /** Parses Nightscout entries JSON: [{"date": ms, "sgv": mg/dL, "direction": "Flat"}, ...]. */
    fun parse(json: String): List<Reading> {
        val arr = JSONArray(json)
        val out = ArrayList<Reading>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val type = o.optString("type", "sgv")
            if (type != "sgv") continue
            val time = o.optLong("date", 0L)
            val mgdl = o.optDouble("sgv", Double.NaN)
            if (time <= 0L || mgdl.isNaN() || mgdl < 10.0 || mgdl > 700.0) continue
            val direction = o.optString("direction").takeIf { it.isNotBlank() && it != "NONE" }
            out += Reading(time, mgdl, direction, "juggluco-history")
        }
        out.sortBy { it.timeMs }
        return out
    }
}
