package dev.andromancer.launcher

import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException

/** Keep unrelated settings and check that the requested removals reached disk before reporting success. */
internal fun SharedPreferences.removeKeys(keys: Collection<String>) {
    if (keys.isEmpty()) return
    val change = edit()
    keys.forEach { change.remove(it) }
    check(change.commit()) { "Couldn’t save the changed settings." }
}

/** A review exists only in the open app. Keep settings for a different app out of the review. */
internal data class AppLinks(
    val defaultList: Boolean,
    val invoice: InvoiceTarget?,
    val reminder: InvoiceReminder?,
    val schedules: List<Int>,
    val timer: Map<String, *>?,
    val workflows: List<Workflow> = emptyList(),
    val preferredBook: Boolean = false,
    val routines: List<Routine> = emptyList(),
    val dashboard: HomeCard? = null,
)

internal class DeleteReview(val app: SavedApp, val links: AppLinks) {
    fun contents(): String {
        val versions = if (app.revision == 1) "1 design version" else "${app.revision} design versions"
        val state = when {
            app.linkedCounts != null -> {
                val spec = requireNotNull(app.definition.linked)
                "${app.linkedCounts.parents} · ${spec.parents}\n${app.linkedCounts.children} · ${spec.children}" +
                    spec.details?.let { "\n${app.linkedCounts.details} · ${it.label}" }.orEmpty() +
                    (if (spec.related.isNotEmpty()) "\n${app.linkedCounts.related} · Related records" else "") +
                    (if (app.linkedCounts.payments > 0) "\n${app.linkedCounts.payments} · Payments and refunds" else "")
            }
            app.bookCounts != null -> app.bookCounts.label(requireNotNull(app.definition.appointments))
            app.definition.kind == "list" -> if (app.data.items.size == 1) "1 list item" else "${app.data.items.size} list items"
            app.definition.kind == "counter" -> "Count of ${app.data.count}"
            app.definition.fields.isNotEmpty() -> if (app.entryCount == 1) "1 entry" else "${app.entryCount} entries"
            app.definition.form?.mode == "timer" -> "Timer"
            else -> "Calculator"
        }
        return "$state · $versions"
    }

    fun related() = buildList {
        if (links.dashboard != null) add("Andromancer dashboard card")
        if (links.preferredBook) add("Preferred appointment book setting")
        if (links.defaultList) add("Default list setting")
        for (item in links.routines) add("Routine · ${item.description} · ${item.time.label()}")
        for (link in links.workflows) add("Workflow · ${link.name} and its copy history")
        if (links.invoice != null) add("Preferred invoice app setting")
        if (links.reminder != null) add("Weekly invoice reminder")
        if (links.schedules.isNotEmpty()) {
            val count = links.schedules.size
            add(if (count == 1) "1 scheduled report and its result" else "$count scheduled reports and their results")
        }
        if (!links.timer.isNullOrEmpty()) add("Saved timer settings and progress")
    }
}

internal data class DeletedApp(val id: Long, val issues: List<String>)

/** SQLite owns the app, all its records and the key. Settings and Android Home are separate stores. */
internal class AppDeletion(
    private val store: AppStore,
    private val memory: PreferenceMemory,
    private val reminders: InvoiceReminders,
    private val schedules: ScheduleStore?,
    private val timer: (Long) -> SharedPreferences,
    private val disable: (String) -> Unit,
    private val business: BusinessMemory? = null,
) {
    private fun links(app: SavedApp): AppLinks = try {
        val id = app.id
        val invoices = app.definition.form?.pdf != null
        AppLinks(app.definition.kind == "list" && memory.usesList(id),
            if (invoices) reminders.preferred()?.takeIf { it.id == id } else null,
            if (invoices) reminders.reminder()?.takeIf { it.target.id == id } else null,
            schedules?.forApp(id).orEmpty(),
            if (app.definition.form?.mode == "timer") timer(id).all else null,
            store.allWorkflows().filter { it.source.id == id || it.target.id == id },
            app.definition.appointments != null && business?.usesBook(id) == true, store.routines().filter { it.uses(id) },
            store.homeCards().singleOrNull { it.source.id == id })
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        throw IllegalArgumentException("Couldn’t check linked settings. The app is unchanged.")
    }

    fun review(app: SavedApp) = DeleteReview(app, links(app))

    fun confirm(review: DeleteReview): DeletedApp {
        val app = review.app
        val id = app.id
        val shown = review.links
        require(shown == links(app)) { "Linked settings changed. Review the deletion again." }
        val key = store.deleteApp(app)
        // Nothing outside SQLite is touched until commit. A platform failure cannot restore the
        // deleted app or make its old shortcut resolve to a replacement.
        val issues = mutableListOf<String>()
        fun finish(label: String, action: () -> Unit) {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                issues.add(label)
            }
        }
        if (shown.preferredBook) finish("preferred appointment book") { business?.forgetBook(id) }
        if (shown.defaultList) finish("default list") { memory.forgetList(id) }
        if (shown.invoice != null || shown.reminder != null) {
            finish("invoice settings") { reminders.removeForApp(id) }
        }
        if (shown.schedules.isNotEmpty()) finish("scheduled reports") { schedules?.removeForApp(id) }
        if (!shown.timer.isNullOrEmpty()) finish("timer settings") { timer(id).removeKeys(shown.timer.keys) }
        if (key != null) finish("Home shortcut") { disable(key) }
        return DeletedApp(id, issues)
    }
}
