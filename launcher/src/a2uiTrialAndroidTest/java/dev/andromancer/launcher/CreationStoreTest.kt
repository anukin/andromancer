package dev.andromancer.launcher

import androidx.a2ui.compose.runtime.A2uiMessageParser
import androidx.a2ui.model.protocol.A2uiUpdateComponentsMessage
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class CreationStoreTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val design = parseForm("Appointments|calendar|event:text,day:date|count()|-")
    private val plan = CreationMenu(design).parse("agenda|tabs|picker|compact|cards")
    private val day = LocalDate.of(2026, 12, 16)

    @Test fun sqliteRollsBackIdentityAppRevisionAndLayoutTogether() {
        AppStore(context, null).use { store ->
            val existing = store.createWithLayout(design, plan)
            assertEquals(1, existing.revision)
            val db = store.writableDatabase
            fun onlyOriginal() {
                for (table in listOf("app_identities", "apps", "revisions", "app_layouts")) {
                    db.rawQuery("SELECT COUNT(*) FROM $table", null).use {
                        assertTrue(it.moveToFirst())
                        assertEquals(table, 1, it.getInt(0))
                    }
                }
                assertEquals(listOf(existing), store.all())
                assertEquals(plan.code, store.readLayout(existing.design()).code)
            }
            onlyOriginal()
            assertThrows(IllegalArgumentException::class.java) {
                store.createWithLayout(localDefinition("Make a list"), plan)
            }
            onlyOriginal()
            // A real SQLite error after the layout INSERT, inside the same transaction.
            db.execSQL("""CREATE TRIGGER block_creation AFTER INSERT ON app_layouts
                BEGIN SELECT RAISE(ABORT, 'fixture refused insert'); END""")
            assertThrows(IllegalStateException::class.java) { store.createWithLayout(design, plan) }
            onlyOriginal()
            val plain = store.create(design.copy(title = "Other"))
            assertNull(store.readLayout(plain.design()).code)
            assertEquals(plan.code, store.readLayout(existing.design()).code)
        }
    }

    @Test fun backingOutAndRecreatingTheSameDesignCannotReuseOldApproval() = runBlocking {
        AppStore(context, null).use { store ->
            val work = Workspace(store, this, PreferenceMemory(context), null, context)
            suspend fun settle() {
                coroutineContext.job.children.toList().joinAll()
                assertFalse(work.waiting)
                assertFalse(work.saving)
            }
            settle()
            work.create("Make an expense tracker", false)
            settle()
            val earlier = requireNotNull(work.proposal)
            val choice = CreationMenu(earlier).parse("history|tabs|picker|roomy|cards")
            assertTrue(store.all().isEmpty())
            work.back()
            work.confirmCreation(earlier) { createWithLayout(it, choice) }
            work.propose(false)
            settle()
            val current = requireNotNull(work.proposal)
            assertEquals(earlier, current)
            assertNotSame(earlier, current)
            work.confirmCreation(earlier) { createWithLayout(it, choice) }
            settle()
            assertTrue(store.all().isEmpty())
            work.confirmCreation(current) { createWithLayout(it, choice) }
            work.confirmCreation(current) { createWithLayout(it, choice) }
            settle()
            assertEquals(Page.Running, work.page)
            val saved = store.all().single()
            assertEquals(saved, work.current)
            assertEquals(choice.code, store.readLayout(saved.design()).code)
            work.edit()
            work.prompt = "Make it compact"
            work.propose(false)
            settle()
            assertEquals(Page.Preview, work.page)
            work.confirmCreation(requireNotNull(work.proposal)) { createWithLayout(it, choice) }
            settle()
            assertEquals(listOf(saved), store.all())
            assertEquals(choice.code, store.readLayout(saved.design()).code)
        }
    }

    @Test fun selectedDayContainsOnlyItsRowsBeforeAndAfterSqlitePaging() {
        AppStore(context, null).use { store ->
            var app = store.createWithLayout(design, plan)
            val tomorrow = day.plusDays(1)
            fun add(title: String, date: LocalDate) {
                app = store.act(AppCall(app.id, app.revision, "insert",
                    mapOf("event" to title, "day" to date.toString())))
            }
            add("Other day", tomorrow)
            repeat(26) { i ->
                add("Visit ${i + 1}", day)
                if (i !in setOf(0, 23, 24, 25)) return@repeat
                val paged = i >= 24
                assertEquals(paged, app.overview != null)
                fun render(on: LocalDate): AppSurface {
                    val page = if (paged) store.recordPage(app, day = on) else null
                    return appSurface(design, app.data, false, day, app.overview,
                        view = RecordView(day = on, page = page), layout = store.readLayout(app.design()).plan)
                }
                val today = render(day)
                assertTrue("Visit 1" in today.messages[1])
                assertFalse("Other day" in today.messages[1])
                assertTrue(today.targets.values.any { it.event == AppEvent.BrowseDay })
                val next = render(tomorrow)
                assertTrue("Other day" in next.messages[1])
                assertFalse("Visit " in next.messages[1])
                if (i > 2) assertTrue("See all ${i + 1} events" in today.messages[1])
            }
            val first = store.recordPage(app, day = day)
            assertEquals(26, first.total)
            assertEquals(25, first.rows.size)
            val cursor = requireNotNull(first.next)
            assertThrows(IllegalArgumentException::class.java) { store.recordPage(app, cursor, day = tomorrow) }
            val last = store.recordPage(app, cursor, day = day)
            assertEquals("Visit 26", last.rows.single().value["event"])
            assertEquals(0, store.recordPage(app, search = "Other", day = day).total)
            assertEquals(1, store.recordPage(app, search = "Other", day = tomorrow).total)
            assertEquals(plan.code, store.readLayout(app.design()).plan?.code)
        }
    }

    @Test fun androidParserReadsTheNewNodesAndNoPreviewCanDispatch() {
        val parser = A2uiMessageParser()
        for (preview in listOf(true, false)) {
            val doc = appSurface(design, AppData(), preview, day, layout = plan)
            val messages = doc.messages.map { parser.parse(it) }
            val nodes = (messages.last() as A2uiUpdateComponentsMessage).components
            assertEquals(2, nodes.count { it.type == "Icon" })
            assertEquals(1, nodes.count { it.type == "DateTimeInput" })
            assertEquals(1, nodes.count { it.type == "Tabs" })
            assertTrue(nodes.all { n -> surfaceCatalog.components.any { it.name == n.type } })
            assertEquals(doc.inputs.keys, nodes.filter { it.type in setOf("DateTimeInput", "TextField") }
                .map { it.id }.toSet())
            if (preview) {
                assertTrue(doc.targets.isEmpty())
                assertTrue(doc.inputs.values.none { it.editable })
                assertNull(doc.resolve("preview", "root", "Insert", emptyMap()))
            } else {
                assertEquals(setOf(AppEvent.Insert, AppEvent.ChooseDay, AppEvent.PreviousDay, AppEvent.NextDay),
                    doc.targets.values.map { it.event }.toSet())
            }
        }
    }
}
