package com.example.platform.wristband

import android.content.Context

class WristbandOutputSettings(context: Context) {
    private val preferences = context.getSharedPreferences("wristband_output", Context.MODE_PRIVATE)
    var rateHz: Int
        get() = preferences.getInt("rate_hz", 500).takeIf { it in setOf(250, 125, 500, 1000) } ?: 500
        set(value) { require(value in setOf(250, 125, 500, 1000)); preferences.edit().putInt("rate_hz", value).apply() }
}
