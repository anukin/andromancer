package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessReportBoundaryTest {
    @Test fun unsupportedTimeFramesAreRejectedBeforeInference() {
        val base = "Create a business app. Track members and classes with a fee. "
        for (text in listOf("Show quarterly revenue.", "Calculate yearly earnings.", "Show weekly revenue last month.")) {
            val tool = BusinessBuilder(base + text, PhoneModel.QWEN3)
            assertNotNull(text, tool.issue)
            assertNull(text, tool.generating)
            assertNull(text, tool.draft)
        }
        assertNotNull(BusinessBuilder(base + "Show weekly earnings.", PhoneModel.QWEN3).generating)
        assertNotNull(BusinessBuilder(base + "Record a quarterly fee.", PhoneModel.QWEN3).generating)
    }
}
