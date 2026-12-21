package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class FormCatalogTest {
    @Test fun catalogAndWireGrammarAgree() {
        for (word in FormCatalog.components.keys + FormCatalog.fieldKinds.keys +
            FormCatalog.calculations.keys + FormCatalog.rules.keys) {
            assertTrue(word, FORM_GRAMMAR.contains("\"$word\"") || FORM_GRAMMAR.contains("\"$word(") ||
                FORM_GRAMMAR.contains("\"$word|"))
        }
        for (line in designExamples) {
            val design = parseForm(line)
            val component = FormCatalog.components.getValue(line.split('|')[1])
            assertEquals(component.fieldsRequired, design.fields.isNotEmpty())
            val actions = registerApp(1, 1, design).actions
            assertEquals(design.actions, actions.map { it.name })
            assertEquals(actions.size, actions.distinctBy { it.name }.size)
        }
    }

    @Test fun everyCalculationIsBoundToTypedFieldsAndAnImplementation() {
        for ((name, calculation) in FormCatalog.calculations) {
            val fields = calculation.inputs.mapIndexed { i, type -> RecordField("f$i", type) }
            val metric = FormCatalog.metric(name, fields.map { it.name })
            validateMetric(metric, fields)
            assertTrue(metricValue(metric, emptyList()).isNotBlank())
            if (fields.isNotEmpty()) {
                assertThrows(IllegalArgumentException::class.java) {
                    validateMetric(metric, fields.map { it.copy(type = ArgumentType.TEXT) })
                }
            }
        }
        assertThrows(IllegalArgumentException::class.java) { FormCatalog.metric("execute", emptyList()) }
    }
}
