package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class WorkflowLanguageTest {
    @Test fun recognizesManagementConnectionAndOneEntryRun() {
        assertEquals(WorkflowIntent.Manage, workflowIntent("Show workflows"))
        assertEquals(WorkflowIntent.Manage, workflowIntent("Manage workflows?"))
        assertEquals(WorkflowIntent.Connect("Paper Stock", "Orders", "Restock"),
            workflowIntent("Connect Paper Stock to Orders as Restock"))
        assertEquals(WorkflowIntent.Connect("Quotes", "Jobs", "Book job"),
            workflowIntent("When I choose a record in Quotes, copy it to Jobs as Book job"))
        assertEquals(WorkflowIntent.Run("Restock", 3), workflowIntent("Run Restock for entry 3"))
    }

    @Test fun unsupportedWorkflowRequestsFailClosed() {
        val unsupported = listOf(
            "Connect Quotes to Jobs as Book job and then email the customer",
            "Connect Quotes to Jobs as Book job and connect Parts to Orders as Restock",
            "Automatically copy records from Quotes to Jobs as Book job",
            "Connect Quotes to a cloud API as Sync", "Run Restock for entry 0",
            "Run Restock for entry -1", "Run Restock for entry 999999999999999999999",
            "When I choose a record in Quotes, copy it to Jobs as Book job whenever it changes",
        )
        for (text in unsupported) assertTrue(text, workflowIntent(text) is WorkflowIntent.Invalid)
    }

    @Test fun unrelatedCommandsAndLiteralEntriesStayOutOfWorkflowRouting() {
        val unrelated = listOf(
            "Invoice 2 books in Books and deduct from Paper Stock", "Add to Notes: item=workflow",
            "Record to Journal: title=Connect plan", "Make a workflow tracker", "Run counter"
        )
        for (text in unrelated) assertNull(text, workflowIntent(text))
    }

    @Test fun appNamesMayContainSpacesNumbersAndAnd() {
        assertEquals(WorkflowIntent.Connect("R&D Parts 2", "Service Orders", "Reorder and ship"),
            workflowIntent("Connect R&D Parts 2 to Service Orders as Reorder and ship"))
    }
}
