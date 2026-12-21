package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class InteractiveToolsTest {
    private fun KeypadState.type(keys: String) = keys.fold(this) { state, key -> state.press(key.toString()) }

    @Test fun timerUsesConfiguredDurationsAndSwitchesAtTheBoundary() {
        val timer = IntervalTimer(20, 10).start(1000)
        assertTrue(timer.running)
        assertEquals(TimerReading("Work", 20), timer.reading(1000))
        assertEquals(TimerReading("Work", 1), timer.reading(20999))
        assertEquals(TimerReading("Break", 10), timer.reading(21000))
        assertEquals(TimerReading("Break", 1), timer.reading(30999))
        assertEquals(TimerReading("Work", 20), timer.reading(31000))
    }

    @Test fun pausePreservesFractionalTimeAndResumeContinuesFromThatPosition() {
        val frozen = IntervalTimer(20, 10).start(5000).pause(24500)
        assertFalse(frozen.running)
        assertFalse(frozen.ready)
        assertEquals(TimerReading("Work", 1), frozen.reading(123456))
        val resumed = frozen.start(200000)
        assertEquals(TimerReading("Work", 1), resumed.reading(200499))
        assertEquals(TimerReading("Break", 10), resumed.reading(200500))
        assertEquals(TimerReading("Break", 8), resumed.pause(202500).reading(999999))
        assertEquals(IntervalTimer(20, 10), resumed.reset())
        assertEquals(IntervalTimer(20, 10), frozen.reset())
    }

    @Test fun savedAnchorRecoversAcrossManyCyclesAndHandlesClockRollback() {
        val running = IntervalTimer(15, 5).start(8000).pause(9000).start(20000)
        val reopened = IntervalTimer(running.workSeconds, running.breakSeconds, running.offsetMs, running.startedAtMs)
        assertEquals(TimerReading("Break", 4), reopened.reading(20000L + 20_000L * 100000 + 15000))
        assertEquals(TimerReading("Work", 14), reopened.reading(10000))
        assertEquals(running, reopened.start(100000))
    }

    @Test fun timerRejectsInvalidDurationsAndClockStates() {
        for (bad in listOf(-1, 0, 86401)) {
            assertThrows(IllegalArgumentException::class.java) { IntervalTimer(bad, 10) }
            assertThrows(IllegalArgumentException::class.java) { IntervalTimer(10, bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { IntervalTimer(1, 1, offsetMs = 2000) }
        assertThrows(IllegalArgumentException::class.java) { IntervalTimer(1, 1, startedAtMs = 50) }
        assertEquals(TimerReading("Work", 86400), IntervalTimer(86400, 1).reading(1))
    }

    @Test fun operatorsNeverBecomePartOfAnOperand() {
        val keypad = KeypadState()
        assertEquals("13", keypad.type("6+7=").display)
        assertEquals("40", keypad.type("8*5=").display)
        assertEquals("5.25", keypad.type("7.5-2.25=").display)
        assertEquals("-4", keypad.type("2-6=").display)
        assertEquals("0.3", keypad.type(".1+.2=").display)
        assertEquals("0.3", keypad.type("0..3=").display)
        assertEquals("0.3333333333333333", keypad.type("1/3=").display)
    }

    @Test fun keypadChainsLeftToRightAndAllowsAnotherCalculation() {
        val chain = KeypadState().type("6+2*3=")
        assertEquals("24", chain.display)
        assertEquals("6", chain.type("/4=").display)
        assertEquals("2", chain.type("1+1=").display)
        assertEquals("4", KeypadState().type("8+/2=").display)
        assertEquals(KeypadState(), chain.press("Clear"))
    }

    @Test fun keypadBoundsInputAndRecoversFromErrors() {
        val error = KeypadState().type("8/0=")
        assertEquals("Cannot divide by zero.", error.error)
        assertEquals(KeypadState(), error.press("Clear"))
        assertEquals("3", error.press("Clear").type("9/3=").display)
        assertNull(error.type("6+7=").error)
        assertNotNull(KeypadState().type("9".repeat(17)).error)
        assertNotNull(KeypadState().type("9".repeat(16) + "*9=").error)
        assertThrows(IllegalArgumentException::class.java) { KeypadState().press("run") }
    }
}
