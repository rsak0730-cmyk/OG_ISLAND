package com.ogisland.app.service

import android.app.Notification
import android.content.ComponentName
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.ogisland.app.core.ActivityCoordinator
import com.ogisland.app.core.MediaSessionMonitor
import com.ogisland.app.model.ActivityKind
import com.ogisland.app.model.IslandActivity

/**
 * Reads notification content only after the user enables Android's notification-listener access.
 * Notification text, keys and actions stay in this process and are never uploaded.
 */
class IslandNotificationListenerService : NotificationListenerService() {
    companion object {
        @Volatile private var connectedService: IslandNotificationListenerService? = null

        fun perform(notificationKey: String, action: NotificationAction): Boolean =
            connectedService?.performAction(notificationKey, action) ?: false
    }

    private var mediaMonitor: MediaSessionMonitor? = null

    override fun onListenerConnected() {
        super.onListenerConnected()
        connectedService = this
        activeNotifications.orEmpty().forEach(::publishNotification)
        mediaMonitor = MediaSessionMonitor(
            this,
            ComponentName(this, IslandNotificationListenerService::class.java),
        ).also(MediaSessionMonitor::start)
    }

    override fun onListenerDisconnected() {
        mediaMonitor?.stop()
        mediaMonitor = null
        if (connectedService === this) connectedService = null
        ActivityCoordinator.removeWhere { it.notificationKey != null }
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        publishNotification(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        ActivityCoordinator.remove(notificationActivityId(sbn.key))
    }

    override fun onDestroy() {
        mediaMonitor?.stop()
        mediaMonitor = null
        if (connectedService === this) connectedService = null
        ActivityCoordinator.removeWhere { it.notificationKey != null }
        super.onDestroy()
    }

    private fun publishNotification(sbn: StatusBarNotification) {
        val notification = sbn.notification ?: return
        val extras = notification.extras ?: Bundle.EMPTY
        val packageName = sbn.packageName
        val title = (extras.getCharSequence(Notification.EXTRA_TITLE)
            ?: extras.getCharSequence(Notification.EXTRA_TITLE_BIG)
            ?: packageName.substringAfterLast('.'))
            .toString()
            .trim()
            .ifBlank { packageName.substringAfterLast('.') }
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
            ?.toString()
            .orEmpty()
            .trim()
        val category = notification.category.orEmpty().lowercase()
        val kind = classify(category, title, text, notification)
        val progressMax = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
        val progressValue = extras.getInt(Notification.EXTRA_PROGRESS, 0)
        val progress = if (progressMax > 0) (progressValue.toFloat() / progressMax).coerceIn(0f, 1f) else null
        // RemoteInput actions need a reply payload; they are not exposed until a real reply UI exists.
        val actions = notification.actions.orEmpty()
            .filter { it.remoteInputs.isNullOrEmpty() }
            .mapNotNull { it.title?.toString()?.takeIf(String::isNotBlank) }
        val icon: Drawable? = runCatching { notification.smallIcon?.loadDrawable(this) }.getOrNull()
        val ongoing = (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0 || !sbn.isClearable
        val id = notificationActivityId(sbn.key)
        ActivityCoordinator.update(
            IslandActivity(
                id = id,
                kind = kind,
                title = title.take(64),
                detail = text.take(128),
                sourcePackage = packageName,
                notificationKey = sbn.key,
                icon = icon,
                progress = progress,
                isPersistent = kind == ActivityKind.CALL || kind == ActivityKind.NAVIGATION,
                isOngoing = ongoing,
                hasContentIntent = notification.contentIntent != null,
                canDismiss = sbn.isClearable,
                actionLabels = actions,
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    private fun classify(category: String, title: String, text: String, notification: Notification): ActivityKind {
        val content = "$title $text".lowercase()
        return when {
            category == "call" -> ActivityKind.CALL
            category == "missed_call" -> ActivityKind.ALERT
            category == "navigation" || category == "transport" -> ActivityKind.NAVIGATION
            category == "progress" && ("transfer" in content || "sharing" in content || "nearby" in content) -> ActivityKind.FILE_TRANSFER
            category == "progress" || "download" in content -> ActivityKind.DOWNLOAD
            "file transfer" in content || "transferring file" in content -> ActivityKind.FILE_TRANSFER
            notification.priority >= Notification.PRIORITY_HIGH -> ActivityKind.ALERT
            else -> ActivityKind.NOTIFICATION
        }
    }

    private fun performAction(key: String, action: NotificationAction): Boolean {
        val notification = runCatching { activeNotifications.orEmpty().firstOrNull { it.key == key }?.notification }.getOrNull()
            ?: return false
        return try {
            when (action) {
                NotificationAction.OPEN -> {
                    val pendingIntent = notification.contentIntent ?: return false
                    pendingIntent.send()
                    true
                }
                NotificationAction.DISMISS -> {
                    cancelNotification(key)
                    true
                }
                NotificationAction.ACCEPT -> invokeMatchingAction(notification, listOf("answer", "accept", "pickup"))
                NotificationAction.DECLINE -> invokeMatchingAction(notification, listOf("decline", "reject", "hang up", "end call"))
                is NotificationAction.NAMED -> invokeMatchingAction(notification, listOf(action.label.lowercase()))
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun invokeMatchingAction(notification: Notification, needles: List<String>): Boolean {
        val action = notification.actions.orEmpty().firstOrNull { candidate ->
            val label = candidate.title?.toString()?.lowercase().orEmpty()
            candidate.remoteInputs.isNullOrEmpty() && label.isNotBlank() && needles.any(label::contains)
        } ?: return false
        action.actionIntent.send()
        return true
    }

    private fun notificationActivityId(key: String) = "notification:$key"
}

sealed interface NotificationAction {
    data object OPEN : NotificationAction
    data object DISMISS : NotificationAction
    data object ACCEPT : NotificationAction
    data object DECLINE : NotificationAction
    data class NAMED(val label: String) : NotificationAction
}
