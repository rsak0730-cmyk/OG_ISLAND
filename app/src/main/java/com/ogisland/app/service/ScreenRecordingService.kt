package com.ogisland.app.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import android.widget.Toast
import com.ogisland.app.R
import com.ogisland.app.core.ActivityCoordinator
import com.ogisland.app.model.ActivityKind
import com.ogisland.app.model.IslandActivity
import com.ogisland.app.ui.MainActivity
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

data class SavedScreenRecording(
    val fileName: String,
    val sizeBytes: Long,
    val modifiedAtMs: Long,
    val uri: android.net.Uri,
)

/** User-consented, local-only screen video capture through Android MediaProjection. No audio is recorded. */
class ScreenRecordingService : Service() {
    companion object {
        const val ACTION_STOP = "com.ogisland.app.action.STOP_SCREEN_RECORDING"
        const val EXTRA_RESULT_CODE = "screen_capture_result_code"
        const val EXTRA_RESULT_DATA = "screen_capture_result_data"
        private const val CHANNEL_ID = "og_island_screen_recording"
        private const val NOTIFICATION_ID = 4312
        private const val COMPLETED_NOTIFICATION_ID = 4313
        private const val PREFS = "og_island_screen_recordings"
        private const val KEY_LAST_FILE = "last_file"
        private const val KEY_ACTIVE_FILE = "active_file"
        private const val ACTIVITY_ID = "local:screen_recording"
        private const val MIN_VALID_VIDEO_BYTES = 1_024L

        @Volatile
        var isRecording: Boolean = false
            private set
        @Volatile
        var isStarting: Boolean = false
            private set
        @Volatile
        private var activeFileName: String? = null
        @Volatile
        private var lastError: String? = null

        fun consumeLastError(): String? {
            val error = lastError
            lastError = null
            return error
        }

        fun isRecordingNotificationId(notificationId: Int): Boolean =
            notificationId == NOTIFICATION_ID || notificationId == COMPLETED_NOTIFICATION_ID

        fun markStarting() {
            lastError = null
            isStarting = true
        }

        fun cancelStart() {
            isStarting = false
        }

        fun stop(context: Context): Boolean = try {
            context.startService(Intent(context, ScreenRecordingService::class.java).setAction(ACTION_STOP)) != null
        } catch (_: Exception) {
            false
        }

        fun recordings(context: Context): List<SavedScreenRecording> {
            val app = context.applicationContext
            discardInterruptedRecording(app)
            val directory = app.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: return emptyList()
            val root = runCatching { directory.canonicalFile }.getOrNull() ?: return emptyList()
            return directory.listFiles().orEmpty()
                .mapNotNull { candidate ->
                    val file = runCatching { candidate.canonicalFile }.getOrNull() ?: return@mapNotNull null
                    if (file.name == activeFileName || file.parentFile != root || !file.isFile || !file.name.startsWith("OGIsland-screen-") ||
                        !file.name.endsWith(".mp4", ignoreCase = true) || file.length() < MIN_VALID_VIDEO_BYTES) return@mapNotNull null
                    SavedScreenRecording(
                        fileName = file.name,
                        sizeBytes = file.length(),
                        modifiedAtMs = file.lastModified(),
                        uri = ScreenRecordingFileProvider.uriFor(app, file),
                    )
                }
                .sortedByDescending(SavedScreenRecording::modifiedAtMs)
        }

        fun open(context: Context, uri: android.net.Uri): Boolean {
            val app = context.applicationContext
            val opened = runCatching {
                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                app.startActivity(
                    Intent.createChooser(intent, "Open screen recording")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION),
                )
                true
            }.getOrDefault(false)
            if (!opened) Toast.makeText(app, "No compatible video app could open this recording", Toast.LENGTH_LONG).show()
            return opened
        }

        fun share(context: Context, uri: android.net.Uri): Boolean {
            val app = context.applicationContext
            val shared = runCatching {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "video/mp4"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newUri(app.contentResolver, "OG Island screen recording", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                app.startActivity(Intent.createChooser(send, "Share screen recording").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
                true
            }.getOrDefault(false)
            if (!shared) Toast.makeText(app, "Android could not share this recording", Toast.LENGTH_LONG).show()
            return shared
        }

        fun delete(context: Context, fileName: String): Boolean {
            val app = context.applicationContext
            val directory = app.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: return false
            val root = runCatching { directory.canonicalFile }.getOrNull() ?: return false
            if (fileName == activeFileName || fileName != File(fileName).name || !fileName.startsWith("OGIsland-screen-") || !fileName.endsWith(".mp4", ignoreCase = true)) return false
            val file = runCatching { File(root, fileName).canonicalFile }.getOrNull() ?: return false
            if (file.parentFile != root || !file.isFile || !file.delete()) return false

            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getString(KEY_LAST_FILE, null) == fileName) {
                val replacement = recordings(app).firstOrNull()
                val editor = prefs.edit()
                if (replacement == null) editor.remove(KEY_LAST_FILE) else editor.putString(KEY_LAST_FILE, replacement.fileName)
                editor.apply()
                cancelCompletedNotification(app)
                if (!isRecording) {
                    if (replacement == null) ActivityCoordinator.remove(ACTIVITY_ID) else publishLast(app)
                }
            }
            return true
        }

        private fun cancelCompletedNotification(context: Context) {
            runCatching {
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                    .cancel(COMPLETED_NOTIFICATION_ID)
            }
        }

        private fun discardInterruptedRecording(context: Context) {
            if (isRecording || isStarting) return
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val name = prefs.getString(KEY_ACTIVE_FILE, null) ?: return
            if (name != activeFileName && name == File(name).name && name.startsWith("OGIsland-screen-") && name.endsWith(".mp4", ignoreCase = true)) {
                val directory = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
                if (directory != null) runCatching {
                    val root = directory.canonicalFile
                    val file = File(root, name).canonicalFile
                    if (file.parentFile == root) file.delete()
                }
            }
            prefs.edit().remove(KEY_ACTIVE_FILE).apply()
        }

        fun dismissLast(context: Context) {
            val app = context.applicationContext
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_LAST_FILE).apply()
            cancelCompletedNotification(app)
            ActivityCoordinator.remove(ACTIVITY_ID)
        }

        fun publishLast(context: Context) {
            if (isRecording) return
            val app = context.applicationContext
            val name = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST_FILE, null)
            if (name == null) {
                cancelCompletedNotification(app)
                ActivityCoordinator.remove(ACTIVITY_ID)
                return
            }
            val recording = recordings(app).firstOrNull { it.fileName == name }
            if (recording == null) {
                dismissLast(app)
                return
            }
            ActivityCoordinator.update(
                IslandActivity(
                    id = ACTIVITY_ID,
                    kind = ActivityKind.SCREEN_RECORDING,
                    title = "Last screen recording",
                    detail = recording.fileName,
                    sourcePackage = app.packageName,
                    recordingUri = recording.uri,
                    hasContentIntent = true,
                    canDismiss = true,
                    updatedAtMs = recording.modifiedAtMs,
                ),
            )
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var recordingStartedAt = 0L
    private var recording = false
    private var finalizing = false

    private val ticker = object : Runnable {
        override fun run() {
            if (!recording) return
            publishRecordingActivity()
            mainHandler.postDelayed(this, 1_000L)
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (!finalizing) finishRecording(stopProjection = false)
            stopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            isStarting = false
            if (recording) finishRecording(stopProjection = true) else stopForegroundCompat()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (recording) {
            isStarting = false
            return START_NOT_STICKY
        }
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val resultData = intent?.readIntentExtra(EXTRA_RESULT_DATA)
        if (resultCode != Activity.RESULT_OK || resultData == null) {
            isStarting = false
            stopSelf(startId)
            return START_NOT_STICKY
        }
        try {
            startForegroundCompat(createRecordingNotification())
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val activeProjection = projectionManager.getMediaProjection(resultCode, resultData)
                ?: throw IllegalStateException("Android did not provide screen capture access")
            projection = activeProjection
            activeProjection.registerCallback(projectionCallback, mainHandler)
            startCapture(activeProjection)
            recording = true
            isStarting = false
            isRecording = true
            recordingStartedAt = SystemClock.elapsedRealtime()
            publishRecordingActivity()
            mainHandler.removeCallbacks(ticker)
            mainHandler.postDelayed(ticker, 1_000L)
            return START_NOT_STICKY
        } catch (_: Exception) {
            isStarting = false
            lastError = "Android could not start screen recording. Check free storage and try again."
            finishRecording(stopProjection = true, notifyFailure = true)
            stopSelf(startId)
            return START_NOT_STICKY
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isStarting = false
        mainHandler.removeCallbacks(ticker)
        if (recording && !finalizing) finishRecording(stopProjection = true)
        isRecording = false
        super.onDestroy()
    }

    private fun startCapture(activeProjection: MediaProjection) {
        @Suppress("DEPRECATION")
        val windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        val width = (metrics.widthPixels.coerceAtLeast(2) / 2) * 2
        val height = (metrics.heightPixels.coerceAtLeast(2) / 2) * 2
        val directory = getExternalFilesDir(Environment.DIRECTORY_MOVIES)
            ?: throw IllegalStateException("App-specific Movies storage is unavailable")
        if (!directory.exists() && !directory.mkdirs()) throw IllegalStateException("Could not create recording directory")
        val file = File(directory, "OGIsland-screen-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}.mp4")
        activeFileName = file.name
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_ACTIVE_FILE, file.name).apply()
        val mediaRecorder = createMediaRecorder()
        outputFile = file
        recorder = mediaRecorder
        mediaRecorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        mediaRecorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        mediaRecorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        mediaRecorder.setVideoSize(width, height)
        mediaRecorder.setVideoFrameRate(30)
        mediaRecorder.setVideoEncodingBitRate((width.toLong() * height * 4L).coerceIn(2_000_000L, 16_000_000L).toInt())
        mediaRecorder.setOutputFile(file.absolutePath)
        mediaRecorder.prepare()
        virtualDisplay = activeProjection.createVirtualDisplay(
            "OG Island screen recording",
            width,
            height,
            metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            mediaRecorder.surface,
            null,
            mainHandler,
        ) ?: throw IllegalStateException("Android could not create the recording display")
        mediaRecorder.start()
    }

    private fun createMediaRecorder(): MediaRecorder = if (Build.VERSION.SDK_INT >= 31) {
        MediaRecorder(this)
    } else {
        @Suppress("DEPRECATION")
        MediaRecorder()
    }

    private fun publishRecordingActivity() {
        val elapsed = (SystemClock.elapsedRealtime() - recordingStartedAt).coerceAtLeast(0L)
        val seconds = TimeUnit.MILLISECONDS.toSeconds(elapsed)
        val detail = "Recording · ${seconds / 60L}:${(seconds % 60L).toString().padStart(2, '0')} · no audio"
        ActivityCoordinator.update(
            IslandActivity(
                id = ACTIVITY_ID,
                kind = ActivityKind.SCREEN_RECORDING,
                title = "Screen recording",
                detail = detail,
                sourcePackage = packageName,
                isPersistent = true,
                isOngoing = true,
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    private fun finishRecording(stopProjection: Boolean, notifyFailure: Boolean = false) {
        if (finalizing) return
        finalizing = true
        recording = false
        isRecording = false
        mainHandler.removeCallbacks(ticker)
        var stoppedSuccessfully = false
        val activeRecorder = recorder
        if (activeRecorder != null) {
            stoppedSuccessfully = runCatching { activeRecorder.stop(); true }.getOrDefault(false)
        }
        recorder = null
        runCatching { activeRecorder?.reset() }
        runCatching { activeRecorder?.release() }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        val activeProjection = projection
        projection = null
        if (activeProjection != null) {
            runCatching { activeProjection.unregisterCallback(projectionCallback) }
            if (stopProjection) runCatching { activeProjection.stop() }
        }

        val file = outputFile
        outputFile = null
        activeFileName = null
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_ACTIVE_FILE).apply()
        if (!notifyFailure && stoppedSuccessfully && file != null && file.isFile && file.length() >= MIN_VALID_VIDEO_BYTES) {
            val uri = ScreenRecordingFileProvider.uriFor(this, file)
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LAST_FILE, file.name).apply()
            ActivityCoordinator.update(
                IslandActivity(
                    id = ACTIVITY_ID,
                    kind = ActivityKind.SCREEN_RECORDING,
                    title = "Screen recording saved",
                    detail = file.name,
                    sourcePackage = packageName,
                    recordingUri = uri,
                    hasContentIntent = true,
                    canDismiss = true,
                    updatedAtMs = System.currentTimeMillis(),
                ),
            )
            stopForegroundCompat()
            postCompletedNotification(file.name, uri)
        } else {
            file?.delete()
            if (lastError == null) lastError = "Screen recording was not saved. Check free storage and try again."
            stopForegroundCompat()
            postFailureNotification()
            publishLast(this)
        }
        finalizing = false
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun createRecordingNotification(): Notification {
        val stopIntent = PendingIntent.getService(
            this,
            3,
            Intent(this, ScreenRecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val openAppIntent = PendingIntent.getActivity(
            this,
            4,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_island_status)
            .setContentTitle("OG Island is recording your screen")
            .setContentText("Video only · saved on this device · tap Stop to end")
            .setContentIntent(openAppIntent)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Stop recording", stopIntent).build())
            .build()
    }

    private fun postCompletedNotification(fileName: String, uri: android.net.Uri) {
        runCatching {
            val viewIntent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val openPending = PendingIntent.getActivity(
                this,
                5,
                Intent.createChooser(viewIntent, "Open screen recording")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_island_status)
                .setContentTitle("Screen recording saved")
                .setContentText(fileName)
                .setContentIntent(openPending)
                .setCategory(Notification.CATEGORY_STATUS)
                .setAutoCancel(true)
                .build()
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(COMPLETED_NOTIFICATION_ID, notification)
        }
    }

    private fun postFailureNotification() {
        runCatching {
            val openPending = PendingIntent.getActivity(
                this,
                6,
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_island_status)
                .setContentTitle("Screen recording could not be saved")
                .setContentText("Check free storage and try again")
                .setContentIntent(openPending)
                .setAutoCancel(true)
                .build()
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(COMPLETED_NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Screen recording", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Visible controls for a user-consented screen recording"
                },
            )
        }
    }
}

@Suppress("DEPRECATION")
private fun Intent.readIntentExtra(name: String): Intent? = if (Build.VERSION.SDK_INT >= 33) {
    getParcelableExtra(name, Intent::class.java)
} else {
    getParcelableExtra(name)
}
