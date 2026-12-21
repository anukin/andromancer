package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class ArchiveStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val day = LocalDate.of(2028, 2, 29)
    private val recordForm = recordDefinition("Track jobs", "name" to ArgumentType.TEXT, "fee" to ArgumentType.DECIMAL)
    private val targetForm = parseForm("Record copies|log|customer:text,price:decimal|sum(price)|-")
    private val booking = localDefinition(BOOK_EXAMPLE)
    private val budgetForm = parseForm("Expenses|log|category:text,amount:decimal,budget:decimal|" +
        "sum(amount) remaining(budget,amount)|group(category) positive(amount)")

    private fun AppStore.post(app: SavedApp, row: Record) = act(AppCall(app.id, app.revision, "insert", row))

    @Test fun restoreKeepsScalarsBudgetsHistoricalDefinitionsAndOverOneHundredOrderedRows() {
        AppStore(context, null).use { db ->
            val count = db.create(localDefinition("Make a lap counter")).let { db.act(it.id, 1, "increment") }
            val list = db.create(localDefinition("Make a shopping list")).let { db.act(it.id, 1, "append", "Synthetic item") }
            val budget = db.create(budgetForm)
            db.post(budget, mapOf("category" to "Synthetic category", "amount" to "10.00", "budget" to "100.00"))
            val savedBudget = db.act(AppCall(budget.id, 1, "setBudget", mapOf("budget" to "240.00")))
            val invoice = db.create(parseForm(DATED_INVOICE))
            val line = mapOf("customer" to "Synthetic Client", "job" to "Synthetic job",
                "quantity" to "1.00", "price" to "4.25", "date" to day.toString())
            val dated = db.post(invoice, line)
            db.evolve(dated, requireNotNull(proposeEvolution("Add a payment status field", dated.definition)))
            val tracker = db.create(recordForm)
            repeat(108) { index ->
                db.invoke(AppCall(tracker.id, 1, "insert", mapOf("name" to "Entry $index", "fee" to "1.00")))
            }
            db.edit(tracker.id, tracker.revision, tracker.definition.copy(title = "Track paid jobs", layout = "compact"))
            val originals = db.all().associateBy { it.id }
            val bytes = db.exportArchive()
            val inspected = inspectArchive(bytes)
            assertEquals(5, inspected.totalApps)
            assertEquals(110, inspected.entries)
            val restored = db.restoreArchive(bytes)
            val copies = db.all().filter { it.id !in originals }
            assertEquals(5, copies.size)
            assertEquals(originals, db.all().filter { it.id in originals }.associateBy { it.id })
            assertEquals(copies.map { it.definition.title }.toSet(), restored.titles.toSet())
            assertEquals(5, copies.map { it.definition.title }.toSet().size)
            assertTrue(copies.none { copy -> originals.values.any { it.definition.title == copy.definition.title } })
            assertEquals(count.data, copies.single { it.definition.kind == "counter" }.data)
            assertEquals(list.data, copies.single { it.definition.kind == "list" }.data)
            val copiedBudget = copies.single { it.definition.title.startsWith("Expenses") }
            assertEquals(savedBudget.data, copiedBudget.data)
            assertEquals("240.00", copiedBudget.data.budget)
            val copiedInvoice = copies.single { it.definition.form?.pdf != null }
            assertEquals(listOf(2, 1), db.history(copiedInvoice.id))
            assertFalse(db.version(copiedInvoice.id, 1).fields.any { it.name == "payment_status" })
            assertEquals(line + ("payment_status" to "Unknown"), db.recordPage(copiedInvoice).rows.single().value)
            val copiedTracker = copies.single { it.definition.kind == "records" }
            assertEquals(108, copiedTracker.entryCount)
            assertEquals(2, copiedTracker.revision)
            assertEquals("compact", copiedTracker.definition.layout)
            assertEquals("Track jobs - copy 2", db.version(copiedTracker.id, 1).title)
            assertEquals("Track paid jobs - copy 2", copiedTracker.definition.title)
            assertEquals("Entry 107", db.recordPage(copiedTracker, search = "Entry 107").rows.single().value["name"])
        }
    }

    @Test fun profilesVisitedOutcomesCancelledOverlapAndInAppReminderAreRemapped() {
        AppStore(context, null).use { db ->
            val (first, profile) = db.changeBook(db.create(booking), BookChange.Person(null, "Synthetic Client", "Private note"))
            var book = first
            for ((index, status) in listOf(VisitStatus.COMPLETED, VisitStatus.MISSED, VisitStatus.CANCELLED,
                VisitStatus.BOOKED).withIndex()) {
                val start = 540 + minOf(index, 2) * 60
                val (next, id) = db.changeBook(book, BookChange.Slot(null, profile, day, start, 45,
                    "Synthetic service", 4999, remind = status == VisitStatus.BOOKED))
                book = if (status == VisitStatus.BOOKED) next else db.changeBook(next, BookChange.Finish(id, status)).first
            }
            val prior = AppointmentStore(db, book).day(day, 0).visits.rows
            val summary = db.restoreArchive(db.exportArchive())
            assertEquals(1, summary.people)
            assertEquals(4, summary.visits)
            val copy = db.all().single { it.id != book.id }
            val restored = AppointmentStore(db, copy)
            val after = restored.day(day, 0).visits.rows
            assertNotEquals(profile, after.first().person.id)
            assertTrue(after.none { visit -> prior.any { it.id == visit.id } })
            assertEquals(prior, after.zip(prior).map { (actual, expected) ->
                actual.copy(id = expected.id, person = actual.person.copy(id = expected.person.id))
            })
            assertEquals("Private note", after.first().person.note)
            assertEquals(VisitReminder(day, 660), restored.reminder(day.atStartOfDay()))
            assertEquals(book, db.get(book.id))
        }
    }

    @Test fun workflowLinksKeepTheirOriginalRevisionAndReceiptsBlockReplayInTheCopy() {
        AppStore(context, null).use { db ->
            val source = db.post(db.create(recordForm), mapOf("name" to "First", "fee" to "2.00"))
            val withTwo = db.post(source, mapOf("name" to "Second", "fee" to "3.00"))
            val target = db.create(targetForm)
            val mapping = mapOf("customer" to "name", "price" to "fee")
            val active = db.saveWorkflow("Copy job", withTwo.design(), target.design(), mapping)
            val copy = db.confirmWorkflow(db.reviewWorkflow(active, 1))
            val targetRow = db.recordPage(copy).rows.single()
            db.act(AppCall(copy.id, copy.revision, "delete", targetRow.arguments()), targetRow.id, copy.recordVersion)
            val obsolete = db.create(targetForm.copy(title = "Other destination"))
            db.saveWorkflow("Old job", withTwo.design(), obsolete.design(), mapping)
            db.edit(obsolete.id, obsolete.revision, obsolete.definition.copy(layout = "compact"))
            val originalIds = db.all().map { it.id }.toSet()

            val snapshot = db.exportArchive()
            assertEquals(2, inspectArchive(snapshot).workflows)
            db.restoreArchive(snapshot)
            val links = db.allWorkflows().filter { it.source.id !in originalIds }
            val restored = links.single { it.name.startsWith("Copy job") }
            assertEquals("Copy job - copy 2", restored.name)
            assertTrue(restored.target.id !in originalIds)
            assertThrows(IllegalArgumentException::class.java) { db.reviewWorkflow(restored, 1) }
            val written = db.confirmWorkflow(db.reviewWorkflow(restored, 2))
            assertEquals("Second", db.recordPage(written).rows.single().value["customer"])
            assertEquals(0, db.get(target.id).entryCount)
            val stale = links.single { it.name == "Old job" }
            assertEquals(1, stale.target.revision)
            assertEquals(2, db.get(stale.target.id).revision)
            assertFalse(db.workflows().any { it.id == stale.id })
        }
    }

    @Test fun invalidGraphMalformedJsonAndOversizeAreRefusedBeforeWriting() {
        AppStore(context, null).use { db ->
            val source = db.post(db.create(recordForm), mapOf("name" to "First", "fee" to "2.00"))
            val target = db.create(targetForm)
            val link = db.saveWorkflow("Copy job", source.design(), target.design(),
                mapOf("customer" to "name", "price" to "fee"))
            db.confirmWorkflow(db.reviewWorkflow(link, 1))
            val before = db.all()
            val bytes = db.exportArchive()
            val text = bytes.toString(Charsets.UTF_8)
            val invalid = listOf(
                text.replace("\"copiedRows\":[1]", "\"copiedRows\":[999]"),
                text.replace("\"sourceRevision\":1", "\"sourceRevision\":9"),
                text.replace("\"target\":2", "\"target\":1"),
                text.replace("\"version\":1", "\"version\":2"),
                text.replace("\"version\":1", "\"version\":1,\"version\":1"),
                text.replace("\"count\":0", "\"count\":\"0\""),
                text.dropLast(1),
                "$text{}",
            )
            for (bad in invalid) {
                assertNotEquals(text, bad)
                assertThrows(IllegalArgumentException::class.java) { inspectArchive(bad.toByteArray()) }
                assertThrows(IllegalArgumentException::class.java) { db.restoreArchive(bad.toByteArray()) }
                assertEquals(before, db.all())
            }
            assertThrows(IllegalArgumentException::class.java) { inspectArchive(ByteArray(MAX_ARCHIVE_BYTES + 1)) }
            val malformedUtf8 = byteArrayOf(0x7b, 0x22, 0xc3.toByte(), 0x22, 0x7d)
            assertThrows(IllegalArgumentException::class.java) { inspectArchive(malformedUtf8) }
        }
    }

    @Test fun lateReceiptFailureRollsBackAllAppsRowsProfilesAndLinks() {
        AppStore(context, null).use { db ->
            val source = db.post(db.create(recordForm), mapOf("name" to "First", "fee" to "2.00"))
            val target = db.create(targetForm)
            val link = db.saveWorkflow("Copy job", source.design(), target.design(),
                mapOf("customer" to "name", "price" to "fee"))
            db.confirmWorkflow(db.reviewWorkflow(link, 1))
            val (book, person) = db.changeBook(db.create(booking), BookChange.Person(null, "Synthetic Client", "Note"))
            db.changeBook(book, BookChange.Slot(null, person, day, 600, 45, "Service", 2000))
            val snapshot = db.exportArchive()
            val before = db.all()
            val workflows = db.allWorkflows()
            db.writableDatabase.execSQL("""CREATE TRIGGER reject_archive_receipt BEFORE INSERT ON workflow_copies
                BEGIN SELECT RAISE(ABORT, 'synthetic failure'); END""")
            assertThrows(IllegalStateException::class.java) { db.restoreArchive(snapshot) }
            assertEquals(before, db.all())
            assertEquals(workflows, db.allWorkflows())
            assertArrayEquals(snapshot, db.exportArchive())
        }
    }
}
