package com.netcompss.walight.data

import android.content.Context
import com.netcompss.walight.model.WaFontSize

class WaPreferences(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var isBackgroundMonitorEnabled: Boolean
        get() = prefs.getBoolean(KEY_BG_MONITOR, false)
        set(value) {
            prefs.edit().putBoolean(KEY_BG_MONITOR, value).apply()
        }

    var fontSize: WaFontSize
        get() = WaFontSize.fromStorageKey(prefs.getString(KEY_FONT_SIZE, WaFontSize.NORMAL.storageKey))
        set(value) {
            prefs.edit().putString(KEY_FONT_SIZE, value.storageKey).apply()
        }

    companion object {
        private const val PREFS_NAME = "walight_prefs"
        private const val KEY_BG_MONITOR = "background_monitor_enabled"
        private const val KEY_FONT_SIZE = "font_size"
    }
}
