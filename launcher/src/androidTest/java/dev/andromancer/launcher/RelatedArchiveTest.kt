package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class RelatedArchiveTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fields = listOf(RecordField("label", ArgumentType.TEXT), RecordField("amount", ArgumentType.DECIMAL))
    private fun definition(owners: List<Int>): Definition {
        val spec = LinkedSpec("Clients", listOf(RecordField("name", ArgumentType.TEXT)),
            "Visits", fields, "amount", LinkedDetails("Invoices", fields, "amount"),
            related = owners.mapIndexed { index, owner -> RelatedScreen("Extra ${index + 1}", owner, fields, "amount") })
        return linkedDefinition("Example", spec)
    }

    private fun populate(db: AppStore, owners: List<Int>): Pair<SavedApp, List<Long>> {
        val spec = requireNotNull(definition(owners).linked)
        var app = db.create(definition(owners))
        app = db.putLinked(app, null, null, mapOf("name" to "One"))
        val parent = db.linkedPage(app, null, 0).rows.single().id
        app = db.putLinked(app, parent, null, mapOf("label" to "Visit", "amount" to "2.00"))
        val child = db.linkedPage(app, parent, 0).rows.single().id
        app = db.putLinkedDetail(app, parent, child, null, mapOf("label" to "Invoice", "amount" to "3.00"))
        val detail = db.linkedDetailPage(app, parent, child, 0).rows.single().id
        val ids = mutableListOf(parent, child, detail)
        db.transaction(true) {
            ensureRelated(app.id, spec)
            for ((index, owner) in owners.withIndex()) {
                ids.add(insertRelated(app.id, spec, index + 3, RelatedOwner(owner, ids[owner]),
                    mapOf("label" to "Sample ${index + 1}", "amount" to "4.00")))
            }
        }
        return db.get(app.id) to ids
    }

    @Test fun encryptedRoundTripRemapsAllOwnerLevelsAndReportsCounts() {
        for (owners in listOf(listOf(0, 1, 2), listOf(0, 3, 4))) {
            AppStore(context, null).use { db ->
                val (original, oldIds) = populate(db, owners)
                db.create(localDefinition("Make a lap counter"))
                val key = "synthetic passphrase".toCharArray()
                val (cipher, summary) = db.encryptedSnapshot(key)
                assertEquals(3, summary.related)
                val review = RestoreReview.unlock(cipher, "synthetic passphrase".toCharArray())
                assertEquals(3, review.summary.related)
                review.restore(db)
                val copy = db.all().single { it.definition.kind == "linked" && it.id != original.id }
                val spec = requireNotNull(copy.definition.linked)
                db.transaction(false) {
                    val ids = (0..2).map { linkedRowIds(copy.id, it).single() }.toMutableList()
                    for ((index, owner) in owners.withIndex()) {
                        val (actualOwner, row) = relatedRows(copy.id, spec, index + 3).single()
                        assertEquals(RelatedOwner(owner, ids[owner]), actualOwner)
                        assertNotEquals(oldIds[index + 3], row.id)
                        assertEquals("Sample ${index + 1}", row.values["label"])
                        ids.add(row.id)
                    }
                }
                assertEquals(2, db.all().count { it.definition.kind == "linked" })
            }
        }
    }

    @Test fun ownerPositionsFollowTreeOrderRatherThanGlobalChildId() {
        AppStore(context, null).use { db ->
            var app = db.create(definition(listOf(1)))
            app = db.putLinked(app, null, null, mapOf("name" to "First"))
            app = db.putLinked(app, null, null, mapOf("name" to "Second"))
            val parents = db.linkedPage(app, null, 0).rows
            app = db.putLinked(app, parents[1].id, null, mapOf("label" to "Second visit", "amount" to "2.00"))
            app = db.putLinked(app, parents[0].id, null, mapOf("label" to "First visit", "amount" to "1.00"))
            val firstChild = db.linkedPage(app, parents[0].id, 0).rows.single()
            val spec = requireNotNull(app.definition.linked)
            db.transaction(true) {
                ensureRelated(app.id, spec)
                insertRelated(app.id, spec, 3, RelatedOwner(1, firstChild.id), mapOf("label" to "Owned", "amount" to "4.00"))
            }
            db.restoreArchive(db.exportArchive())
            val copy = db.all().single { it.id != app.id }
            val copiedParents = db.linkedPage(copy, null, 0).rows
            val copiedChild = db.linkedPage(copy, copiedParents.first().id, 0).rows.single()
            db.transaction(false) {
                assertEquals(RelatedOwner(1, copiedChild.id), relatedRows(copy.id, requireNotNull(copy.definition.linked), 3).single().first)
            }
        }
    }

    @Test fun relatedRowsShareArchiveCapacityWithLegacyRows() {
        val limits = ArchiveLimits()
        limits.linked(10000, 10000, 10000)
        limits.related(listOf(10000, 10000))
        assertThrows(IllegalArgumentException::class.java) { limits.related(listOf(1)) }
        assertThrows(IllegalArgumentException::class.java) { ArchiveLimits().related(listOf(MAX_RELATED_ROWS + 1)) }
    }

    @Test fun invalidPositionsAndMalformedRowsAreRejectedWithoutRestore() {
        AppStore(context, null).use { db ->
            populate(db, listOf(0, 3, 4))
            val bytes = db.exportArchive()
            val archive = decodeArchive(bytes)
            val app = archive.apps.single()
            val first = app.related.first().single()
            val wrongType = app.copy(related = listOf(listOf(first.copy(values = first.values + ("amount" to "not-a-number")))) + app.related.drop(1))
            assertThrows(IllegalArgumentException::class.java) { encodeArchive(archive.copy(apps = listOf(wrongType))) }
            val invalid = app.copy(related = listOf(listOf(first.copy(owner = 2))) + app.related.drop(1))
            assertThrows(IllegalArgumentException::class.java) { encodeArchive(archive.copy(apps = listOf(invalid))) }
            val json = bytes.toString(Charsets.UTF_8)
            val before = db.exportArchive()
            for (value in listOf("0", "-1", "2", "1.0", "\"1\"")) {
                val bad = json.replaceFirst("\"owner\":1,", "\"owner\":$value,")
                assertNotEquals("Expected to change the archive owner position", json, bad)
                assertThrows(IllegalArgumentException::class.java) { inspectArchive(bad.toByteArray()) }
                assertThrows(IllegalArgumentException::class.java) { db.restoreArchive(bad.toByteArray()) }
                assertArrayEquals(before, db.exportArchive())
            }
            db.restoreArchive(bytes)
            assertEquals(2, db.all().size)
        }
    }
}
