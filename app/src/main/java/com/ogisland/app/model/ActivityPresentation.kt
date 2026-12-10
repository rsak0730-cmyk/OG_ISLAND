package com.ogisland.app.model

/** Collapses notification children from the same Android group into one compact island item. */
object ActivityPresentation {
    fun groupNotifications(activities: List<IslandActivity>): List<IslandActivity> {
        val grouped = LinkedHashMap<String, MutableList<IslandActivity>>()
        activities.forEach { activity ->
            val key = activity.notificationGroupKey?.takeIf(String::isNotBlank)
            if (key != null) grouped.getOrPut(key) { ArrayList() }.add(activity)
        }

        val emitted = HashSet<String>()
        return buildList {
            activities.forEach { activity ->
                val key = activity.notificationGroupKey?.takeIf(String::isNotBlank)
                if (key == null) {
                    add(activity)
                } else if (emitted.add(key)) {
                    val members = grouped[key].orEmpty()
                    val representative = members.maxByOrNull { it.updatedAtMs } ?: activity
                    val count = maxOf(members.size, members.maxOfOrNull { it.notificationGroupSize } ?: 1)
                    val label = representative.notificationGroupLabel
                        ?.takeIf(String::isNotBlank)
                        ?: representative.title
                    val detail = if (count > 1) {
                        val latestDetail = representative.detail.takeIf(String::isNotBlank)
                        if (latestDetail == null) "$count notifications" else "$count notifications · $latestDetail"
                    } else {
                        representative.detail
                    }
                    add(representative.copy(title = label, detail = detail, notificationGroupSize = count))
                }
            }
        }
    }
}
