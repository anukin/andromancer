package dev.andromancer.launcher

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Offline model trial. Report timing and pass/fail, never a user's prompt, response or records. */
class LinkedDesignTrial {
    private data class Case(val tag: String, val request: String, val parent: String, val child: String, val total: String?)
    private val cases = listOf(
        Case("known-explicit",
            "Build a salon app with clients and visits. For each client keep their name and phone. Each visit needs a service, date and price. Show total price per client.",
            "clients", "visits", "price"),
        Case("known-suggestions",
            "Make a salon app with clients and visits. Suggest fields. Total charge per client.",
            "clients", "visits", "charge"),
        Case("tailoring",
            "Build an app called Alterations with customers and fittings. Suggest fields. Total fee per customer.",
            "customers", "fittings", "fee"),
        Case("catalog",
            "Make a music log with bands and albums. Suggest fields.",
            "bands", "albums", null),
        Case("classes",
            "Design a tutoring app with students and lessons. Every student has a name and phone. Each lesson needs a topic, date and cost. Total cost per student.",
            "students", "lessons", "cost"),
        Case("rentals",
            "Build a rentals tracker with venues and bookings. Each venue has a name and city. Each booking needs a label, hours and rate. Total hours times rate per venue.",
            "venues", "bookings", "hours*rate"),
    )

    @Test fun validateNamedFieldsAndProposedFieldsOffline() = runBlocking {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        assertTrue(LocalInference.available)
        var passed = 0
        for (example in cases) {
            val plan = planLinked(example.request)
            val start = SystemClock.elapsedRealtime()
            val raw = withTimeout(120_000L) {
                LocalInference.complete(context, PhoneModel.QWEN3, plan.prompt, plan.grammar, plan.example)
            }
            val design = try { plan.validate(raw) } catch (_: IllegalArgumentException) { null }
            val linked = design?.linked
            val matches = linked != null && example.parent.equals(linked.parents, true) &&
                example.child.equals(linked.children, true) && example.total == linked.formula?.replace(" ", "")
            if (matches) {
                passed++
                AppStore(context, null).use { db ->
                    val saved = db.create(requireNotNull(design))
                    assertEquals(design, db.get(saved.id).definition)
                }
            }
            val ms = SystemClock.elapsedRealtime() - start
            runner.sendStatus(0, Bundle().apply {
                putString("stream", "\nLINKED case=${example.tag} pass=$matches ms=$ms\n")
            })
        }
        assertEquals(cases.size, passed)
    }
}
