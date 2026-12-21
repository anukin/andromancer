package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LinkedRuleStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val parentFields = listOf(RecordField("name", ArgumentType.TEXT))
    private val visitFields = listOf(
        RecordField("service", ArgumentType.TEXT),
        RecordField("status", ArgumentType.TEXT),
        RecordField("fee", ArgumentType.DECIMAL),
        RecordField("net", ArgumentType.DECIMAL),
    )
    private val detailFields = listOf(
        RecordField("label", ArgumentType.TEXT),
        RecordField("status", ArgumentType.TEXT),
        RecordField("fee", ArgumentType.DECIMAL),
        RecordField("net", ArgumentType.DECIMAL),
    )
    private val ruleRequest = "For Visits when status is completed take 10% off fee into net every 5 matches"
    private val detailRuleRequest = "For Invoices when status is completed take 10% off fee into net every 5 matches"
    private val client = mapOf("name" to "Same name")
    private val completed = mapOf("service" to "Cut", "status" to "completed", "fee" to "10.00")
    private val cancelled = completed + ("status" to "cancelled")

    private fun design(details: Boolean = false, rule: LinkedRule? = null): Definition = linkedDefinition(
        "Studio",
        LinkedSpec("Clients", parentFields, "Visits", visitFields, details = if (details) {
            LinkedDetails("Invoices", detailFields)
        } else null, rule = rule),
    )

    private fun inputForCreate(record: Record, output: String = "net"): Record = record - output

    private fun AppStore.addVisit(app: SavedApp, owner: Long, record: Record): SavedApp {
        val result = previewLinkedRule(app, owner, null, null, inputForCreate(record))
        return putLinked(app, owner, null, record + ("net" to result.proposed))
    }

    private fun AppStore.addInvoice(app: SavedApp, owner: Long, visit: Long, record: Record): SavedApp {
        val result = previewLinkedRule(app, owner, visit, null, inputForCreate(record))
        return putLinkedDetail(app, owner, visit, null, record + ("net" to result.proposed))
    }

    @Test fun everyFifthCompletedMatchIsScopedToExactOwnerAndCancelledRowsDoNotCount() {
        AppStore(context, null).use { db ->
            var app = db.create(design())
            app = db.putLinked(app, null, null, client)
            app = db.putLinked(app, null, null, client)
            val (firstOwner, secondOwner) = db.linkedPage(app, null, 0).rows
            val rule = linkedEditRequest(requireNotNull(app.definition.linked), ruleRequest)
            app = db.applyLinkedEdit(db.reviewLinkedEdit(app, rule))

            // A cancelled record for this same owner has an earlier persisted ID but is not a match.
            app = db.addVisit(app, firstOwner.id, cancelled)
            repeat(4) { app = db.addVisit(app, firstOwner.id, completed) }
            val firstRows = db.linkedPage(app, firstOwner.id, 0).rows
            assertEquals(listOf("10.00", "10.00", "10.00", "10.00", "10.00"),
                firstRows.map { it.values.getValue("net") })

            val fifthPreview = db.previewLinkedRule(app, firstOwner.id, null, null, inputForCreate(completed))
            assertEquals(5, fifthPreview.matchNumber) // cancelled row is ignored; four prior matches + this one
            assertTrue(fifthPreview.applied)
            assertFalse(fifthPreview.retained)
            assertEquals("9.00", fifthPreview.proposed)
            app = db.putLinked(app, firstOwner.id, null, completed + ("net" to fifthPreview.proposed))

            val otherOwnerPreview = db.previewLinkedRule(app, secondOwner.id, null, null, inputForCreate(completed))
            assertEquals(1, otherOwnerPreview.matchNumber)
            assertFalse(otherOwnerPreview.applied)
            assertEquals("10.00", otherOwnerPreview.proposed)
            assertEquals(6, db.linkedPage(app, firstOwner.id, 0).count)
            assertTrue(db.linkedPage(app, secondOwner.id, 0).rows.isEmpty())
        }
    }

    @Test fun ruleCanBeAddedAfterRowsAndRejectsForgedOutputAndStaleWrites() {
        AppStore(context, null).use { db ->
            var app = db.create(design())
            app = db.putLinked(app, null, null, client)
            val owner = db.linkedPage(app, null, 0).rows.single().id
            repeat(4) { app = db.putLinked(app, owner, null, completed + ("net" to "10.00")) }
            val beforeRule = db.linkedPage(app, owner, 0).rows
            app = db.applyLinkedEdit(db.reviewLinkedEdit(app,
                linkedEditRequest(requireNotNull(app.definition.linked), ruleRequest)))
            assertEquals(beforeRule, db.linkedPage(app, owner, 0).rows)

            val proposed = db.previewLinkedRule(app, owner, null, null, inputForCreate(completed))
            assertEquals(5, proposed.matchNumber)
            assertEquals("9.00", proposed.proposed)
            assertThrows(IllegalArgumentException::class.java) {
                db.putLinked(app, owner, null, completed + ("net" to "8.99"))
            }
            val changed = db.putLinked(app, owner, null, completed + ("net" to proposed.proposed))
            assertThrows(IllegalArgumentException::class.java) {
                db.putLinked(app, owner, null, completed + ("net" to proposed.proposed))
            }
            assertEquals(5, db.linkedPage(changed, owner, 0).count)
        }
    }

    @Test fun retainedOutputSurvivesEarlierSourceOrConditionEditsAndAnUnchangedEdit() {
        AppStore(context, null).use { db ->
            var app = db.create(design(rule = linkedEditRequest(requireNotNull(design().linked), ruleRequest)
                .let { it as LinkedEdit.Rule }.rule))
            app = db.putLinked(app, null, null, client)
            val owner = db.linkedPage(app, null, 0).rows.single().id
            repeat(5) { app = db.addVisit(app, owner, completed) }
            val rows = db.linkedPage(app, owner, 0).rows
            val fifth = rows.last()
            assertEquals("9.00", fifth.values["net"])

            // Editing an earlier row does not silently re-rank/reprice an existing result.
            val editedFirst = rows.first().values + mapOf("status" to "cancelled")
            app = db.putLinked(app, owner, rows.first(), editedFirst + ("net" to "10.00"))
            val currentFifth = db.linkedPage(app, owner, 0).rows.last()
            val retained = db.previewLinkedRule(app, owner, null, currentFifth,
                inputForCreate(currentFifth.values))
            assertTrue(retained.retained)
            assertFalse(retained.applied)
            assertEquals("9.00", retained.proposed)
            assertNull(retained.matchNumber)
            app = db.putLinked(app, owner, currentFifth, currentFifth.values)
            assertEquals("9.00", db.linkedPage(app, owner, 0).rows.last().values["net"])

            // Deleting an earlier match also leaves this saved result untouched.
            val beforeDelete = db.linkedPage(app, owner, 0).rows
            app = db.removeLinked(app, owner, beforeDelete[1])
            val afterDelete = db.linkedPage(app, owner, 0).rows.last()
            val afterDeletePreview = db.previewLinkedRule(app, owner, null, afterDelete,
                inputForCreate(afterDelete.values))
            assertTrue(afterDeletePreview.retained)
            assertEquals("9.00", afterDeletePreview.proposed)
            assertNull(afterDeletePreview.matchNumber)
            val capitalized = db.previewLinkedRule(app, owner, null, afterDelete,
                inputForCreate(afterDelete.values + ("status" to "Completed")))
            assertTrue(capitalized.retained)
            assertEquals("9.00", capitalized.proposed)

            // A changed qualification is a fresh proposal and uses the current earlier rows.
            val fresh = db.previewLinkedRule(app, owner, null, afterDelete,
                inputForCreate(afterDelete.values + ("status" to "cancelled")))
            assertFalse(fresh.retained)
            assertFalse(fresh.applied)
            assertEquals("10.00", fresh.proposed)
            assertNull(fresh.matchNumber)
        }
    }

    @Test fun changingRuleAndRenamingItsOutputPreservesRecordsAndArchiveRoundTripsRule() {
        AppStore(context, null).use { db ->
            val rule = (linkedEditRequest(requireNotNull(design().linked), ruleRequest) as LinkedEdit.Rule).rule
            var app = db.create(design(rule = rule))
            app = db.putLinked(app, null, null, client)
            val owner = db.linkedPage(app, null, 0).rows.single().id
            repeat(5) { app = db.addVisit(app, owner, completed) }
            val oldRows = db.linkedPage(app, owner, 0).rows

            val changedRule = linkedEditRequest(requireNotNull(app.definition.linked),
                "For Visits when status is completed take 20% off fee into net every 2 matches")
            app = db.applyLinkedEdit(db.reviewLinkedEdit(app, changedRule))
            assertEquals(oldRows, db.linkedPage(app, owner, 0).rows)
            val renamed = db.applyLinkedEdit(db.reviewLinkedEdit(app,
                LinkedEdit.Rename(LinkedLevel.CHILDREN, "net", "amount")))
            val renamedRule = requireNotNull(renamed.definition.linked?.rule)
            assertEquals("amount", renamedRule.output)
            assertEquals("amount", renamed.definition.linked?.childFields?.last()?.name)
            assertEquals(oldRows.map { it.values - "net" + ("amount" to it.values.getValue("net")) },
                db.linkedPage(renamed, owner, 0).rows.map { it.values })

            val passphrase = java.util.UUID.randomUUID().toString().toCharArray()
            try {
                val (archive, _) = db.encryptedSnapshot(passphrase)
                val restored = RestoreReview.unlock(archive, passphrase).restore(db)
                val copy = db.all().single { it.id != renamed.id }
                assertEquals(renamed.definition.linked, copy.definition.linked)
                assertEquals(renamed.linkedCounts, copy.linkedCounts)
                assertEquals(1, restored.linkedParents)
                assertEquals(5, restored.linkedChildren)
                assertEquals(0, restored.linkedDetails)
                assertEquals(db.linkedPage(renamed, owner, 0).rows.map { it.values },
                    db.linkedPage(copy, null, 0).rows.let { copiedParents ->
                        db.linkedPage(copy, copiedParents.single().id, 0).rows.map { it.values }
                    })
            } finally {
                passphrase.fill('\u0000')
            }
        }
    }

    @Test fun removedRuleInHistoryRequiresTheNewArchiveFormatAndRestoresTheOriginalAgreement() {
        AppStore(context, null).use { db ->
            val start = requireNotNull(linkedChainRequest(SALON_PRICING_EXAMPLE))
            var app = db.create(start)
            fun edit(command: String) {
                app = db.applyLinkedEdit(db.reviewLinkedEdit(app, linkedEditRequest(requireNotNull(app.definition.linked), command)))
            }
            edit(ruleRequest)
            app = db.putLinked(app, null, null, client)
            val owner = db.linkedPage(app, null, 0).rows.single().id
            repeat(5) { app = db.addVisit(app, owner, completed) }
            edit("Remove rule for Visits")
            assertEquals(start.linked, app.definition.linked)
            val key = java.util.UUID.randomUUID().toString().toCharArray()
            try {
                val (bytes, _) = db.encryptedSnapshot(key)
                val plain = BackupCipher.open(bytes, key)
                try {
                    val encoded = plain.toString(Charsets.UTF_8)
                    assertTrue(encoded.startsWith("{\"format\":\"andromancer-app-backup\",\"version\":5,"))
                    val downgraded = encoded.replaceFirst("\"version\":5", "\"version\":4").toByteArray()
                    assertThrows(IllegalArgumentException::class.java) { decodeArchive(downgraded) }
                } finally { plain.fill(0) }
                RestoreReview.unlock(bytes, key).restore(db)
                val copy = db.all().single { it.id != app.id }
                assertEquals(listOf(3, 2, 1), db.history(copy.id))
                assertEquals(5, db.version(copy.id, 2).linked?.rule?.every)
                assertNull(copy.definition.linked?.rule)
                val restoredOwner = db.linkedPage(copy, null, 0).rows.single().id
                val page = db.linkedPage(copy, restoredOwner, 0)
                assertEquals("49.00", page.total)
                assertEquals("9.00", page.rows.last().values["net"])
                assertEquals(app, db.get(app.id))
            } finally { key.fill('\u0000') }
        }
    }

    @Test fun detailRulesUseTheSelectedVisitAndKeepOtherVisitsAndAppsIndependent() {
        AppStore(context, null).use { db ->
            var app = db.create(design(details = true))
            app = db.putLinked(app, null, null, client)
            val owner = db.linkedPage(app, null, 0).rows.single().id
            app = db.putLinked(app, owner, null, completed + ("net" to "10.00"))
            app = db.putLinked(app, owner, null, completed + ("net" to "10.00"))
            val visits = db.linkedPage(app, owner, 0).rows
            val other = db.create(design(details = true).let {
                it.editedLinkedDesign(linkedEditRequest(requireNotNull(it.linked), detailRuleRequest))
            })
            val otherOwnerApp = db.putLinked(other, null, null, client)
            val otherOwner = db.linkedPage(otherOwnerApp, null, 0).rows.single().id
            val otherVisitApp = db.putLinked(otherOwnerApp, otherOwner, null, completed + ("net" to "10.00"))
            val otherVisit = db.linkedPage(otherVisitApp, otherOwner, 0).rows.single().id
            val rule = linkedEditRequest(requireNotNull(app.definition.linked), detailRuleRequest)
            app = db.applyLinkedEdit(db.reviewLinkedEdit(app, rule))

            val invoice = mapOf("label" to "Invoice", "status" to "completed", "fee" to "10.00")
            repeat(4) { app = db.addInvoice(app, owner, visits.first().id, invoice) }
            val fifth = db.previewLinkedRule(app, owner, visits.first().id, null, inputForCreate(invoice))
            assertTrue(fifth.applied)
            assertEquals(5, fifth.matchNumber)
            assertEquals("9.00", fifth.proposed)
            app = db.putLinkedDetail(app, owner, visits.first().id, null, invoice + ("net" to fifth.proposed))

            val anotherVisit = db.previewLinkedRule(app, owner, visits.last().id, null, inputForCreate(invoice))
            assertEquals(1, anotherVisit.matchNumber)
            assertFalse(anotherVisit.applied)
            assertEquals("10.00", anotherVisit.proposed)
            val unrelated = db.previewLinkedRule(otherVisitApp, otherOwner, otherVisit, null, inputForCreate(invoice))
            assertThrows(IllegalArgumentException::class.java) {
                db.previewLinkedRule(app, owner, otherVisit, null, inputForCreate(invoice))
            }
            assertEquals(1, unrelated.matchNumber)
            assertFalse(unrelated.applied)
            assertEquals(LinkedCounts(1, 2, 5), db.get(app.id).linkedCounts)
            assertTrue(db.linkedDetailPage(app, owner, visits.last().id, 0).rows.isEmpty())
            assertEquals(otherVisitApp, db.get(otherVisitApp.id))
        }
    }
}
