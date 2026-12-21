package dev.andromancer.launcher

import android.content.Context
import android.content.SharedPreferences
import java.time.DayOfWeek

/** Only explicit preferences. No transcripts, prompts, item values or generated records. */
internal class PreferenceMemory(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("preferences", Context.MODE_PRIVATE))

    val weekStart: DayOfWeek get() = DayOfWeek.valueOf(prefs.getString("week", null) ?: "MONDAY")

    fun defaultList(registry: List<RegisteredApp>): RegisteredApp? {
        if (!prefs.contains("list")) return null
        val id = prefs.getLong("list", -1)
        return requireNotNull(registry.singleOrNull {
            it.kind == "list" && it.id == id && it.revision == prefs.getInt("revision", -1)
        }) { "Your default list changed. Set it again or forget my default list." }
    }

    fun usesList(id: Long): Boolean = synchronized(prefs) { prefs.all["list"] == id }

    fun forgetList(id: Long) = synchronized(prefs) {
        if (usesList(id)) prefs.removeKeys(listOf("list", "revision"))
    }

    fun handle(input: String, registry: List<RegisteredApp>, current: RegisteredApp?): String = synchronized(prefs) {
        val text = input.trim().trimEnd('.', '?', '!').lowercase()
        val edit = prefs.edit()
        when {
            text in listOf("memory", "show memory", "what do you remember") -> Unit
            text == "forget my default list" -> edit.remove("list").remove("revision")
            text == "forget my week start" -> edit.remove("week")
            text == "forget my preferences" -> edit.remove("list").remove("revision").remove("week")
            text == "remember my week starts on sunday" -> edit.putString("week", "SUNDAY")
            text == "remember my week starts on monday" -> edit.putString("week", "MONDAY")
            text == "remember this list as my default" || text.startsWith("remember my default list is ") -> {
                val name = text.removePrefix("remember my default list is ")
                val list = registry.singleOrNull {
                    it.kind == "list" && if (text == "remember this list as my default") it == current
                    else it.title.equals(name, true) || it.label().equals(name, true)
                }
                require(list != null) { "Choose a single saved list, then say “Remember this list as my default”." }
                edit.putLong("list", list.id).putInt("revision", list.revision)
            }
            else -> throw IllegalArgumentException("Try “Show memory” or “Remember my week starts on Sunday”.")
        }
        // A successful answer means the settings reached disk.
        check(edit.commit())
        buildList {
            if (prefs.contains("list")) {
                val name = try { defaultList(registry)?.label() } catch (_: IllegalArgumentException) {
                    "Changed · choose again"
                }
                add("Default list · $name")
            }
            if (prefs.contains("week")) add("Week starts · " + weekStart.name.lowercase().replaceFirstChar { it.uppercase() })
        }.joinToString("\n").ifEmpty { "No saved preferences." }
    }
}

internal fun isMemoryRequest(input: String): Boolean {
    val text = input.trim().lowercase().trimEnd('.', '?', '!')
    return text in listOf("memory", "show memory", "what do you remember", "remember", "forget") ||
        text.startsWith("remember ") || text.startsWith("forget ")
}
