package dev.andromancer.launcher

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class LayoutPositionTest {
    private fun order(text: String) = runBlocking {
        proposeLayout(LayoutKind.CALCULATOR, text) { _, _ -> "clear,keys,result|roomy|flat" }.code
    }

    @Test fun overlappingRelationsIncludeTheirSharedSection() {
        assertEquals("keys,result,clear|roomy|flat", order("Keys above result above Clear."))
        assertEquals("keys,result,clear|roomy|flat", order("Clear below the result after the keypad."))
    }

    @Test fun aSinglePlacementDoesNotNeedAnotherRelation() {
        assertEquals("keys,result,clear|roomy|flat", order("Put Clear last."))
        assertEquals("result,clear,keys|roomy|flat", order("Answer first, please."))
        assertEquals("result,clear,keys|roomy|flat", order("Answer first. No panels."))
    }
}
