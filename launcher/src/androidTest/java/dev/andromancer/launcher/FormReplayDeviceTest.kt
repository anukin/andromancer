package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Reopen the actual accepted designs on Android. The model need not be installed to replay them. */
class FormReplayDeviceTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val context = instrument.targetContext

    private fun load(name: String) = instrument.context.assets.open("forms/forms-$name.jsonl")
        .bufferedReader().useLines { lines -> lines.map { JSONObject(it) }.associateBy { it.getString("case") } }

    private fun exercise(model: String, cases: Set<String>) {
        val first = load(model)
        val revisions = load("$model-rewrite")
        val dbName = "form-replay-$model-${System.nanoTime()}.db"
        val saved = AppStore(context, dbName).use { db ->
            cases.associateWith { name ->
                val row = revisions[name] ?: first.getValue(name)
                val design = checkFormRequest(row.getString("task"), row.getString("design"))
                val id = db.create(design).id
                fun add(vararg pairs: Pair<String, String>) = db.act(AppCall(id, 1, "insert", mapOf(*pairs)))
                when (name) {
                    "period" -> {
                        add("start" to "2024-02-29")
                        add("start" to "2024-02-01")
                        assertThrows(IllegalArgumentException::class.java) { add("start" to "2024-02-01") }
                        assertThrows(IllegalArgumentException::class.java) { add("start" to "2024-02-30") }
                    }
                    "habit" -> {
                        add("habit" to "Read", "date" to "2024-02-28")
                        add("habit" to "Read", "date" to "2024-02-29")
                        assertThrows(IllegalArgumentException::class.java) {
                            add("habit" to "read", "date" to "2024-02-29")
                        }
                    }
                    "loan" -> {
                        add("principal" to "1200", "rate" to "0", "months" to "12")
                        assertThrows(IllegalArgumentException::class.java) {
                            add("principal" to "1200", "rate" to "0", "months" to "0")
                        }
                    }
                    "invoice" -> for (item in listOf("Box", "Tape")) {
                        add("customer" to "Sample", "date" to "2024-01-01", "description" to item,
                            "quantity" to "3", "unit_price" to "2.50")
                    }
                    "notes" -> {
                        add("title" to "First", "body" to "Blue")
                        add("title" to "Second", "body" to "Green")
                        db.act(AppCall(id, 1, "update", mapOf("position" to "1", "old.title" to "First",
                            "old.body" to "Blue", "title" to "First", "body" to "Red")))
                    }
                    "calculator", "pomodoro" -> Unit
                    else -> error("Missing scenario")
                }
                db.get(id)
            }
        }
        AppStore(context, dbName).use { db ->
            assertEquals(cases.size, db.all().size)
            saved.forEach { (name, original) ->
                val app = db.get(original.id)
                assertEquals(original, app)
                val spec = requireNotNull(app.definition.form)
                val rows = app.data.records
                fun value(op: String) = metricValue(spec.metrics.single { it.op == op }, rows,
                    LocalDate.of(2024, 2, 29))
                when (name) {
                    "period" -> assertEquals("2024-03-28", value("forecast"))
                    "habit" -> assertEquals("2", value("streak"))
                    "loan" -> {
                        assertEquals("100.00", value("payment"))
                        assertEquals("0.00", value("interest"))
                    }
                    "notes" -> assertEquals(listOf("Red", "Green"), rows.map { it["body"] })
                    "invoice" -> {
                        val contents = pdfContents(app.definition, rows, "Sample")
                        assertEquals(2, contents.lines.size)
                        assertEquals("15.00", contents.total)
                        assertTrue(writeFormPdf(context, app.definition, rows, "Sample").length() > 0)
                    }
                    "calculator" -> {
                        fun calc(keys: String) = keys.fold(KeypadState()) { acc, c -> acc.press(c.toString()) }
                        assertEquals("8.5", calc("5*2-1.5=").display)
                        assertNotNull(calc("3/0=").error)
                    }
                    "pomodoro" -> {
                        val timer = IntervalTimer(spec.workSeconds, spec.breakSeconds).start(0)
                        val boundary = 1000L * spec.workSeconds
                        assertEquals("Break", timer.reading(boundary).phase)
                        assertEquals("Work", timer.reading(boundary + 1000L * spec.breakSeconds).phase)
                    }
                }
            }
        }
    }

    @Test fun droidSeniorDesigns() = exercise("droid", setOf("period", "calculator", "pomodoro"))
    @Test fun qwenDesigns() = exercise("qwen", setOf("period", "calculator", "pomodoro", "notes", "habit", "loan", "invoice"))
}
