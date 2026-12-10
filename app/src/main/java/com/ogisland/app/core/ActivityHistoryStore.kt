package com.ogisland.app.core

import android.content.Context
import com.ogisland.app.model.IslandActivity
import org.json.JSONArray
import org.json.JSONObject

/** Opt-in, on-device event history. It stores titles and event types, never notification bodies. */
data class ActivityHistoryEntry(
    val timestampMs: Long,
    val event: String,
    val kind: String,
    val title: String,
)

object ActivityHistoryStore {
    private const val PREFS = "og_island_activity_history"
    private const val KEY_ENTRIES = "entries"
    private const val MAX_ENTRIES = 100
    private val lock = Any()
    private data class State(val kind: String, val title: String, val playing: Boolean, val ongoing: Boolean)
    private val lastStates = LinkedHashMap<String, State>()

    fun recordSnapshot(context: Context, activities: List<IslandActivity>) {
        val app = context.applicationContext
        val settings = IslandSettings(app)
        val next = activities.associate { activity ->
            activity.id to State(activity.kind.name, activity.title.take(96), activity.isPlaying, activity.isOngoing)
        }
        val changes = synchronized(lock) {
            if (!settings.isActivityHistoryEnabled()) {
                lastStates.clear()
                lastStates.putAll(next)
                emptyList()
            } else {
                val events = ArrayList<ActivityHistoryEntry>()
                next.forEach { (id, state) ->
                    val previous = lastStates[id]
                    when {
                        previous == null -> events += ActivityHistoryEntry(System.currentTimeMillis(), "Started", state.kind, state.title)
                        previous != state -> events += ActivityHistoryEntry(System.currentTimeMillis(), "Updated", state.kind, state.title)
                    }
                }
                lastStates.forEach { (id, state) ->
                    if (id !in next) events += ActivityHistoryEntry(System.currentTimeMillis(), "Ended", state.kind, state.title)
                }
                lastStates.clear()
                lastStates.putAll(next)
                events
            }
        }
        if (changes.isEmpty()) return
        synchronized(lock) {
            val all = entries(app).toMutableList()
            all.addAll(changes)
            val json = JSONArray()
            all.takeLast(MAX_ENTRIES).forEach { entry ->
                json.put(
                    JSONObject()
                        .put("time", entry.timestampMs)
                        .put("event", entry.event)
                        .put("kind", entry.kind)
                        .put("title", entry.title),
                )
            }
            prefs(app).edit().putString(KEY_ENTRIES, json.toString()).apply()
        }
    }

    fun entries(context: Context): List<ActivityHistoryEntry> = runCatching {
        val json = JSONArray(prefs(context).getString(KEY_ENTRIES, "[]"))
        List(json.length()) { index ->
            val item = json.getJSONObject(index)
            ActivityHistoryEntry(
                timestampMs = item.optLong("time"),
                event = item.optString("event", "Updated"),
                kind = item.optString("kind", "Activity"),
                title = item.optString("title", "Activity"),
            )
        }
    }.getOrDefault(emptyList())

    /** Portable, versioned export contains the same bounded title/type/timestamp data stored locally. */
    fun exportJson(context: Context): String {
        val items = JSONArray()
        entries(context).forEach { entry ->
            items.put(
                JSONObject()
                    .put("time", entry.timestampMs)
                    .put("event", entry.event)
                    .put("kind", entry.kind)
                    .put("title", entry.title),
            )
        }
        return JSONObject()
            .put("format", "og-island-activity-history")
            .put("version", 1)
            .put("entries", items)
            .toString(2)
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY_ENTRIES).apply()
    }

    fun resetTransientState() {
        synchronized(lock) { lastStates.clear() }
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
