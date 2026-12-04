package com.mytvhome

import android.content.Context
import android.content.SharedPreferences

/** UI-process preferences. Other processes must not write these (see [Store] for shared state). */
class Prefs(ctx: Context, multiProcessRead: Boolean = false) {
    @Suppress("DEPRECATION")   // read-only use from the :homekey process: re-reads the file when it changed
    private val sp: SharedPreferences = ctx.getSharedPreferences("home",
        if (multiProcessRead) Context.MODE_MULTI_PROCESS else Context.MODE_PRIVATE)

    var order: List<String>
        get() = sp.getString("order", "")!!.split(',').filter { it.isNotBlank() }
        set(v) = sp.edit().putString("order", v.joinToString(",")).apply()

    var hidden: Set<String>
        get() = sp.getStringSet("hidden", null)?.toSet() ?: DEFAULT_HIDDEN
        set(v) = sp.edit().putStringSet("hidden", v).apply()

    var background: String
        get() = sp.getString("bg", "gurudongmar")!!
        set(v) = sp.edit().putString("bg", v).apply()

    var rotateDaily: Boolean
        get() = sp.getBoolean("rotateDaily", false)
        set(v) = sp.edit().putBoolean("rotateDaily", v).apply()

    var transitions: Boolean
        get() = sp.getBoolean("transitions", true)
        set(v) = sp.edit().putBoolean("transitions", v).apply()

    /** Dim the home screen and screensaver from 22:00 to 06:00. */
    var bedtime: Boolean
        get() = sp.getBoolean("bedtime", true)
        set(v) = sp.edit().putBoolean("bedtime", v).apply()

    var weatherJson: String?
        get() = sp.getString("weatherJson", null)
        set(v) = sp.edit().putString("weatherJson", v).apply()

    var airJson: String?
        get() = sp.getString("airJson", null)
        set(v) = sp.edit().putString("airJson", v).apply()

    var weatherAt: Long
        get() = sp.getLong("weatherAt", 0)
        set(v) = sp.edit().putLong("weatherAt", v).apply()

    var sleepPreset: Int
        get() = sp.getInt("sleepPreset", 0)
        set(v) = sp.edit().putInt("sleepPreset", v).apply()

    companion object {
        const val BEDTIME_START = 22
        const val BEDTIME_END = 6
        fun isNight(hour: Int = java.time.LocalTime.now().hour) = hour >= BEDTIME_START || hour < BEDTIME_END
    }
}
