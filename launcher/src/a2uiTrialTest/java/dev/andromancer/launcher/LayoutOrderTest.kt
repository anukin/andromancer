package dev.andromancer.launcher

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LayoutOrderTest {
    private fun sample(kind: LayoutKind, words: String, model: String) = runBlocking {
        proposeLayout(kind, words) { _, _ -> model }.code
    }

    @Test fun explicitRelativePositionSurvivesAReversedProposal() {
        assertEquals("keys,result,clear|roomy|cards", sample(LayoutKind.CALCULATOR,
            "Put the number pad above the result and leave Clear last. Roomy cards.",
            "result,keys,clear|roomy|cards"))
    }

    @Test fun aRelationshipAndAnEndPointTakePriorityOverTheModelOrderOnly() {
        assertEquals("controls,intervals,clock|compact|flat", sample(LayoutKind.TIMER,
            "Put intervals below controls and keep clock last.", "clock,intervals,controls|compact|flat"))
        assertEquals("items,add|roomy|flat", sample(LayoutKind.LIST,
            "Add after items.", "add,items|roomy|flat"))
    }

    @Test fun unconstrainedAndNegatedInstructionsLeaveRoomForTheModel() {
        val code = "result,clear,keys|roomy|flat"
        for (words in listOf("Help me compare results.", "Answer above Clear.",
            "Do not put keys above result and clear last.", "Display the answer in roomy panels.")) {
            assertEquals(code, sample(LayoutKind.CALCULATOR, words, code))
        }
        assertEquals("clear,keys,result|roomy|flat", sample(LayoutKind.CALCULATOR, "Keys before the result.", code))
        assertEquals("entry,history,summary|roomy|cards|button", sample(LayoutKind.TRACKER,
            "Form before history. Summary last.", "summary,entry,history|roomy|cards|button"))
        assertEquals("buttons,count|compact|cards", sample(LayoutKind.COUNTER,
            "Buttons before count.", "count,buttons|compact|cards"))
    }

    @Test fun contradictionsAndMalformedOrDeclinedOutputsAreNotRepaired() {
        val words = "Keys above the answer and Clear last."
        for (code in listOf("unsupported", "answer,keys,clear|compact|flat", "keys,keys,clear|roomy|flat")) {
            assertThrows(IllegalArgumentException::class.java) { sample(LayoutKind.CALCULATOR, words, code) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            sample(LayoutKind.CALCULATOR, "Keys above result. Result above keys.", "result,keys,clear|compact|cards")
        }
    }
}
