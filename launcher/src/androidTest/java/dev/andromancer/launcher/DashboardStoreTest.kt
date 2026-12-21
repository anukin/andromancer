package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class DashboardStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val today = LocalDate.of(2028, 2, 29)
    private val counter = localDefinition("Make a lap counter")
    private val list = localDefinition("Make a shopping list")
    private val book = localDefinition(BOOK_EXAMPLE)
    private val tracker = recordDefinition("Entries", "name" to ArgumentType.TEXT)

    private fun SavedApp.card(tint: HomeTint = HomeTint.MINT) = HomeCard(design(), tint)

    @Test fun optingInSelectsAnOrderedAggregateListAndRecordsStayPrivate() {
        AppStore(context, null).use { db ->
            val counter = db.create(this.counter)
            val list = db.create(this.list)
            val tracker = db.create(this.tracker)
            val (createdBook, profile) = db.changeBook(db.create(book), BookChange.Person(null, "Synthetic Name", "Synthetic Note"))
            val other = db.create(this.tracker)
            db.act(counter.id, counter.revision, "increment")
            db.act(list.id, list.revision, "append", "Synthetic list item")
            db.act(list.id, list.revision, "append", "Synthetic second item")
            db.act(AppCall(tracker.id, tracker.revision, "insert", mapOf("name" to "Synthetic entry")))
            db.act(AppCall(other.id, other.revision, "insert", mapOf("name" to "Unselected synthetic entry")))
            val (booked, visit) = db.changeBook(createdBook,
                BookChange.Slot(null, profile, today, 540, 45, "Synthetic Service", 1900))
            val (completed, _) = db.changeBook(booked, BookChange.Finish(visit, VisitStatus.COMPLETED))
            val (later, _) = db.changeBook(completed,
                BookChange.Slot(null, profile, today.plusDays(1), 540, 45, "Synthetic Service", 2000))
            val (cancelled, cancelledId) = db.changeBook(later,
                BookChange.Slot(null, profile, today, 600, 45, "Synthetic Service", 2100))
            db.changeBook(cancelled, BookChange.Finish(cancelledId, VisitStatus.CANCELLED))

            assertTrue(db.homeCards().isEmpty())
            assertTrue(db.dashboard(today).isEmpty())
            assertFalse(db.readableDatabase.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='home_cards'", null,
            ).use { it.moveToFirst() })

            val cards = listOf(tracker.card(HomeTint.LILAC), list.card(HomeTint.SKY),
                createdBook.card(HomeTint.AMBER), counter.card())
            assertEquals(cards, db.saveHomeCards(emptyList(), cards))
            assertEquals(cards, db.homeCards())
            assertEquals(listOf(HomeMetric.ENTRIES, HomeMetric.ITEMS, HomeMetric.TODAY, HomeMetric.COUNT),
                cards.map { it.source.homeMetric() })
            // A record value that cannot decode still has an aggregate count. Neither selected
            // nor unselected records are passed through a row decoder by the dashboard.
            db.writableDatabase.execSQL(
                "UPDATE record_rows SET text_0=NULL,key_0=NULL,fold_0=NULL WHERE app_id=?",
                arrayOf<Any>(tracker.id),
            )
            val values = db.dashboard(today)
            assertEquals(cards.zip(listOf(1, 2, 1, 1)).map { (card, count) -> HomeValue(card, count) }, values)
            for (secret in listOf("Synthetic Name", "Synthetic list item", "Synthetic Note",
                "Synthetic Service", "Synthetic entry", "Unselected synthetic entry")) {
                assertFalse(values.toString().contains(secret))
            }
            assertEquals(0, db.dashboard(today.minusDays(1))[2].value)
            db.act(counter.id, counter.revision, "increment")
            assertEquals(2, db.dashboard(today).last().value)
            assertEquals(2, db.readableDatabase.homeValue(counter.design(), today))
        }
    }

    @Test fun staleRevisionDoesNotReadNewDataAndDeletionCascadesOnlyItsCard() {
        AppStore(context, null).use { db ->
            val app = db.create(counter)
            val other = db.create(list)
            val saved = db.saveHomeCards(emptyList(), listOf(app.card(), other.card()))
            val edited = db.edit(app.id, app.revision, app.definition.copy(layout = "compact"))
            assertEquals(saved, db.homeCards())
            assertEquals(listOf(HomeValue(app.card(), null), HomeValue(other.card(), 0)), db.dashboard(today))
            assertThrows(IllegalArgumentException::class.java) { db.readableDatabase.homeValue(app.design(), today) }
            assertThrows(IllegalArgumentException::class.java) { db.saveHomeCards(saved, saved.reversed()) }
            assertEquals(saved, db.homeCards())

            val updated = listOf(other.card(), edited.card(HomeTint.SKY))
            db.saveHomeCards(saved, updated)
            assertEquals(listOf(0, 0), db.dashboard(today).map { it.value })
            db.deleteApp(other)
            assertEquals(listOf(edited.card(HomeTint.SKY)), db.homeCards())
            assertThrows(IllegalArgumentException::class.java) { db.saveHomeCards(updated, emptyList()) }
        }
    }

    @Test fun validatesDistinctEligibleCardsAndRejectsOutdatedDashboardEdits() {
        AppStore(context, null).use { db ->
            val apps = List(MAX_HOME_CARDS + 1) { db.create(counter) }
            val keypad = db.create(parseForm("Keys|keypad"))
            val form = db.create(parseForm("Rows|log|fee:decimal|sum(fee)|-"))
            assertNull(keypad.design().homeMetric())
            assertEquals(HomeMetric.ENTRIES, form.design().homeMetric())
            assertThrows(IllegalArgumentException::class.java) {
                db.saveHomeCards(emptyList(), apps.map { it.card() })
            }
            assertThrows(IllegalArgumentException::class.java) {
                db.saveHomeCards(emptyList(), listOf(apps[0].card(), apps[0].card(HomeTint.AMBER)))
            }
            assertThrows(IllegalArgumentException::class.java) { db.saveHomeCards(emptyList(), listOf(keypad.card())) }
            val forged = apps.first().card().let { it.copy(source = it.source.copy(definition = list)) }
            assertThrows(IllegalArgumentException::class.java) { db.saveHomeCards(emptyList(), listOf(forged)) }
            val current = db.saveHomeCards(emptyList(), apps.take(MAX_HOME_CARDS).map { it.card() })
            assertThrows(IllegalArgumentException::class.java) {
                db.saveHomeCards(emptyList(), listOf(apps.last().card()))
            }
            assertEquals(current, db.homeCards())
            val reversed = current.reversed()
            assertEquals(reversed, db.saveHomeCards(current, reversed))
            assertEquals(reversed, db.homeCards())
            db.saveHomeCards(reversed, emptyList())
            assertTrue(db.homeCards().isEmpty())
        }
    }

    @Test fun replacementFailureLeavesThePreviousCardsAndOrderIntact() {
        AppStore(context, null).use { db ->
            val first = db.create(counter).card()
            val second = db.create(list).card(HomeTint.SKY)
            val before = db.saveHomeCards(emptyList(), listOf(first, second))
            db.writableDatabase.execSQL("""CREATE TRIGGER block_home_card BEFORE INSERT ON home_cards
                WHEN new.position=1 BEGIN SELECT RAISE(ABORT,'synthetic failure'); END""")
            assertThrows(IllegalStateException::class.java) { db.saveHomeCards(before, before.reversed()) }
            assertEquals(before, db.homeCards())
        }
    }

    @Test fun deletingACardedAppRequiresAReviewAndBackupsNeverGrantHomeAccess() {
        AppStore(context, null).use { db ->
            val app = db.create(counter)
            val deletion = AppDeletion(db, PreferenceMemory(context), InvoiceReminders(context), null,
                { error("Unexpected timer") }, { error("Unexpected shortcut") })
            val original = deletion.review(app)
            val archive = db.exportArchive()
            val approved = db.saveHomeCards(emptyList(), listOf(app.card()))
            assertArrayEquals(archive, db.exportArchive())
            db.restoreArchive(archive)
            assertEquals(approved, db.homeCards())
            assertThrows(IllegalArgumentException::class.java) { deletion.confirm(original) }
            val next = deletion.review(app)
            assertTrue("Andromancer dashboard card" in next.related())
            assertEquals(DeletedApp(app.id, emptyList()), deletion.confirm(next))
            assertTrue(db.homeCards().isEmpty())
            assertNotEquals(app.id, db.designs().single().id)
        }
    }

    @Test fun approvedCardOrderAndColorSurviveReopen() {
        val path = "dashboard-${System.nanoTime()}.db"
        val cards = AppStore(context, path).use { db ->
            val first = db.create(counter)
            val second = db.create(list)
            db.saveHomeCards(emptyList(), listOf(second.card(HomeTint.SKY), first.card(HomeTint.AMBER)))
        }
        AppStore(context, path).use { db ->
            assertEquals(cards, db.homeCards())
            assertEquals(cards.map { HomeValue(it, 0) }, db.dashboard(today))
        }
    }

    @Test fun openingAnOldCardRequiresCurrentConsentAndTheExactRevision() {
        AppStore(context, null).use { db ->
            val app = db.create(counter)
            val design = app.design()
            assertThrows(IllegalArgumentException::class.java) { db.openCard(design) }
            val first = db.saveHomeCards(emptyList(), listOf(app.card()))
            db.act(app.id, app.revision, "increment")
            assertEquals(1, db.openCard(design).data.count)
            db.saveHomeCards(first, emptyList())
            assertThrows(IllegalArgumentException::class.java) { db.openCard(design) }
            db.saveHomeCards(emptyList(), listOf(app.card()))
            val revised = db.edit(app.id, app.revision, app.definition.copy(title = "Renamed counter"))
            assertThrows(IllegalArgumentException::class.java) { db.openCard(design) }
            assertThrows(IllegalArgumentException::class.java) { db.openCard(revised.design()) }
            assertEquals(1, db.get(app.id).data.count)
        }
    }
}
