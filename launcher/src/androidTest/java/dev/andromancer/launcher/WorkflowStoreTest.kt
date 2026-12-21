package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class WorkflowStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val sourceForm = parseForm("Jobs|log|client:text,fee:decimal,note:text,date:date|sum(fee)|-")
    private val targetTracker = recordDefinition(
        "Entries", "name" to ArgumentType.TEXT, "amount" to ArgumentType.DECIMAL, "day" to ArgumentType.DATE,
    )
    private val fields = mapOf("name" to "client", "amount" to "fee")
    private val constants = mapOf("day" to "2028-02-29")
    private val sourceValues = mapOf(
        "client" to "Synthetic Client", "fee" to "24.50", "date" to "2028-02-28", "note" to "Private synthetic note",
    )
    private val line = mapOf("name" to "Synthetic Client", "amount" to "24.50", "day" to "2028-02-29")

    private fun AppStore.post(app: SavedApp, values: Record = sourceValues): SavedApp =
        act(AppCall(app.id, app.revision, "insert", values))

    private fun AppStore.connect(name: String, source: SavedApp, target: SavedApp): Workflow =
        saveWorkflow(name, source.design(), target.design(), fields, constants)

    @Test fun restartKeepsTheReceiptAndDeletingEitherAppRequiresACurrentReview() {
        val file = "workflow-${System.nanoTime()}.db"
        val link = AppStore(context, file).use { db ->
            val source = db.post(db.create(sourceForm))
            val target = db.create(targetTracker)
            val saved = db.connect("Copy job", source, target)
            db.confirmWorkflow(db.reviewWorkflow(saved, 1))
            saved
        }
        AppStore(context, file).use { db ->
            assertEquals(link, db.allWorkflows().single())
            assertThrows(IllegalArgumentException::class.java) { db.reviewWorkflow(link, 1) }
            val remove = AppDeletion(db, PreferenceMemory(context), InvoiceReminders(context), null,
                { error("No timers") }, { error("No shortcut") })
            val from = db.get(link.source.id)
            val to = db.get(link.target.id)
            val stale = remove.review(from)
            val other = db.connect("New mapping", from, to)
            assertThrows(IllegalArgumentException::class.java) { remove.confirm(stale) }
            assertEquals(from, db.get(from.id))
            val approved = remove.review(to)
            assertEquals(listOf(link, other), approved.links.workflows)
            assertTrue(approved.related().any { "Copy job" in it && "copy history" in it })
            remove.confirm(approved)
            assertTrue(db.allWorkflows().isEmpty())
            assertEquals(from, db.get(from.id))
        }
    }

    @Test fun reviewProjectsOnlyMappedFieldsAndCopiesExactlyOneRowToTheSelectedTarget() {
        AppStore(context, null).use { db ->
            val source = db.post(db.create(sourceForm))
            val withTwo = db.post(source, sourceValues + ("client" to "Other"))
            val target = db.create(targetTracker)
            val other = db.create(targetTracker)
            val link = db.connect("Copy entries", withTwo, target)
            assertEquals(listOf(link), db.workflows())
            assertEquals(listOf("client", "note"), withTwo.design().workflowFieldsFor(target.design())["name"])
            val draft = db.reviewWorkflow(link, 1)
            val competing = db.reviewWorkflow(link, 1)
            assertEquals(sourceValues.filterKeys { it in setOf("client", "fee") }, draft.values)
            assertTrue("Synthetic Client" in draft.values.values)
            assertFalse(sourceValues.getValue("note") in draft.values.values)
            assertEquals(line, draft.line)
            assertEquals(target, db.get(target.id))

            val result = db.confirmWorkflow(draft)
            assertEquals(result, db.get(target.id))
            assertEquals(listOf(line), db.recordPage(result).rows.map { it.value })
            assertEquals(withTwo, db.get(source.id))
            assertEquals(other, db.get(other.id))
            assertThrows(IllegalArgumentException::class.java) { db.confirmWorkflow(draft) }
            assertThrows(IllegalArgumentException::class.java) { db.confirmWorkflow(competing) }
            assertThrows(IllegalArgumentException::class.java) { db.reviewWorkflow(db.workflows().single(), 1) }
            assertEquals("Other", db.reviewWorkflow(link, 2).line["name"])
        }
    }

    @Test fun invalidMappingsDesignsAndRepeatedNamesAreRejected() {
        AppStore(context, null).use { db ->
            val source = db.create(sourceForm)
            val target = db.create(targetTracker)
            val counter = db.create(localDefinition("Make a counter"))
            val budget = db.create(parseForm("Budget rows|log|name:text,amount:decimal,day:date,budget:decimal|" +
                "remaining(budget,amount)|-"))
            val fake = target.design().copy(definition = target.definition.copy(title = "Different"))
            assertThrows(IllegalArgumentException::class.java) { db.connect("Same app", source, source) }
            assertThrows(IllegalArgumentException::class.java) { db.connect("Counter", source, counter) }
            assertThrows(IllegalArgumentException::class.java) {
                db.saveWorkflow("Budget", source.design(), budget.design(), fields, constants + ("budget" to "100"))
            }
            assertThrows(IllegalArgumentException::class.java) {
                db.saveWorkflow("Forged", source.design(), fake, fields, constants)
            }
            val invalidMappings = listOf(
                fields - "name",
                fields + ("name" to "fee"),
                fields + ("missing" to "client"),
                fields + ("day" to "date"),
                fields + ("name" to "missing"),
            )
            for (mapping in invalidMappings) {
                assertThrows(IllegalArgumentException::class.java) {
                    db.saveWorkflow("Bad mapping", source.design(), target.design(), mapping, constants)
                }
            }
            assertThrows(IllegalArgumentException::class.java) {
                db.saveWorkflow("Bad date", source.design(), target.design(), fields, mapOf("day" to "2028-02-30"))
            }
            val saved = db.connect("Daily copy", source, target)
            assertThrows(IllegalArgumentException::class.java) { db.connect("daily COPY", source, target) }
            assertEquals(listOf(saved), db.workflows())
        }
    }

    @Test fun revokedDraftsAndVersionsOrSourcePositionsThatChangedCannotWrite() {
        AppStore(context, null).use { db ->
            val source = db.post(db.create(sourceForm))
            val target = db.create(targetTracker)
            val link = db.connect("Copy entries", source, target)
            val revoked = db.reviewWorkflow(link, 1).apply { revoke() }
            assertThrows(IllegalArgumentException::class.java) { db.confirmWorkflow(revoked) }
            val outdatedSource = db.reviewWorkflow(link, 1)
            val old = db.recordPage(source).rows.single()
            val changed = db.act(AppCall(source.id, source.revision, "update",
                old.arguments() + (old.value + ("client" to "Changed"))), old.id, source.recordVersion)
            assertThrows(IllegalArgumentException::class.java) { db.confirmWorkflow(outdatedSource) }

            val outdatedTarget = db.reviewWorkflow(link, 1)
            val updatedTarget = db.post(target, line)
            assertThrows(IllegalArgumentException::class.java) { db.confirmWorkflow(outdatedTarget) }
            val staleDesign = db.reviewWorkflow(link, 1)
            db.edit(changed.id, changed.revision, changed.definition.copy(layout = "compact"))
            assertThrows(IllegalArgumentException::class.java) { db.confirmWorkflow(staleDesign) }
            assertEquals(updatedTarget, db.get(target.id))
            assertTrue(db.workflows().isEmpty())
        }
    }

    @Test fun destinationValidationAndReceiptFailureLeaveBothAppsUnchanged() {
        AppStore(context, null).use { db ->
            val source = db.post(db.create(sourceForm))
            val constrained = db.create(parseForm("Unique rows|log|name:text,amount:decimal,day:date|sum(amount)|unique(name)"))
            val occupied = db.post(constrained, line)
            val conflict = db.connect("Unique copy", source, occupied)
            assertThrows(IllegalArgumentException::class.java) { db.reviewWorkflow(conflict, 1) }
            val target = db.create(targetTracker)
            val link = db.connect("Atomic copy", source, target)
            val draft = db.reviewWorkflow(link, 1)
            db.writableDatabase.execSQL("""CREATE TRIGGER reject_workflow_receipt BEFORE INSERT ON workflow_copies
                BEGIN SELECT RAISE(ABORT, 'synthetic receipt failure'); END""")
            assertThrows(IllegalStateException::class.java) { db.confirmWorkflow(draft) }
            assertThrows(IllegalArgumentException::class.java) { db.confirmWorkflow(draft) }
            assertEquals(line, db.reviewWorkflow(link, 1).line)
            assertEquals(source, db.get(source.id))
            assertEquals(target, db.get(target.id))
            assertEquals(occupied, db.get(constrained.id))
        }
    }

    @Test fun staleLinksStayStoredUntilExplicitlyForgottenOrAnAppIsDeleted() {
        AppStore(context, null).use { db ->
            val source = db.post(db.create(sourceForm))
            val target = db.create(targetTracker)
            val stale = db.connect("Daily copy", source, target)
            val changed = db.edit(source.id, source.revision, source.definition.copy(layout = "compact"))
            assertTrue(db.workflows().isEmpty())
            val replacement = db.connect("Daily copy", changed, target)
            assertNotEquals(stale.id, replacement.id)
            assertEquals(listOf(stale, replacement), db.allWorkflows())
            assertEquals(listOf(replacement), db.workflows())
            db.forgetWorkflow(stale)
            assertEquals(listOf(replacement), db.allWorkflows())
            assertThrows(IllegalArgumentException::class.java) { db.forgetWorkflow(stale) }
            db.confirmWorkflow(db.reviewWorkflow(replacement, 1))
            db.deleteApp(changed)
            assertTrue(db.workflows().isEmpty())
            assertEquals(1, db.get(target.id).entryCount)
            assertTrue(db.readableDatabase.rawQuery("SELECT 1 FROM workflow_copies", null).use { !it.moveToFirst() })
        }
    }

    @Test fun deletingACopiedDestinationRowDoesNotAuthorizeAnotherCopy() {
        AppStore(context, null).use { db ->
            val source = db.post(db.create(sourceForm))
            val target = db.create(parseForm("Target form|log|name:text,amount:decimal,day:date|sum(amount)|-"))
            val link = db.connect("Copy entries", source, target)
            val result = db.confirmWorkflow(db.reviewWorkflow(link, 1))
            val row = db.recordPage(result).rows.single()
            val emptied = db.act(AppCall(target.id, target.revision, "delete", row.arguments()), row.id, result.recordVersion)
            assertEquals(0, emptied.entryCount)
            assertThrows(IllegalArgumentException::class.java) { db.reviewWorkflow(link, 1) }
        }
    }
}
