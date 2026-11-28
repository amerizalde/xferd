package dev.xferd.server

import android.content.Context
import android.content.SharedPreferences

class Prefs(ctx: Context) {
    private val sp: SharedPreferences = ctx.getSharedPreferences("xferd", Context.MODE_PRIVATE)

    var port: Int
        get() = sp.getInt("port", DEFAULT_PORT)
        set(v) {
            if (v in 1..65535) sp.edit().putInt("port", v).apply()
        }

    var showStats: Boolean
        get() = sp.getBoolean("showStats", true)
        set(v) {
            sp.edit().putBoolean("showStats", v).apply()
        }

    fun saveStats(json: String, ts: Long) {
        sp.edit().putString("statsJson", json).putLong("statsTs", ts).apply()
    }

    fun statsJson(): String? = sp.getString("statsJson", null)

    fun statsTs(): Long = sp.getLong("statsTs", 0L)

    companion object {
        const val DEFAULT_PORT = 4445
    }
}
