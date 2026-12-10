package com.ogisland.app.core

import com.ogisland.app.model.ActivityKind
import com.ogisland.app.model.PixelStyle
import org.junit.Assert.assertEquals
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
}
