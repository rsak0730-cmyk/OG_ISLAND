package com.ogisland.app.core

import android.content.Context
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import com.ogisland.app.model.ActivityKind
import com.ogisland.app.model.PixelStyle

private const val PREFS_NAME = "og_island_settings"

@Suppress("EnumEntryName")
enum class IslandTheme(
    val title: String,
    val primary: Int,
    val secondary: Int,
    val glow: Int,
    val surface: Int,
) {
    DEEP_OCEAN("Deep Ocean Neon", 0xFF18C8F8.toInt(), 0xFF5878FF.toInt(), 0xFF00D7FF.toInt(), 0xFF07111D.toInt()),
    AURORA_GLASS("Aurora Glass", 0xFF61D8FF.toInt(), 0xFFB06DFF.toInt(), 0xFF52F0BD.toInt(), 0xFF0B1020.toInt()),
    CYBER_MATRIX("Cyber Matrix", 0xFF00D7FF.toInt(), 0xFF2E87FF.toInt(), 0xFF00B8FF.toInt(), 0xFF03090D.toInt()),
    LIQUID_TITANIUM("Liquid Titanium", 0xFFD5E7F5.toInt(), 0xFF77B6D8.toInt(), 0xFFB9E8FF.toInt(), 0xFF10161D.toInt()),
    VIOLET_PULSE("Violet Pulse", 0xFFBD72FF.toInt(), 0xFFFF64C7.toInt(), 0xFFDA54FF.toInt(), 0xFF100817.toInt()),
    MINIMAL_IOS("Minimal iOS Glass", 0xFFE7F4FF.toInt(), 0xFF89A8C2.toInt(), 0xFFA8D8FF.toInt(), 0xFF05070B.toInt()),
}

enum class BorderStyle(val title: String) {
    NEON_SWIMMER("Neon Swimmer"),
    FLOWING_LIGHT("Flowing Light"),
    BREATHING_GLOW("Breathing Glow"),
    PIXEL_RUNNER("Pixel Runner"),
    DUAL_ENERGY("Dual Energy"),
    AURORA_FLOW("Aurora Flow"),
    LIQUID_BORDER("Liquid Border"),
    SPARK_TRAIL("Spark Trail"),
    ENERGY_PULSE("Energy Pulse"),
    LIQUID_REFLECTION("Liquid Reflection"),
}

enum class ExpansionStyle(val title: String) {
    LIQUID_MORPH("Liquid Morph"),
    ELASTIC_STRETCH("Elastic Stretch"),
    MAGNETIC_EXPANSION("Magnetic Expansion"),
    PIXEL_FORMATION("Pixel Formation"),
    RIPPLE_EXPANSION("Ripple Expansion"),
    GLASS_FOLDING("Glass Folding"),
    SPRING_MORPH("Spring Morph"),
}

enum class GlassFinish(val title: String) {
    FROSTED("Frosted glass"),
    IRIDESCENT("Iridescent glass"),
    LIQUID("Liquid glass"),
    CRYSTAL("Crystal facets"),
    SMOKED("Smoked glass"),
}

enum class GestureBehavior(val title: String) {
    NONE("Disabled"),
    TOGGLE_EXPANSION("Expand / collapse"),
    OPEN_ACTIVITY("Open source app"),
    QUICK_CONTROLS("Quick controls"),
    SWITCH_ACTIVITY("Switch activity"),
    EXPAND_COLLAPSE("Expand or collapse by direction"),
}

enum class AnimationQuality(val title: String, val frameDelayMs: Long) {
    BATTERY_SAVER("Battery Saver", 42L),
    BALANCED("Balanced", 32L),
    SMOOTH("Smooth", 20L),
    HIGH_QUALITY("High Quality", 16L),
}

data class IslandConfig(
    val theme: IslandTheme = IslandTheme.DEEP_OCEAN,
    val widthDp: Int = 190,
    val heightDp: Int = 40,
    val cornerRadiusDp: Int = 26,
    val borderWidthDp: Float = 1.4f,
    val glowIntensity: Float = 0.62f,
    val transparency: Float = 0.96f,
    val animationSpeed: Float = 1f,
    val borderStyle: BorderStyle = BorderStyle.NEON_SWIMMER,
    val expansionStyle: ExpansionStyle = ExpansionStyle.LIQUID_MORPH,
    val glassFinish: GlassFinish = GlassFinish.FROSTED,
    val pixelStyle: PixelStyle = PixelStyle.EQUALIZER,
    val tapGesture: GestureBehavior = GestureBehavior.TOGGLE_EXPANSION,
    val doubleTapGesture: GestureBehavior = GestureBehavior.OPEN_ACTIVITY,
    val longPressGesture: GestureBehavior = GestureBehavior.QUICK_CONTROLS,
    val horizontalSwipeGesture: GestureBehavior = GestureBehavior.SWITCH_ACTIVITY,
    val verticalSwipeGesture: GestureBehavior = GestureBehavior.EXPAND_COLLAPSE,
    val quality: AnimationQuality = AnimationQuality.BALANCED,
    val autoCollapseSeconds: Int = 6,
    val miniPillsEnabled: Boolean = true,
    val idlePixelsEnabled: Boolean = true,
    val horizontalOffsetDp: Int = 0,
    val verticalOffsetDp: Int = 0,
    val customPrimary: Int = Color.TRANSPARENT,
    val customSecondary: Int = Color.TRANSPARENT,
    val customGlow: Int = Color.TRANSPARENT,
) {
    val primaryColor: Int get() = customPrimary.takeUnless { it == Color.TRANSPARENT } ?: theme.primary
    val secondaryColor: Int get() = customSecondary.takeUnless { it == Color.TRANSPARENT } ?: theme.secondary
    val glowColor: Int get() = customGlow.takeUnless { it == Color.TRANSPARENT } ?: theme.glow
}

/** SharedPreferences keeps all customization local and works without a cloud account or database. */
class IslandSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun snapshot(): IslandConfig = IslandConfig(
        theme = enumValue(prefs.getString("theme", null), IslandTheme.DEEP_OCEAN),
        widthDp = prefs.getInt("width", 190).coerceIn(136, 300),
        heightDp = prefs.getInt("height", 40).coerceIn(30, 62),
        cornerRadiusDp = prefs.getInt("radius", 26).coerceIn(12, 38),
        borderWidthDp = prefs.getFloat("border", 1.4f).coerceIn(0.5f, 4f),
        glowIntensity = prefs.getFloat("glow", 0.62f).coerceIn(0f, 1f),
        transparency = prefs.getFloat("transparency", 0.96f).coerceIn(0.55f, 1f),
        animationSpeed = prefs.getFloat("speed", 1f).coerceIn(0.25f, 2.5f),
        borderStyle = enumValue(prefs.getString("border_style", null), BorderStyle.NEON_SWIMMER),
        expansionStyle = enumValue(prefs.getString("expansion_style", null), ExpansionStyle.LIQUID_MORPH),
        glassFinish = enumValue(prefs.getString("glass_finish", null), GlassFinish.FROSTED),
        pixelStyle = enumValue(prefs.getString("pixel_style", null), PixelStyle.EQUALIZER),
        tapGesture = enumValue(prefs.getString("gesture_tap", null), GestureBehavior.TOGGLE_EXPANSION),
        doubleTapGesture = enumValue(prefs.getString("gesture_double_tap", null), GestureBehavior.OPEN_ACTIVITY),
        longPressGesture = enumValue(prefs.getString("gesture_long_press", null), GestureBehavior.QUICK_CONTROLS),
        horizontalSwipeGesture = enumValue(prefs.getString("gesture_horizontal", null), GestureBehavior.SWITCH_ACTIVITY),
        verticalSwipeGesture = enumValue(prefs.getString("gesture_vertical", null), GestureBehavior.EXPAND_COLLAPSE),
        quality = enumValue(prefs.getString("quality", null), AnimationQuality.BALANCED),
        autoCollapseSeconds = prefs.getInt("collapse_seconds", 6).coerceAtLeast(0),
        miniPillsEnabled = prefs.getBoolean("mini_pills", true),
        idlePixelsEnabled = prefs.getBoolean("idle_pixels", true),
        horizontalOffsetDp = prefs.getInt("offset_x", 0).coerceIn(-80, 80),
        verticalOffsetDp = prefs.getInt("offset_y", 0).coerceIn(-40, 80),
        customPrimary = prefs.getInt("custom_primary", Color.TRANSPARENT),
        customSecondary = prefs.getInt("custom_secondary", Color.TRANSPARENT),
        customGlow = prefs.getInt("custom_glow", Color.TRANSPARENT),
    )

    fun save(config: IslandConfig) {
        prefs.edit()
            .putString("theme", config.theme.name)
            .putInt("width", config.widthDp.coerceIn(136, 300))
            .putInt("height", config.heightDp.coerceIn(30, 62))
            .putInt("radius", config.cornerRadiusDp.coerceIn(12, 38))
            .putFloat("border", config.borderWidthDp.coerceIn(0.5f, 4f))
            .putFloat("glow", config.glowIntensity.coerceIn(0f, 1f))
            .putFloat("transparency", config.transparency.coerceIn(0.55f, 1f))
            .putFloat("speed", config.animationSpeed.coerceIn(0.25f, 2.5f))
            .putString("border_style", config.borderStyle.name)
            .putString("expansion_style", config.expansionStyle.name)
            .putString("glass_finish", config.glassFinish.name)
            .putString("pixel_style", config.pixelStyle.name)
            .putString("gesture_tap", config.tapGesture.name)
            .putString("gesture_double_tap", config.doubleTapGesture.name)
            .putString("gesture_long_press", config.longPressGesture.name)
            .putString("gesture_horizontal", config.horizontalSwipeGesture.name)
            .putString("gesture_vertical", config.verticalSwipeGesture.name)
            .putString("quality", config.quality.name)
            .putInt("collapse_seconds", config.autoCollapseSeconds.coerceAtLeast(0))
            .putBoolean("mini_pills", config.miniPillsEnabled)
            .putBoolean("idle_pixels", config.idlePixelsEnabled)
            .putInt("offset_x", config.horizontalOffsetDp.coerceIn(-80, 80))
            .putInt("offset_y", config.verticalOffsetDp.coerceIn(-40, 80))
            .putInt("custom_primary", config.customPrimary)
            .putInt("custom_secondary", config.customSecondary)
            .putInt("custom_glow", config.customGlow)
            .apply()
        ActivityCoordinator.notifySettingsChanged()
    }

    fun priorityOrder(): List<ActivityKind> {
        val stored = prefs.getString("priority_order", null)
            ?.split(',')
            ?.mapNotNull { value -> ActivityKind.entries.firstOrNull { it.name == value } }
            .orEmpty()
        return (stored + ActivityKind.entries.sortedBy { it.defaultPriority }).distinct()
    }

    fun savePriorityOrder(order: List<ActivityKind>) {
        val normalized = (order + ActivityKind.entries).distinct()
        prefs.edit().putString("priority_order", normalized.joinToString(",") { it.name }).apply()
        ActivityCoordinator.setPriorityOrder(normalized)
    }

    fun isActivityHistoryEnabled(): Boolean = prefs.getBoolean("history_enabled", false)

    fun setActivityHistoryEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("history_enabled", enabled).apply()
        ActivityHistoryStore.resetTransientState()
        ActivityCoordinator.notifySettingsChanged()
    }

    fun savePreset(name: String, config: IslandConfig) {
        val key = presetKey(name)
        val json = JSONObject()
            .put("theme", config.theme.name)
            .put("width", config.widthDp)
            .put("height", config.heightDp)
            .put("radius", config.cornerRadiusDp)
            .put("border", config.borderWidthDp.toDouble())
            .put("glow", config.glowIntensity.toDouble())
            .put("transparency", config.transparency.toDouble())
            .put("speed", config.animationSpeed.toDouble())
            .put("borderStyle", config.borderStyle.name)
            .put("expansionStyle", config.expansionStyle.name)
            .put("glassFinish", config.glassFinish.name)
            .put("pixelStyle", config.pixelStyle.name)
            .put("tapGesture", config.tapGesture.name)
            .put("doubleTapGesture", config.doubleTapGesture.name)
            .put("longPressGesture", config.longPressGesture.name)
            .put("horizontalSwipeGesture", config.horizontalSwipeGesture.name)
            .put("verticalSwipeGesture", config.verticalSwipeGesture.name)
            .put("quality", config.quality.name)
            .put("collapse", config.autoCollapseSeconds)
            .put("mini", config.miniPillsEnabled)
            .put("idle", config.idlePixelsEnabled)
            .put("primary", config.customPrimary)
            .put("secondary", config.customSecondary)
            .put("glowColor", config.customGlow)
            .toString()
        val names = presetNames().toMutableSet().apply { add(name.trim()) }
        prefs.edit().putString(key, json).putString("preset_names", JSONArray(names.toList()).toString()).apply()
    }

    fun presetNames(): List<String> = runCatching {
        val array = JSONArray(prefs.getString("preset_names", "[]"))
        List(array.length()) { array.getString(it) }.sorted()
    }.getOrDefault(emptyList())

    fun loadPreset(name: String): IslandConfig? {
        val stored = prefs.getString(presetKey(name), null) ?: return null
        return runCatching {
            val json = JSONObject(stored)
            val current = snapshot()
            current.copy(
                theme = enumValue(json.optString("theme"), current.theme),
                widthDp = json.optInt("width", current.widthDp),
                heightDp = json.optInt("height", current.heightDp),
                cornerRadiusDp = json.optInt("radius", current.cornerRadiusDp),
                borderWidthDp = json.optDouble("border", current.borderWidthDp.toDouble()).toFloat(),
                glowIntensity = json.optDouble("glow", current.glowIntensity.toDouble()).toFloat(),
                transparency = json.optDouble("transparency", current.transparency.toDouble()).toFloat(),
                animationSpeed = json.optDouble("speed", current.animationSpeed.toDouble()).toFloat(),
                borderStyle = enumValue(json.optString("borderStyle"), current.borderStyle),
                expansionStyle = enumValue(json.optString("expansionStyle"), current.expansionStyle),
                glassFinish = enumValue(json.optString("glassFinish"), current.glassFinish),
                pixelStyle = enumValue(json.optString("pixelStyle"), current.pixelStyle),
                tapGesture = enumValue(json.optString("tapGesture"), current.tapGesture),
                doubleTapGesture = enumValue(json.optString("doubleTapGesture"), current.doubleTapGesture),
                longPressGesture = enumValue(json.optString("longPressGesture"), current.longPressGesture),
                horizontalSwipeGesture = enumValue(json.optString("horizontalSwipeGesture"), current.horizontalSwipeGesture),
                verticalSwipeGesture = enumValue(json.optString("verticalSwipeGesture"), current.verticalSwipeGesture),
                quality = enumValue(json.optString("quality"), current.quality),
                autoCollapseSeconds = json.optInt("collapse", current.autoCollapseSeconds),
                miniPillsEnabled = json.optBoolean("mini", current.miniPillsEnabled),
                idlePixelsEnabled = json.optBoolean("idle", current.idlePixelsEnabled),
                customPrimary = json.optInt("primary", current.customPrimary),
                customSecondary = json.optInt("secondary", current.customSecondary),
                customGlow = json.optInt("glowColor", current.customGlow),
            )
        }.getOrNull()
    }

    private fun presetKey(name: String) = "preset_${name.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "_")}"

    private inline fun <reified T : Enum<T>> enumValue(value: String?, fallback: T): T =
        value?.let { candidate -> enumValues<T>().firstOrNull { it.name == candidate } } ?: fallback
}
