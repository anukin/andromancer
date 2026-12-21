package dev.andromancer.launcher

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import java.time.LocalDate

internal enum class HomeMetric(val label: String) {
    COUNT("Count"), ITEMS("List items"), ENTRIES("Entries"), LINKED("Child records"), TODAY("Appointments today"),
}

internal enum class HomeTint { MINT, SKY, LILAC, AMBER }

internal fun SavedDesign.homeMetric(): HomeMetric? = when {
    definition.appointments != null -> HomeMetric.TODAY
    definition.linked != null -> HomeMetric.LINKED
    definition.kind == "counter" -> HomeMetric.COUNT
    definition.kind == "list" -> HomeMetric.ITEMS
    definition.fields.isNotEmpty() -> HomeMetric.ENTRIES
    else -> null
}

internal data class HomeCard(val source: SavedDesign, val tint: HomeTint)
internal data class HomeValue(val card: HomeCard, val value: Int?)

internal const val MAX_HOME_CARDS = 6
private const val HOME_CHANGED = "The dashboard changed. Reopen its settings."
private const val HOME_APP_CHANGED = "This app changed. Select its current version for Home."

internal fun AppStore.homeCards(): List<HomeCard> = transaction(false) { storedHomeCards() }

internal fun AppStore.saveHomeCards(previous: List<HomeCard>, next: List<HomeCard>): List<HomeCard> {
    val expected = previous.toList()
    val cards = next.toList()
    require(cards.size <= MAX_HOME_CARDS) { "Choose up to $MAX_HOME_CARDS Home cards." }
    require(cards.map { it.source.id }.toSet().size == cards.size) { "Choose each app only once." }
    return transaction(true) {
        val saved = storedHomeCards()
        require(expected == saved) { HOME_CHANGED }
        for (card in cards) {
            require(card.source.homeMetric() != null) { "Choose an app with a Home metric." }
            require(currentHomeSource(card.source)) { HOME_APP_CHANGED }
        }
        if (cards != saved) {
            installHomeCards()
            delete("home_cards", null, null)
            cards.forEachIndexed { index, card ->
                insertOrThrow("home_cards", null, ContentValues().apply {
                    put("position", index)
                    put("app_id", card.source.id)
                    put("revision", card.source.revision)
                    put("tint", card.tint.name)
                })
            }
        }
        cards
    }
}

internal fun AppStore.dashboard(today: LocalDate): List<HomeValue> = transaction(false) {
    storedHomeCards().map { card -> HomeValue(card, checkedHomeValue(card.source, today)) }
}

/** Callers can share an existing read snapshot or let this function open one. */
internal fun SQLiteDatabase.homeValue(source: SavedDesign, today: LocalDate): Int {
    if (inTransaction()) return requireNotNull(checkedHomeValue(source, today)) { HOME_APP_CHANGED }
    beginTransactionNonExclusive()
    try {
        val value = requireNotNull(checkedHomeValue(source, today)) { HOME_APP_CHANGED }
        setTransactionSuccessful()
        return value
    } finally {
        endTransaction()
    }
}

private fun SQLiteDatabase.installHomeCards() {
    execSQL("""CREATE TABLE IF NOT EXISTS home_cards (
        position INTEGER PRIMARY KEY CHECK(position BETWEEN 0 AND ${MAX_HOME_CARDS - 1}),
        app_id INTEGER NOT NULL UNIQUE REFERENCES apps(id) ON DELETE CASCADE,
        revision INTEGER NOT NULL CHECK(revision BETWEEN 1 AND 2147483647),
        tint TEXT NOT NULL CHECK(tint IN ('MINT','SKY','LILAC','AMBER')))""")
}

private fun SQLiteDatabase.storedHomeCards(): List<HomeCard> {
    val exists = rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='home_cards'", null)
        .use { it.moveToFirst() }
    if (!exists) return emptyList()
    return rawQuery(
        """SELECT h.app_id,h.revision,r.definition,h.tint FROM home_cards h
           LEFT JOIN revisions r ON r.app_id=h.app_id AND r.revision=h.revision
           ORDER BY h.position""", null,
    ).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                check(!rows.isNull(2)) { "Missing Home card design." }
                val source = SavedDesign(rows.getLong(0), rows.getInt(1), parseDefinition(rows.getString(2)))
                add(HomeCard(source, HomeTint.valueOf(rows.getString(3))))
            }
        }
    }
}

private fun SQLiteDatabase.currentHomeSource(source: SavedDesign): Boolean = rawQuery(
    """SELECT r.definition,a.records='[]' FROM revisions r JOIN apps a ON a.id=r.app_id
       WHERE r.app_id=? AND r.revision=?
       AND r.revision=(SELECT max(revision) FROM revisions WHERE app_id=r.app_id)""",
    arrayOf(source.id.toString(), source.revision.toString()),
).use { rows ->
    rows.moveToFirst() && rows.getInt(1) == 1 && parseDefinition(rows.getString(0)) == source.definition
}

private fun SQLiteDatabase.checkedHomeValue(source: SavedDesign, today: LocalDate): Int? {
    if (!currentHomeSource(source)) return null
    val args = arrayOf(source.id.toString())
    return when (source.homeMetric()) {
        HomeMetric.COUNT -> rawQuery("SELECT count FROM apps WHERE id=?", args).use { rows ->
            check(rows.moveToFirst())
            rows.getInt(0).also { check(it in 0..MAX_COUNT) }
        }
        HomeMetric.ITEMS -> rawQuery("SELECT items FROM apps WHERE id=?", args).use { rows ->
            check(rows.moveToFirst())
            countHomeItems(rows.getString(0))
        }
        HomeMetric.ENTRIES -> recordCount(source.id)
        HomeMetric.LINKED -> linkedCounts(source.id).children
        HomeMetric.TODAY -> rawQuery(
            "SELECT count(*) FROM bookings WHERE app_id=? AND day=? AND status!='CANCELLED'",
            args + today.toString(),
        ).use { rows ->
            check(rows.moveToFirst())
            rows.getInt(0).also { check(it in 0..BOOK_MAX_VISITS) }
        }
        null -> null
    }
}

/** The list is stored as a bounded JSON array. No item strings leave this reader. */
private fun countHomeItems(items: String): Int = JsonReader(StringReader(items)).use { reader ->
    reader.strictness = Strictness.STRICT
    reader.beginArray()
    var count = 0
    while (reader.hasNext()) {
        check(count < MAX_ITEMS && reader.peek() == JsonToken.STRING) { "Invalid list data." }
        reader.skipValue()
        count++
    }
    reader.endArray()
    check(reader.peek() == JsonToken.END_DOCUMENT) { "Invalid list data." }
    count
}

/** Opening a card rechecks both the current consent and the revision in one snapshot. */
internal fun AppStore.openCard(source: SavedDesign): SavedApp = forDesign(source, false) {
    require(storedHomeCards().any { it.source == source }) { "Reopen the dashboard." }
    val db = this
    with(this@openCard) { db.current(source.id, source.revision) }
}
