package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class LinkedEditConversationTest {
    private val spec = LinkedSpec("Clients", listOf(RecordField("name", ArgumentType.TEXT)),
        "Sessions", listOf(RecordField("service", ArgumentType.TEXT), RecordField("fee", ArgumentType.DECIMAL)), "fee")

    @Test fun underspecifiedAddsAskForScreenThenTypeAndAnExplicitDefault() {
        val screen = LinkedEditConversation.begin(spec, "Add notes")
        assertEquals(EditQuestion.SCREEN, screen.question)
        assertEquals(listOf("Clients", "Sessions"), screen.choices)
        assertNull(screen.edit)

        val type = screen.answer("Sessions")
        assertEquals(EditQuestion.TYPE, type.question)
        assertEquals(listOf("Text", "Decimal", "Date"), type.choices)
        assertNull(type.edit)
        val value = type.answer("text")
        assertEquals(EditQuestion.DEFAULT, value.question)
        assertTrue(value.choices.isEmpty())
        assertNull(value.edit)
        val complete = value.answer("\"No notes, yet\"")
        assertEquals(LinkedEdit.Add(LinkedLevel.CHILDREN, RecordField("notes", ArgumentType.TEXT), "No notes, yet"), complete.edit)
        assertNull(complete.question)
        assertEquals(EditQuestion.SCREEN, screen.question)
        assertThrows(IllegalArgumentException::class.java) { complete.answer("Clients") }
    }

    @Test fun exactAndSingularTargetsAndExplicitTypesSkipOnlyTheirOwnQuestions() {
        val natural = LinkedEditConversation.begin(spec, "Add a notes field to Sessions")
        assertEquals(EditQuestion.TYPE, natural.question)
        val typed = LinkedEditConversation.begin(spec, "Can you add a text field called notes to each session?")
        assertEquals(EditQuestion.DEFAULT, typed.question)
        assertEquals(natural.answer("Text").answer("Unknown").edit, typed.answer("Unknown").edit)

        val phone = LinkedEditConversation.begin(spec, "I want to track a phone number for every client")
        assertEquals(EditQuestion.TYPE, phone.question)
        assertEquals(LinkedEdit.Add(LinkedLevel.PARENTS, RecordField("phone_number", ArgumentType.TEXT), "Unknown"),
            phone.answer("Text").answer("Unknown").edit)

        val inline = LinkedEditConversation.begin(spec, "Please add joined to Clients with default 2028-02-29")
        assertEquals(EditQuestion.TYPE, inline.question)
        assertEquals(LinkedEdit.Add(LinkedLevel.PARENTS, RecordField("joined", ArgumentType.DATE), "2028-02-29"), inline.answer("Date").edit)
    }

    @Test fun fullTypedRequestsKeepTheirExistingSemantics() {
        for (command in listOf("Add decimal field hours to Sessions with default 0", "Remove total",
            "Add text field notes to Clients with default \"Fish and Chips, Inc.\"", "Rename fee to price in Sessions")) {
            val complete = LinkedEditConversation.begin(spec, command)
            assertEquals(linkedEditRequest(spec, command), complete.edit)
            assertNull(complete.question)
        }
    }

    @Test fun renamesResolveUniqueNamesAndAskAboutDuplicateScreens() {
        val unique = LinkedEditConversation.begin(spec, "Rename fee to price")
        assertEquals(LinkedEdit.Rename(LinkedLevel.CHILDREN, "fee", "price"), unique.edit)
        val duplicate = spec.copy(parentFields = spec.parentFields + RecordField("fee", ArgumentType.DECIMAL),
            details = LinkedDetails("Invoices", listOf(RecordField("label", ArgumentType.TEXT))))
        val choice = LinkedEditConversation.begin(duplicate, "Rename fee to price")
        assertEquals(EditQuestion.SCREEN, choice.question)
        assertEquals(listOf("Clients", "Sessions"), choice.choices)
        assertThrows(IllegalArgumentException::class.java) { choice.answer("Invoices") }
        assertEquals(LinkedEdit.Rename(LinkedLevel.PARENTS, "fee", "price"), choice.answer("Clients").edit)
        assertEquals(unique.edit, choice.answer("Sessions").edit)
    }

    @Test fun followUpsUseOnlyThePriorResultOnItsOriginalScreen() {
        val add = LinkedEdit.Add(LinkedLevel.PARENTS, RecordField("notes", ArgumentType.TEXT), "Unknown")
        val withNotes = requireNotNull(linkedDefinition("Studio", spec).editedLinkedDesign(add).linked)
        val followup = LinkedEditConversation.begin(withNotes, "Call it price instead", add)
        assertEquals(LinkedEdit.Rename(LinkedLevel.PARENTS, "notes", "price"), followup.edit)
        val renamed = requireNotNull(linkedDefinition("Studio", withNotes).editedLinkedDesign(requireNotNull(followup.edit)).linked)
        assertEquals(LinkedEdit.Rename(LinkedLevel.PARENTS, "price", "client_notes"),
            LinkedEditConversation.begin(renamed, "Rename it to client notes", followup.edit).edit)
        val stale = spec.copy(childFields = spec.childFields + add.field)
        assertThrows(IllegalArgumentException::class.java) { LinkedEditConversation.begin(stale, "Call it price instead", add) }
        assertThrows(IllegalArgumentException::class.java) { LinkedEditConversation.begin(withNotes, "Rename it to client notes") }
        assertThrows(IllegalArgumentException::class.java) {
            LinkedEditConversation.begin(withNotes, "Call it price instead", LinkedEdit.Formula("fee * 2"))
        }
    }

    @Test fun malformedCommandsAndAnswersCannotBecomeEdits() {
        for (request in listOf("Don't add notes to Sessions", "Add no notes", "Add notes and phone to Sessions",
            "Add notes to Sessions then delete Clients", "Rename fee to price and send the data", "Remove notes",
            "Rename fee to service", "Rename missing to price", "Rename fee to price in Clients", "Add a text field",
            "Add notes to missing", "Add a Number field called notes", "Add notes to Sessions with default",
            "Add notes to Sessions with default \"Unknown\" then open Clients", "Add notes\n", "Add notes\u202E")) {
            assertThrows(request, IllegalArgumentException::class.java) { LinkedEditConversation.begin(spec, request) }
        }
        val type = LinkedEditConversation.begin(spec, "Add hours to Sessions")
        assertThrows(IllegalArgumentException::class.java) { type.answer("Decimal and add notes") }
        val value = type.answer("Decimal")
        for (invalid in listOf("", "-1", "1.234", "0; remove total")) {
            assertThrows(invalid, IllegalArgumentException::class.java) { value.answer(invalid) }
        }
        assertEquals(LinkedEdit.Add(LinkedLevel.CHILDREN, RecordField("hours", ArgumentType.DECIMAL), "0"), value.answer("0").edit)
    }
}
