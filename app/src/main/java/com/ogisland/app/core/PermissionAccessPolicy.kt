package com.ogisland.app.core

/** Privacy-first permission copy and enable requirements, kept pure for regression testing. */
data class PermissionAccessStatus(
    val granted: Boolean,
    val requiredForIsland: Boolean,
    val statusText: String,
    val badgeText: String,
)

object PermissionAccessPolicy {
    fun overlay(granted: Boolean) = PermissionAccessStatus(
        granted = granted,
        requiredForIsland = true,
        statusText = if (granted) "Granted · required for the camera pill" else "Required · opens Android overlay settings",
        badgeText = if (granted) "GRANTED" else "REQUIRED",
    )

    fun notificationAccess(granted: Boolean) = PermissionAccessStatus(
        granted = granted,
        requiredForIsland = false,
        statusText = if (granted) "Granted · local notification and media activities" else "Optional · supported notification actions and media",
        badgeText = if (granted) "GRANTED" else "OPTIONAL",
    )

    fun bluetoothConnect(apiLevel: Int, granted: Boolean): PermissionAccessStatus? =
        if (apiLevel < 31) null else PermissionAccessStatus(
            granted = granted,
            requiredForIsland = false,
            statusText = if (granted) "Granted · connected profiles only, no scanning" else "Optional · never scans for nearby devices",
            badgeText = if (granted) "GRANTED" else "OPTIONAL",
        )

    fun postNotifications(apiLevel: Int, granted: Boolean): PermissionAccessStatus = when {
        apiLevel < 33 -> PermissionAccessStatus(
            granted = true,
            requiredForIsland = false,
            statusText = "Not required on this Android version",
            badgeText = "AVAILABLE",
        )
        granted -> PermissionAccessStatus(
            granted = true,
            requiredForIsland = false,
            statusText = "Granted · optional Android service notification",
            badgeText = "GRANTED",
        )
        else -> PermissionAccessStatus(
            granted = false,
            requiredForIsland = false,
            statusText = "Optional · requested when you enable the island",
            badgeText = "OPTIONAL",
        )
    }

    /** Only the overlay grant is a hard prerequisite; notification and Bluetooth access stay optional. */
    fun canEnableIsland(overlayGranted: Boolean): Boolean = overlayGranted
}
