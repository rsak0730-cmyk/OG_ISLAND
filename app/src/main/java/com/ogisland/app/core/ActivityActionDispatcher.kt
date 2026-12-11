package com.ogisland.app.core

import android.content.Context
import android.content.Intent
import android.media.session.PlaybackState
import android.provider.Settings
import com.ogisland.app.model.ActivityKind
import com.ogisland.app.model.IslandActivity
import com.ogisland.app.service.IslandNotificationListenerService
import com.ogisland.app.service.ScreenRecordingService
import com.ogisland.app.ui.NotificationReplyActivity
import com.ogisland.app.service.NotificationAction

/** Routes visible controls to platform APIs or to the originating app's public notification actions. */
object ActivityActionDispatcher {
    enum class Action {
        PLAY_PAUSE,
        PREVIOUS,
        NEXT,
        SEEK,
        ADD_TIME,
        CANCEL,
        LAP,
        RESET,
        OPEN,
        DISMISS,
        ACCEPT,
        DECLINE,
        BLUETOOTH_SETTINGS,
        BATTERY_SETTINGS,
        NAMED_ACTION,
        REPLY,
    }

    fun perform(
        context: Context,
        activity: IslandActivity?,
        action: Action,
        value: Long = 0L,
        namedAction: String? = null,
        remoteInputActionIndex: Int? = null,
    ): Boolean {
        val app = context.applicationContext
        if (activity == null) return false
        if (action == Action.REPLY) return launchReply(context, activity, remoteInputActionIndex)
        return when (activity.kind) {
            ActivityKind.MEDIA -> when (action) {
                Action.PLAY_PAUSE -> {
                    val pauseAvailable = (activity.mediaActions and PlaybackState.ACTION_PAUSE) != 0L ||
                        (activity.mediaActions and PlaybackState.ACTION_PLAY_PAUSE) != 0L
                    MediaSessionMonitor.dispatch(activity.id, if (activity.isPlaying && pauseAvailable) MediaCommand.PAUSE else MediaCommand.PLAY)
                }
                Action.PREVIOUS -> MediaSessionMonitor.dispatch(activity.id, MediaCommand.PREVIOUS)
                Action.NEXT -> MediaSessionMonitor.dispatch(activity.id, MediaCommand.NEXT)
                Action.SEEK -> MediaSessionMonitor.dispatch(activity.id, MediaCommand.SEEK, value)
                Action.OPEN -> openPackage(context, activity.sourcePackage)
                else -> false
            }
            ActivityKind.TIMER -> when (action) {
                Action.PLAY_PAUSE -> { TimerEngine.toggle(app); true }
                Action.ADD_TIME -> { TimerEngine.addTime(app, value.takeIf { it > 0L } ?: 60L); true }
                Action.RESET -> { TimerEngine.reset(app); true }
                Action.CANCEL, Action.DISMISS -> { TimerEngine.cancel(app); true }
                else -> false
            }
            ActivityKind.STOPWATCH -> when (action) {
                Action.PLAY_PAUSE -> { StopwatchEngine.toggle(app); true }
                Action.LAP -> { StopwatchEngine.lap(app); true }
                Action.RESET, Action.CANCEL, Action.DISMISS -> { StopwatchEngine.reset(app); true }
                else -> false
            }
            ActivityKind.CHARGING -> when (action) {
                Action.OPEN, Action.BATTERY_SETTINGS -> openSystemSettings(context, Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))
                else -> false
            }
            ActivityKind.BLUETOOTH -> when (action) {
                Action.OPEN, Action.BLUETOOTH_SETTINGS -> openSystemSettings(context, Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                else -> false
            }
            ActivityKind.CALL -> when (action) {
                Action.OPEN -> notificationAction(activity, NotificationAction.OPEN)
                Action.DISMISS -> notificationAction(activity, NotificationAction.DISMISS)
                Action.ACCEPT -> notificationAction(activity, NotificationAction.ACCEPT)
                Action.DECLINE -> notificationAction(activity, NotificationAction.DECLINE)
                Action.NAMED_ACTION -> notificationAction(activity, NotificationAction.NAMED(namedAction.orEmpty()))
                else -> false
            }
            ActivityKind.DOWNLOAD -> if (activity.downloadId != null) {
                when (action) {
                    Action.OPEN -> DownloadManagerActivityMonitor.open(context, activity.downloadId)
                    Action.DISMISS, Action.CANCEL -> DownloadManagerActivityMonitor.cancelOrDismiss(context, activity.downloadId)
                    else -> false
                }
            } else when (action) {
                Action.OPEN -> if (activity.notificationKey != null) notificationAction(activity, NotificationAction.OPEN) else openPackage(context, activity.sourcePackage)
                Action.DISMISS, Action.CANCEL -> notificationAction(activity, NotificationAction.DISMISS)
                Action.NAMED_ACTION -> notificationAction(activity, NotificationAction.NAMED(namedAction.orEmpty()))
                else -> false
            }
            ActivityKind.SCREEN_RECORDING -> if (activity.id == "local:screen_recording") {
                when (action) {
                    Action.OPEN -> activity.recordingUri?.let { ScreenRecordingService.open(context, it) } ?: false
                    Action.CANCEL, Action.DISMISS -> if (activity.isOngoing) ScreenRecordingService.stop(context) else {
                        ScreenRecordingService.dismissLast(context)
                        true
                    }
                    else -> false
                }
            } else when (action) {
                Action.OPEN -> if (activity.notificationKey != null) notificationAction(activity, NotificationAction.OPEN) else openPackage(context, activity.sourcePackage)
                Action.DISMISS, Action.CANCEL -> notificationAction(activity, NotificationAction.DISMISS)
                Action.NAMED_ACTION -> notificationAction(activity, NotificationAction.NAMED(namedAction.orEmpty()))
                else -> false
            }
            ActivityKind.ALERT, ActivityKind.NAVIGATION, ActivityKind.FILE_TRANSFER,
            ActivityKind.NOTIFICATION -> when (action) {
                Action.OPEN -> if (activity.notificationKey != null) notificationAction(activity, NotificationAction.OPEN) else openPackage(context, activity.sourcePackage)
                Action.DISMISS, Action.CANCEL -> notificationAction(activity, NotificationAction.DISMISS)
                Action.NAMED_ACTION -> notificationAction(activity, NotificationAction.NAMED(namedAction.orEmpty()))
                else -> false
            }
        }
    }

    private fun launchReply(context: Context, activity: IslandActivity, actionIndex: Int?): Boolean {
        val key = activity.notificationKey ?: return false
        val input = activity.remoteInputActions.firstOrNull { it.actionIndex == actionIndex }
            ?: activity.remoteInputActions.firstOrNull()
            ?: return false
        return try {
            val intent = Intent(context, NotificationReplyActivity::class.java)
                .putExtra(NotificationReplyActivity.EXTRA_NOTIFICATION_KEY, key)
                .putExtra(NotificationReplyActivity.EXTRA_ACTION_INDEX, input.actionIndex)
                .putExtra(NotificationReplyActivity.EXTRA_RESULT_KEY, input.resultKey)
                .putExtra(NotificationReplyActivity.EXTRA_INPUT_LABEL, input.inputLabel)
                .putStringArrayListExtra(NotificationReplyActivity.EXTRA_CHOICES, ArrayList(input.choices))
                .putExtra(NotificationReplyActivity.EXTRA_ALLOW_FREE_FORM, input.allowsFreeForm)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun notificationAction(activity: IslandActivity, action: NotificationAction): Boolean =
        activity.notificationKey?.let { IslandNotificationListenerService.perform(it, action) } ?: false

    private fun openPackage(context: Context, packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        return try {
            val launch = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun openSystemSettings(context: Context, intent: Intent): Boolean = try {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    } catch (_: Exception) {
        false
    }
}
