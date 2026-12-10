package com.ogisland.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import com.ogisland.app.R
import com.ogisland.app.core.ActivityCoordinator
import com.ogisland.app.core.ActivityHistoryStore
import com.ogisland.app.core.BatteryActivityMonitor
import com.ogisland.app.core.BluetoothActivityMonitor
import com.ogisland.app.core.CameraCutoutManager
import com.ogisland.app.core.DownloadManagerActivityMonitor
import com.ogisland.app.core.IslandRuntime
import com.ogisland.app.core.IslandSettings
import com.ogisland.app.core.StopwatchEngine
import com.ogisland.app.core.TimerEngine
import com.ogisland.app.ui.IslandCanvasView
import com.ogisland.app.ui.MainActivity
import kotlin.math.max
import kotlin.math.min

/** Owns exactly one system overlay and coordinates all activity sources in one foreground service. */
class IslandOverlayService : Service(), ComponentCallbacks2 {
    companion object {
        const val ACTION_STOP = "com.ogisland.app.action.STOP_ISLAND"
        const val ACTION_REFRESH = "com.ogisland.app.action.REFRESH_ISLAND"
        private const val CHANNEL_ID = "og_island_active"
        private const val NOTIFICATION_ID = 4310
        @Volatile var isRunning: Boolean = false
            private set
    }

    private lateinit var windowManager: WindowManager
    private lateinit var settings: IslandSettings
    private var islandView: IslandCanvasView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var batteryMonitor: BatteryActivityMonitor? = null
    private var bluetoothMonitor: BluetoothActivityMonitor? = null
    private var downloadMonitor: DownloadManagerActivityMonitor? = null
    private var screenReceiverRegistered = false
    private var overlayAdded = false
    private var legacyCutoutBounds: Rect? = null
    private var legacyCutoutScreenWidthPx = 0
    private var legacyCutoutScreenHeightPx = 0

    private val observer = object : ActivityCoordinator.Observer {
        override fun onActivitiesChanged(activities: List<com.ogisland.app.model.IslandActivity>) {
            islandView?.setActivities(activities)
            ActivityHistoryStore.recordSnapshot(this@IslandOverlayService, activities)
            updateOverlayGeometry()
        }

        override fun onSettingsChanged() {
            islandView?.applySettings()
            updateOverlayGeometry(reposition = true)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> islandView?.setScreenActive(false)
                Intent.ACTION_SCREEN_ON -> {
                    islandView?.setScreenActive(true)
                    updateOverlayGeometry(reposition = true)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        settings = IslandSettings(this)
        createNotificationChannel()
        startAsForeground()
        IslandCoordinatorSetup.apply(this)
        ScreenRecordingService.publishLast(this)
        ActivityCoordinator.observe(observer)
        TimerEngine.resume(this)
        StopwatchEngine.resume(this)
        batteryMonitor = BatteryActivityMonitor(this).also(BatteryActivityMonitor::start)
        bluetoothMonitor = BluetoothActivityMonitor(this).also(BluetoothActivityMonitor::start)
        downloadMonitor = DownloadManagerActivityMonitor(this).also(DownloadManagerActivityMonitor::start)
        registerScreenReceiver()
        registerComponentCallbacks(this)
        if (com.ogisland.app.core.PlatformPermissions.hasOverlay(this)) {
            attachOverlay()
            isRunning = overlayAdded
        } else {
            IslandRuntime.setEnabled(this, false)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                IslandRuntime.setEnabled(this, false)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH -> {
                bluetoothMonitor?.start()
                bluetoothMonitor?.refresh()
            }
        }
        if (!overlayAdded && com.ogisland.app.core.PlatformPermissions.hasOverlay(this)) attachOverlay()
        isRunning = overlayAdded
        IslandRuntime.setEnabled(this, overlayAdded)
        if (!overlayAdded) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        islandView?.refreshDisplayMetrics()
        updateOverlayGeometry(reposition = true)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // The Canvas owns no bitmap cache; system memory pressure needs no mutable app state here.
    }

    override fun onLowMemory() {
        super.onLowMemory()
    }

    override fun onDestroy() {
        isRunning = false
        ActivityCoordinator.removeObserver(observer)
        batteryMonitor?.stop()
        bluetoothMonitor?.stop()
        downloadMonitor?.stop()
        batteryMonitor = null
        bluetoothMonitor = null
        downloadMonitor = null
        if (screenReceiverRegistered) runCatching { unregisterReceiver(screenReceiver) }
        screenReceiverRegistered = false
        unregisterComponentCallbacks(this)
        if (overlayAdded) runCatching { windowManager.removeView(islandView) }
        overlayAdded = false
        islandView = null
        layoutParams = null
        legacyCutoutBounds = null
        legacyCutoutScreenWidthPx = 0
        legacyCutoutScreenHeightPx = 0
        IslandRuntime.setEnabled(this, false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun attachOverlay() {
        if (overlayAdded || !com.ogisland.app.core.PlatformPermissions.hasOverlay(this)) return
        val view = IslandCanvasView(this)
        view.setActivities(ActivityCoordinator.snapshot())
        view.setHeightChangeListener { updateOverlayGeometry() }
        val display = CameraCutoutManager.resolve(this)
        val params = WindowManager.LayoutParams(
            windowWidthPx(display.screenWidthPx, resources.displayMetrics.density, display.cutoutBounds?.width() ?: 0),
            view.desiredWindowHeightPx(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            if (Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                setFitInsetsTypes(0)
                setFitInsetsSides(0)
            } else if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            title = "OG Island"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            view.setOnApplyWindowInsetsListener { target, insets ->
                if (insets.displayCutout != null) {
                    target.post {
                        if (overlayAdded && islandView === target) {
                            val cutoutDisplay = resolveDisplayPosition(target, insets)
                            val bounds = cutoutDisplay.cutoutBounds
                            val changed = bounds != null && (
                                bounds != legacyCutoutBounds ||
                                    cutoutDisplay.screenWidthPx != legacyCutoutScreenWidthPx ||
                                    cutoutDisplay.screenHeightPx != legacyCutoutScreenHeightPx
                                )
                            if (changed) {
                                placeAroundCamera(target, params, cutoutDisplay, settings.snapshot())
                                params.height = target.desiredWindowHeightPx()
                                legacyCutoutBounds = Rect(bounds!!)
                                legacyCutoutScreenWidthPx = cutoutDisplay.screenWidthPx
                                legacyCutoutScreenHeightPx = cutoutDisplay.screenHeightPx
                                runCatching { windowManager.updateViewLayout(target, params) }
                            }
                        }
                    }
                }
                insets
            }
        }
        placeAroundCamera(view, params, display, settings.snapshot())
        params.height = view.desiredWindowHeightPx()
        try {
            windowManager.addView(view, params)
            islandView = view
            layoutParams = params
            overlayAdded = true
            isRunning = true
            IslandRuntime.setEnabled(this, true)
        } catch (_: SecurityException) {
            overlayAdded = false
            IslandRuntime.setEnabled(this, false)
        } catch (_: WindowManager.BadTokenException) {
            overlayAdded = false
            IslandRuntime.setEnabled(this, false)
        } catch (_: IllegalStateException) {
            overlayAdded = false
            IslandRuntime.setEnabled(this, false)
        }
    }

    private fun updateOverlayGeometry(reposition: Boolean = false) {
        val view = islandView ?: return
        val params = layoutParams ?: return
        if (!overlayAdded) return
        var changed = false
        if (reposition) {
            placeAroundCamera(view, params, resolveDisplayPosition(view), settings.snapshot())
            changed = true
        }
        view.requestLayout()
        val desiredHeight = view.desiredWindowHeightPx()
        if (params.height != desiredHeight) {
            params.height = desiredHeight
            changed = true
        }
        if (changed) runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun resolveDisplayPosition(
        view: IslandCanvasView,
        rootInsets: WindowInsets? = null,
    ): CameraCutoutManager.Position {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            val origin = IntArray(2)
            view.getLocationOnScreen(origin)
            return CameraCutoutManager.resolve(
                this,
                rootInsets = rootInsets ?: view.rootWindowInsets,
                windowOriginX = origin[0],
                windowOriginY = origin[1],
            )
        }
        return CameraCutoutManager.resolve(this)
    }

    private fun placeAroundCamera(
        view: IslandCanvasView,
        params: WindowManager.LayoutParams,
        display: CameraCutoutManager.Position,
        config: com.ogisland.app.core.IslandConfig,
    ) {
        val density = resources.displayMetrics.density
        params.width = windowWidthPx(display.screenWidthPx, density, display.cutoutBounds?.width() ?: 0)
        val requestedX = display.cameraCenterXPx - display.screenWidthPx / 2 + (config.horizontalOffsetDp * density).toInt()
        val minWindowX = -display.screenWidthPx / 2 + params.width / 2
        val maxWindowX = display.screenWidthPx / 2 - params.width / 2
        params.x = requestedX.coerceIn(minWindowX, maxWindowX)
        params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL

        // Resolve cutout coordinates relative to the repositioned overlay so camera and glass
        // remain one shape, including user calibration offsets and non-centered cutouts.
        repeat(2) {
            val compactHeight = view.compactPillHeightPx()
            val desiredTop = display.cameraCenterYPx - compactHeight / 2 + (config.verticalOffsetDp * density).toInt()
            val lastVisibleTop = (display.screenHeightPx - compactHeight).coerceAtLeast(0)
            params.y = desiredTop.coerceIn(0, lastVisibleTop)
            val windowLeft = display.screenWidthPx / 2 + params.x - params.width / 2
            val localCutout = display.cutoutBounds?.let { bounds ->
                android.graphics.Rect(bounds).apply { offset(-windowLeft, -params.y) }
            }
            view.setCameraGeometry(localCutout)
        }
    }

    private fun windowWidthPx(screenWidthPx: Int, density: Float, cutoutWidthPx: Int): Int {
        val minWidth = (240f * density).toInt()
        val available = (screenWidthPx - (16f * density).toInt()).coerceAtLeast(minWidth)
        val baseWidth = min((360f * density).toInt(), available)
        val cutoutWidthWithPillMargins = cutoutWidthPx + (44f * density).toInt()
        return min(screenWidthPx, max(baseWidth, cutoutWidthWithPillMargins)).coerceAtLeast(1)
    }

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(screenReceiver, filter)
        screenReceiverRegistered = true
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { description = getString(R.string.notification_channel_description) },
            )
        }
    }

    private fun startAsForeground() {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, IslandOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_island_status)
            .setContentTitle(getString(R.string.island_running_title))
            .setContentText(getString(R.string.island_running_text))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, "Turn off", stopIntent).build())
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }
}

private object IslandCoordinatorSetup {
    fun apply(context: Context) {
        ActivityCoordinator.setPriorityOrder(IslandSettings(context).priorityOrder())
    }
}
