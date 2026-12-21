package dev.andromancer.launcher

import java.time.DayOfWeek
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QuestionScopeTest {
    private val expense = SavedDesign(1, 1, localDefinition("Make an expense tracker"))
    private fun form(body: String) = SavedDesign(2, 1, parseForm(body))
    private fun choices(input: String, vararg apps: SavedDesign) =
        recordQueries(apps.toList(), runBlocking { planQuestion(input) },
            LocalDate.of(2024, 1, 24), DayOfWeek.MONDAY).choices

    @Test fun aSalesFormIsNotEvidenceOfSpending() {
        val sales = form("Sales|log|amount:decimal,category:text,date:date|sum(amount)|-")
        val question = "How much did I spend today?"
        assertTrue(choices(question, sales).isEmpty())
        assertEquals(expense, choices(question, sales, expense).single().source)
        assertEquals(sales, choices("Total amount today", sales).single().source)
    }

    @Test fun pluralAmountsCanBeSummedWithoutGuessingTheNamesOfOtherFields() {
        val question = "Add up the amounts for this year."
        assertEquals(listOf("amount"), choices(question, expense).map { it.metric.args.single() })
        val both = form("Sales|log|amount:decimal,amounts:decimal,date:date|sum(amount)|-")
        assertEquals(listOf("amounts"), choices(question, both).map { it.metric.args.single() })
        val units = form("Inventory|log|unit:whole,units:whole|sum(units)|-")
        assertEquals(listOf("units"), choices("Sum of units", units).map { it.metric.args.single() })
        assertTrue(choices("Total units", expense).isEmpty())
    }

    @Test fun unsupportedAnalyticsStayLocalAtHome() {
        for (query in listOf("What was the average amount per entry?", "What was the median amount?",
            "Which entry has the largest amount?", "List the distinct categories in my records.",
            "Who had the highest invoice?", "What is my profit margin?", "Compare sales and spending",
            "Show me the average price", "Which customers paid?", "What is my most expensive purchase?")) {
            assertEquals(query, query, recordQuestion(query))
            assertThrows(query, IllegalArgumentException::class.java) { runBlocking { planQuestion(query) } }
        }
    }

    @Test fun explicitLegacyReadsWritesAndScheduledReportsKeepTheirOwnHandlers() {
        for (command in listOf("Show summary of Sales", "Please show total price in Invoices",
            "Every Monday at 09:00 show my weekly spending", "In 2 minutes show total amount in Sales",
            "Add to Sales: name=Show,amount=4", "Add records to my shopping list")) {
            assertNull(command, recordQuestion(command))
        }
    }

    @Test fun noSilentSubstitutionOfAnUnfilteredAggregate() {
        for (query in listOf("How much did I save?", "How much do I owe?",
            "How much did I spend yesterday excluding lunch?", "How many unpaid entries last year?",
            "How many cancelled entries?", "How much did I spend on coffee in Rome?",
            "How many entries include books?", "How much did I spend on travel since June?",
            "How much did I invoice this morning?", "How much did I spend this evening?",
            "How much did I spend recently?", "What was the largest expense?",
            "What was the total amount plus fees?", "How much did I spend on coffee excluding tea?",
            "How many expense entries?", "How much did I spend on coffee, lunch yesterday?",
            "What did the invoice items total for Alex last year?", "Total amount across all my apps",
            "Total amount across all my records last month", "How much did my invoices total for customers?",
            "What do the invoices add up to for my other business?",
            "How much did I spend today instead of yesterday?",
            "How many entries last week or last month?",
            "How much did I spend per day last month?",
            "What is the average of all my records?",
        )) {
            assertThrows(query, IllegalArgumentException::class.java) { runBlocking { planQuestion(query) } }
        }
    }
}
