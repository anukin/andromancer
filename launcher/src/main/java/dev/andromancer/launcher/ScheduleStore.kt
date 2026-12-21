package dev.andromancer.launcher

import android.content.SharedPreferences
import org.json.JSONObject
import java.time.DayOfWeek

private fun Schedule.encode() = JSONObject()
    .put("app", appId).put("revision", revision).put("title", title).put("report", report.name)
    .put("due", due).put("zone", zone).put("repeat", recurrence).put("clock", clock)
    .put("week", weekStart.name).put("result", result).put("field", field).toString()

private fun decodeSchedule(raw: String): Schedule = JSONObject(raw).run {
    Schedule(getLong("app"), getInt("revision"), getString("title"), Report.valueOf(getString("report")),
        getLong("due"), getString("zone"), getString("repeat"), getString("clock"),
        DayOfWeek.valueOf(getString("week")), getString("result"), optString("field", ""))
}

/** One process serializes alarms, cancellations and approvals across launcher and receiver instances. */
internal class ScheduleStore(
    private val prefs: SharedPreferences,
    private val arm: (Long?) -> Unit,
    private val notify: () -> Unit,
) {
    private companion object { val lock = Any() }

    private fun entries() = prefs.all.mapNotNull { (key, value) ->
        key.toIntOrNull()?.let { id -> id to decodeSchedule(value as String) }
    }.sortedByDescending { it.first }

    private fun rearm() = arm(entries().map { it.second.due }.filter { it > 0 }.minOrNull())

    fun describe() = synchronized(lock) {
        entries().joinToString("\n\n") { (id, task) ->
            "Schedule $id · " + task.describe() + if (task.result.isEmpty()) "" else "\n" + task.result
        }.ifEmpty { "No schedules. Try “In 10 minutes read my shopping list”." }
    }

    fun add(task: Schedule, store: AppStore, now: Long = System.currentTimeMillis()): Int = synchronized(lock) {
        require(task.due > now) { "The scheduled time passed. Give a new time." }
        require(entries().size < 24) { "Cancel a schedule before adding another." }
        task.validate(store.target(task.appId))
        val id = prefs.getInt("last", 0) + 1
        check(prefs.edit().putInt("last", id).putString(id.toString(), task.encode()).commit())
        rearm()
        id
    }

    fun cancel(id: Int) = synchronized(lock) {
        require(prefs.contains(id.toString())) { "That schedule was not found." }
        prefs.removeKeys(listOf(id.toString()))
        rearm()
    }

    fun forApp(id: Long) = synchronized(lock) {
        entries().filter { it.second.appId == id }.map { it.first }
    }

    fun removeForApp(id: Long) = synchronized(lock) {
        val targets = forApp(id)
        if (targets.isNotEmpty()) {
            prefs.removeKeys(targets.map { it.toString() })
            rearm()
        }
    }

    fun deliver(store: AppStore, now: Long = System.currentTimeMillis()) = synchronized(lock) {
        val due = entries().filter { it.second.due in 1..now }
        for ((id, task) in due) {
            val updated = try {
                val app = store.target(task.appId)
                val request = task.validate(app)
                val result = store.runCommand(app, request).result
                task.advance(now, answer(result))
            } catch (_: IllegalArgumentException) {
                task.copy(due = 0, result = "Blocked. The app changed. Schedule again.")
            }
            check(prefs.edit().putString(id.toString(), updated.encode()).commit())
        }
        rearm()
        if (due.isNotEmpty()) notify()
    }
}

private fun AppStore.target(id: Long) = requireNotNull(registry().singleOrNull { it.id == id }) {
    "This app is no longer available."
}
