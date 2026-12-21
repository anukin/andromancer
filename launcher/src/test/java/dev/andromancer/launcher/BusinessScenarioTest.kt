package dev.andromancer.launcher

import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

internal fun businessRequests(set: String = "business"): Map<String, String> =
    requireNotNull(BusinessScenarioTest::class.java.getResourceAsStream("/reliability/$set.json"))
        .bufferedReader().use { reader ->
            JsonParser.parseReader(reader).asJsonObject.entrySet().associate { it.key to it.value.asString }
        }

/** Positive and negative controls for the scoring code, independent of model responses and compiler repairs. */
class BusinessScenarioTest {
    private val controls = mapOf(
        "lessons" to "Lessons|log|student:text,day:date,fee:decimal|sum(fee)|positive(fee) group(student)",
        "receipts" to "Receipts|log|supplier:text,receipt:text,amount:decimal|sum(amount)|unique(supplier,receipt)",
        "printshop" to "Print Shop|log|customer:text,description:text,copies:whole,price:decimal|product(copies,price)|pdf(customer)",
        "hardware" to "Parts|log|part_code:text,units:whole,unit_cost:decimal|product(units,unit_cost)|unique(part_code) adjust(units)",
        "deliveries" to "Dispatch|calendar|driver:text,date:date|count()|unique(driver,date)",
        "kiln" to "Kiln|timer|135,45",
    )

    @Test fun eachScenarioPassesWithRealActionsAndKnownInputs() {
        assertEquals(controls.keys + "sms", businessRequests().keys)
        controls.forEach { (name, line) -> verifyBusinessScenario(name, parseForm(line)) }
    }

    @Test fun eachScenarioDetectsAPlausibleButIncorrectDesign() {
        val wrong = mapOf(
            "lessons" to listOf("positive(fee) " to "", "group(student)" to "unique(student,day)"),
            "receipts" to listOf("unique(supplier,receipt)" to "unique(receipt)", "unique(supplier,receipt)" to "-"),
            "printshop" to listOf("copies:whole" to "copies:decimal", "pdf(customer)" to "pdf(description)"),
            "hardware" to listOf("unique(part_code) " to "", " adjust(units)" to ""),
            "deliveries" to listOf("unique(driver,date)" to "unique(date)", "unique(driver,date)" to "-"),
            "kiln" to listOf("135,45" to "120,45", "135,45" to "135,45000"),
        )
        assertEquals(controls.keys, wrong.keys)
        for ((name, variants) in wrong) for ((valid, broken) in variants) {
            val design = parseForm(controls.getValue(name).replace(valid, broken))
            assertThrows(name, IllegalArgumentException::class.java) { verifyBusinessScenario(name, design) }
        }
    }

    @Test fun automaticSmsIsRefusedBeforeThereIsAModelCallOrAProposal() {
        var calls = 0
        val error = assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                proposeCheckedForm(businessRequests().getValue("sms")) {
                    calls++
                    "Shipments|log|tracking_number:text,phone:text|count()|-"
                }
            }
        }
        assertTrue(error.message.orEmpty().contains("cannot use phone services"))
        assertEquals(0, calls)
    }
}
