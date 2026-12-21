package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LinkedRollupStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val credit = RecordField("credit", ArgumentType.DECIMAL)
    private val amount = RecordField("amount", ArgumentType.DECIMAL)
    private val cost = RecordField("cost", ArgumentType.DECIMAL)
    private val owner = mapOf("name" to "Same name", "credit" to "5.00")
    private val childA = mapOf("title" to "A", "amount" to "7.00")
    private val childB = mapOf("title" to "B", "amount" to "2.00")
    private val detail = mapOf("label" to "Line", "cost" to "1.25")

    private fun spec(rollup: LinkedRollup? = null) = LinkedSpec(
        "Clients", listOf(RecordField("name", ArgumentType.TEXT), credit),
        "Visits", listOf(RecordField("title", ArgumentType.TEXT), amount),
        details = LinkedDetails("Invoices", listOf(RecordField("label", ArgumentType.TEXT), cost)),
        rollup = rollup,
    )

    private fun seed(db: AppStore, design: Definition): SavedApp {
        val app = db.create(design)
        db.transaction(true) {
            insertLinkedArchive(app.id, requireNotNull(design.linked), listOf(
                LinkedGroup(owner, listOf(childA, childB), listOf(listOf(detail, detail), listOf(detail))),
                LinkedGroup(owner + ("credit" to "1.00"), emptyList()),
            ))
        }
        return db.get(app.id)
    }

    @Test fun parentFieldMinusAllChildValuesPreservesANegativeBalance() {
        AppStore(context, null).use { db ->
            val rollup = LinkedRollup("Remaining credit", LinkedTerm(LinkedLevel.PARENTS, "credit"),
                LinkedTerm(LinkedLevel.CHILDREN, "amount"))
            val app = seed(db, linkedDefinition("Studio", spec(rollup)))
            val parents = db.linkedPage(app, null, 0)
            assertEquals(2, parents.balances.size)
            assertEquals(LinkedBalance("5.00", "9.00", "-4.00"), parents.balances[parents.rows.first().id])
            val children = db.linkedPage(app, parents.rows.first().id, 0)
            assertEquals(2, children.count)
            assertTrue(children.balances.isEmpty())
            assertEquals(LinkedBalance("1.00", "0.00", "1.00"), parents.balances[parents.rows.last().id])
        }
    }

    @Test fun childAndGrandchildSumsAreIndependentForParentAndPerChildPages() {
        AppStore(context, null).use { db ->
            val rollup = LinkedRollup("Visit plus invoice total", LinkedTerm(LinkedLevel.CHILDREN, "amount"),
                LinkedTerm(LinkedLevel.DETAILS, "cost"), subtract = false)
            val app = seed(db, linkedDefinition("Studio", spec(rollup)))
            val root = db.linkedPage(app, null, 0)
            assertEquals(LinkedBalance("9.00", "3.75", "12.75"), root.balances[root.rows.first().id])
            assertEquals(LinkedBalance("0.00", "0.00", "0.00"), root.balances[root.rows.last().id])

            val firstOwner = root.rows.first().id
            val visits = db.linkedPage(app, firstOwner, 0)
            assertEquals(2, visits.balances.size)
            assertEquals(LinkedBalance("7.00", "2.50", "9.50"), visits.balances[visits.rows[0].id])
            assertEquals(LinkedBalance("2.00", "1.25", "3.25"), visits.balances[visits.rows[1].id])
            assertTrue(db.linkedPage(app, root.rows.last().id, 0).balances.isEmpty())
        }
    }

    @Test fun renameAndArchiveRestoreKeepTheRollupAndItsExactBalances() {
        AppStore(context, null).use { db ->
            val rollup = LinkedRollup("Available", LinkedTerm(LinkedLevel.PARENTS, "credit"),
                LinkedTerm(LinkedLevel.CHILDREN, "amount"))
            var app = seed(db, linkedDefinition("Studio", spec(rollup)))
            val before = db.linkedPage(app, null, 0).balances
            app = db.applyLinkedEdit(db.reviewLinkedEdit(app,
                LinkedEdit.Rename(LinkedLevel.PARENTS, "credit", "balance")))
            val renamed = requireNotNull(app.definition.linked?.rollup)
            assertEquals("balance", renamed.left.field)
            assertEquals(before, db.linkedPage(app, null, 0).balances)

            val summary = db.restoreArchive(db.exportArchive())
            val copy = db.all().single { it.id != app.id }
            assertEquals(2, summary.linkedParents)
            assertEquals(app.definition.linked, copy.definition.linked)
            val restored = db.linkedPage(copy, null, 0)
            assertTrue(restored.balances.keys.intersect(before.keys).isEmpty())
            assertEquals(before.values.toList(), restored.rows.map { restored.balances.getValue(it.id) })
        }
    }

    @Test fun pagesWithoutRowsAndAppsWithoutRollupsReturnNoBalances() {
        AppStore(context, null).use { db ->
            val noRule = linkedDefinition("Plain", spec())
            val plain = db.create(noRule)
            assertTrue(db.linkedPage(plain, null, 0).balances.isEmpty())

            val rollup = LinkedRollup("Available", LinkedTerm(LinkedLevel.PARENTS, "credit"),
                LinkedTerm(LinkedLevel.CHILDREN, "amount"))
            val empty = db.create(linkedDefinition("Empty", spec(rollup)))
            assertTrue(db.linkedPage(empty, null, 0).balances.isEmpty())
        }
    }
}
