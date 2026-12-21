package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class LinkedArchiveTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val spec = LinkedSpec(
        "Customers", listOf(RecordField("name", ArgumentType.TEXT)),
        "Orders", listOf(RecordField("item", ArgumentType.TEXT), RecordField("quantity", ArgumentType.DECIMAL),
            RecordField("price", ArgumentType.DECIMAL)),
        "quantity * price",
    )
    private val definition = linkedDefinition("Customer orders", spec)
    private val parent = mapOf("name" to "Synthetic Client")
    private val child = mapOf("item" to "Synthetic Item", "quantity" to "0.10", "price" to "0.30")

    @Test fun encryptedV2RestoresEmptyAndPopulatedGroupsAsFreshCopiesWithHistory() {
        AppStore(context, null).use { db ->
            val first = db.putLinked(db.create(definition), null, null, parent)
            val withTwo = db.putLinked(first, null, null, parent)
            val olderParents = db.linkedPage(withTwo, null, 0).rows
            val withChild = db.putLinked(withTwo, olderParents.first().id, null, child)
            val originalChild = db.linkedPage(withChild, olderParents.first().id, 0).rows.single()
            val current = db.edit(withChild.id, withChild.revision,
                withChild.definition.copy(title = "Current orders", layout = "compact"))
            val counter = db.create(localDefinition("Make a lap counter"))
            db.act(counter.id, counter.revision, "increment")
            val original = db.all().associateBy { it.id }

            val passphrase = "synthetic archive key".toCharArray()
            try {
                val (encrypted, summary) = db.encryptedSnapshot(passphrase)
                assertEquals(2, summary.totalApps)
                assertEquals(0, summary.entries)
                assertEquals(2, summary.linkedParents)
                assertEquals(1, summary.linkedChildren)
                val plaintext = BackupCipher.open(encrypted, passphrase)
                try {
                    assertTrue(plaintext.toString(Charsets.UTF_8).contains("\"version\":2"))
                } finally {
                    plaintext.fill(0)
                }

                val review = RestoreReview.unlock(encrypted, passphrase)
                assertEquals(summary, review.summary)
                val restored = review.restore(db)
                assertEquals(2, restored.linkedParents)
                assertEquals(1, restored.linkedChildren)
                assertThrows(IllegalArgumentException::class.java) { review.restore(db) }
                val copied = db.all().single { it.id !in original && it.definition.kind == "linked" }
                assertEquals(listOf(2, 1), db.history(copied.id))
                assertEquals("Customer orders - copy 2", db.version(copied.id, 1).title)
                assertEquals("Current orders - copy 2", copied.definition.title)
                assertEquals(spec, copied.definition.linked)
                assertEquals(LinkedCounts(2, 1), copied.linkedCounts)
                val newParents = db.linkedPage(copied, null, 0).rows
                assertEquals(listOf(parent, parent), newParents.map { it.values })
                assertTrue(newParents.none { row -> olderParents.any { it.id == row.id } })
                val copiedChild = db.linkedPage(copied, newParents.first().id, 0).rows.single()
                assertNotEquals(originalChild.id, copiedChild.id)
                assertEquals(child, copiedChild.values)
                assertEquals("0.03", db.linkedPage(copied, newParents.first().id, 0).total)
                assertEquals("0.00", db.linkedPage(copied, newParents.last().id, 0).total)
                assertEquals(current, db.get(current.id))
                assertEquals(original, db.all().filter { it.id in original }.associateBy { it.id })
            } finally {
                passphrase.fill(0.toChar())
            }
        }
    }

    @Test fun anEntirelyEmptyLinkedAppStillUsesV2AndRestoresItsDefinition() {
        AppStore(context, null).use { db ->
            val app = db.create(definition)
            val archive = db.exportArchive()
            assertTrue(archive.toString(Charsets.UTF_8).contains("\"version\":2"))
            assertEquals(0, inspectArchive(archive).linkedParents)
            db.restoreArchive(archive)
            val copied = db.all().single { it.id != app.id }
            assertEquals("linked", copied.definition.kind)
            assertEquals(spec, copied.definition.linked)
            assertEquals(LinkedCounts(0, 0), copied.linkedCounts)
            assertTrue(db.linkedPage(copied, null, 0).rows.isEmpty())
        }
    }

    @Test fun strictV1ContentRestoresAndOrdinaryExportsRemainReadableAsV1() {
        val counter = localDefinition("Make a lap counter")
        val bytes = fixture(1, listOf(counter), count = 3)
        val summary = inspectArchive(bytes)
        assertEquals(1, summary.totalApps)
        assertEquals(0, summary.linkedParents)
        assertEquals(0, summary.linkedChildren)
        AppStore(context, null).use { db ->
            db.restoreArchive(bytes)
            val restored = db.all().single()
            assertEquals(counter, restored.definition)
            assertEquals(3, restored.data.count)
            assertArrayEquals(bytes, db.exportArchive())
        }
        val wrong = listOf(
            fixture(1, listOf(counter), groups = "[]"),
            fixture(1, listOf(definition)),
            fixture(2, listOf(counter)),
            fixture(3, listOf(counter), groups = "[]"),
            fixture(2, listOf(counter), groups = """[{"parent":{"name":"Synthetic Client"},"children":[]}]"""),
        )
        for (bad in wrong) assertThrows(IllegalArgumentException::class.java) { inspectArchive(bad) }
    }

    @Test fun changingLinkedSchemaInHistoryRejectsEvenAnEmptyLibraryCopy() {
        val different = linkedDefinition("Later orders", spec.copy(formula = "quantity + price"))
        val counter = localDefinition("Make a lap counter")
        val invalid = listOf(
            fixture(2, listOf(definition, different), groups = "[]"),
            fixture(2, listOf(definition, different), groups = """[{"parent":{"name":"Synthetic Client"},"children":[
                {"item":"Synthetic Item","quantity":"0.10","price":"0.30"}]}]"""),
            fixture(2, listOf(definition, counter), groups = "[]"),
            fixture(2, listOf(counter, definition), groups = "[]"),
            fixture(2, listOf(definition), groups = """[{"parent":{"name":"Synthetic Client","note":"extra"},"children":[]}]"""),
            fixture(2, listOf(definition), groups = """[{"parent":{"name":"Synthetic Client"},"children":[
                {"item":"Synthetic Item","quantity":"0.1","price":"0.30"}]}]"""),
        )
        AppStore(context, null).use { db ->
            val before = db.create(counter)
            for (bad in invalid) {
                assertThrows(IllegalArgumentException::class.java) { inspectArchive(bad) }
                assertThrows(IllegalArgumentException::class.java) { db.restoreArchive(bad) }
            }
            assertEquals(listOf(before), db.all())
        }
    }

    @Test fun linkedRowsShareTheOrdinaryArchiveBudgetAndHaveIndependentPerAppLimits() {
        val limits = ArchiveLimits()
        repeat(4) { limits.rows(MAX_STORED_ROWS) }
        limits.linked(MAX_LINKED_PARENTS - 1, 1)
        assertThrows(IllegalArgumentException::class.java) { limits.linked(1, 0) }
        val fresh = ArchiveLimits()
        assertThrows(IllegalArgumentException::class.java) { fresh.linked(MAX_LINKED_PARENTS + 1, 0) }
        assertThrows(IllegalArgumentException::class.java) { fresh.linked(1, MAX_LINKED_CHILDREN.toLong() + 1) }
    }

    private fun fixture(
        version: Int,
        revisions: List<Definition>,
        count: Int = 0,
        groups: String? = null,
    ): ByteArray {
        val encoded = revisions.joinToString(",") { Gson().toJson(encodeDefinition(it)) }
        val linkedField = groups?.let { ",\"linkedGroups\":$it" }.orEmpty()
        return ("""{"format":"andromancer-app-backup","version":$version,"apps":[{"key":1,"revisions":[$encoded],""" +
            """"count":$count,"items":[],"budget":null,"rows":[],"people":[],"visits":[]$linkedField}],"workflows":[]}""")
            .toByteArray()
    }
}
