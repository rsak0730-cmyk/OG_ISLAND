package com.ogisland.app.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.ogisland.app.core.ActivityCoordinator
import com.ogisland.app.core.ActivityHistoryStore
import com.ogisland.app.core.CameraGeometryManager
import com.ogisland.app.core.IslandBoundsManager
import com.ogisland.app.core.AnimationQuality
import com.ogisland.app.core.DownloadManagerActivityMonitor
import com.ogisland.app.core.DragShareManager
import com.ogisland.app.core.BorderStyle
import com.ogisland.app.core.ExpansionStyle
import com.ogisland.app.core.GestureBehavior
import com.ogisland.app.core.GlassFinish
import com.ogisland.app.core.IslandConfig
import com.ogisland.app.core.IslandRuntime
import com.ogisland.app.core.IslandSettings
import com.ogisland.app.core.IslandTheme
import com.ogisland.app.core.MapsNavigationLauncher
import com.ogisland.app.core.PlatformPermissions
import com.ogisland.app.core.PermissionAccessPolicy
import com.ogisland.app.core.PermissionAccessStatus
import com.ogisland.app.core.StopwatchEngine
import com.ogisland.app.core.TimerEngine
import com.ogisland.app.model.ActivityKind
import com.ogisland.app.model.ActivityPresentation
import com.ogisland.app.model.IslandActivity
import com.ogisland.app.model.PixelStyle
import com.ogisland.app.service.IslandOverlayService
import com.ogisland.app.service.SavedScreenRecording
import com.ogisland.app.service.ScreenRecordingService
import java.text.DateFormat
import java.util.Date

/** Native Android setup dashboard and local Island Studio. */
class MainActivity : Activity() {
    private enum class StartupTone { PENDING, SUCCESS, ERROR }
    private data class StartupFeedback(val message: String, val tone: StartupTone)

    private lateinit var settings: IslandSettings
    private var studioSelected = false
    private var pendingEnable = false
    private var startupFeedback: StartupFeedback? = null
    private var startupFeedbackView: TextView? = null
    private val startupFeedbackHandler = Handler(Looper.getMainLooper())
    private var startupFeedbackCheck: Runnable? = null
    private var startupFeedbackToken = 0
    private var preview: IslandCanvasView? = null
    private var currentRoot: LinearLayout? = null
    private var previewRootInsets: WindowInsets? = null
    private var previewObserverRegistered = false
    private val previewObserver = object : ActivityCoordinator.Observer {
        override fun onActivitiesChanged(activities: List<IslandActivity>) {
            preview?.setActivities(activities)
        }
    }
    private var pendingPresetExport: String? = null
    private var pendingHistoryExport: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = IslandSettings(this)
        studioSelected = savedInstanceState?.getBoolean(STATE_STUDIO_SELECTED) ?: false
        pendingEnable = savedInstanceState?.getBoolean(STATE_PENDING_ENABLE) ?: false
        pendingPresetExport = savedInstanceState?.getString(STATE_PENDING_PRESET_EXPORT)
        pendingHistoryExport = savedInstanceState?.getString(STATE_PENDING_HISTORY_EXPORT)
        ActivityCoordinator.setPriorityOrder(settings.priorityOrder())
        TimerEngine.resume(this)
        StopwatchEngine.resume(this)
        ScreenRecordingService.publishLast(this)
        window.statusBarColor = Color.rgb(6, 11, 20)
        window.navigationBarColor = Color.rgb(6, 11, 20)
        window.decorView.systemUiVisibility = 0
        render()
    }

    override fun onResume() {
        super.onResume()
        if (::settings.isInitialized) {
            ActivityCoordinator.setPriorityOrder(settings.priorityOrder())
            TimerEngine.resume(this)
            StopwatchEngine.resume(this)
            ScreenRecordingService.publishLast(this)
            ScreenRecordingService.consumeLastError()?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
            if (currentRoot != null) render()
            if (!previewObserverRegistered) {
                ActivityCoordinator.observe(previewObserver)
                previewObserverRegistered = true
            }
            updatePreviewCameraGeometry()
        }
    }

    @Deprecated("The Storage Access Framework result API is used for broad Android-version compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQUEST_SHARE_FILES -> {
                if (resultCode != RESULT_OK || data == null) return
                val uris = buildList<Uri> {
                    data.clipData?.let { clip ->
                        for (index in 0 until clip.itemCount) clip.getItemAt(index).uri?.let(::add)
                    }
                    data.data?.let(::add)
                }.distinct()
                if (uris.isEmpty()) {
                    Toast.makeText(this, "No files were selected", Toast.LENGTH_SHORT).show()
                    return
                }
                val types = uris.mapNotNull { uri -> runCatching { contentResolver.getType(uri) }.getOrNull() }.distinct()
                DragShareManager.shareUris(this, uris, types.singleOrNull() ?: "*/*")
            }
            REQUEST_SCREEN_CAPTURE -> {
                if (resultCode == RESULT_OK && data != null) startScreenRecordingService(resultCode, data)
                else {
                    ScreenRecordingService.cancelStart()
                    Toast.makeText(this, "Screen recording was not started", Toast.LENGTH_SHORT).show()
                    render()
                }
            }
            REQUEST_EXPORT_HISTORY -> {
                val document = pendingHistoryExport
                pendingHistoryExport = null
                if (resultCode != RESULT_OK || data?.data == null || document == null) return
                val saved = writeDocument(data.data!!, document)
                Toast.makeText(this, if (saved) "Activity history exported" else "Could not write the history file", Toast.LENGTH_LONG).show()
            }
            REQUEST_EXPORT_PRESET -> {
                val document = pendingPresetExport
                pendingPresetExport = null
                if (resultCode != RESULT_OK || data?.data == null || document == null) return
                val saved = runCatching {
                    contentResolver.openOutputStream(data.data!!, "wt")?.use { stream ->
                        stream.write(document.toByteArray(Charsets.UTF_8))
                    } != null
                }.getOrDefault(false)
                Toast.makeText(this, if (saved) "Preset exported" else "Could not write the preset file", Toast.LENGTH_LONG).show()
            }
            REQUEST_IMPORT_PRESET -> {
                if (resultCode != RESULT_OK || data?.data == null) return
                val document = readPresetDocument(data.data!!) ?: run {
                    Toast.makeText(this, "Could not read preset file (maximum 256 KB)", Toast.LENGTH_LONG).show()
                    return
                }
                val fallback = data.data?.lastPathSegment?.substringAfterLast(':')
                    ?.removeSuffix(".ogisland.json")?.removeSuffix(".json")
                importPresetDocument(document, fallback)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_STUDIO_SELECTED, studioSelected)
        outState.putBoolean(STATE_PENDING_ENABLE, pendingEnable)
        pendingPresetExport?.let { outState.putString(STATE_PENDING_PRESET_EXPORT, it) }
        pendingHistoryExport?.let { outState.putString(STATE_PENDING_HISTORY_EXPORT, it) }
        super.onSaveInstanceState(outState)
    }

    override fun onPause() {
        if (previewObserverRegistered) {
            ActivityCoordinator.removeObserver(previewObserver)
            previewObserverRegistered = false
        }
        preview?.setScreenActive(false)
        super.onPause()
    }

    override fun onDestroy() {
        startupFeedbackToken += 1
        startupFeedbackHandler.removeCallbacksAndMessages(null)
        startupFeedbackCheck = null
        startupFeedbackView = null
        if (previewObserverRegistered) ActivityCoordinator.removeObserver(previewObserver)
        previewObserverRegistered = false
        preview = null
        currentRoot = null
        previewRootInsets = null
        super.onDestroy()
    }

    @Deprecated("Permission callbacks are used to remain compatible with the minimum supported API")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQUEST_POST_NOTIFICATIONS -> if (pendingEnable) {
                pendingEnable = false
                startIsland()
            }
            REQUEST_BLUETOOTH -> {
                if (grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    refreshBluetoothMonitor()
                    Toast.makeText(this, "Connected-device status enabled", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Bluetooth device names remain off until you grant access", Toast.LENGTH_SHORT).show()
                }
                render()
            }
        }
    }

    private fun render() {
        startupFeedbackView = null
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(6, 11, 20))
            setOnApplyWindowInsetsListener { view, insets ->
                val top = if (Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.statusBars()).top else insets.systemWindowInsetTop
                val bottom = if (Build.VERSION.SDK_INT >= 30) insets.getInsets(WindowInsets.Type.navigationBars()).bottom else insets.systemWindowInsetBottom
                val islandOverlayVisible = IslandOverlayService.isRunning || IslandRuntime.isEnabled(this@MainActivity)
                val contentTopGap = if (islandOverlayVisible) dp(56) else dp(8)
                view.setPadding(dp(18), top + contentTopGap, dp(18), bottom + dp(18))
                previewRootInsets = insets
                view.post { updatePreviewCameraGeometry() }
                insets
            }
        }
        currentRoot = root

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(3), dp(2), dp(15))
        }
        val eyebrow = label("OG ISLAND   /   DEEP OCEAN SYSTEM", 10f, 0xFF76DFF7.toInt(), true).apply { letterSpacing = 0.12f }
        header.addView(eyebrow)
        val title = label(if (studioSelected) "Island Studio" else "Your island, alive.", 27f, Color.WHITE, true).apply {
            setPadding(0, dp(8), 0, dp(3))
        }
        header.addView(title)
        header.addView(label("Target · Galaxy A14 5G / Android 15", 12f, 0xFF8DA0B4.toInt(), false))
        root.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(Color.rgb(11, 19, 31), 18, 0xFF1C2B3B.toInt())
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val homeTab = tabButton("Overview", !studioSelected) { studioSelected = false; render() }
        val studioTab = tabButton("ISLAND STUDIO", studioSelected) { studioSelected = true; render() }
        tabs.addView(homeTab, LinearLayout.LayoutParams(0, dp(42), 1f))
        tabs.addView(studioTab, LinearLayout.LayoutParams(0, dp(42), 1f))
        root.addView(tabs, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(7) })

        val scroll = ScrollView(this).apply {
            clipToPadding = false
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(24))
        }
        if (studioSelected) buildStudio(body) else buildOverview(body)
        scroll.addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        root.requestApplyInsets()
    }

    private fun buildOverview(parent: LinearLayout) {
        val config = settings.snapshot()
        val previewCard = card(parent)
        previewCard.addView(label("CAMERA-INTEGRATED PREVIEW", 10f, 0xFF91A5B9.toInt(), true))
        previewCard.addView(label("The compact pill stays attached to your camera.", 13f, 0xFFE8F3FB.toInt(), false).apply { setPadding(0, dp(5), 0, dp(5)) })
        val previewFrame = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = rounded(0xFF05080D.toInt(), 20, 0xFF172536.toInt())
            setPadding(dp(8), dp(7), dp(8), dp(7))
        }
        val canvas = IslandCanvasView(this).apply { setPreviewMode(true) }
        setPreviewCanvas(canvas)
        previewFrame.addView(canvas, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(110)))
        previewCard.addView(previewFrame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(124)).apply { topMargin = dp(9) })
        parent.addView(primaryButton(if (IslandRuntime.isEnabled(this)) "Turn Dynamic Island off" else "Enable Dynamic Island") {
            if (IslandRuntime.isEnabled(this) || IslandOverlayService.isRunning) stopIsland() else requestEnable()
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(12) })
        startupFeedback?.let { addStartupFeedback(parent, it) }

        val permissionsCard = card(parent)
        permissionsCard.addView(sectionTitle("Permissions & privacy"))
        permissionsCard.addView(label("Only enable the access you want. Notification and media details stay on this device.", 12f, 0xFF9BAFC2.toInt(), false).apply { setPadding(0, dp(4), 0, dp(9)) })
        permissionRow(
            permissionsCard,
            "Display over other apps",
            PermissionAccessPolicy.overlay(PlatformPermissions.hasOverlay(this)),
        ) { requestOverlayPermission() }
        permissionRow(
            permissionsCard,
            "Notification & media access",
            PermissionAccessPolicy.notificationAccess(PlatformPermissions.hasNotificationAccess(this)),
        ) { requestNotificationAccess() }
        val bluetoothStatus = PermissionAccessPolicy.bluetoothConnect(
            apiLevel = Build.VERSION.SDK_INT,
            granted = Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED,
        )
        if (bluetoothStatus != null) {
            permissionRow(
                permissionsCard,
                "Connected Bluetooth device names",
                bluetoothStatus,
            ) { requestBluetoothAccess() }
        }
        val notificationsGranted = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
        permissionRow(
            permissionsCard,
            "Service notification",
            PermissionAccessPolicy.postNotifications(Build.VERSION.SDK_INT, notificationsGranted),
        ) { requestNotificationPostPermission() }

        val quick = card(parent)
        quick.addView(sectionTitle("Quick activities"))
        quick.addView(label("Timer and stopwatch run locally. Screen recording asks Android for fresh consent each time; navigation and downloads use public APIs.", 12f, 0xFF9BAFC2.toInt(), false).apply { setPadding(0, dp(3), 0, dp(12)) })
        val activityRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        activityRow.addView(secondaryButton("＋  Timer") { showTimerDialog() }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { rightMargin = dp(5) })
        activityRow.addView(secondaryButton(if (StopwatchEngine.isRunning(this)) "Ⅱ  Stopwatch" else "◷  Stopwatch") {
            if (StopwatchEngine.isRunning(this)) StopwatchEngine.toggle(this) else StopwatchEngine.start(this)
            Toast.makeText(this, "Stopwatch updated", Toast.LENGTH_SHORT).show()
            render()
        }, LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(5) })
        quick.addView(activityRow)
        quick.addView(secondaryButton("▧  Share file(s) from device") { requestFileShare() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(7) })
        quick.addView(secondaryButton("⌖  Navigate to a destination") { showNavigationDialog() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(7) })
        quick.addView(secondaryButton("↓  Download from a URL") { showDownloadDialog() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(7) })
        val recordingButton = when {
            ScreenRecordingService.isRecording -> "■  Stop screen recording"
            ScreenRecordingService.isStarting -> "Starting screen recording…"
            else -> "◉  Record this screen"
        }
        quick.addView(secondaryButton(recordingButton) {
            when {
                ScreenRecordingService.isRecording -> stopScreenRecording()
                ScreenRecordingService.isStarting -> Unit
                else -> showScreenRecordingRationale()
            }
        }.apply { isEnabled = !ScreenRecordingService.isStarting }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(7) })
        val resetButton = textButton("Reset stopwatch", 11f, 0xFF9EB1C3.toInt(), false) {
            StopwatchEngine.reset(this)
            render()
        }
        quick.addView(resetButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(35)).apply { topMargin = dp(4) })

        val recordings = ScreenRecordingService.recordings(this)
        val recordingsCard = card(parent)
        recordingsCard.addView(sectionTitle("Screen recordings · ${recordings.size}"))
        recordingsCard.addView(label("Saved in OG Island's app-specific Movies folder. Share or delete recordings here; Android removes them when the app is uninstalled.", 11f, 0xFF9BAFC2.toInt(), false).apply { setPadding(0, 0, 0, dp(8)) })
        if (recordings.isEmpty()) {
            recordingsCard.addView(label("No recordings yet. Choose Record this screen and approve Android's capture prompt.", 12f, 0xFF94A8BB.toInt(), false))
        } else {
            recordings.forEachIndexed { index, recording ->
                val entry = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, dp(8)) }
                entry.addView(label(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(recording.modifiedAtMs)), 12f, Color.WHITE, true))
                entry.addView(label("${recording.fileName} · ${formatBytes(recording.sizeBytes)}", 10f, 0xFF91A5B9.toInt(), false).apply { setPadding(0, dp(2), 0, dp(7)) })
                val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                actions.addView(smallAction("Open") { ScreenRecordingService.open(this@MainActivity, recording.uri) }, LinearLayout.LayoutParams(0, dp(34), 1f).apply { rightMargin = dp(4) })
                actions.addView(smallAction("Share") { ScreenRecordingService.share(this@MainActivity, recording.uri) }, LinearLayout.LayoutParams(0, dp(34), 1f).apply { leftMargin = dp(2); rightMargin = dp(2) })
                actions.addView(smallAction("Delete") { confirmDeleteRecording(recording) }, LinearLayout.LayoutParams(0, dp(34), 1f).apply { leftMargin = dp(4) })
                entry.addView(actions)
                recordingsCard.addView(entry)
                if (index < recordings.lastIndex) {
                    recordingsCard.addView(View(this).apply { setBackgroundColor(0xFF1B2B3D.toInt()) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)))
                }
            }
        }

        val activityCard = card(parent)
        activityCard.addView(sectionTitle("What is active now"))
        val active = ActivityPresentation.groupNotifications(ActivityCoordinator.snapshot())
        if (active.isEmpty()) {
            activityCard.addView(label("No activities are active. Start music, a timer or connect a device to see independent mini pills here.", 12f, 0xFF94A8BB.toInt(), false))
        } else {
            active.take(6).forEach { item ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(7), 0, dp(7))
                }
                val dot = View(this).apply { background = rounded(item.kind.accent, 20, item.kind.accent) }
                row.addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(11) })
                val copy = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                copy.addView(label(item.title, 13f, Color.WHITE, true))
                copy.addView(label(item.detail.ifBlank { item.kind.label }, 10f, 0xFF91A5B9.toInt(), false).apply { setPadding(0, dp(2), 0, 0) })
                row.addView(copy, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                activityCard.addView(row)
            }
        }

        val historyCard = card(parent)
        historyCard.addView(sectionTitle("Local activity history"))
        val historyEnabled = settings.isActivityHistoryEnabled()
        val historyCount = ActivityHistoryStore.entries(this).size
        historyCard.addView(label(
            if (historyEnabled) "On · titles and timestamps stay on this device. Notification message bodies are never recorded."
            else "Off by default · turn on to keep a compact, on-device activity timeline.",
            11f,
            0xFF9BAFC2.toInt(),
            false,
        ).apply { setPadding(0, 0, 0, dp(8)) })
        historyCard.addView(secondaryButton(if (historyEnabled) "View activity history ($historyCount)" else "Enable local history") {
            if (historyEnabled) showActivityHistory() else {
                settings.setActivityHistoryEnabled(true)
                ActivityHistoryStore.recordSnapshot(this, ActivityCoordinator.snapshot())
                Toast.makeText(this, "Local activity history enabled", Toast.LENGTH_SHORT).show()
                render()
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)))
        if (historyCount > 0) {
            historyCard.addView(secondaryButton("Export history JSON") { requestHistoryExport() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40)).apply { topMargin = dp(6) })
        }
        if (!historyEnabled && historyCount > 0) {
            historyCard.addView(textButton("View or clear saved history", 11f, 0xFF91A5B9.toInt(), false) {
                showActivityHistory()
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(38)).apply { topMargin = dp(3) })
        }
        if (historyEnabled) {
            historyCard.addView(textButton("Turn history off", 11f, 0xFF91A5B9.toInt(), false) {
                settings.setActivityHistoryEnabled(false)
                Toast.makeText(this, "Local activity history disabled", Toast.LENGTH_SHORT).show()
                render()
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(38)).apply { topMargin = dp(3) })
        }

        val limitations = card(parent)
        limitations.addView(sectionTitle("Designed for Android, not around it"))
        limitations.addView(label("OG Island uses the system cutout and user-granted notification access. It does not read private app internals, capture audio, intercept accessibility events or upload notification content. Some controls are available only when the source app publishes them.", 12f, 0xFF9BAFC2.toInt(), false))
        parent.addView(textButton("Open Island Studio  →", 13f, config.primaryColor, true) { studioSelected = true; render() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)).apply { topMargin = dp(7) })
    }

    private fun buildStudio(parent: LinearLayout) {
        var current = settings.snapshot()
        val previewCard = card(parent)
        previewCard.addView(sectionTitle("Real-time preview"))
        previewCard.addView(label("Same Canvas renderer as the live overlay · saved locally", 11f, 0xFF91A5B9.toInt(), false))
        val previewFrame = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = rounded(0xFF04070C.toInt(), 20, 0xFF172536.toInt())
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        val studioPreview = IslandCanvasView(this).apply { setPreviewMode(true) }
        setPreviewCanvas(studioPreview)
        previewFrame.addView(studioPreview, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(105)))
        previewCard.addView(previewFrame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(118)).apply { topMargin = dp(10) })

        val appearance = card(parent)
        appearance.addView(sectionTitle("Appearance · glass & geometry"))
        addEnumSpinner(appearance, "Theme", IslandTheme.entries.map { it.title }, IslandTheme.entries.indexOf(current.theme)) { index ->
            current = current.copy(theme = IslandTheme.entries[index], customPrimary = Color.TRANSPARENT, customSecondary = Color.TRANSPARENT, customGlow = Color.TRANSPARENT)
            savePreview(current)
        }
        addSlider(appearance, "Pill width", 136, 300, current.widthDp, "dp") { value -> current = current.copy(widthDp = value); savePreview(current) }
        addSlider(appearance, "Pill height", 30, 62, current.heightDp, "dp") { value -> current = current.copy(heightDp = value); savePreview(current) }
        addSlider(appearance, "Corner radius", 12, 38, current.cornerRadiusDp, "dp") { value -> current = current.copy(cornerRadiusDp = value); savePreview(current) }
        addSlider(appearance, "Border thickness", 5, 40, (current.borderWidthDp * 10).toInt(), "×0.1 dp") { value -> current = current.copy(borderWidthDp = value / 10f); savePreview(current) }
        addSlider(appearance, "Glass transparency", 55, 100, (current.transparency * 100).toInt(), "%") { value -> current = current.copy(transparency = value / 100f); savePreview(current) }
        addSlider(appearance, "Camera horizontal offset", -80, 80, current.horizontalOffsetDp, "dp") { value -> current = current.copy(horizontalOffsetDp = value); savePreview(current) }
        addSlider(appearance, "Camera vertical offset", -40, 80, current.verticalOffsetDp, "dp") { value -> current = current.copy(verticalOffsetDp = value); savePreview(current) }
        appearance.addView(secondaryButton("Set custom accent colours") { showCustomColors(current) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)).apply { topMargin = dp(8) })

        val animation = card(parent)
        animation.addView(sectionTitle("Animation engine"))
        addEnumSpinner(animation, "Border animation", BorderStyle.entries.map { it.title }, BorderStyle.entries.indexOf(current.borderStyle)) { index -> current = current.copy(borderStyle = BorderStyle.entries[index]); savePreview(current) }
        addEnumSpinner(animation, "Expansion morph", ExpansionStyle.entries.map { it.title }, ExpansionStyle.entries.indexOf(current.expansionStyle)) { index -> current = current.copy(expansionStyle = ExpansionStyle.entries[index]); savePreview(current) }
        addEnumSpinner(animation, "Glass finish", GlassFinish.entries.map { it.title }, GlassFinish.entries.indexOf(current.glassFinish)) { index -> current = current.copy(glassFinish = GlassFinish.entries[index]); savePreview(current) }
        addEnumSpinner(animation, "Pixel matrix", PixelStyle.entries.map { it.name.lowercase().replaceFirstChar(Char::uppercase) }, PixelStyle.entries.indexOf(current.pixelStyle)) { index -> current = current.copy(pixelStyle = PixelStyle.entries[index]); savePreview(current) }
        addEnumSpinner(animation, "Animation quality", AnimationQuality.entries.map { it.title }, AnimationQuality.entries.indexOf(current.quality)) { index -> current = current.copy(quality = AnimationQuality.entries[index]); savePreview(current) }
        addSlider(animation, "Glow intensity", 0, 100, (current.glowIntensity * 100).toInt(), "%") { value -> current = current.copy(glowIntensity = value / 100f); savePreview(current) }
        addSlider(animation, "Animation speed", 25, 250, (current.animationSpeed * 100).toInt(), "%") { value -> current = current.copy(animationSpeed = value / 100f); savePreview(current) }
        addToggle(animation, "Living pixel idle", current.idlePixelsEnabled) { enabled -> current = current.copy(idlePixelsEnabled = enabled); savePreview(current) }

        val behaviour = card(parent)
        behaviour.addView(sectionTitle("Activities · gestures · behaviour"))
        addToggle(behaviour, "Mini pills", current.miniPillsEnabled) { enabled -> current = current.copy(miniPillsEnabled = enabled); savePreview(current) }
        val standardCollapseSeconds = listOf(0, 2, 4, 6, 10, 15)
        val collapseSeconds = (standardCollapseSeconds + current.autoCollapseSeconds).distinct()
        val collapseOptions = collapseSeconds.map { if (it == 0) "Disabled" else if (it !in standardCollapseSeconds) "Custom · ${it}s" else "$it seconds" }
        addEnumSpinner(behaviour, "Auto-collapse", collapseOptions, collapseSeconds.indexOf(current.autoCollapseSeconds).coerceAtLeast(0)) { index -> current = current.copy(autoCollapseSeconds = collapseSeconds[index]); savePreview(current) }
        behaviour.addView(secondaryButton("Set custom collapse duration") {
            val input = EditText(this).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER; setText(current.autoCollapseSeconds.takeIf { it > 0 }?.toString() ?: "6"); hint = "Seconds (0 disables)" }
            AlertDialog.Builder(this).setTitle("Auto-collapse delay").setMessage("Choose 0 to keep the island expanded, or 1–600 seconds.").setView(input)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save") { _, _ ->
                    val seconds = input.text.toString().toIntOrNull()?.coerceIn(0, 600) ?: 6
                    current = current.copy(autoCollapseSeconds = seconds)
                    savePreview(current)
                    render()
                }.show()
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)).apply { topMargin = dp(7) })
        behaviour.addView(secondaryButton("Per-activity collapse overrides · ${current.collapseOverrides.size}") {
            showCollapsePolicyDialog(current) { updated ->
                current = updated
                savePreview(current)
                render()
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)).apply { topMargin = dp(7) })
        val tapChoices = listOf(GestureBehavior.NONE, GestureBehavior.TOGGLE_EXPANSION, GestureBehavior.OPEN_ACTIVITY, GestureBehavior.QUICK_CONTROLS)
        val doubleTapChoices = listOf(GestureBehavior.NONE, GestureBehavior.OPEN_ACTIVITY, GestureBehavior.TOGGLE_EXPANSION, GestureBehavior.QUICK_CONTROLS)
        val longPressChoices = listOf(GestureBehavior.NONE, GestureBehavior.QUICK_CONTROLS, GestureBehavior.TOGGLE_EXPANSION, GestureBehavior.OPEN_ACTIVITY)
        val horizontalChoices = listOf(GestureBehavior.NONE, GestureBehavior.SWITCH_ACTIVITY, GestureBehavior.EXPAND_COLLAPSE)
        val verticalChoices = listOf(GestureBehavior.NONE, GestureBehavior.EXPAND_COLLAPSE, GestureBehavior.SWITCH_ACTIVITY)
        addEnumSpinner(behaviour, "Tap", tapChoices.map { it.title }, tapChoices.indexOf(current.tapGesture)) { index -> current = current.copy(tapGesture = tapChoices[index]); savePreview(current) }
        addEnumSpinner(behaviour, "Double tap", doubleTapChoices.map { it.title }, doubleTapChoices.indexOf(current.doubleTapGesture)) { index -> current = current.copy(doubleTapGesture = doubleTapChoices[index]); savePreview(current) }
        addEnumSpinner(behaviour, "Long press", longPressChoices.map { it.title }, longPressChoices.indexOf(current.longPressGesture)) { index -> current = current.copy(longPressGesture = longPressChoices[index]); savePreview(current) }
        addEnumSpinner(behaviour, "Horizontal swipe", horizontalChoices.map { it.title }, horizontalChoices.indexOf(current.horizontalSwipeGesture)) { index -> current = current.copy(horizontalSwipeGesture = horizontalChoices[index]); savePreview(current) }
        addEnumSpinner(behaviour, "Vertical swipe", verticalChoices.map { it.title }, verticalChoices.indexOf(current.verticalSwipeGesture)) { index -> current = current.copy(verticalSwipeGesture = verticalChoices[index]); savePreview(current) }
        behaviour.addView(label("Gesture choices apply to the live island and remain saved on this device.", 10.5f, 0xFF9BAFC2.toInt(), false).apply { setPadding(0, dp(5), 0, dp(6)) })
        addToggle(behaviour, "Keep local activity history (titles only)", settings.isActivityHistoryEnabled()) { enabled ->
            settings.setActivityHistoryEnabled(enabled)
            if (enabled) ActivityHistoryStore.recordSnapshot(this, ActivityCoordinator.snapshot())
            Toast.makeText(this, if (enabled) "Local activity history enabled" else "Local activity history disabled", Toast.LENGTH_SHORT).show()
        }

        val priorities = card(parent)
        priorities.addView(sectionTitle("Activity priority & ordering"))
        priorities.addView(label("Higher items win the camera pill. Mini pills remain independent; drag within a priority group to reorder.", 11f, 0xFF91A5B9.toInt(), false).apply { setPadding(0, 0, 0, dp(8)) })
        settings.priorityOrder().forEachIndexed { index, kind ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(3), 0, dp(3)) }
            row.addView(label("${index + 1}.  ${kind.label}", 12f, 0xFFDDEAF4.toInt(), false), LinearLayout.LayoutParams(0, dp(36), 1f))
            row.addView(smallAction("↑") { movePriority(kind, -1); render() }, LinearLayout.LayoutParams(dp(36), dp(34)).apply { rightMargin = dp(4) })
            row.addView(smallAction("↓") { movePriority(kind, 1); render() }, LinearLayout.LayoutParams(dp(36), dp(34)))
            priorities.addView(row)
        }

        val presets = card(parent)
        presets.addView(sectionTitle("Your presets"))
        presets.addView(label("Keep looks on this device, or export/import a portable JSON preset.", 11f, 0xFF91A5B9.toInt(), false))
        presets.addView(secondaryButton("Save current preset") { showSavePresetDialog(current) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)).apply { topMargin = dp(9) })
        presets.addView(secondaryButton("Import preset from file") { requestPresetImport() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42)).apply { topMargin = dp(7) })
        settings.presetNames().forEach { name ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(label(name, 11f, Color.WHITE, true), LinearLayout.LayoutParams(0, dp(42), 1f))
            row.addView(smallAction("Load") {
                settings.loadPreset(name)?.let { current = it; settings.save(it); render() }
            }, LinearLayout.LayoutParams(dp(52), dp(34)).apply { rightMargin = dp(4) })
            row.addView(smallAction("Export") { requestPresetExport(name) }, LinearLayout.LayoutParams(dp(58), dp(34)).apply { rightMargin = dp(4) })
            row.addView(smallAction("Delete") { confirmDeletePreset(name) }, LinearLayout.LayoutParams(dp(58), dp(34)))
            presets.addView(row)
        }

        val privacy = card(parent)
        privacy.addView(sectionTitle("Privacy & limits"))
        privacy.addView(label("Notification previews stay local. Replies and mark-as-read actions appear only when the source notification publishes a RemoteInput or matching action; replies require your confirmation. Activity history is opt-in, titles-only and exportable. Screen recording requires Android's consent each session and captures no audio. Android does not expose private video metadata or unrestricted audio levels to an overlay.", 11f, 0xFF9BAFC2.toInt(), false))
    }

    private fun showCollapsePolicyDialog(config: IslandConfig, onSave: (IslandConfig) -> Unit) {
        val kinds = ActivityKind.entries
        var selectedKind = kinds.first()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), 0)
        }
        val picker = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, kinds.map { it.label })
        }
        val delayInput = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "Seconds (0 disables)"
        }
        val summary = label("Choose an activity type.", 11f, 0xFF91A5B9.toInt(), false)
        content.addView(picker, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)))
        content.addView(delayInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)))
        content.addView(summary, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        fun showKind(kind: ActivityKind) {
            selectedKind = kind
            val override = config.collapseOverrides[kind]
            delayInput.setText((override ?: config.autoCollapseSeconds).toString())
            summary.text = if (override == null) {
                "Using global default: ${config.autoCollapseSeconds} seconds. Saving adds a per-type override."
            } else {
                "Current override: $override seconds. Use the reset button to inherit the global default."
            }
        }
        showKind(selectedKind)
        picker.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parentView: android.widget.AdapterView<*>?) = Unit
            override fun onItemSelected(parentView: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                kinds.getOrNull(position)?.let(::showKind)
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Per-activity auto-collapse")
            .setMessage("Choose a delay from 0 to 600 seconds. Zero disables collapse for this activity type.")
            .setView(content)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Use global default") { _, _ ->
                onSave(config.copy(collapseOverrides = config.collapseOverrides - selectedKind))
            }
            .setPositiveButton("Save override") { _, _ ->
                val seconds = delayInput.text.toString().toIntOrNull()
                if (seconds == null) {
                    Toast.makeText(this, "Enter a delay from 0 to 600 seconds", Toast.LENGTH_LONG).show()
                } else {
                    onSave(config.copy(collapseOverrides = config.collapseOverrides + (selectedKind to seconds.coerceIn(0, 600))))
                }
            }
            .show()
    }

    private fun showActivityHistory() {
        val entries = ActivityHistoryStore.entries(this).asReversed()
        val builder = AlertDialog.Builder(this).setTitle("Recent activity")
        if (entries.isEmpty()) {
            builder.setMessage("No activity has been recorded yet. History starts when the island service observes an activity.")
        } else {
            val formatter = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            val rows = entries.map { entry ->
                "${formatter.format(Date(entry.timestampMs))}  ·  ${entry.event}\n${entry.kind}: ${entry.title}"
            }
            builder.setAdapter(ArrayAdapter(this, android.R.layout.simple_list_item_1, rows)) { _, _ -> }
        }
        builder.setNeutralButton("Clear history") { _, _ ->
            ActivityHistoryStore.clear(this)
            Toast.makeText(this, "Activity history cleared", Toast.LENGTH_SHORT).show()
            render()
        }
        builder.setPositiveButton("Done", null).show()
    }

    private fun setPreviewCanvas(canvas: IslandCanvasView) {
        preview = canvas
        canvas.setActivities(ActivityCoordinator.snapshot())
        canvas.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updatePreviewCameraGeometry() }
        canvas.post { updatePreviewCameraGeometry() }
    }

    private fun updatePreviewCameraGeometry() {
        val canvas = preview ?: return
        if (canvas.width <= 0 || canvas.height <= 0) return
        val origin = IntArray(2)
        window.decorView.getLocationOnScreen(origin)
        val display = CameraGeometryManager.resolve(
            this,
            rootInsets = previewRootInsets ?: window.decorView.rootWindowInsets,
            windowOriginX = origin[0],
            windowOriginY = origin[1],
        )
        val placement = IslandBoundsManager.resolve(
            display,
            settings.snapshot(),
            miniActivityCount = canvas.miniActivityCount(),
            hasMainActivity = canvas.hasMainActivityForLayout(),
            expanded = canvas.isExpandedForLayout(),
            expandedMiniList = canvas.isMiniListExpandedForLayout(),
            miniPageStart = canvas.miniPageStartForLayout(),
        )
        val scale = IslandBoundsManager.previewScale(canvas.width.toFloat(), display.screenWidthPx)
        val previewCutout = display.cutoutBounds?.let { bounds ->
            RectF(
                IslandBoundsManager.previewCoordinate(bounds.left.toFloat(), scale),
                IslandBoundsManager.previewCoordinate(bounds.top.toFloat(), scale),
                IslandBoundsManager.previewCoordinate(bounds.right.toFloat(), scale),
                IslandBoundsManager.previewCoordinate(bounds.bottom.toFloat(), scale),
            )
        }
        val previewCutoutPath = display.cutoutPath?.let { source ->
            Path(source).apply { transform(Matrix().apply { setScale(scale, scale) }) }
        }
        val pillCenterOnScreen = placement.windowLeftPx + placement.pillCenterXPx
        canvas.setPreviewGeometry(
            cutoutBounds = previewCutout,
            pillCenterXPx = IslandBoundsManager.previewCoordinate(pillCenterOnScreen, scale),
            pillTopPx = IslandBoundsManager.previewCoordinate(placement.windowTopPx.toFloat(), scale),
            displayScale = scale,
            cutoutPath = previewCutoutPath,
        )
    }

    private fun savePreview(config: IslandConfig) {
        settings.save(config)
        preview?.applySettings()
        updatePreviewCameraGeometry()
    }

    private fun addEnumSpinner(parent: LinearLayout, title: String, labels: List<String>, selected: Int, onSelected: (Int) -> Unit) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(5), 0, dp(5)) }
        row.addView(label(title, 12f, 0xFFD7E5F0.toInt(), false), LinearLayout.LayoutParams(0, dp(46), 1f))
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, labels)
            setSelection(selected.coerceIn(labels.indices))
            background = rounded(Color.rgb(17, 29, 44), 12, 0xFF25374A.toInt())
            setPadding(dp(9), 0, dp(9), 0)
        }
        row.addView(spinner, LinearLayout.LayoutParams(dp(176), dp(42)))
        parent.addView(row)
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parentView: android.widget.AdapterView<*>?) = Unit
            override fun onItemSelected(parentView: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position != selected) onSelected(position)
            }
        }
    }

    private fun addSlider(parent: LinearLayout, title: String, minimum: Int, maximum: Int, initial: Int, unit: String, onValue: (Int) -> Unit) {
        val labelRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(7), 0, 0) }
        val titleView = label(title, 11.5f, 0xFFD5E3EE.toInt(), false)
        val initialLabel = if (unit == "×0.1 dp") String.format("%.1f dp", initial / 10f) else "$initial $unit"
        val valueView = label(initialLabel, 10f, 0xFF81DDF3.toInt(), true).apply { gravity = Gravity.RIGHT }
        labelRow.addView(titleView, LinearLayout.LayoutParams(0, dp(25), 1f))
        labelRow.addView(valueView, LinearLayout.LayoutParams(dp(86), dp(25)))
        parent.addView(labelRow)
        val seek = SeekBar(this).apply {
            max = maximum - minimum
            progress = (initial - minimum).coerceIn(0, max)
            progressTintList = android.content.res.ColorStateList.valueOf(0xFF1BC8F4.toInt())
            thumbTintList = android.content.res.ColorStateList.valueOf(0xFFB7F2FF.toInt())
        }
        parent.addView(seek, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(37)))
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val value = minimum + progress
                valueView.text = if (unit == "×0.1 dp") String.format("%.1f dp", value / 10f) else "$value $unit"
                if (fromUser) onValue(value)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
    }

    private fun addToggle(parent: LinearLayout, title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        val toggle = Switch(this).apply {
            text = title
            textSize = 12f
            setTextColor(0xFFD5E3EE.toInt())
            isChecked = checked
            thumbTintList = android.content.res.ColorStateList.valueOf(if (checked) 0xFFB8F5FF.toInt() else 0xFFADB8C3.toInt())
            trackTintList = android.content.res.ColorStateList.valueOf(if (checked) 0xFF1B718C.toInt() else 0xFF334150.toInt())
            setPadding(0, dp(7), 0, dp(7))
        }
        parent.addView(toggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(47)))
        toggle.setOnCheckedChangeListener { _, value -> onChange(value) }
    }

    private fun permissionRow(parent: LinearLayout, title: String, status: PermissionAccessStatus, onClick: () -> Unit) {
        val grantedColor = 0xFF79E3BF.toInt()
        val pendingColor = if (status.requiredForIsland) 0xFFFFD27D.toInt() else 0xFF78D8F0.toInt()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            minimumHeight = dp(58)
            setPadding(0, dp(8), 0, dp(8))
            contentDescription = "$title. ${status.statusText}"
            setOnClickListener { onClick() }
        }
        val copy = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        copy.addView(label(title, 12f, Color.WHITE, true))
        copy.addView(
            label(status.statusText, 10f, if (status.granted) grantedColor else pendingColor, false).apply {
                setPadding(0, dp(3), dp(6), 0)
            },
        )
        row.addView(copy, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val badgeColor = if (status.granted) grantedColor else pendingColor
        row.addView(TextView(this).apply {
            text = status.badgeText
            gravity = Gravity.CENTER
            textSize = 8f
            letterSpacing = 0.04f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(badgeColor)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = rounded(
                if (status.granted) 0xFF102820.toInt() else 0xFF132337.toInt(),
                10,
                if (status.granted) 0xFF275A4A.toInt() else 0xFF2A4C66.toInt(),
            )
        })
        parent.addView(row)
        parent.addView(View(this).apply { setBackgroundColor(0xFF182637.toInt()) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)))
    }

    private fun showNavigationDialog() {
        val destination = EditText(this).apply {
            hint = "Place, address or business"
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF71869A.toInt())
        }
        AlertDialog.Builder(this)
            .setTitle("Navigate with Maps")
            .setMessage("Enter a destination. OG Island opens Google Maps when installed, then shows turn-by-turn details only if Maps publishes its navigation notification.")
            .setView(destination)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Open navigation") { _, _ ->
                val query = destination.text.toString().trim()
                if (MapsNavigationLauncher.launch(this, query)) {
                    Toast.makeText(this, "Opening navigation", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "No compatible navigation app was found", Toast.LENGTH_LONG).show()
                }
            }
            .show()
    }

    private fun showDownloadDialog() {
        val urlInput = EditText(this).apply {
            hint = "https://example.com/file.zip"
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF71869A.toInt())
        }
        AlertDialog.Builder(this)
            .setTitle("Download a file")
            .setMessage("OG Island sends the URL to Android DownloadManager. The file is saved in OG Island's app-specific Downloads folder and appears as a tracked activity while the island is running.")
            .setView(urlInput)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Download") { _, _ ->
                val url = urlInput.text.toString().trim()
                if (!DownloadManagerActivityMonitor.isHttpsUrl(url)) {
                    Toast.makeText(this, "Enter a valid HTTPS URL", Toast.LENGTH_LONG).show()
                } else {
                    val id = DownloadManagerActivityMonitor.enqueue(this, url)
                    Toast.makeText(
                        this,
                        if (id != null) "Download queued" else "Android could not start this download",
                        Toast.LENGTH_LONG,
                    ).show()
                    if (id != null) render()
                }
            }
            .show()
    }

    private fun showScreenRecordingRationale() {
        AlertDialog.Builder(this)
            .setTitle("Record this screen?")
            .setMessage("Android will show its screen-capture consent prompt. OG Island records video only (no microphone or audio) and saves it in this app's on-device recordings. When notifications are allowed, its ongoing notification includes Stop; Android also provides system stop controls. You can stop at any time.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Continue") { _, _ -> requestScreenCaptureConsent() }
            .show()
    }

    private fun requestScreenCaptureConsent() {
        ScreenRecordingService.markStarting()
        try {
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(manager.createScreenCaptureIntent(), REQUEST_SCREEN_CAPTURE)
        } catch (_: Exception) {
            ScreenRecordingService.cancelStart()
            Toast.makeText(this, "Android screen capture is unavailable on this device", Toast.LENGTH_LONG).show()
            render()
        }
    }

    private fun startScreenRecordingService(resultCode: Int, resultData: Intent) {
        val start = Intent(this, ScreenRecordingService::class.java)
            .putExtra(ScreenRecordingService.EXTRA_RESULT_CODE, resultCode)
            .putExtra(ScreenRecordingService.EXTRA_RESULT_DATA, resultData)
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(start) else startService(start)
            Toast.makeText(this, "Starting screen recording", Toast.LENGTH_SHORT).show()
            window.decorView.postDelayed({
                if (!isFinishing) {
                    ScreenRecordingService.consumeLastError()?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
                    render()
                }
            }, 900L)
        } catch (_: Exception) {
            ScreenRecordingService.cancelStart()
            Toast.makeText(this, "Android could not start the screen recorder", Toast.LENGTH_LONG).show()
            render()
        }
    }

    private fun stopScreenRecording() {
        if (!ScreenRecordingService.stop(this)) {
            Toast.makeText(this, "Could not stop screen recording", Toast.LENGTH_LONG).show()
        }
        window.decorView.postDelayed({
            if (!isFinishing) {
                ScreenRecordingService.consumeLastError()?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
                render()
            }
        }, 900L)
    }

    private fun showTimerDialog() {
        val picker = NumberPicker(this).apply { minValue = 1; maxValue = 180; value = 5; wrapSelectorWheel = false }
        val labelInput = EditText(this).apply {
            hint = "Timer label (optional)"
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF71869A.toInt())
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(12), dp(18), dp(6)) }
        content.addView(label("Duration in minutes", 12f, 0xFFD7E5F0.toInt(), false))
        content.addView(picker, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(100)))
        content.addView(labelInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(50)))
        AlertDialog.Builder(this)
            .setTitle("Start a timer")
            .setView(content)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Start") { _, _ ->
                TimerEngine.start(this, picker.value * 60L, labelInput.text.toString().ifBlank { "Timer" })
                Toast.makeText(this, "Timer started", Toast.LENGTH_SHORT).show()
                render()
            }
            .show()
    }

    private fun showCustomColors(config: IslandConfig) {
        val fields = listOf("Primary", "Secondary", "Glow")
        val inputs = fields.mapIndexed { index, title ->
            EditText(this).apply {
                hint = "$title colour · #18C8F8"
                setSingleLine(true)
                setTextColor(Color.WHITE)
                setHintTextColor(0xFF71869A.toInt())
                setText(String.format("#%06X", (listOf(config.primaryColor, config.secondaryColor, config.glowColor)[index] and 0xFFFFFF)))
            }
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(10), dp(18), 0) }
        inputs.forEach { content.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48))) }
        AlertDialog.Builder(this).setTitle("Custom neon colours").setMessage("Use a hex colour such as #18C8F8.").setView(content)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Apply") { _, _ ->
                try {
                    val colors = inputs.map { Color.parseColor(it.text.toString().trim()) }
                    val updated = config.copy(customPrimary = colors[0], customSecondary = colors[1], customGlow = colors[2])
                    settings.save(updated)
                    preview?.applySettings()
                    render()
                } catch (_: IllegalArgumentException) {
                    Toast.makeText(this, "Enter valid hex colours, for example #18C8F8", Toast.LENGTH_LONG).show()
                }
            }.show()
    }

    private fun confirmDeleteRecording(recording: SavedScreenRecording) {
        AlertDialog.Builder(this)
            .setTitle("Delete screen recording?")
            .setMessage("${recording.fileName} will be removed from this device. This cannot be undone.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                if (ScreenRecordingService.delete(this, recording.fileName)) {
                    Toast.makeText(this, "Recording deleted", Toast.LENGTH_SHORT).show()
                    render()
                } else {
                    Toast.makeText(this, "Recording could not be deleted", Toast.LENGTH_LONG).show()
                }
            }
            .show()
    }

    private fun confirmDeletePreset(name: String) {
        AlertDialog.Builder(this)
            .setTitle("Delete preset?")
            .setMessage("“$name” will be removed from this device. An exported JSON file is not affected.")
            .setNegativeButton("Keep", null)
            .setPositiveButton("Delete") { _, _ ->
                if (settings.deletePreset(name)) {
                    Toast.makeText(this, "Preset deleted", Toast.LENGTH_SHORT).show()
                    render()
                } else {
                    Toast.makeText(this, "Preset was not found", Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private fun requestHistoryExport() {
        pendingHistoryExport = ActivityHistoryStore.exportJson(this)
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "og-island-activity-history.json")
        }
        try {
            startActivityForResult(intent, REQUEST_EXPORT_HISTORY)
        } catch (_: Exception) {
            pendingHistoryExport = null
            Toast.makeText(this, "No file picker is available", Toast.LENGTH_LONG).show()
        }
    }

    private fun writeDocument(uri: Uri, document: String): Boolean = runCatching {
        contentResolver.openOutputStream(uri, "wt")?.use { it.write(document.toByteArray(Charsets.UTF_8)) } != null
    }.getOrDefault(false)

    private fun requestPresetExport(name: String) {
        val document = settings.exportPreset(name)
        if (document == null) {
            Toast.makeText(this, "Could not export this preset", Toast.LENGTH_LONG).show()
            return
        }
        pendingPresetExport = document
        val fileName = name.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").take(32).ifBlank { "preset" }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "$fileName.ogisland.json")
        }
        try {
            startActivityForResult(intent, REQUEST_EXPORT_PRESET)
        } catch (_: Exception) {
            pendingPresetExport = null
            Toast.makeText(this, "No file picker is available", Toast.LENGTH_LONG).show()
        }
    }

    private fun requestFileShare() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, REQUEST_SHARE_FILES)
        } catch (_: Exception) {
            Toast.makeText(this, "No file picker is available", Toast.LENGTH_LONG).show()
        }
    }

    private fun requestPresetImport() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivityForResult(intent, REQUEST_IMPORT_PRESET)
        } catch (_: Exception) {
            Toast.makeText(this, "No file picker is available", Toast.LENGTH_LONG).show()
        }
    }

    private fun readPresetDocument(uri: Uri): String? {
        return runCatching {
            contentResolver.openInputStream(uri)?.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_PRESET_DOCUMENT_BYTES) throw IllegalArgumentException("Preset document is too large")
                    output.write(buffer, 0, count)
                }
                output.toString(Charsets.UTF_8.name())
            }
        }.getOrNull()
    }

    private fun importPresetDocument(document: String, fallbackName: String?) {
        val name = settings.importedPresetName(document, fallbackName)
        if (name == null) {
            Toast.makeText(this, "This file is not a valid OG Island preset", Toast.LENGTH_LONG).show()
            return
        }
        if (settings.hasPreset(name)) {
            AlertDialog.Builder(this)
                .setTitle("Replace preset?")
                .setMessage("A preset named “$name” already exists. Replace it with the imported settings?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Replace") { _, _ -> finishPresetImport(name, document, replace = true) }
                .show()
        } else {
            finishPresetImport(name, document, replace = false)
        }
    }

    private fun finishPresetImport(name: String, document: String, replace: Boolean) {
        if (settings.importPreset(name, document, replaceExisting = replace)) {
            Toast.makeText(this, "Preset imported: $name", Toast.LENGTH_SHORT).show()
            render()
        } else {
            Toast.makeText(this, "Could not import this preset", Toast.LENGTH_LONG).show()
        }
    }

    private fun showSavePresetDialog(config: IslandConfig) {
        val input = EditText(this).apply { hint = "Preset name"; setSingleLine(true); setTextColor(Color.WHITE) }
        AlertDialog.Builder(this).setTitle("Save this look").setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim().take(32)
                if (name.isNotBlank()) {
                    settings.savePreset(name, config)
                    Toast.makeText(this, "Preset saved locally", Toast.LENGTH_SHORT).show()
                    render()
                }
            }.show()
    }

    private fun movePriority(kind: ActivityKind, direction: Int) {
        val order = settings.priorityOrder().toMutableList()
        val from = order.indexOf(kind)
        val to = (from + direction).coerceIn(0, order.lastIndex)
        if (from < 0 || from == to) return
        order.removeAt(from)
        order.add(to, kind)
        settings.savePriorityOrder(order)
    }

    private fun addStartupFeedback(parent: LinearLayout, feedback: StartupFeedback) {
        val banner = TextView(this).apply {
            textSize = 11.5f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            setPadding(dp(13), dp(11), dp(13), dp(11))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            alpha = 0f
            translationY = -dp(4).toFloat()
            applyStartupFeedbackStyle(this, feedback)
        }
        startupFeedbackView = banner
        parent.addView(banner, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })
        banner.post {
            if (startupFeedbackView === banner) {
                banner.animate().alpha(1f).translationY(0f).setDuration(220L).start()
            }
        }
    }

    private fun applyStartupFeedbackStyle(view: TextView, feedback: StartupFeedback) {
        val (foreground, fill, stroke) = when (feedback.tone) {
            StartupTone.PENDING -> Triple(0xFFB7EDFF.toInt(), 0xFF0C2130.toInt(), 0xFF24516B.toInt())
            StartupTone.SUCCESS -> Triple(0xFF8CF0CA.toInt(), 0xFF0B241F.toInt(), 0xFF27634D.toInt())
            StartupTone.ERROR -> Triple(0xFFFFD19A.toInt(), 0xFF2A1D16.toInt(), 0xFF76503A.toInt())
        }
        view.text = feedback.message
        view.setTextColor(foreground)
        view.background = rounded(fill, 14, stroke)
        view.contentDescription = feedback.message
    }

    private fun beginStartupFeedback() {
        startupFeedbackToken += 1
        val token = startupFeedbackToken
        startupFeedback = StartupFeedback("Starting camera-aligned island…", StartupTone.PENDING)
        var attempts = 0
        val check = object : Runnable {
            override fun run() {
                if (token != startupFeedbackToken) return
                if (IslandOverlayService.isRunning) {
                    startupFeedbackCheck = null
                    updateStartupFeedback(StartupFeedback("Camera-aligned island is live", StartupTone.SUCCESS), token)
                    scheduleStartupFeedbackDismiss(token, STARTUP_SUCCESS_DISMISS_MS)
                    return
                }
                attempts += 1
                if (attempts >= STARTUP_MAX_POLLS) {
                    startupFeedbackCheck = null
                    IslandRuntime.setEnabled(this@MainActivity, false)
                    startupFeedback = StartupFeedback("Island didn’t start · check overlay access", StartupTone.ERROR)
                    render()
                    scheduleStartupFeedbackDismiss(token, STARTUP_ERROR_DISMISS_MS)
                    return
                }
                startupFeedbackHandler.postDelayed(this, STARTUP_POLL_INTERVAL_MS)
            }
        }
        startupFeedbackCheck = check
        startupFeedbackHandler.postDelayed(check, STARTUP_POLL_INTERVAL_MS)
    }

    private fun updateStartupFeedback(feedback: StartupFeedback, token: Int) {
        if (token != startupFeedbackToken) return
        startupFeedback = feedback
        val view = startupFeedbackView ?: return
        view.animate().cancel()
        view.animate().alpha(0f).translationY(-dp(3).toFloat()).setDuration(100L).withEndAction {
            if (token != startupFeedbackToken || startupFeedbackView !== view) return@withEndAction
            applyStartupFeedbackStyle(view, feedback)
            view.animate().alpha(1f).translationY(0f).setDuration(170L).start()
        }.start()
    }

    private fun scheduleStartupFeedbackDismiss(token: Int, delayMs: Long) {
        startupFeedbackHandler.postDelayed({
            if (token == startupFeedbackToken) dismissStartupFeedback()
        }, delayMs)
    }

    private fun dismissStartupFeedback() {
        startupFeedbackToken += 1
        startupFeedbackCheck?.let(startupFeedbackHandler::removeCallbacks)
        startupFeedbackCheck = null
        startupFeedback = null
        val view = startupFeedbackView ?: return
        view.animate().cancel()
        view.animate().alpha(0f).translationY(-dp(4).toFloat()).setDuration(190L).withEndAction {
            (view.parent as? ViewGroup)?.removeView(view)
            if (startupFeedbackView === view) startupFeedbackView = null
        }.start()
    }

    private fun cancelStartupFeedback() {
        startupFeedbackToken += 1
        startupFeedbackCheck?.let(startupFeedbackHandler::removeCallbacks)
        startupFeedbackCheck = null
        startupFeedback = null
        startupFeedbackView?.animate()?.cancel()
        startupFeedbackView?.let { view ->
            view.animate().alpha(0f).translationY(-dp(4).toFloat()).setDuration(120L).start()
        }
        startupFeedbackView = null
    }

    private fun requestEnable() {
        if (!PermissionAccessPolicy.canEnableIsland(PlatformPermissions.hasOverlay(this))) {
            requestOverlayPermission()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingEnable = true
            AlertDialog.Builder(this)
                .setTitle("Keep the island reliable")
                .setMessage("Android uses an ongoing notification for this user-enabled overlay service. You can deny notification display; the island can still run, subject to Android's service rules.")
                .setNegativeButton("Not now") { _, _ -> pendingEnable = false; startIsland() }
                .setPositiveButton("Continue") { _, _ -> requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_POST_NOTIFICATIONS) }
                .show()
        } else startIsland()
    }

    private fun startIsland() {
        if (!PermissionAccessPolicy.canEnableIsland(PlatformPermissions.hasOverlay(this))) {
            requestOverlayPermission()
            return
        }
        if (IslandOverlayService.isRunning || startupFeedbackCheck != null) return
        beginStartupFeedback()
        val intent = Intent(this, IslandOverlayService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
            IslandRuntime.setEnabled(this, true)
        } catch (_: Exception) {
            startupFeedbackCheck?.let(startupFeedbackHandler::removeCallbacks)
            startupFeedbackCheck = null
            IslandRuntime.setEnabled(this, false)
            startupFeedback = StartupFeedback("Android couldn’t start the island · check overlay access", StartupTone.ERROR)
            render()
            scheduleStartupFeedbackDismiss(startupFeedbackToken, STARTUP_ERROR_DISMISS_MS)
            return
        }
        render()
    }

    private fun stopIsland() {
        if (IslandOverlayService.isRunning) {
            val intent = Intent(this, IslandOverlayService::class.java).setAction(IslandOverlayService.ACTION_STOP)
            startService(intent)
        } else {
            stopService(Intent(this, IslandOverlayService::class.java))
        }
        IslandRuntime.setEnabled(this, false)
        cancelStartupFeedback()
        Toast.makeText(this, "Island turned off", Toast.LENGTH_SHORT).show()
        render()
    }

    private fun requestOverlayPermission() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
    }

    private fun requestNotificationAccess() {
        AlertDialog.Builder(this)
            .setTitle("Notification and media access")
            .setMessage("If enabled in Android Settings, OG Island can read notification previews and active media-session metadata to show local activity pills. Replies are sent only after you confirm, and only through an action published by the source app. OG Island does not upload notification content. You can revoke access at any time.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Open Android settings") { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                } catch (_: Exception) {
                    Toast.makeText(this, "Open Android Settings to enable notification access", Toast.LENGTH_LONG).show()
                }
            }
            .show()
    }

    private fun requestNotificationPostPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_POST_NOTIFICATIONS)
        }
    }

    private fun requestBluetoothAccess() {
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            AlertDialog.Builder(this).setTitle("Connected Bluetooth device status")
                .setMessage("This permission is used only to show the name and battery level of a currently connected profile. OG Island does not scan for nearby devices.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Allow") { _, _ -> requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQUEST_BLUETOOTH) }
                .show()
        } else refreshBluetoothMonitor()
    }

    private fun refreshBluetoothMonitor() {
        val intent = Intent(this, IslandOverlayService::class.java).setAction(IslandOverlayService.ACTION_REFRESH)
        if (IslandOverlayService.isRunning) startService(intent)
        else if (IslandRuntime.isEnabled(this) && PlatformPermissions.hasOverlay(this)) {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        }
    }

    private fun card(parent: LinearLayout): LinearLayout {
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(15), dp(15), dp(15), dp(15))
            background = rounded(0xFF0B1320.toInt(), 20, 0xFF1B2B3D.toInt())
        }
        parent.addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(11) })
        return view
    }

    private fun sectionTitle(text: String) = label(text, 15f, Color.WHITE, true).apply { setPadding(0, 0, 0, dp(6)) }

    private fun label(text: String, size: Float, color: Int, bold: Boolean): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        typeface = android.graphics.Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", android.graphics.Typeface.NORMAL)
        includeFontPadding = true
    }

    private fun tabButton(text: String, selected: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = 10.5f
        gravity = Gravity.CENTER
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        setTextColor(if (selected) Color.WHITE else 0xFF91A4B8.toInt())
        background = rounded(if (selected) 0xFF14283C.toInt() else Color.TRANSPARENT, 14, if (selected) 0xFF244B68.toInt() else Color.TRANSPARENT)
        setOnClickListener { onClick() }
    }

    private fun primaryButton(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        textSize = 14f
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        setTextColor(0xFF04111A.toInt())
        background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFF5AE2FF.toInt(), 0xFF6AB6FF.toInt())).apply { cornerRadius = dp(17).toFloat() }
        setOnClickListener { onClick() }
    }

    private fun secondaryButton(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        textSize = 11.5f
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        setTextColor(0xFFEAF7FF.toInt())
        background = rounded(0xFF102237.toInt(), 14, 0xFF2A516C.toInt())
        setOnClickListener { onClick() }
    }

    private fun smallAction(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        textSize = 10f
        setTextColor(0xFFB6EFFF.toInt())
        background = rounded(0xFF122337.toInt(), 11, 0xFF2A4C66.toInt())
        setOnClickListener { onClick() }
    }

    private fun textButton(text: String, size: Float, color: Int, bold: Boolean, onClick: () -> Unit): TextView = label(text, size, color, bold).apply {
        gravity = Gravity.CENTER_VERTICAL
        setOnClickListener { onClick() }
    }

    private fun rounded(fill: Int, radiusDp: Int, stroke: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
        setColor(fill)
        if (stroke != Color.TRANSPARENT) setStroke(dp(1), stroke)
    }

    private fun formatBytes(value: Long): String = when {
        value >= 1_000_000_000L -> "%.1f GB".format(value / 1_000_000_000f)
        value >= 1_000_000L -> "%.1f MB".format(value / 1_000_000f)
        value >= 1_000L -> "%.0f KB".format(value / 1_000f)
        else -> "$value B"
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQUEST_POST_NOTIFICATIONS = 4101
        private const val REQUEST_BLUETOOTH = 4102
        private const val REQUEST_EXPORT_PRESET = 4103
        private const val REQUEST_IMPORT_PRESET = 4104
        private const val REQUEST_EXPORT_HISTORY = 4108
        private const val REQUEST_SCREEN_CAPTURE = 4106
        private const val REQUEST_SHARE_FILES = 4107
        private const val MAX_PRESET_DOCUMENT_BYTES = 256 * 1024
        private const val STARTUP_POLL_INTERVAL_MS = 150L
        private const val STARTUP_MAX_POLLS = 32
        private const val STARTUP_SUCCESS_DISMISS_MS = 1_600L
        private const val STARTUP_ERROR_DISMISS_MS = 4_000L
        private const val STATE_STUDIO_SELECTED = "studio_selected"
        private const val STATE_PENDING_ENABLE = "pending_enable"
        private const val STATE_PENDING_PRESET_EXPORT = "pending_preset_export"
        private const val STATE_PENDING_HISTORY_EXPORT = "pending_history_export"
    }
}
