package com.mytvhome

import android.content.Context
import android.content.SharedPreferences

class Prefs(ctx: Context) {
    private val sp: SharedPreferences = ctx.getSharedPreferences("home", Context.MODE_PRIVATE)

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

    var weatherJson: String?
        get() = sp.getString("weatherJson", null)
        set(v) = sp.edit().putString("weatherJson", v).apply()

    var weatherAt: Long
        get() = sp.getLong("weatherAt", 0)
        set(v) = sp.edit().putLong("weatherAt", v).apply()
}
