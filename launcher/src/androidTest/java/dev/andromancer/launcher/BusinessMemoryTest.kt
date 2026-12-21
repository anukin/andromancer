package dev.andromancer.launcher

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class BusinessMemoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val filename = "business-memory-test-${System.nanoTime()}"
    private val prefs = context.getSharedPreferences(filename, Context.MODE_PRIVATE)
    private val memory = BusinessMemory(prefs)
    private val book = SavedDesign(7, 1, localDefinition(BOOK_EXAMPLE))
    private val hours = BusinessHours(540, 1080, 45)
    private val haircut = ServiceRate("Hair cut", 3550)
    private val settings = BusinessSettings(hours, PreferredBook(book.id, book.revision), listOf(haircut))

    @Test fun removingTheDefaultAppointmentBookOnlyForgetsTheBook() {
        AppStore(context, null).use { db ->
            val a = db.create(localDefinition(BOOK_EXAMPLE))
            val removal = AppDeletion(db, PreferenceMemory(context), InvoiceReminders(context), null,
                { error("No timers") }, { error("No shortcuts") }, memory)
            val before = removal.review(a)
            val saved = settings.copy(book = PreferredBook(a.id, a.revision))
            memory.save(BusinessSettings(), saved, db.designs())
            assertThrows(IllegalArgumentException::class.java) { removal.confirm(before) }
            val ready = removal.review(a)
            assertTrue("Preferred appointment book setting" in ready.related())
            assertEquals(DeletedApp(a.id, emptyList()), removal.confirm(ready))
            assertEquals(saved.copy(book = null), BusinessMemory(prefs).read())
        }
    }

    @Test fun explicitSettingsPersistAcrossMemoryInstancesAndClearOnlyTheirOwnKey() {
        assertTrue(prefs.edit().putString("independent", "keep").commit())
        assertEquals(BusinessSettings(), memory.read())
        memory.save(memory.read(), settings, listOf(book))
        val reopened = BusinessMemory(context.getSharedPreferences(filename, Context.MODE_PRIVATE))
        val actual = reopened.read()
        assertEquals(settings, actual)
        assertEquals(3550L, actual.feeFor("HAIR CUT"))
        assertNull(actual.feeFor("Hair"))
        assertNull(actual.feeFor(" Hair cut "))
        assertNull(actual.feeFor("Colour"))
        assertEquals(setOf("settings", "independent"), prefs.all.keys)
        assertTrue(reopened.usesBook(book.id))

        reopened.clear()
        assertEquals(BusinessSettings(), memory.read())
        assertFalse(memory.usesBook(book.id))
        assertEquals(mapOf("independent" to "keep"), prefs.all)
    }

    @Test fun validationRejectsOutOfRangeHoursFeesAndDuplicateOrMalformedNames() {
        for ((opens, closes, minutes) in listOf(Triple(541, 1080, 45), Triple(540, 541, 45),
            Triple(540, 1080, 31), Triple(-15, 1080, 30), Triple(540, 1455, 60))) {
            assertThrows(IllegalArgumentException::class.java) { BusinessHours(opens, closes, minutes) }
        }
        for (name in listOf("", "Trim ", "Bad\nline", "a".repeat(81), "Cafe\u0301")) {
            assertThrows(IllegalArgumentException::class.java) { ServiceRate(name, 100) }
        }
        assertThrows(IllegalArgumentException::class.java) { ServiceRate("Trim", -1) }
        assertThrows(IllegalArgumentException::class.java) { ServiceRate("Trim", 1_000_000_000) }
        assertThrows(IllegalArgumentException::class.java) {
            BusinessSettings(rates = listOf(haircut, ServiceRate("HAIR CUT", 1234)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            BusinessSettings(rates = List(MAX_SERVICE_RATES + 1) { ServiceRate("Service $it", 0) })
        }
        assertThrows(IllegalArgumentException::class.java) { PreferredBook(0, 1) }
        assertThrows(IllegalArgumentException::class.java) { PreferredBook(7, 0) }
        val bounded = BusinessSettings(rates = List(MAX_SERVICE_RATES) {
            ServiceRate("Service $it", if (it == 0) 0 else 999_999_999)
        })
        memory.save(memory.read(), bounded, emptyList())
        assertEquals(bounded, memory.read())
        assertEquals(0L, memory.read().feeFor("service 0"))
    }

    @Test fun stalePreviewsAndChangedOrForeignBooksDoNotOverwriteSettings() {
        val noSettings = memory.read()
        memory.save(noSettings, settings, listOf(book))
        val updated = settings.copy(rates = listOf(ServiceRate("Trim", 1500)))
        assertThrows(IllegalArgumentException::class.java) { memory.save(noSettings, updated, listOf(book)) }
        val changedBook = book.copy(revision = 2)
        val fake = book.copy(definition = localDefinition("Make a counter"))
        for (available in listOf(listOf(changedBook), listOf(fake), listOf(book.copy(id = 8)), listOf(book, fake),
            emptyList())) {
            assertThrows(IllegalArgumentException::class.java) { memory.save(settings, updated, available) }
            assertEquals(settings, memory.read())
        }
        val explicitlySelected = updated.copy(book = PreferredBook(changedBook.id, changedBook.revision))
        memory.save(settings, explicitlySelected, listOf(changedBook))
        assertEquals(explicitlySelected, memory.read())
    }

    @Test fun forgettingOneBookLeavesRatesHoursAndAnyOtherSelectedBookAlone() {
        val other = book.copy(id = 8)
        memory.save(memory.read(), settings, listOf(book, other))
        memory.forgetBook(other.id)
        assertTrue(memory.usesBook(book.id))
        assertFalse(memory.usesBook(other.id))
        assertEquals(settings, memory.read())

        memory.forgetBook(book.id)
        assertEquals(settings.copy(book = null), memory.read())
        assertFalse(memory.usesBook(book.id))
        assertEquals(haircut.cents, memory.read().feeFor(haircut.service))
        assertEquals(hours, memory.read().hours)
        assertThrows(IllegalArgumentException::class.java) { memory.save(settings, settings, listOf(book)) }
    }

    @Test fun invalidStoredSettingsNeverDisappearOrBecomeAnEmptyPreferenceSilently() {
        val malformed = """{"book":{"id":7.5,"revision":1},"rates":[]}"""
        assertTrue(prefs.edit().putString("settings", malformed).putString("independent", "keep").commit())
        assertThrows(IllegalStateException::class.java) { memory.read() }
        assertThrows(IllegalStateException::class.java) { memory.forgetBook(book.id) }
        assertEquals(malformed, prefs.getString("settings", null))
        memory.clear()
        assertEquals(BusinessSettings(), memory.read())
        assertEquals("keep", prefs.getString("independent", null))
    }
}
