package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class WidgetPublicationTest {
    @Test fun aRefusedAlarmNeverChangesThePublicationResultOrBlanksAnActiveCard() {
        val lock = Any()
        for (hasWidget in listOf(true, false)) {
            for (success in listOf(true, false)) {
                var calls = 0
                val result = publishWidgets(lock, { due ->
                    assertTrue(Thread.holdsLock(lock))
                    assertEquals(hasWidget, due != null)
                    calls++
                    throw SecurityException()
                }, { fail("A refused alarm must not blank the provider") }) { plan ->
                    assertTrue(Thread.holdsLock(lock))
                    if (hasWidget) plan.include(AgendaSummary(plan.now.toLocalDateTime(), 0, null))
                    success
                }
                assertEquals(1, calls)
                assertEquals(success, result)
                assertFalse(Thread.holdsLock(lock))
            }
        }
    }

    @Test fun aProviderFailureCancelsThenBlanksBeforeReleasingTheDisplay() {
        val lock = Any()
        val calls = mutableListOf<String>()
        val result = publishWidgets(lock, { due ->
            assertTrue(Thread.holdsLock(lock))
            assertNull(due)
            calls.add("cancel")
            throw SecurityException()
        }, {
            assertTrue(Thread.holdsLock(lock))
            calls.add("blank")
            throw IllegalStateException()
        }) { plan ->
            calls.add("publish")
            plan.include(AgendaSummary(plan.now.toLocalDateTime(), 1, null))
            throw IllegalArgumentException()
        }
        assertFalse(result)
        assertFalse(Thread.holdsLock(lock))
        assertEquals(listOf("publish", "cancel", "blank"), calls)
    }

    @Test fun aRevokedCardIsClearedBeforeTheOtherCardsAndExcludedFromTheirRefresh() {
        val calls = mutableListOf<Int>()
        assertTrue(clearRevokedWidget(14, { calls.add(it) }, { calls.add(-it) }))
        assertEquals(listOf(14, -14), calls)
    }

    @Test fun aTransientHideFailureStillRemovesTheSummaryAndAPersistentFailureIsReported() {
        for (persistent in listOf(true, false)) {
            val calls = mutableListOf<Int>()
            val cleared = clearRevokedWidget(14, {
                calls.add(it)
                if (persistent || calls.size == 1) throw IllegalStateException()
            }, { calls.add(-it) })
            assertEquals(!persistent, cleared)
            assertEquals(listOf(14, -14, 14), calls)
        }
    }
}
