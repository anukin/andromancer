package dev.andromancer.launcher

import com.google.gson.Gson
import org.junit.Assert.*
import org.junit.Test

class LinkedEditTest {
    private val name = RecordField("name", ArgumentType.TEXT)
    private val cost = RecordField("cost", ArgumentType.DECIMAL)
    private val tax = RecordField("cost_tax", ArgumentType.DECIMAL)
    private val spec = LinkedSpec("Clients", listOf(name, cost), "Jobs", listOf(name, cost, tax),
        "cost_tax + (cost * cost)")
    private val design = linkedDefinition("Projects", spec)
    private val childRename = LinkedEdit.Rename(LinkedLevel.CHILDREN, "cost", "fee")

    @Test fun renameReplacesOnlyExactChildTokensAndPreservesLayoutTypesAndOtherScreen() {
        val compact = design.copy(layout = "compact")
        val renamed = compact.editedLinkedDesign(childRename)
        assertEquals(compact.copy(linked = spec.copy(childFields = listOf(name, cost.copy(name = "fee"), tax),
            formula = "cost_tax + (fee * fee)")), renamed)
        assertEquals(compact.copy(linked = spec.copy(parentFields = listOf(name, cost.copy(name = "fee")))),
            compact.editedLinkedDesign(childRename.copy(level = LinkedLevel.PARENTS)))
        assertEquals(design, parseDefinition(encodeDefinition(design)))
        assertThrows(IllegalArgumentException::class.java) { validateDefinition(renamed, compact) }
        assertThrows(IllegalArgumentException::class.java) { validateDefinition(compact, renamed) }
    }

    @Test fun rejectUnsupportedChangesAndInvalidOrOversizedExpressions() {
        for (edit in listOf(
            childRename.copy(from = "missing"), childRename.copy(to = "cost"), childRename.copy(to = "cost_tax"),
            childRename.copy(to = "other field"), LinkedEdit.Add(LinkedLevel.PARENTS, cost, "1"),
            LinkedEdit.Add(LinkedLevel.CHILDREN, RecordField("where", ArgumentType.POSITION), "1"),
            LinkedEdit.Formula(spec.formula), LinkedEdit.Formula("cost / 0"), LinkedEdit.Formula("name"),
            LinkedEdit.Formula("missing + cost"), LinkedEdit.Formula(""),
        )) assertThrows(IllegalArgumentException::class.java) { design.editedLinkedDesign(edit) }
        val repeated = design.copy(linked = spec.copy(formula = List(8) { "cost" }.joinToString("+")))
        validateDefinition(repeated)
        assertThrows(IllegalArgumentException::class.java) {
            repeated.editedLinkedDesign(childRename.copy(to = "c".repeat(24)))
        }
    }

    @Test fun onlyChangedLinkedHistoriesUseVersionThreeAndOlderVersionsCannotOptIn() {
        val renamed = design.editedLinkedDesign(childRename)
        val extended = renamed.editedLinkedDesign(LinkedEdit.Add(LinkedLevel.PARENTS, tax, "0"))
        val revised = extended.editedLinkedDesign(LinkedEdit.Formula("fee / 2"))
        val cleared = revised.editedLinkedDesign(LinkedEdit.Formula(null))
        val archive = archive(design, renamed, extended, revised, cleared, cleared.copy(layout = "compact"))
        val encoded = encodeArchive(archive).decodeToString()
        assertTrue(encoded.startsWith("""{"format":"andromancer-app-backup","version":3,"""))
        assertEquals(archive, decodeArchive(encoded.toByteArray()))
        for (version in listOf(1, 2, 4)) assertThrows(IllegalArgumentException::class.java) {
            decodeArchive(encoded.replaceFirst("\"version\":3", "\"version\":$version").toByteArray())
        }
        val ordinary = encodeArchive(archive(localDefinition("Make a counter"))).decodeToString()
        assertTrue(ordinary.contains("\"version\":1"))
        val layout = encodeArchive(archive(design, design.copy(layout = "compact"))).decodeToString()
        assertTrue(layout.contains("\"version\":2"))
        assertThrows(IllegalArgumentException::class.java) {
            decodeArchive(layout.replaceFirst("\"version\":2", "\"version\":3").toByteArray())
        }
    }

    @Test fun versionThreeRejectsDropsTypeChangesReorderingAndCompoundEditsEvenWithoutRows() {
        val valid = design.editedLinkedDesign(childRename)
        val json = encodeArchive(archive(design, valid)).decodeToString()
        val parentChange = listOf(name.copy(name = "customer"), cost)
        for (bad in listOf(
            spec.copy(parentFields = listOf(name)),
            spec.copy(parentFields = listOf(name, cost.copy(type = ArgumentType.DATE))),
            spec.copy(childFields = listOf(name, tax, cost)),
            spec.copy(parentFields = listOf(name, tax, cost)),
            spec.copy(parents = "Others"),
            spec.copy(parentFields = parentChange, formula = "cost"),
            valid.linked!!.copy(parentFields = parentChange),
            valid.linked.copy(formula = "cost_tax + fee"),
        ).map { design.copy(linked = it) } + listOf(valid.copy(title = "Other"), localDefinition("Make a counter"))) {
            val malformed = json.replace(Gson().toJson(encodeDefinition(valid)), Gson().toJson(encodeDefinition(bad)))
            assertNotEquals(json, malformed)
            assertThrows(IllegalArgumentException::class.java) { decodeArchive(malformed.toByteArray()) }
            assertThrows(IllegalArgumentException::class.java) { encodeArchive(archive(design, bad)) }
        }
    }

    private fun archive(vararg designs: Definition) = AppArchive(listOf(
        ArchivedApp(1, designs.toList(), 0, emptyList(), null, emptyList(), emptyList(), emptyList()),
    ), emptyList())
}
