package dev.andromancer.launcher

import android.database.sqlite.SQLiteConstraintException
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class RecordSqlTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val expenses = localDefinition("Make an expense tracker")
    private val date = LocalDate.parse("2026-03-14")
    private val invoice = parseForm("Studio|log|buyer:text,hours:decimal,rate:decimal,date:date|" +
        "product(hours,rate)|pdf(buyer)")

    private fun query(app: SavedApp, intent: RecordIntent) =
        recordQueries(listOf(app.design()), intent, date, DayOfWeek.MONDAY).choices.single()

    private fun expense(category: String, amount: String = "2.50", day: String = "2026-02-28") =
        mapOf("category" to category, "amount" to amount, "date" to day)

    private fun line(hours: String, rate: String) =
        mapOf("buyer" to "Example", "hours" to hours, "rate" to rate, "date" to "2026-02-01")

    @Test fun compareSqlWithExactKotlinTotalsBeforeRoundingIncludingTheLargestAllowedProduct() {
        AppStore(runner.targetContext, null).use { store ->
            for (entries in listOf(
                listOf(line("0.01", "0.50"), line("0.01", "0.50")),
                listOf(line("12345678.91", "54321234.56"), line("0.01", "0.49")),
                List(MAX_ITEMS) { line("999999999.99", "999999999.99") },
            )) {
                val app = store.create(invoice)
                val columns = RecordColumns(app.definition.fields)
                entries.forEach { store.writableDatabase.insertRecord(app.id, columns, it) }
                val query = query(app, RecordIntent(QuestionMeasure.INVOICE, QuestionPeriod.LAST_MONTH))
                assertEquals(query.aggregate(entries), store.answer(RecordPermit(query)))
                if (entries.first()["hours"] == "0.01") {
                    assertEquals(Aggregate(2, "0.01"), store.answer(RecordPermit(query)))
                }
            }
        }
    }

    @Test fun caseInsensitiveExactMatchesUseBoundValuesAndDistinguishNoMatchesFromZero() {
        AppStore(runner.targetContext, null).use { store ->
            val app = store.create(expenses)
            val rows = listOf(expense("Café"), expense("CAFÉ", "0.00", "2026-03-01"), expense("ς"),
                expense("O'Brien"), expense("x' OR 1=1 --", "0.00"), expense("Other", "99.00"))
            rows.forEach { store.invoke(AppCall(app.id, 1, "insert", it)) }
            for (name in listOf("CAFÉ", "σ", "o'BRIEN", "x' OR 1=1 --", "missing", "%")) {
                val query = query(app, RecordIntent(QuestionMeasure.EXPENSES, QuestionPeriod.LAST_MONTH,
                    category = name))
                val actual = store.answer(RecordPermit(query))
                assertEquals(query.aggregate(rows), actual)
                when (name) {
                    "missing", "%" -> assertEquals(Aggregate(0, null), actual)
                    "x' OR 1=1 --" -> assertEquals(Aggregate(1, "0.00"), actual)
                    else -> assertEquals(Aggregate(1, "2.50"), actual)
                }
            }
        }
    }

    @Test fun databaseIdentifiersCannotComeFromFieldsAndTheChosenDateControlsFiltering() {
        AppStore(runner.targetContext, null).use { store ->
            val fields = listOf("select", "id", "from", "app_id", "number_0", "key_0")
            val design = recordDefinition("Dates", *fields.map { it to ArgumentType.DATE }.toTypedArray())
            val app = store.create(design)
            val row = fields.associateWith { "2026-03-01" } + ("key_0" to "2026-02-01")
            store.invoke(AppCall(app.id, 1, "insert", row))
            val options = recordQueries(store.designs(), RecordIntent(QuestionMeasure.COUNT, QuestionPeriod.LAST_MONTH),
                date, DayOfWeek.MONDAY)
            assertEquals(fields, options.choices.map { it.dateField })
            options.choices.forEach {
                assertEquals(it.aggregate(listOf(row)), store.answer(RecordPermit(it)))
            }
            assertEquals(Aggregate(1, "1"), store.answer(RecordPermit(options.choices.last())))
            assertEquals(listOf(row), store.get(app.id).data.records)
        }
    }

    @Test fun rejectOverflowInvalidCalendarDaysAndMissingInputsWithoutReadingAnotherApp() {
        AppStore(runner.targetContext, null).use { store ->
            val db = store.writableDatabase
            val good = store.create(expenses)
            val other = store.create(expenses)
            listOf(good, other).forEach { store.invoke(AppCall(it.id, 1, "insert", expense("A"))) }
            for (assignment in listOf("number_0 = 100000000000", "number_0 = 0.75", "number_0 = -1",
                "date_0 = '2026-02-29'", "date_0 = 'nonsense'")) {
                assertThrows(SQLiteConstraintException::class.java) {
                    db.execSQL("UPDATE record_rows SET $assignment WHERE app_id = ?", arrayOf(other.id))
                }
            }
            db.execSQL("UPDATE record_rows SET number_0 = NULL WHERE app_id = ?", arrayOf(other.id))
            val intent = RecordIntent(QuestionMeasure.EXPENSES, QuestionPeriod.ALL)
            assertEquals(Aggregate(1, "2.50"), store.answer(RecordPermit(query(good, intent))))
            assertThrows(IllegalArgumentException::class.java) { store.answer(RecordPermit(query(other, intent))) }
            assertThrows(IllegalArgumentException::class.java) { store.get(other.id) }
            assertEquals(2, store.designs().size)
        }
    }

    @Test fun registryCommandsOnlyReadTheRequestedColumnsAndValidateEveryArgument() {
        AppStore(runner.targetContext, null).use { store ->
            val app = store.create(expenses)
            val rows = listOf(expense("A"), expense("B", "1.00"), expense("C", "3.00", "2026-03-01"))
            rows.forEach { store.invoke(AppCall(app.id, 1, "insert", it)) }
            val filters = mapOf("eq.amount" to "2.5", "to.date" to "2026-02-28")
            assertEquals(ActionResult.Rows(listOf(rows.first())), store.invoke(AppCall(app.id, 1, "query", filters)))
            assertEquals(ActionResult.Count(1), store.invoke(AppCall(app.id, 1, "count", filters)))
            for (invalid in listOf(mapOf("field" to "category"), mapOf("field" to "id"),
                mapOf("field" to "amount", "eq.category" to "  "), mapOf("field" to "amount",
                    "from.date" to "2026-03-01", "to.date" to "2026-02-28"),
                mapOf("field" to "amount", "or" to "1=1"))) {
                assertThrows(IllegalArgumentException::class.java) {
                    store.invoke(AppCall(app.id, 1, "sum", invalid))
                }
            }
            // A broken, unrequested display field must never be read for a numeric total.
            store.writableDatabase.execSQL("UPDATE record_rows SET text_0 = NULL, key_0 = NULL WHERE id = 3")
            assertThrows(IllegalArgumentException::class.java) { store.get(app.id) }
            val target = store.registry().single()
            val request = requireNotNull(parseCommand("How much did I spend this month?", date))
            assertEquals(ActionResult.Sum("amount", "3.00"), store.runCommand(target, request).result)
            assertEquals(ActionResult.Sum("amount", "6.50"),
                store.invoke(AppCall(app.id, 1, "sum", mapOf("field" to "amount"))))
            assertEquals(ActionResult.Rows(listOf(rows.first())), store.invoke(AppCall(app.id, 1, "query", filters)))
            assertThrows(IllegalArgumentException::class.java) { store.invoke(AppCall(app.id, 1, "query")) }
        }
    }

    @Test fun tenThousandRowsUseTheAppDateAndCategoryIndexes() {
        AppStore(runner.targetContext, null).use { store ->
            val apps = List(100) { store.create(expenses) }
            val columns = RecordColumns(expenses.fields)
            val db = store.writableDatabase
            db.beginTransaction()
            try {
                for (app in apps) repeat(100) { index ->
                    db.insertRecord(app.id, columns, expense(if (index % 2 == 0) "Tea" else "Coffee",
                        day = LocalDate.parse("2026-01-01").plusDays(index.toLong()).toString()))
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            val app = apps[42]
            for (category in listOf(null, "tea")) {
                val query = query(app, RecordIntent(QuestionMeasure.EXPENSES, QuestionPeriod.LAST_MONTH,
                    category = category))
                val scope = columns.scope(app.id, query.filters())
                val projection = SqlMeasure(columns, query.metric).projection
                val plan = db.rawQuery("EXPLAIN QUERY PLAN SELECT $projection FROM record_rows WHERE " +
                    scope.condition, scope.bindings).use {
                    assertTrue(it.moveToFirst())
                    it.getString(3)
                }
                runner.sendStatus(0, Bundle().apply { putString("stream", "\n10,000 rows · $plan\n") })
                assertTrue(plan, plan.contains("SEARCH record_rows") && plan.contains("app_id=?") &&
                    plan.contains("date_0>?") && plan.contains("date_0<?"))
                assertTrue(plan, plan.contains(if (category == null) "records_by_date_0" else "records_by_category"))
                assertEquals(if (category == null) Aggregate(28, "70.00") else Aggregate(14, "35.00"),
                    store.answer(RecordPermit(query)))
            }
        }
    }
}
