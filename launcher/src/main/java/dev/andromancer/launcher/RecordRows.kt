package dev.andromancer.launcher

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.math.BigDecimal

/**
 * Each type has its own numbered slots. Existing slots never move across
 * revisions. A user field called "id" or "select" is just a key.
 */
internal class RecordColumns(val fields: List<RecordField>) {
    private val slots = fields.mapIndexed { i, field ->
        val ordinal = fields.take(i).count { it.type == field.type }
        when (field.type) {
            ArgumentType.DECIMAL -> "number_$ordinal"
            ArgumentType.DATE -> "date_$ordinal"
            ArgumentType.TEXT -> "text_$ordinal"
            ArgumentType.POSITION -> error("Invalid record type")
        }
    }

    init {
        require(fields.size in 1..MAX_FIELDS && fields.map { it.name }.distinct().size == fields.size)
    }

    fun column(name: String, type: ArgumentType): String {
        val index = fields.indexOf(RecordField(name, type))
        require(index >= 0) { "Check the field names and types." }
        return slots[index]
    }

    fun key(name: String) = column(name, ArgumentType.TEXT).replace("text_", "key_")

    // Form uniqueness and grouping use String.lowercase(). This is intentionally
    // distinct from the ignoreCase comparison used by tracker filters.
    fun folded(name: String) = column(name, ArgumentType.TEXT).replace("text_", "fold_")

    fun initialValue(field: RecordField, value: String): ContentValues {
        require(field == fields.last() && field.normalize(value) == value)
        val col = column(field.name, field.type)
        return ContentValues().apply {
            if (field.type == ArgumentType.DECIMAL) put(col, hundredths(value)) else put(col, value)
            if (field.type == ArgumentType.TEXT) {
                put(key(field.name), equalKey(value))
                put(folded(field.name), value.lowercase())
            }
        }
    }

    fun values(row: Record): ContentValues {
        require(row == normalizeRecord(fields, row)) { "Invalid saved entry." }
        return ContentValues().apply {
            fields.forEachIndexed { index, field ->
                val value = row.getValue(field.name)
                when (field.type) {
                    ArgumentType.DECIMAL -> put(slots[index], hundredths(value))
                    ArgumentType.TEXT -> {
                        put(slots[index], value)
                        put(key(field.name), equalKey(value))
                        put(folded(field.name), value.lowercase())
                    }
                    ArgumentType.DATE -> put(slots[index], value)
                    ArgumentType.POSITION -> error("Invalid record type")
                }
            }
        }
    }

    val projection get() = slots.joinToString()

    fun read(cursor: Cursor): Record = buildMap {
        fields.forEachIndexed { index, field ->
            require(!cursor.isNull(index)) { "Incomplete saved entry." }
            val value = if (field.type == ArgumentType.DECIMAL) {
                require(cursor.getType(index) == Cursor.FIELD_TYPE_INTEGER) { "Invalid saved number." }
                BigDecimal.valueOf(cursor.getLong(index), 2).toPlainString()
            } else cursor.getString(index)
            put(field.name, value)
        }
    }
}

internal fun hundredths(value: String) = BigDecimal(value).movePointRight(2).longValueExact()

// Match Kotlin's ignoreCase equality, including final sigma and non-ASCII text.
// Keep the original spelling separately for display, grouping and invoice identity.
internal fun equalKey(value: String): String = buildString {
    value.codePoints().forEach { cp -> appendCodePoint(Character.toLowerCase(Character.toUpperCase(cp))) }
}

internal fun SQLiteDatabase.createRecordRows() {
    val slots = (0 until MAX_FIELDS).joinToString(",\n") { i ->
        """number_$i INTEGER CHECK (number_$i IS NULL OR
              (typeof(number_$i) = 'integer' AND number_$i BETWEEN 0 AND 99999999999)),
           date_$i TEXT CHECK (date_$i IS NULL OR
              (length(date_$i) = 10 AND date_$i BETWEEN '0001-01-01' AND '9999-12-31'
               AND date(date_$i, '+0 days') IS date_$i)),
           text_$i TEXT, key_$i TEXT CHECK ((key_$i IS NULL) = (text_$i IS NULL)), fold_$i TEXT"""
    }
    execSQL("""CREATE TABLE record_rows (
        id INTEGER PRIMARY KEY,
        app_id INTEGER NOT NULL REFERENCES apps(id),
        $slots
    )""")
    execSQL("CREATE INDEX records_by_app ON record_rows(app_id, id)")
    for (i in 0 until MAX_FIELDS) {
        execSQL("CREATE INDEX records_by_date_$i ON record_rows(app_id, date_$i) WHERE date_$i IS NOT NULL")
    }
    // The built-in expense schema has one text field (category) and one date.
    execSQL("CREATE INDEX records_by_category ON record_rows(app_id, key_0, date_0) WHERE key_0 IS NOT NULL")
}

internal fun SQLiteDatabase.insertRecord(id: Long, columns: RecordColumns, row: Record): Long {
    return insertOrThrow("record_rows", null, columns.values(row).apply { put("app_id", id) })
}

internal fun SQLiteDatabase.readRecords(
    id: Long, fields: List<RecordField>, filters: Record = emptyMap(),
): List<Record> {
    if (fields.isEmpty()) return emptyList()
    val columns = RecordColumns(fields)
    val scope = columns.scope(id, filters)
    return rawQuery("SELECT " + columns.projection + " FROM record_rows WHERE " +
        scope.condition + " ORDER BY id LIMIT " + (MAX_ITEMS + 1), scope.bindings).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(columns.read(cursor))
        }
    }
}
