package com.ogisland.app.core

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.app.NotificationManager
import com.ogisland.app.service.IslandNotificationListenerService

object PlatformPermissions {
    fun hasOverlay(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun hasNotificationAccess(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 27) {
            return runCatching {
                val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                notificationManager.isNotificationListenerAccessGranted(
                    ComponentName(context, IslandNotificationListenerService::class.java),
                )
            }.getOrDefault(false)
        }
        val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
        val component = ComponentName(context, IslandNotificationListenerService::class.java).flattenToString()
        return enabled.split(':').any { it.equals(component, ignoreCase = true) }
    }
}
