package dev.xferd.server

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Donation stats (SPEC §7). Public chain data only — mempool.space reveals
 * this device's IP to a public block explorer, so the feature has a settings
 * opt-out (default: on). No server-side component, no accounts.
 */
object Donation {
    const val ADDRESS = "1Ha8NJwpzKn3dWnSvKYmK42wpcudrgGPjX"
    private const val ENDPOINT = "https://mempool.space/api/address/"

    class Stats(val balanceBtc: Double, val txCount: Int)

    fun fetch(): Stats {
        val conn = URL(ENDPOINT + ADDRESS).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.requestMethod = "GET"
        conn.setRequestProperty("User-Agent", "xferd/${BuildConfig.VERSION_NAME}")
        try {
            conn.connect()
            check(conn.responseCode == 200) { "http ${conn.responseCode}" }
            val body = conn.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)
            val chain = JSONObject(body).getJSONObject("chain_stats")
            val funded = chain.getLong("funded_txo_sum")
            val spent = chain.getLong("spent_txo_sum")
            val tx = chain.getInt("tx_count")
            return Stats((funded - spent) / 1e8, tx)
        } finally {
            conn.disconnect()
        }
    }

    fun toJson(s: Stats): String =
        JSONObject().put("b", s.balanceBtc).put("tx", s.txCount).toString()

    fun fromJson(s: String): Stats? = try {
        val o = JSONObject(s)
        Stats(o.getDouble("b"), o.getInt("tx"))
    } catch (t: Throwable) {
        null
    }
}
