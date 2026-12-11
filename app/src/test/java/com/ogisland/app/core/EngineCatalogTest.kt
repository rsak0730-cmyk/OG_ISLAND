package com.ogisland.app.core

import com.ogisland.app.model.ActivityKind
import com.ogisland.app.model.ActivityPresentation
import com.ogisland.app.model.IslandActivity
import com.ogisland.app.model.NotificationActionLabels
import com.ogisland.app.model.PixelStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineCatalogTest {
    @Test
    fun everyRequestedBorderPresetHasASelectableRendererStyle() {
        assertEquals(10, BorderStyle.entries.size)
        assertEquals(
            setOf(
                "NEON_SWIMMER", "FLOWING_LIGHT", "BREATHING_GLOW", "PIXEL_RUNNER", "DUAL_ENERGY",
                "AURORA_FLOW", "LIQUID_BORDER", "SPARK_TRAIL", "ENERGY_PULSE", "LIQUID_REFLECTION",
            ),
            BorderStyle.entries.map { it.name }.toSet(),
        )
    }

    @Test
    fun pixelMatrixCatalogHasTenDistinctActivityPatterns() {
        assertEquals(10, PixelStyle.entries.size)
        assertEquals(10, PixelStyle.entries.map { it.name }.toSet().size)
    }

    @Test
    fun activityPriorityDefaultsAreUniqueAndUrgentActivitiesLead() {
        val sorted = ActivityKind.entries.sortedBy { it.defaultPriority }
        assertEquals(ActivityKind.CALL, sorted.first())
        assertEquals(ActivityKind.ALERT, sorted[1])
        assertEquals(ActivityKind.NAVIGATION, sorted[2])
        assertEquals(ActivityKind.entries.size, sorted.map { it.defaultPriority }.toSet().size)
    }

    @Test
    fun everyThemeUsesOpaqueRgbValuesForItsCorePalette() {
        assertTrue(IslandTheme.entries.all { theme ->
            listOf(theme.primary, theme.secondary, theme.glow, theme.surface).all { (it ushr 24) == 0xFF }
        })
    }

    @Test
    fun notificationChildrenFromSameGroupRenderAsOnePill() {
        val grouped = ActivityPresentation.groupNotifications(
            listOf(
                IslandActivity(
                    id = "n1", kind = ActivityKind.NOTIFICATION, title = "Alex", detail = "New message",
                    notificationGroupKey = "messages", notificationGroupLabel = "Chat", notificationGroupSize = 2,
                ),
                IslandActivity(
                    id = "n2", kind = ActivityKind.NOTIFICATION, title = "Alex", detail = "Photo received",
                    notificationGroupKey = "messages", notificationGroupLabel = "Chat", notificationGroupSize = 2,
                ),
                IslandActivity(id = "media", kind = ActivityKind.MEDIA, title = "Track"),
            ),
        )

        assertEquals(2, grouped.size)
        assertEquals("Chat", grouped.first().title)
        assertEquals(2, grouped.first().notificationGroupSize)
        assertTrue(grouped.first().detail.startsWith("2 notifications"))
        assertEquals("media", grouped[1].id)
    }

    @Test
    fun mediaPositionAdvancesBetweenSessionUpdatesAndStaysStillWhenPaused() {
        assertEquals(13_000L, PlaybackPositionEstimator.estimate(10_000L, 1_000L, 3_000L, 1.5f, advancing = true)!!)
        assertEquals(10_000L, PlaybackPositionEstimator.estimate(10_000L, 1_000L, 3_000L, 1f, advancing = false)!!)
        assertTrue(PlaybackPositionEstimator.estimate(-1L, 1_000L, 3_000L, 1f, advancing = true) == null)
    }

    @Test
    fun downloadShortcutAcceptsOnlyWellFormedHttpsUrlsWithoutCredentials() {
        assertTrue(DownloadManagerActivityMonitor.isHttpsUrl("https://example.com/file.zip"))
        assertTrue(DownloadManagerActivityMonitor.isHttpsUrl("HTTPS://example.com:8443/file"))
        assertFalse(DownloadManagerActivityMonitor.isHttpsUrl("http://example.com/file"))
        assertFalse(DownloadManagerActivityMonitor.isHttpsUrl("https://user@example.com/file"))
        assertFalse(DownloadManagerActivityMonitor.isHttpsUrl("https://example.com:70000/file"))
        assertFalse(DownloadManagerActivityMonitor.isHttpsUrl("not a URL"))
    }

    @Test
    fun markReadActionMatcherRejectsUnreadAndUnrelatedSourceActions() {
        assertTrue(NotificationActionLabels.isMarkRead("Mark as read"))
        assertTrue(NotificationActionLabels.isMarkRead("Mark read"))
        assertTrue(NotificationActionLabels.isMarkRead("Mark as seen"))
        assertFalse(NotificationActionLabels.isMarkRead("Mark as unread"))
        assertFalse(NotificationActionLabels.isMarkRead("Mark as spam"))
        assertFalse(NotificationActionLabels.isMarkRead("Read more"))
    }

    @Test
    fun sharedIslandMeasurementsIncludeCameraClearanceAndMiniRows() {
        assertEquals(40, IslandBoundsManager.compactPillHeightPx(40, 20f, 1f))
        assertEquals(52, IslandBoundsManager.compactPillHeightPx(40, 40f, 1f))
        assertEquals(86f, IslandBoundsManager.expandedContentOffsetPx(0f, 100f, 2f), 0.001f)
        assertEquals(386f, IslandBoundsManager.expandedPanelHeightPx(80, 86f, 2f), 0.001f)
        assertEquals(
            532,
            IslandBoundsManager.desiredWindowHeightPx(
                pillTopPx = 0f,
                compactPillHeightPx = 80,
                cutoutBottomInWindowPx = 100f,
                miniActivityCount = 4,
                expanded = true,
                densityScale = 2f,
                miniPillsEnabled = true,
            ),
        )
        assertEquals(
            160,
            IslandBoundsManager.desiredWindowHeightPx(
                pillTopPx = 0f,
                compactPillHeightPx = 80,
                cutoutBottomInWindowPx = 100f,
                miniActivityCount = 7,
                expanded = false,
                densityScale = 2f,
                miniPillsEnabled = true,
            ),
        )
        assertEquals(
            96,
            IslandBoundsManager.desiredWindowHeightPx(
                pillTopPx = 0f,
                compactPillHeightPx = 80,
                cutoutBottomInWindowPx = null,
                miniActivityCount = 7,
                expanded = false,
                densityScale = 2f,
                miniPillsEnabled = false,
            ),
        )
    }

    @Test
    fun overlayPlacementReturnsHeightAndHonorsSafeDisplayInsets() {
        val display = CameraGeometryManager.Position(
            screenWidthPx = 400,
            screenHeightPx = 800,
            cameraCenterXPx = 200,
            cameraCenterYPx = 26,
            cutoutBounds = null,
            statusBarInsetTopPx = 52,
            density = 1f,
            safeInsetLeftPx = 20,
            safeInsetRightPx = 24,
            safeInsetBottomPx = 30,
        )
        val placement = IslandBoundsManager.resolve(
            display = display,
            config = IslandConfig(),
            miniActivityCount = 4,
            hasMainActivity = true,
            expanded = true,
        )
        val expectedHeight = IslandBoundsManager.desiredWindowHeightPx(
            pillTopPx = 0f,
            compactPillHeightPx = placement.pillHeightPx,
            cutoutBottomInWindowPx = null,
            miniActivityCount = 4,
            expanded = true,
            densityScale = display.density,
            miniPillsEnabled = true,
        )
        assertTrue(placement.windowLeftPx >= display.safeInsetLeftPx)
        assertTrue(placement.windowLeftPx + placement.windowWidthPx <= display.screenWidthPx - display.safeInsetRightPx)
        assertTrue(placement.windowTopPx + placement.windowHeightPx <= display.screenHeightPx - display.safeInsetBottomPx)
        assertEquals(expectedHeight, placement.windowHeightPx)
    }

    @Test
    fun cameraCandidateSelectionUsesReportedTopAndEdgeGeometry() {
        val portraitCamera = CameraGeometryManager.selectCameraCandidate(
            listOf(
                CameraGeometryManager.CutoutCandidate(180, 0, 220, 24),
                CameraGeometryManager.CutoutCandidate(0, 0, 56, 38),
                CameraGeometryManager.CutoutCandidate(180, 870, 220, 895),
                CameraGeometryManager.CutoutCandidate(-90, 0, -40, 24),
            ),
            screenWidthPx = 400,
            screenHeightPx = 900,
        )
        assertEquals(CameraGeometryManager.CutoutCandidate(180, 0, 220, 24), portraitCamera)

        val landscapeCamera = CameraGeometryManager.selectCameraCandidate(
            listOf(
                CameraGeometryManager.CutoutCandidate(0, 180, 24, 220),
                CameraGeometryManager.CutoutCandidate(876, 180, 900, 220),
                CameraGeometryManager.CutoutCandidate(440, 0, 460, 28),
            ),
            screenWidthPx = 900,
            screenHeightPx = 400,
        )
        assertEquals(CameraGeometryManager.CutoutCandidate(0, 180, 24, 220), landscapeCamera)
    }

    @Test
    fun miniPillRowsAreSpacedCenteredAndReserveTheirOverflowControl() {
        val compact = MiniPillLayoutManager.layout(
            itemCount = 8,
            viewWidthPx = 400f,
            centerXPx = 200f,
            topPx = 50f,
            densityScale = 1f,
            expanded = false,
        )
        assertEquals(3, compact.cells.size)
        assertEquals(2, compact.measurement.visibleItemCount)
        assertEquals(6, compact.measurement.overflowCount)
        assertEquals(1, compact.measurement.rowCount)
        assertEquals(MiniPillLayoutManager.CellKind.MORE, compact.cells.last().kind)
        assertEquals(6f, compact.cells[1].bounds.left - compact.cells[0].bounds.right, 0.001f)
        assertEquals(50f, compact.cells.first().bounds.top, 0.001f)
        assertEquals(200f, (compact.cells.first().bounds.left + compact.cells.last().bounds.right) / 2f, 0.001f)
        assertTrue(compact.cells.all { it.bounds.left >= 0f && it.bounds.right <= 400f })
        assertTrue(
            MiniPillLayoutManager.labelMaxWidthPx(compact.chipWidthPx, 1f, hasStatusIndicator = true) <
                MiniPillLayoutManager.labelMaxWidthPx(compact.chipWidthPx, 1f, hasStatusIndicator = false),
        )

        val expanded = MiniPillLayoutManager.layout(
            itemCount = 8,
            viewWidthPx = 400f,
            centerXPx = 200f,
            topPx = 100f,
            densityScale = 1f,
            expanded = true,
        )
        assertEquals(5, expanded.measurement.visibleItemCount)
        assertEquals(2, expanded.measurement.rowCount)
        assertEquals(
            MiniPillLayoutManager.CHIP_HEIGHT_DP + MiniPillLayoutManager.ROW_GAP_DP,
            expanded.cells[3].bounds.top - expanded.cells[0].bounds.top,
            0.001f,
        )
    }

    @Test
    fun expandedMiniPillOverflowPagesExposeEveryActivityAndAVisibleBackControl() {
        val first = MiniPillLayoutManager.measure(itemCount = 25, expanded = true, showAll = true)
        assertEquals(11, first.visibleItemCount)
        assertEquals(14, first.overflowCount)
        assertEquals(4, first.rowCount)
        assertEquals(11, first.nextPageStart)
        assertEquals(MiniPillLayoutManager.CellKind.MORE, first.cells.last().kind)

        val second = MiniPillLayoutManager.measure(itemCount = 25, expanded = true, showAll = true, pageStart = 11)
        assertTrue(second.hasPreviousPage)
        assertEquals(MiniPillLayoutManager.CellKind.BACK, second.cells.first().kind)
        assertEquals(10, second.visibleItemCount)
        assertEquals(4, second.overflowCount)
        assertEquals(21, second.nextPageStart)

        val last = MiniPillLayoutManager.measure(itemCount = 25, expanded = true, showAll = true, pageStart = 21)
        assertTrue(last.hasPreviousPage)
        assertEquals(4, last.visibleItemCount)
        assertEquals(0, last.overflowCount)
        assertEquals(2, last.rowCount)
        assertTrue(last.cells.none { it.kind == MiniPillLayoutManager.CellKind.MORE })
    }

    @Test
    fun studioPreviewScaleAndExpandedOverlayRowsShareThePlacementContract() {
        val scale = IslandBoundsManager.previewScale(viewportWidthPx = 360f, displayWidthPx = 900)
        assertEquals(0.4f, scale, 0.001f)
        assertEquals(128f, IslandBoundsManager.previewCoordinate(320f, scale), 0.001f)

        val compactHeight = IslandBoundsManager.desiredWindowHeightPx(
            pillTopPx = 0f,
            compactPillHeightPx = 80,
            cutoutBottomInWindowPx = null,
            miniActivityCount = 25,
            expanded = true,
            densityScale = 1f,
            miniPillsEnabled = true,
        )
        val expandedListHeight = IslandBoundsManager.desiredWindowHeightPx(
            pillTopPx = 0f,
            compactPillHeightPx = 80,
            cutoutBottomInWindowPx = null,
            miniActivityCount = 25,
            expanded = true,
            densityScale = 1f,
            miniPillsEnabled = true,
            expandedMiniList = true,
        )
        assertEquals(66, expandedListHeight - compactHeight)

        val display = CameraGeometryManager.Position(
            screenWidthPx = 400,
            screenHeightPx = 900,
            cameraCenterXPx = 200,
            cameraCenterYPx = 24,
            cutoutBounds = null,
            statusBarInsetTopPx = 48,
            density = 1f,
        )
        val placement = IslandBoundsManager.resolve(
            display = display,
            config = IslandConfig(),
            miniActivityCount = 25,
            hasMainActivity = true,
            expanded = true,
            expandedMiniList = true,
        )
        assertEquals(
            IslandBoundsManager.desiredWindowHeightPx(
                pillTopPx = 0f,
                compactPillHeightPx = placement.pillHeightPx,
                cutoutBottomInWindowPx = null,
                miniActivityCount = 25,
                expanded = true,
                densityScale = display.density,
                miniPillsEnabled = true,
                expandedMiniList = true,
            ),
            placement.windowHeightPx,
        )
    }

    @Test
    fun permissionStatusKeepsOptionalAccessOutOfTheIslandStartRequirement() {
        val overlayDenied = PermissionAccessPolicy.overlay(granted = false)
        assertTrue(overlayDenied.requiredForIsland)
        assertFalse(PermissionAccessPolicy.canEnableIsland(overlayDenied.granted))

        val notificationsDenied = PermissionAccessPolicy.notificationAccess(granted = false)
        assertFalse(notificationsDenied.requiredForIsland)
        assertTrue(PermissionAccessPolicy.canEnableIsland(overlayGranted = true))
        assertEquals("OPTIONAL", notificationsDenied.badgeText)

        assertTrue(PermissionAccessPolicy.bluetoothConnect(apiLevel = 30, granted = false) == null)
        assertFalse(PermissionAccessPolicy.bluetoothConnect(apiLevel = 35, granted = false)!!.requiredForIsland)
        assertEquals("AVAILABLE", PermissionAccessPolicy.postNotifications(apiLevel = 32, granted = false).badgeText)
        assertFalse(PermissionAccessPolicy.postNotifications(apiLevel = 35, granted = false).requiredForIsland)
    }

    @Test
    fun glassFinishesAndGestureActionsAreConfigurableCatalogs() {
        assertEquals(5, GlassFinish.entries.size)
        assertEquals(6, GestureBehavior.entries.size)
        val defaults = IslandConfig()
        assertEquals(GestureBehavior.TOGGLE_EXPANSION, defaults.tapGesture)
        assertEquals(GestureBehavior.OPEN_ACTIVITY, defaults.doubleTapGesture)
        assertEquals(GestureBehavior.QUICK_CONTROLS, defaults.longPressGesture)
        assertEquals(GestureBehavior.SWITCH_ACTIVITY, defaults.horizontalSwipeGesture)
        assertEquals(GestureBehavior.EXPAND_COLLAPSE, defaults.verticalSwipeGesture)
        val policies = defaults.copy(collapseOverrides = mapOf(ActivityKind.MEDIA to 0, ActivityKind.NOTIFICATION to 12))
        assertEquals(0, policies.collapseSecondsFor(ActivityKind.MEDIA))
        assertEquals(12, policies.collapseSecondsFor(ActivityKind.NOTIFICATION))
        assertEquals(defaults.autoCollapseSeconds, policies.collapseSecondsFor(ActivityKind.TIMER))
        val bounded = defaults.copy(autoCollapseSeconds = 900, collapseOverrides = mapOf(ActivityKind.MEDIA to -4))
        assertEquals(0, bounded.collapseSecondsFor(ActivityKind.MEDIA))
        assertEquals(600, bounded.collapseSecondsFor(ActivityKind.TIMER))
        assertEquals("Screen recording", ActivityKind.SCREEN_RECORDING.label)
    }
}
