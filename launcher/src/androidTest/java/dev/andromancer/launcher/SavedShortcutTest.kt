package dev.andromancer.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SavedShortcutTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val host = ComponentName(context, MainActivity::class.java)
    private val list = localDefinition("Make a shopping list")
    private val name = "shortcuts-${System.nanoTime()}.db"

    @Test fun shortcutIsStableAcrossEditsAndNeverMatchesAnIdenticallyNamedApp() {
        val key = AppStore(context, name).use { store ->
            val first = store.create(list)
            val second = store.create(list)
            val key = store.shortcutFor(first.design())
            assertNotEquals(key, store.shortcutFor(second.design()))
            val renamed = store.edit(first.id, first.revision, list.copy(title = "Current"))
            assertThrows(IllegalArgumentException::class.java) { store.shortcutFor(first.design()) }
            assertEquals(key, store.shortcutFor(renamed.design()))
            store.act(first.id, renamed.revision, "append", "Tea")
            key
        }
        AppStore(context, name).use { store ->
            val current = store.openShortcut(key)
            assertEquals("Current", current.definition.title)
            assertEquals(2, current.revision)
            assertEquals(listOf("Tea"), current.data.items)
            val sameName = store.all().single { it.id != current.id }
            assertEquals(list, sameName.definition)
            assertTrue(sameName.data.items.isEmpty())
            assertThrows(IllegalArgumentException::class.java) { store.openShortcut(current.id.toString()) }
            assertThrows(IllegalArgumentException::class.java) { store.openShortcut("Current") }
        }
    }

    @Test fun aPrivateLabelAndListValueStayOutOfThePublicShortcut() {
        AppStore(context, null).use { store ->
            val app = store.create(list.copy(title = "Private form"))
            val saved = store.act(app.id, app.revision, "append", "Private record")
            val key = store.shortcutFor(saved.design())
            val shortcut = savedShortcut(context, host, key, "Daily")
            assertEquals("Daily", shortcut.shortLabel)
            assertNull(shortcut.longLabel)
            assertNull(shortcut.extras)
            assertEquals(host, shortcut.activity)
            assertEquals(key, shortcut.id)
            val intent = requireNotNull(shortcut.intent)
            assertEquals(host, intent.component)
            assertEquals(key, ShortcutLaunch.from(intent)?.key)
            assertEquals(setOf("saved_app_key"), intent.extras!!.keySet())
            val public = intent.toUri(0)
            assertTrue(public.contains(key))
            assertFalse(public.contains("Private"))
            assertFalse(public.contains("append"))
            assertEquals(saved, store.openShortcut(key))
        }
    }

    @Test fun ordinaryLaunchRecentsMalformedKeysAndRequestsForOtherActionsAreRejected() {
        AppStore(context, null).use { store ->
            val app = store.create(list)
            val key = store.shortcutFor(app.design())
            val intent = requireNotNull(savedShortcut(context, host, key, "Daily").intent)
            assertNull(ShortcutLaunch.from(Intent(Intent.ACTION_MAIN)))
            assertNull(ShortcutLaunch.from(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)))
            assertNull(ShortcutLaunch.from(Intent(intent).setAction("delete")))
            for (broken in listOf(
                Intent(intent).putExtra("saved_app_key", 1L),
                Intent(intent).putExtra("saved_app_key", app.id.toString()),
                Intent(intent).putExtra("saved_app_key", "invalid"),
                Intent(intent).putExtra("command", "Add milk"),
                Intent(intent).setData(Uri.parse("content://example.invalid/1")),
            )) assertNull(ShortcutLaunch.from(broken)?.key)
            assertEquals(key, ShortcutLaunch.from(intent)?.key)
            assertNotSame(ShortcutLaunch.from(intent), ShortcutLaunch.from(intent))
            assertThrows(IllegalArgumentException::class.java) { savedShortcut(context, host, key, "One\nTwo") }
            assertThrows(IllegalArgumentException::class.java) { savedShortcut(context, host, key, " ") }
            assertThrows(IllegalArgumentException::class.java) { savedShortcut(context, host, key, "A".repeat(26)) }
            assertThrows(IllegalArgumentException::class.java) {
                savedShortcut(context, ComponentName("other", "Other"), key, "Daily")
            }
        }
    }

    @Test fun shortcutOpensOnlyAfterPinAndNeverRunsACommandOrAdoptsAnApproval() {
        AppStore(context, null).use { store ->
            val app = store.create(list)
            val saved = store.act(app.id, 1, "append", "Milk")
            val other = store.create(list)
            val key = store.shortcutFor(saved.design())
            val intent = requireNotNull(savedShortcut(context, host, key, "Today").intent)
            val launch = requireNotNull(ShortcutLaunch.from(intent))
            runBlocking {
                val work = Workspace(store, this, PreferenceMemory(context), null, context)
                suspend fun settled() = coroutineContext.job.children.toList().joinAll()
                settled()
                work.openFromHome(launch, mayReplace = { error("Unpinned launch must not replace input") }) { false }
                settled()
                assertEquals(SHORTCUT_UNAVAILABLE, work.error)
                assertNull(work.current)
                work.open(other.design())
                settled()
                assertEquals(other, work.current)
                var reviews = 0
                work.openFromHome(launch, mayReplace = { reviews++; false }) { it == key }
                settled()
                assertEquals(1, reviews)
                assertEquals(other, work.current)
                work.openFromHome(launch, mayReplace = { error("Revoked during review") }) { false }
                settled()
                assertEquals(SHORTCUT_UNAVAILABLE, work.error)
                assertEquals(other, work.current)
                work.openFromHome(launch, mayReplace = { true }) { it == key }
                settled()
                assertEquals(Page.Running, work.page)
                assertEquals(saved, work.current)
                assertNull(work.error)
                assertNull(work.entryStep)
                assertNull(work.recentQuestion)
                assertNull(work.questions.step)
                assertEquals(listOf(other, saved), store.all())
            }
        }
    }

    @Test fun upgradePreservesGapsAndTheLastAllocatedIdAndCreatesNoShortcut() {
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { old ->
            old.execSQL("""CREATE TABLE apps (id INTEGER PRIMARY KEY, count INTEGER NOT NULL,
                items TEXT NOT NULL, records TEXT NOT NULL DEFAULT '[]', budget TEXT,
                record_version INTEGER NOT NULL DEFAULT 0)""")
            old.execSQL("""CREATE TABLE revisions (app_id INTEGER NOT NULL REFERENCES apps(id),
                revision INTEGER NOT NULL, definition TEXT NOT NULL, PRIMARY KEY (app_id, revision))""")
            old.createRecordRows()
            old.execSQL("""INSERT INTO apps(id, count, items) VALUES (3, 0, '["Tea"]'), (21, 0, '[]')""")
            old.execSQL("INSERT INTO revisions VALUES (3, 1, ?), (21, 1, ?)",
                arrayOf(encodeDefinition(list), encodeDefinition(list)))
            old.version = 5
        }
        AppStore(context, name).use { store ->
            assertEquals(6, store.writableDatabase.version)
            assertEquals(listOf(21L, 3L), store.designs().map { it.id })
            assertEquals(listOf("Tea"), store.get(3).data.items)
            store.readableDatabase.rawQuery("SELECT COUNT(*), COUNT(shortcut) FROM app_identities", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(2, it.getInt(0))
                assertEquals(0, it.getInt(1))
            }
            assertEquals(22L, store.create(list).id)
        }
    }
}
