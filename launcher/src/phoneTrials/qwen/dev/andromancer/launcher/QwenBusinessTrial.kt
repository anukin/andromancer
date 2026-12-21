package dev.andromancer.launcher

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Opt-in local inference. Read only the task, never the captured Mac design. */
class QwenBusinessTrial {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val context = instrument.targetContext

    private fun report(line: String) {
        instrument.sendStatus(0, Bundle().apply { putString("stream", "\nQWEN3 $line\n") })
    }

    private fun designFor(task: String): Definition = runBlocking {
        val request = instrument.context.assets.open("catalog/catalog-qwen.jsonl").bufferedReader().useLines { lines ->
            lines.map { JSONObject(it) }.single { it.getString("case") == task }.getString("task")
        }
        val start = SystemClock.elapsedRealtime()
        var calls = 0
        val proposal = try {
            withTimeout(120_000L) {
                proposeCheckedForm(request) { message ->
                    assertTrue(++calls <= 2)
                    if (calls == 1) assertEquals(request, message)
                    LocalInference.form(context, PhoneModel.QWEN3, message)
                }
            }
        } finally {
            val ms = SystemClock.elapsedRealtime() - start
            val rss = File("/proc/self/status").readLines().firstOrNull { it.startsWith("VmHWM:") }
            report("task=$task calls=$calls ms=$ms $rss")
        }
        report("task=$task changes=" + proposal.changes.size)
        proposal.design
    }

    private fun Definition.entry(vararg data: Pair<String, String>): Record =
        fields.associate { field ->
            field.name to when (field.type) {
                ArgumentType.DATE -> "2026-03-03"
                ArgumentType.TEXT -> "Example"
                else -> "2"
            }
        } + data

    @Test fun repeatDonationsSurviveEditingAndReopening() {
        val design = designFor("donations")
        val spec = requireNotNull(design.form)
        val key = design.fields.single { it.name in setOf("donor", "donor_name", "name") }.name
        val amount = design.fields.single { it.type == ArgumentType.DECIMAL }.name
        assertEquals(key, spec.group)
        val sum = spec.metrics.single { it.op == "sum" && it.args == listOf(amount) }
        val dbName = "gifts-" + System.nanoTime() + ".db"
        val saved = AppStore(context, dbName).use { db ->
            val app = db.create(design)
            fun gift(person: String, value: String) = design.entry(key to person, amount to value)
            fun act(args: Record, action: String = "insert") = db.act(AppCall(app.id, app.revision, action, args))
            act(gift("East", "4.25"))
            act(gift("West", "1.50"))
            val before = act(gift("East", "4.25"))
            assertEquals(3, before.data.records.size)
            assertEquals("10.00", metricValue(sum, before.data.records))
            val old = before.data.records.first().mapKeys { "old." + it.key } + ("position" to "1")
            assertThrows(IllegalArgumentException::class.java) { act(gift("South", "0")) }
            assertThrows(IllegalArgumentException::class.java) { act(old + gift("East", "0"), "update") }
            assertEquals(before, db.get(app.id))
            act(old + gift("East", "5.00"), "update")
        }
        AppStore(context, dbName).use { db ->
            val reopened = db.get(saved.id)
            assertEquals(saved, reopened)
            val totals = spec.breakdown(reopened.data.records)
            assertEquals(setOf("East", "West"), totals.keys)
            assertTrue((sum.label + " 9.25") in totals.getValue("East"))
            assertTrue((sum.label + " 1.50") in totals.getValue("West"))
            assertEquals("10.75", metricValue(sum, reopened.data.records))
        }
        report("task=donations repeat=true zeroBlocked=true reopened=true total=10.75")
    }

    @Test fun separateInvoiceLinesSurviveReopeningAndProducePrivatePdfs() {
        val design = designFor("invoice")
        val columns = requireNotNull(invoiceColumns(design.fields))
        val item = design.fields.single { it.type == ArgumentType.TEXT && it.name != columns.recipient }.name
        val dbName = "bills-" + System.nanoTime() + ".db"
        val saved = AppStore(context, dbName).use { db ->
            val app = db.create(design)
            fun add(customer: String, what: String, qty: String, price: String) =
                db.act(AppCall(app.id, app.revision, "insert", design.entry(
                    columns.recipient to customer, item to what, columns.quantity to qty, columns.price to price)))
            add("Reed", "Flyers", "3", "1.25")
            add("reed", "Posters", "4", "6.00")
            add("Reed", "Cards", "2", "2.10")
        }
        val rows = AppStore(context, dbName).use { db ->
            val reopened = db.get(saved.id)
            assertEquals(saved, reopened)
            reopened.data.records
        }
        assertEquals(3, rows.size)
        val contents = pdfContents(design, rows, "Reed")
        assertEquals("7.95", contents.total)
        assertEquals(2, contents.lines.size)
        assertTrue("Flyers" in contents.lines[0] && "3.75" in contents.lines[0])
        assertTrue("Cards" in contents.lines[1] && "4.20" in contents.lines[1])
        assertFalse(contents.lines.any { "Posters" in it || "24.00" in it })
        val other = pdfContents(design, rows, "reed")
        assertEquals("24.00", other.total)
        assertTrue("Posters" in other.lines.single())
        assertFalse("Flyers" in other.lines.single() || "Cards" in other.lines.single())
        for (customer in listOf("Reed", "reed")) {
            val pdf = writeFormPdf(context, design, rows, customer)
            assertEquals(context.noBackupFilesDir, pdf.parentFile)
            val isolated = writeFormPdf(context, design, rows.filter { it[columns.recipient] == customer }, customer)
            assertNotEquals(pdf, isolated)
            assertTrue(renderTestPage(pdf).sameAs(renderTestPage(isolated)))
        }
        report("task=invoice reopened=true totals=7.95,24.00 isolatedPages=2")
    }
}
