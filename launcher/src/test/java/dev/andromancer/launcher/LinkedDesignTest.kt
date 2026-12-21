package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class LinkedDesignTest {
    private val request = "Make an app called Studio with customers and orders. Customers have name and phone. Orders have item, quantity and price. Total quantity times price per customer."
    private val sample = localDefinition(request)
    private val spec = requireNotNull(sample.linked)

    @Test fun strictLinkedDesignKeepsBothTypedSchemasAndNoGrantedActions() {
        val json = encodeDefinition(sample)
        assertTrue(json.startsWith("""{"version":5,"title":"Studio","""))
        assertEquals(sample, parseDefinition(json))
        val without = linkedDefinition("Contacts", spec.copy(formula = null))
        assertEquals(without, parseDefinition(encodeDefinition(without)))
        assertTrue(registerApp(9, 1, sample).actions.isEmpty())
        assertTrue(registerApp(9, 1, sample).reviewedActions.isEmpty())
        val permitted = sample.copy(title = "Shop", layout = "compact")
        assertEquals(permitted, validateDefinition(permitted, sample))
    }

    @Test fun forbiddenCapabilitiesAndMixedVersionsAreRejected() {
        val json = encodeDefinition(sample)
        for (bad in listOf(
            json.replace("\"permissions\":[]", "\"permissions\":[\"contacts\"]"),
            json.replace("\"version\":5", "\"version\":4"),
            json.replace("\"version\":5", "\"version\":5.0"),
            json.replace("\"parents\":", "\"parents\":\"Old\",\"parents\":"),
            json.replaceFirst("\"name\":", "\"name\":\"extra\",\"name\":"),
            json.replaceFirst("\"type\":\"text\"", "\"type\":\"position\""),
            json.replace("\"children\":", "\"book\":\"anything\",\"children\":"),
            json.replace("\"childFields\":", "\"actions\":[],\"childFields\":"),
            json.replace("\"parentFields\":", "\"fields\":"),
            json + "{}", json.dropLast(1),
        )) {
            assertNotEquals(json, bad)
            assertThrows(IllegalArgumentException::class.java) { parseDefinition(bad) }
        }
        val legacy = encodeDefinition(expenseTracker())
        assertThrows(IllegalArgumentException::class.java) {
            parseDefinition(legacy.replace("\"fields\":", "\"children\":\"Sneaky\",\"fields\":"))
        }
        assertEquals(expenseTracker(), parseDefinition(legacy))
    }

    @Test fun linkedSchemaCannotBeSmuggledIntoAnOrdinaryAppOrConvertedAcrossRevisions() {
        val counter = localDefinition("Make a lap counter")
        val changed = linkedDefinition("Studio", spec.copy(formula = "price"))
        for (bad in listOf(counter.copy(linked = spec), sample.copy(linked = null),
            sample.copy(actions = listOf("insert")), sample.copy(fields = spec.childFields),
            sample.copy(linked = spec.copy(children = spec.parents)),
            sample.copy(linked = spec.copy(parentFields = emptyList())),
            sample.copy(linked = spec.copy(childFields = spec.childFields.drop(1))),
            sample.copy(linked = spec.copy(parentFields = spec.parentFields + spec.parentFields)),
            sample.copy(linked = spec.copy(formula = "item + price")))) {
            assertThrows(IllegalArgumentException::class.java) { validateDefinition(bad) }
        }
        for ((now, previous) in listOf(counter to sample, sample to counter, changed to sample)) {
            assertThrows(IllegalArgumentException::class.java) { validateDefinition(now, previous) }
        }
        assertThrows(IllegalArgumentException::class.java) { validateData(sample, AppData(count = 1)) }
        assertThrows(IllegalArgumentException::class.java) {
            validateData(sample, AppData(records = listOf(mapOf("name" to "Unlinked"))))
        }
    }

    @Test fun savedFieldsAreASnapshot() {
        val fields = spec.childFields.toMutableList()
        val saved = linkedDefinition("Shop", spec.copy(childFields = fields))
        fields.clear()
        assertEquals(spec, saved.linked)
    }
}
