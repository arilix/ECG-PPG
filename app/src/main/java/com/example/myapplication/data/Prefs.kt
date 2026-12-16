package com.example.myapplication.data

import android.content.Context

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var windowSec: Int
        get() = sp.getInt("window_sec", 10)
        set(v) = sp.edit().putInt("window_sec", v).apply()
    var lastDeviceAddress: String?
        get() = sp.getString("last_device_addr", null)
        set(v) = sp.edit().putString("last_device_addr", v).apply()
    /** URI folder tujuan salinan rekaman (SAF), null = hanya penyimpanan internal. */
    var exportTreeUri: String?
        get() = sp.getString("export_tree", null)
        set(v) = sp.edit().putString("export_tree", v).apply()
    var googleName: String?
        get() = sp.getString("account_name", null)
        set(v) = sp.edit().putString("account_name", v).apply()
    var googleEmail: String?
        get() = sp.getString("account_email", null)
        set(v) = sp.edit().putString("account_email", v).apply()
    /** Mode tema: AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM (-1), MODE_NIGHT_NO (1), MODE_NIGHT_YES (2). */
    var themeMode: Int
        get() = sp.getInt("theme_mode", androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        set(v) = sp.edit().putInt("theme_mode", v).apply()
}
