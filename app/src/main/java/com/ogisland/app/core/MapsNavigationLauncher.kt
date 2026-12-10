package com.ogisland.app.core

import android.content.Context
import android.content.Intent
import android.net.Uri

/** Starts user-entered navigation through public Google Maps URI intents; no location key/SDK is used. */
object MapsNavigationLauncher {
    fun launch(context: Context, destination: String): Boolean {
        val query = destination.trim()
        if (query.isBlank()) return false
        val mapsIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("google.navigation:q=${Uri.encode(query)}&mode=d"),
        ).apply {
            setPackage("com.google.android.apps.maps")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(mapsIntent)
            return true
        } catch (_: Exception) {
            val genericMapIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("geo:0,0?q=${Uri.encode(query)}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return try {
                context.startActivity(Intent.createChooser(genericMapIntent, "Choose a navigation app").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } catch (_: Exception) {
                false
            }
        }
    }
}
