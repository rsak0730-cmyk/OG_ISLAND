package com.ogisland.app.core

import android.os.Handler
import android.os.Looper
import com.ogisland.app.model.ActivityKind
import com.ogisland.app.model.IslandActivity
import java.util.concurrent.CopyOnWriteArraySet

/** Single in-process source of truth used by media, notifications, timers and the overlay. */
object ActivityCoordinator {
    interface Observer {
        fun onActivitiesChanged(activities: List<IslandActivity>)
        fun onSettingsChanged() = Unit
    }

    private val lock = Any()
    private val activities = LinkedHashMap<String, IslandActivity>()
    private val observers = CopyOnWriteArraySet<Observer>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var priorityOrder: List<ActivityKind> = ActivityKind.entries.sortedBy { it.defaultPriority }
    private val dragOrder = ArrayList<String>()

    fun observe(observer: Observer, sendCurrent: Boolean = true) {
        observers.add(observer)
        if (sendCurrent) dispatchTo(observer, snapshot())
    }

    fun removeObserver(observer: Observer) {
        observers.remove(observer)
    }

    fun update(activity: IslandActivity) {
        synchronized(lock) { activities[activity.id] = activity }
        publishActivities()
    }

    fun remove(id: String) {
        val removed = synchronized(lock) {
            val existed = activities.remove(id) != null
            if (existed) dragOrder.remove(id)
            existed
        }
        if (removed) publishActivities()
    }

    fun removeWhere(predicate: (IslandActivity) -> Boolean) {
        val changed = synchronized(lock) {
            val ids = activities.values.filter(predicate).map { it.id }
            ids.forEach(activities::remove)
            dragOrder.removeAll(ids.toSet())
            ids.isNotEmpty()
        }
        if (changed) publishActivities()
    }

    fun snapshot(): List<IslandActivity> = synchronized(lock) {
        val rank = priorityOrder.withIndex().associate { it.value to it.index }
        val manualRank = dragOrder.withIndex().associate { it.value to it.index }
        activities.values.sortedWith(
            compareBy<IslandActivity> { rank[it.kind] ?: it.kind.defaultPriority }
                .thenBy { manualRank[it.id] ?: Int.MAX_VALUE }
                .thenByDescending { it.isOngoing }
                .thenByDescending { it.updatedAtMs },
        )
    }

    /** Reorders within an activity priority band, leaving urgent-call and navigation priorities intact. */
    fun moveActivity(id: String, direction: Int) {
        synchronized(lock) {
            val ordered = snapshot()
            val current = ordered.indexOfFirst { it.id == id }
            val target = current + direction.coerceIn(-1, 1)
            if (current < 0 || target !in ordered.indices || ordered[current].kind != ordered[target].kind) return
            val mutable = ordered.filter { it.kind == ordered[current].kind }.map { it.id }.toMutableList()
            val localCurrent = mutable.indexOf(id)
            val localTarget = localCurrent + direction.coerceIn(-1, 1)
            if (localTarget !in mutable.indices) return
            val moving = mutable.removeAt(localCurrent)
            mutable.add(localTarget, moving)
            dragOrder.removeAll(mutable.toSet())
            dragOrder.addAll(mutable)
        }
        publishActivities()
    }

    fun setPriorityOrder(order: List<ActivityKind>) {
        val normalized = (order + ActivityKind.entries).distinct()
        synchronized(lock) { priorityOrder = normalized }
        publishActivities()
    }

    fun currentPriorityOrder(): List<ActivityKind> = synchronized(lock) { priorityOrder.toList() }

    fun notifySettingsChanged() {
        val notify = { observers.forEach { it.onSettingsChanged() } }
        if (Looper.myLooper() == Looper.getMainLooper()) notify() else mainHandler.post { notify() }
    }

    private fun publishActivities() {
        val values = snapshot()
        val notify = { observers.forEach { dispatchTo(it, values) } }
        if (Looper.myLooper() == Looper.getMainLooper()) notify() else mainHandler.post { notify() }
    }

    private fun dispatchTo(observer: Observer, activities: List<IslandActivity>) {
        val notify = { if (observers.contains(observer)) observer.onActivitiesChanged(activities) }
        if (Looper.myLooper() == Looper.getMainLooper()) notify() else mainHandler.post { notify() }
    }
}
