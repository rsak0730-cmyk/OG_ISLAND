package com.ogisland.app.service

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.ogisland.app.core.ActivityCoordinator
import com.ogisland.app.core.ActivityHistoryStore
import com.ogisland.app.core.DownloadManagerActivityMonitor
import com.ogisland.app.core.MediaSessionMonitor
import com.ogisland.app.model.ActivityKind
import com.ogisland.app.model.IslandActivity
import com.ogisland.app.model.NotificationInputAction

/**
 * Reads notification content only after the user enables Android's notification-listener access.
 * Notification text, keys and actions stay in this process and are never uploaded.
 */
class IslandNotificationListenerService : NotificationListenerService() {
    companion object {
        @Volatile private var connectedService: IslandNotificationListenerService? = null

        fun perform(notificationKey: String, action: NotificationAction): Boolean =
            connectedService?.performAction(notificationKey, action) ?: false

        fun sendRemoteInput(notificationKey: String, actionIndex: Int, resultKey: String, text: String): Boolean =
            connectedService?.performRemoteInput(notificationKey, actionIndex, resultKey, text) ?: false
    }

    private var mediaMonitor: MediaSessionMonitor? = null
    private val notificationCache = LinkedHashMap<String, StatusBarNotification>()
    private val historyObserver = object : ActivityCoordinator.Observer {
        override fun onActivitiesChanged(activities: List<IslandActivity>) {
            ActivityHistoryStore.recordSnapshot(this@IslandNotificationListenerService, activities)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        connectedService = this
        ActivityCoordinator.observe(historyObserver)
        notificationCache.clear()
        activeNotifications.orEmpty().forEach { notificationCache[it.key] = it }
        refreshAllNotifications()
        mediaMonitor = MediaSessionMonitor(
            this,
            ComponentName(this, IslandNotificationListenerService::class.java),
        ).also(MediaSessionMonitor::start)
    }

    override fun onListenerDisconnected() {
        mediaMonitor?.stop()
        mediaMonitor = null
        notificationCache.clear()
        ActivityCoordinator.removeObserver(historyObserver)
        if (connectedService === this) connectedService = null
        ActivityCoordinator.removeWhere { it.notificationKey != null }
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val previousGroupKey = notificationCache[sbn.key]?.let(::notificationGroupKey)
        notificationCache[sbn.key] = sbn
        val currentGroupKey = notificationGroupKey(sbn)
        if (previousGroupKey != currentGroupKey) refreshGroup(previousGroupKey)
        refreshGroup(currentGroupKey)
        if (currentGroupKey == null) publishNotification(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        val groupKey = notificationGroupKey(sbn)
        notificationCache.remove(sbn.key)
        ActivityCoordinator.remove(notificationActivityId(sbn.key))
        refreshGroup(groupKey)
    }

    override fun onDestroy() {
        mediaMonitor?.stop()
        mediaMonitor = null
        notificationCache.clear()
        ActivityCoordinator.removeObserver(historyObserver)
        if (connectedService === this) connectedService = null
        ActivityCoordinator.removeWhere { it.notificationKey != null }
        super.onDestroy()
    }

    private fun refreshAllNotifications() {
        notificationCache.values
            .filterNot(::isGroupSummary)
            .forEach(::publishNotification)
    }

    private fun refreshGroup(groupKey: String?) {
        if (groupKey == null) return
        val members = notificationCache.values.filter { notificationGroupKey(it) == groupKey }
        members.filterNot(::isGroupSummary).forEach(::publishNotification)
    }

    private fun notificationGroupKey(sbn: StatusBarNotification): String? {
        val group = sbn.notification?.group?.takeIf(String::isNotBlank) ?: return null
        return sbn.groupKey?.takeIf(String::isNotBlank) ?: "${sbn.packageName}:$group"
    }

    private fun isGroupSummary(sbn: StatusBarNotification): Boolean =
        (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0

    private fun publishNotification(sbn: StatusBarNotification) {
        val notification = sbn.notification ?: return
        if (isGroupSummary(sbn)) {
            ActivityCoordinator.remove(notificationActivityId(sbn.key))
            return
        }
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
        if (DownloadManagerActivityMonitor.isOwnDownloadNotification(this, packageName, title, text) ||
            (packageName == this.packageName && ScreenRecordingService.isRecordingNotificationId(sbn.id))) {
            ActivityCoordinator.remove(notificationActivityId(sbn.key))
            return
        }
        val category = notification.category.orEmpty().lowercase()
        val kind = classify(category, title, text, notification, packageName)
        val progressMax = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
        val progressValue = extras.getInt(Notification.EXTRA_PROGRESS, 0)
        val progress = if (progressMax > 0) (progressValue.toFloat() / progressMax).coerceIn(0f, 1f) else null
        val actions = notification.actions.orEmpty()
        val remoteInputs = actions.mapIndexedNotNull { actionIndex, action ->
            val usableInput = action.remoteInputs.orEmpty().firstOrNull { remoteInput ->
                remoteInput.resultKey.isNotBlank() &&
                    (remoteInput.allowFreeFormInput || !remoteInput.choices.isNullOrEmpty())
            } ?: return@mapIndexedNotNull null
            NotificationInputAction(
                actionIndex = actionIndex,
                title = action.title?.toString()?.trim().orEmpty().ifBlank { "Reply" },
                resultKey = usableInput.resultKey,
                inputLabel = usableInput.label?.toString()?.trim().orEmpty().ifBlank { "Reply" },
                choices = usableInput.choices.orEmpty().map { it.toString() }.filter(String::isNotBlank),
                allowsFreeForm = usableInput.allowFreeFormInput,
            )
        }
        val actionLabels = actions
            .filter { it.remoteInputs.isNullOrEmpty() }
            .mapNotNull { it.title?.toString()?.takeIf(String::isNotBlank) }
        val icon: Drawable? = runCatching { notification.smallIcon?.loadDrawable(this) }.getOrNull()
        val ongoing = (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0 || !sbn.isClearable
        val id = notificationActivityId(sbn.key)
        val groupKey = notificationGroupKey(sbn)
        val groupMembers = groupKey?.let { key -> notificationCache.values.filter { notificationGroupKey(it) == key && !isGroupSummary(it) } }.orEmpty()
        val groupSize = groupMembers.size.coerceAtLeast(1)
        val groupSummary = groupKey?.let { key -> notificationCache.values.firstOrNull { notificationGroupKey(it) == key && isGroupSummary(it) } }
        val groupLabel = if (groupKey == null) null else groupLabel(groupSummary, sbn, packageName)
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
                actionLabels = actionLabels,
                remoteInputActions = remoteInputs,
                notificationGroupKey = groupKey,
                notificationGroupLabel = groupLabel,
                notificationGroupSize = groupSize,
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    private fun groupLabel(summary: StatusBarNotification?, child: StatusBarNotification, packageName: String): String {
        val summaryExtras = summary?.notification?.extras
        val childExtras = child.notification?.extras
        val conversational = childExtras?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
        val summaryTitle = summaryExtras?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
            ?: summaryExtras?.getCharSequence(Notification.EXTRA_TITLE_BIG)
            ?: summaryExtras?.getCharSequence(Notification.EXTRA_TITLE)
            ?: summaryExtras?.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)
        return (conversational ?: summaryTitle)?.toString()?.trim()?.takeIf(String::isNotBlank)
            ?: runCatching {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
            }.getOrDefault(packageName.substringAfterLast('.'))
    }

    private fun classify(category: String, title: String, text: String, notification: Notification, packageName: String): ActivityKind {
        val content = "$title $text".lowercase()
        val mapsNavigation = packageName == "com.google.android.apps.maps" &&
            listOf("turn", "destination", "arrive", "continue", "navigation", "kilometres", "meters").any(content::contains)
        val screenRecording = listOf("screen recording", "screen recorder", "screen is being recorded", "recording screen").any(content::contains)
        return when {
            category == "call" -> ActivityKind.CALL
            category == "missed_call" -> ActivityKind.ALERT
            screenRecording -> ActivityKind.SCREEN_RECORDING
            category == "navigation" || category == "transport" || mapsNavigation -> ActivityKind.NAVIGATION
            category == "progress" && ("transfer" in content || "sharing" in content || "nearby" in content) -> ActivityKind.FILE_TRANSFER
            category == "progress" || "download" in content -> ActivityKind.DOWNLOAD
            "file transfer" in content || "transferring file" in content -> ActivityKind.FILE_TRANSFER
            notification.priority >= Notification.PRIORITY_HIGH -> ActivityKind.ALERT
            else -> ActivityKind.NOTIFICATION
        }
    }

    private fun performAction(key: String, action: NotificationAction): Boolean {
        val notification = activeNotification(key)?.notification ?: return false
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

    private fun performRemoteInput(key: String, actionIndex: Int, resultKey: String, text: String): Boolean {
        val notification = activeNotification(key)?.notification ?: return false
        if (text.isBlank()) return false
        val action = notification.actions.orEmpty().getOrNull(actionIndex) ?: return false
        val inputs = action.remoteInputs.orEmpty()
        val input = inputs.firstOrNull { it.resultKey == resultKey } ?: return false
        if (!input.allowFreeFormInput && input.choices.orEmpty().none { it.toString() == text }) return false
        return try {
            val results = Bundle().apply { putCharSequence(input.resultKey, text) }
            val fillInIntent = Intent()
            RemoteInput.addResultsToIntent(inputs, fillInIntent, results)
            action.actionIntent.send(this, 0, fillInIntent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun activeNotification(key: String): StatusBarNotification? =
        runCatching { activeNotifications.orEmpty().firstOrNull { it.key == key } }
            .getOrNull() ?: notificationCache[key]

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
