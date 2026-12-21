package dev.andromancer.launcher

import android.content.Context
import android.content.SharedPreferences
import java.text.Normalizer
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal data class BusinessHours(val opens: Int, val closes: Int, val minutes: Int) {
    init {
        AppointmentSpec(BookingType.GENERAL, minutes = minutes, opens = opens, closes = closes)
    }
}

internal data class ServiceRate(val service: String, val cents: Long) {
    init {
        require(service.isDisplayText(80) && Normalizer.isNormalized(service, Normalizer.Form.NFC)) {
            "Enter a single service name of up to 80 characters."
        }
        require(cents in 0L..999_999_999L) { "Check the appointment fee." }
    }
}

internal data class PreferredBook(val id: Long, val revision: Int) {
    init {
        require(id > 0 && revision > 0) { "Choose a saved appointment book." }
    }
}

internal const val MAX_SERVICE_RATES = 12

internal data class BusinessSettings(
    val hours: BusinessHours? = null,
    val book: PreferredBook? = null,
    val rates: List<ServiceRate> = emptyList(),
) {
    init {
        require(rates.size <= MAX_SERVICE_RATES) { "Save up to $MAX_SERVICE_RATES service fees." }
        require(rates.indices.none { index ->
            rates.subList(0, index).any { it.service.equals(rates[index].service, ignoreCase = true) }
        }) { "Use a different name for each service fee." }
    }

    fun feeFor(service: String): Long? =
        rates.singleOrNull { it.service.equals(service, ignoreCase = true) }?.cents
}

/** Stores only the settings explicitly accepted by the user. */
internal class BusinessMemory(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("business_settings", Context.MODE_PRIVATE))

    fun read(): BusinessSettings = synchronized(prefs) { readSettings() }

    fun save(previous: BusinessSettings, next: BusinessSettings, apps: List<SavedDesign>) = synchronized(prefs) {
        require(readSettings() == previous) { "Business settings changed. Reopen them before saving." }
        val settings = next.copy(rates = next.rates.toList())
        settings.book?.let { book ->
            require(apps.singleOrNull { it.id == book.id }?.let {
                it.revision == book.revision && it.definition.appointments != null
            } == true) { "Your preferred book changed. Choose it again or forget it." }
        }
        writeSettings(settings)
    }

    fun clear() = synchronized(prefs) { writeSettings(BusinessSettings()) }

    fun forgetBook(id: Long) = synchronized(prefs) {
        val current = readSettings()
        if (current.book?.id == id) writeSettings(current.copy(book = null))
    }

    fun usesBook(id: Long): Boolean = synchronized(prefs) { readSettings().book?.id == id }

    private fun writeSettings(settings: BusinessSettings) {
        val edit = prefs.edit()
        if (settings == BusinessSettings()) edit.remove(SETTINGS)
        else edit.putString(SETTINGS, settings.encode())
        check(edit.commit()) { "Could not save business settings." }
    }

    private fun readSettings(): BusinessSettings = try {
        val payload = prefs.getString(SETTINGS, null)
        if (payload == null) BusinessSettings() else decodeSettings(payload)
    } catch (_: JSONException) {
        throw IllegalStateException(INVALID_SETTINGS)
    } catch (_: IllegalArgumentException) {
        throw IllegalStateException(INVALID_SETTINGS)
    } catch (_: ClassCastException) {
        throw IllegalStateException(INVALID_SETTINGS)
    }
}

private const val SETTINGS = "settings"
private const val INVALID_SETTINGS = "Could not read saved business settings."

private fun BusinessSettings.encode(): String = JSONObject().apply {
    hours?.let { hours ->
        put("hours", JSONObject().put("opens", hours.opens).put("closes", hours.closes).put("minutes", hours.minutes))
    }
    book?.let { book -> put("book", JSONObject().put("id", book.id).put("revision", book.revision)) }
    put("rates", JSONArray().apply {
        for (rate in rates) put(JSONObject().put("service", rate.service).put("cents", rate.cents))
    })
}.toString()

private fun JSONObject.number(key: String): Long = when (val value = get(key)) {
    is Int -> value.toLong()
    is Long -> value
    else -> throw IllegalArgumentException(INVALID_SETTINGS)
}

private fun JSONObject.integer(key: String): Int = number(key).also {
    require(it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong())
}.toInt()

private fun decodeSettings(payload: String): BusinessSettings {
    // Even with escaped text, twelve validated names fit within this limit.
    require(payload.length <= 12_000)
    val root = JSONObject(payload)
    require(root.keys().asSequence().all { it in setOf("hours", "book", "rates") })
    val hours = if (root.has("hours")) root.getJSONObject("hours").let {
        require(it.length() == 3)
        BusinessHours(it.integer("opens"), it.integer("closes"), it.integer("minutes"))
    } else null
    val book = if (root.has("book")) root.getJSONObject("book").let {
        require(it.length() == 2)
        PreferredBook(it.number("id"), it.integer("revision"))
    } else null
    val rates = root.getJSONArray("rates")
    require(rates.length() <= MAX_SERVICE_RATES)
    return BusinessSettings(hours, book, buildList {
        for (index in 0 until rates.length()) {
            val rate = rates.getJSONObject(index)
            require(rate.length() == 2)
            add(ServiceRate(requireNotNull(rate.get("service") as? String), rate.number("cents")))
        }
    })
}
