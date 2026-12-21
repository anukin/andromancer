package dev.andromancer.launcher

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

/** An emulator diagnostic, with no assertion on speed. Both reads include revision checks. */
class RecordReadComparisonTest {
    private val runner = InstrumentationRegistry.getInstrumentation()

    @Test fun compareOneApprovedInvoiceMonthOnOneHundredEntries() {
        AppStore(runner.targetContext, null).use { store ->
            val app = store.create(parseForm(DATED_INVOICE))
            val previous = store.create(app.definition)
            val database = store.writableDatabase
            val columns = RecordColumns(app.definition.fields)
            val lines = List(100) { i ->
                mapOf("customer" to "Company " + (i % 5), "job" to "Synthetic line $i",
                    "date" to LocalDate.parse("2024-01-01").plusDays(i.toLong()).toString(),
                    "quantity" to "3.00", "price" to "1.50")
            }
            lines.forEach { database.insertRecord(app.id, columns, it) }
            database.execSQL("UPDATE apps SET records = ? WHERE id = ?", arrayOf<Any>(encodeRecords(lines), previous.id))
            val query = recordQueries(listOf(app.design()),
                RecordIntent(QuestionMeasure.INVOICE, QuestionPeriod.LAST_MONTH),
                LocalDate.parse("2024-03-01"), DayOfWeek.MONDAY).choices.single()
            val old = query.copy(source = previous.design())

            // Reference read from the v3 store at e6ee405. Keep its single SELECT.
            fun legacy(permit: RecordPermit): Aggregate {
                val request = permit.consume()
                val source = request.source
                return database.rawQuery(
                    """SELECT r.definition, a.records FROM apps a JOIN revisions r ON a.id = r.app_id
                       WHERE a.id = ? AND r.revision = ?
                       AND r.revision = (SELECT MAX(revision) FROM revisions WHERE app_id = a.id)""",
                    arrayOf(source.id.toString(), source.revision.toString()),
                ).use { rows ->
                    check(rows.moveToFirst())
                    request.checkSource(source.copy(definition = parseDefinition(rows.getString(0))))
                    request.aggregate(decodeRecords(rows.getString(1)))
                }
            }
            val expected = Aggregate(29, "130.50")
            fun sample(read: () -> Aggregate): Long {
                val start = SystemClock.elapsedRealtimeNanos()
                val observed = read()
                val elapsed = SystemClock.elapsedRealtimeNanos() - start
                assertEquals(expected, observed)
                return elapsed
            }
            val json = mutableListOf<Long>()
            val sql = mutableListOf<Long>()
            repeat(110) { i ->
                fun baseline() = sample { legacy(RecordPermit(old)) }
                fun relational() = sample { store.answer(RecordPermit(query)) }
                if (i % 2 == 0) {
                    json.add(baseline())
                    sql.add(relational())
                } else {
                    sql.add(relational())
                    json.add(baseline())
                }
            }
            fun stats(times: List<Long>): String {
                val measured = times.drop(10).sorted()
                return "median_us=" + (measured[49] + measured[50]) / 2000 + " p95_us=" + measured[94] / 1000
            }
            runner.sendStatus(0, Bundle().apply {
                putString("stream", "\nINVOICE 100 rows, 29 matches, 100 paired reads after 10 warmups" +
                    "\nJSON " + stats(json) + "\nSQL " + stats(sql) + "\n")
            })
        }
    }
}
