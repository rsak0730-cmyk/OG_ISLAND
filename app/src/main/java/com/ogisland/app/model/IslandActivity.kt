package com.ogisland.app.model

import android.graphics.drawable.Drawable
import android.net.Uri

/** One real, currently observable activity. No synthetic activity state is published. */
enum class ActivityKind(
    val label: String,
    val defaultPriority: Int,
    val accent: Int,
    val pixelStyle: PixelStyle,
) {
    CALL("Call", 0, 0xFFFF647C.toInt(), PixelStyle.WAVE),
    ALERT("Alert", 1, 0xFFFFB454.toInt(), PixelStyle.RIPPLE),
    NAVIGATION("Navigation", 2, 0xFF62A8FF.toInt(), PixelStyle.WAVE),
    MEDIA("Media", 3, 0xFF36D9FF.toInt(), PixelStyle.EQUALIZER),
    TIMER("Timer", 4, 0xFFFFB85C.toInt(), PixelStyle.SCANNER),
    STOPWATCH("Stopwatch", 5, 0xFF8BE9FF.toInt(), PixelStyle.EQUALIZER),
    FILE_TRANSFER("Transfer", 6, 0xFF72E2C3.toInt(), PixelStyle.WATERFALL),
    DOWNLOAD("Download", 7, 0xFF77D6FF.toInt(), PixelStyle.WATERFALL),
    SCREEN_RECORDING("Screen recording", 8, 0xFFFF7694.toInt(), PixelStyle.WAVE),
    BLUETOOTH("Bluetooth", 9, 0xFF789BFF.toInt(), PixelStyle.ORBIT),
    NOTIFICATION("Notification", 10, 0xFFB4A0FF.toInt(), PixelStyle.MORPHING),
    CHARGING("Charging", 11, 0xFF70E7B6.toInt(), PixelStyle.MORPHING),
}

data class NotificationInputAction(
    val actionIndex: Int,
    val title: String,
    val resultKey: String,
    val inputLabel: String = "Reply",
    val choices: List<String> = emptyList(),
    val allowsFreeForm: Boolean = true,
)

enum class PixelStyle {
    EQUALIZER,
    EXPLOSION,
    RIPPLE,
    WATERFALL,
    ORBIT,
    SCANNER,
    SHIMMER,
    MORPHING,
    WAVE,
    DISSOLVE,
}

data class IslandActivity(
    val id: String,
    val kind: ActivityKind,
    val title: String,
    val detail: String = "",
    val sourcePackage: String? = null,
    val notificationKey: String? = null,
    val icon: Drawable? = null,
    val progress: Float? = null,
    val positionMs: Long? = null,
    val durationMs: Long? = null,
    val downloadId: Long? = null,
    val recordingUri: Uri? = null,
    val isPlaying: Boolean = false,
    val mediaActions: Long = 0L,
    val isPersistent: Boolean = false,
    val isOngoing: Boolean = false,
    val hasContentIntent: Boolean = false,
    val canDismiss: Boolean = false,
    val actionLabels: List<String> = emptyList(),
    val remoteInputActions: List<NotificationInputAction> = emptyList(),
    val notificationGroupKey: String? = null,
    val notificationGroupLabel: String? = null,
    val notificationGroupSize: Int = 1,
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    val shortLabel: String
        get() = when (kind) {
            ActivityKind.MEDIA -> title.ifBlank { "Media" }
            ActivityKind.NOTIFICATION, ActivityKind.ALERT, ActivityKind.CALL -> title.ifBlank { kind.label }
            else -> kind.label
        }
}
