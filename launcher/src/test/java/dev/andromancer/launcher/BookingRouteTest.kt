package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

/** Only public-to-the-module entry points shared with M5.5. */
class BookingRouteTest {
    @Test fun anOfflineSalonRequestKeepsItsOwnNameAndDesignOnReopen() {
        val request = "Make a salon booking app with clients, appointments and revenue reports called Cedar Studio"
        val design = localDefinition(request)
        assertEquals("appointments", design.kind)
        assertEquals("Cedar Studio", design.title)
        assertEquals(design, parseDefinition(encodeDefinition(design)))
        assertTrue(registerApp(1, 1, design).actions.isEmpty())
    }

    @Test fun aBarberCanChangeTheDefaultVisitWithoutRebuildingTheBook() {
        val before = localDefinition("Create a barbershop appointment manager with 30 minute slots")
        val after = localDefinition("Use 45 minute slots", before)
        assertEquals("appointments", after.kind)
        assertEquals(before.title, after.title)
        assertNotEquals(encodeDefinition(before), encodeDefinition(after))
        assertEquals(after, parseDefinition(encodeDefinition(after)))
    }
}
