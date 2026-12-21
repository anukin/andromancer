package dev.andromancer.launcher

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class DeleteReviewTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val settings = context.getSharedPreferences("review-${System.nanoTime()}", Context.MODE_PRIVATE)
    private val list = localDefinition("Make a shopping list")

    private suspend fun CoroutineScope.settled() {
        val jobs = coroutineContext.job.children.toList()
        withTimeout(5000) { jobs.joinAll() }
    }

    @Test fun cancelPauseBackAndAnotherAppInvalidateTheExactReview() {
        AppStore(context, null).use { store ->
            val first = store.create(list)
            val saved = store.act(first.id, 1, "append", "Peaches")
            val other = store.create(list)
            runBlocking {
                val work = Workspace(store, this, PreferenceMemory(settings), null, context, InvoiceReminders(settings))
                settled()
                work.reviewDeletion()
                assertNull(work.deleteReview)
                work.open(saved.design())
                settled()
                suspend fun show(): DeleteReview {
                    work.reviewDeletion()
                    settled()
                    return requireNotNull(work.deleteReview)
                }
                val cancelled = show()
                work.cancelDeletion()
                work.confirmDeletion(cancelled)
                assertNull(work.deleteReview)
                val paused = show()
                work.endConversation()
                work.confirmDeletion(paused)
                assertNull(work.deleteReview)
                val back = show()
                work.back()
                work.confirmDeletion(back)
                assertEquals(saved, work.current)
                val old = show()
                work.home()
                work.open(other.design())
                settled()
                val live = show()
                work.confirmDeletion(old)
                settled()
                assertSame(live, work.deleteReview)
                assertEquals(listOf(other, saved), store.all())
                work.confirmDeletion(live)
                work.confirmDeletion(live)
                settled()
                assertNull(work.current)
                assertNull(work.deleteReview)
                assertNull(work.recentQuestion)
                assertNull(work.error)
                assertEquals(Page.Home, work.page)
                assertEquals(listOf(saved.design()), work.apps)
                assertEquals(listOf(saved), store.all())
                assertTrue(work.reply.orEmpty().contains("App deleted"))
                assertFalse(work.reply.orEmpty().contains("Peaches"))
                work.confirmDeletion(live)
                settled()
                assertEquals(listOf(saved), store.all())
            }
        }
    }

    @Test fun previewAndAppRegistryCannotDeleteAnAppAndAStaleReviewIsSpent() {
        AppStore(context, null).use { db ->
            val app = db.create(list)
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(settings), null, context, InvoiceReminders(settings))
                settled()
                work.open(app.design())
                settled()
                work.edit()
                work.prompt = "Make it compact"
                work.propose(false)
                settled()
                assertEquals(Page.Preview, work.page)
                work.reviewDeletion()
                settled()
                assertNull(work.deleteReview)
                work.home()
                assertThrows(IllegalArgumentException::class.java) { db.invoke(AppCall(app.id, 1, "deleteApp")) }
                assertEquals(app, db.get(app.id))
                work.open(app.design())
                settled()
                work.reviewDeletion()
                settled()
                val review = requireNotNull(work.deleteReview)
                val updated = db.act(app.id, 1, "append", "Tea")
                work.confirmDeletion(review)
                settled()
                assertTrue(work.error.orEmpty().contains("changed"))
                assertNull(work.deleteReview)
                assertEquals(Page.Running, work.page)
                work.confirmDeletion(review)
                settled()
                assertEquals(updated, db.get(app.id))
            }
        }
    }
}
