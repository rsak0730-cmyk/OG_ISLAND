package com.ogisland.app.core

import android.content.Context
import android.content.SharedPreferences

object IslandRuntime {
    private const val PREFS = "og_island_runtime"
    private const val KEY_ENABLED = "overlay_enabled"

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
