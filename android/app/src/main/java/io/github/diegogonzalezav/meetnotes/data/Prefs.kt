package io.github.diegogonzalezav.meetnotes.data

import android.content.Context
import android.content.SharedPreferences

/** User settings. Stored only on the phone. */
object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(context: Context) {
        sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    }

    /** e.g. https://meetnotes.tail1234.ts.net */
    var serverUrl: String
        get() = sp.getString("serverUrl", "") ?: ""
        set(v) = sp.edit().putString("serverUrl", v.trim().trimEnd('/')).apply()

    /** true = upload only on Wi-Fi; false = Wi-Fi or mobile data. */
    var wifiOnly: Boolean
        get() = sp.getBoolean("wifiOnly", true)
        set(v) = sp.edit().putBoolean("wifiOnly", v).apply()

    /** Opus bit rate in bits per second (mono, 16 kHz). */
    var bitrate: Int
        get() = sp.getInt("bitrate", 24_000)
        set(v) = sp.edit().putInt("bitrate", v).apply()

    /** auto | en | es */
    var defaultLang: String
        get() = sp.getString("defaultLang", "auto") ?: "auto"
        set(v) = sp.edit().putString("defaultLang", v).apply()

    /** forever | 30d | after_upload */
    var keepAudio: String
        get() = sp.getString("keepAudio", "forever") ?: "forever"
        set(v) = sp.edit().putString("keepAudio", v).apply()
}
