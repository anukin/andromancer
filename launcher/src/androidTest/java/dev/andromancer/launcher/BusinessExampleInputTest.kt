package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class BusinessExampleInputTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val words = "Build a business app called Harbor. Track clients and jobs. "

    private suspend fun CoroutineScope.finish() {
        val pending = coroutineContext.job.children.toList()
        withTimeout(5000) { pending.joinAll() }
    }

    @Test fun validSampleCanReplaceAnUndefinedDefaultAndIsNeverPersisted() {
        for ((terms, key, value) in listOf(
            Triple("Total = fee. When completed, subtract 25 from the total.", "fee", "108.43"),
            Triple("Total = hours / (rate - 4). Create invoices automatically.", "rate", "29.71"),
        )) {
            AppStore(context, null).use { db ->
                runBlocking {
                    val work = Workspace(db, this, PreferenceMemory(context), null, context)
                    finish()
                    assertTrue(work.submitCommand(words + terms))
                    val builder = work.tool as BusinessBuilder
                    val initial = requireNotNull(builder.draft)
                    builder.checkDraft(work, initial) { probeBusiness(context, it) }
                    assertTrue(builder.failed)
                    work.createBusiness(builder, initial)
                    assertFalse(work.saving)
                    builder.editExample(initial, key, value)
                    val revised = requireNotNull(builder.draft)
                    assertNotSame(initial, revised)
                    assertFalse(builder.failed)
                    assertTrue(builder.changedExample)
                    work.createBusiness(builder, revised)
                    assertFalse(work.saving)
                    assertTrue(db.all().isEmpty())
                    builder.requestCheck(revised)
                    builder.checkDraft(work, revised) { probeBusiness(context, it, revised.examples) }
                    assertNotNull(builder.proof)
                    builder.editExample(revised, "status", "999")
                    assertSame(revised, builder.draft)
                    builder.editExample(revised, key, "")
                    assertNull(builder.proof)
                    work.createBusiness(builder, revised)
                    assertFalse(work.saving)
                    builder.editExample(requireNotNull(builder.draft), key, value)
                    val checked = requireNotNull(builder.draft)
                    builder.requestCheck(checked)
                    // Direct save must verify the new sample even before composition.
                    work.createBusiness(builder, checked)
                    finish()
                    val app = db.all().single()
                    assertEquals(LinkedCounts(0, 0), app.linkedCounts)
                    val archive = db.exportArchive().decodeToString()
                    assertTrue("Harbor" in archive)
                    assertFalse(value in archive)
                    assertFalse(db.automationAccess(app).allowed)
                }
            }
        }
    }

    @Test fun staleProofForEarlierNumbersCannotEnableSave() {
        AppStore(context, null).use { db ->
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                finish()
                assertTrue(work.submitCommand(words + "Total = income / units."))
                val builder = work.tool as BusinessBuilder
                val old = requireNotNull(builder.draft)
                val started = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val checking = launch {
                    builder.checkDraft(work, old) {
                        started.complete(Unit)
                        release.await()
                        probeBusiness(context, it)
                    }
                }
                withTimeout(5000) { started.await() }
                builder.editExample(old, "units", "0")
                val zero = requireNotNull(builder.draft)
                assertNotSame(old, zero)
                release.complete(Unit)
                withTimeout(5000) { checking.join() }
                assertNull(builder.proof)
                builder.requestCheck(zero)
                builder.checkDraft(work, zero) { probeBusiness(context, it, zero.examples) }
                assertTrue(builder.failed)
                assertNull(builder.proof)
                work.createBusiness(builder, zero)
                assertTrue(db.all().isEmpty())
            }
        }
    }
}
