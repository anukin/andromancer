package dev.andromancer.launcher

import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RoutingTest {
    private val maps = AppEntry("example.maps/.Main", "Maps")
    private val mapsPro = AppEntry("example.mapspro/.Main", "Maps Pro")
    private val calc = AppEntry("example.math/.Main", "Calculator")
    private val apps = listOf(mapsPro, maps, calc)

    @Test fun searchUsesLabelsAndPreservesOrder() {
        assertEquals(apps, searchApps("  ", apps + maps))
        assertEquals(listOf(mapsPro, maps), searchApps(" aPs ", apps))
        assertEquals(listOf(mapsPro), searchApps(" maps   pr ", apps))
        assertTrue(searchApps("example.math", apps).isEmpty())
    }

    @Test fun localUnderstandsBareNamesAndPoliteCommands() = runBlocking {
        for (request in listOf(
            "Maps Pro", "Open MAPS PRO.", "launch Maps   Pro", "Please start Maps Pro!",
            "Can you show me Maps Pro?", "Would you please open Maps Pro for me, please?",
        )) {
            assertEquals(request, Route.Open(mapsPro), route(request, apps, LocalModel))
        }
    }

    @Test fun exactLabelBeatsLongerNameAndUsesInstalledComponent() = runBlocking {
        val model = RequestModel { input ->
            assertEquals("Open Maps", input)
            "maps"
        }
        assertEquals(Route.Open(maps), route("Open Maps", apps, model))
    }

    @Test fun duplicateLabelsRequireChoiceEvenWithAnExactName() = runBlocking {
        val other = AppEntry("other.maps/.Activity", "MAPS")
        assertEquals(
            Route.Choose(listOf(maps, other)),
            route("Open maps", apps + other + maps, LocalModel),
        )
    }

    @Test fun partialNamesAlwaysRequireAnExplicitSelection() = runBlocking {
        assertEquals(Route.Choose(listOf(mapsPro, maps)), route("Open Map", apps, LocalModel))
        assertEquals(Route.Choose(listOf(calc)), route("launch culat", apps, LocalModel))
    }

    @Test fun emptyCommandCannotEnumerateOrOpenApps() = runBlocking {
        val unused = RequestModel { error("Empty targets must stay local") }
        for (request in listOf("", "   ", "Open", "please show me?")) {
            assertSame(Route.Unknown, route(request, apps, unused))
        }
    }

    @Test fun unknownUnsupportedAndCompoundRequestsNeverLaunch() = runBlocking {
        for (request in listOf(
            "Open Weather", "Open " + maps.id, "Do not open Maps", "Open Maps and Calculator",
        )) {
            assertSame(Route.Unknown, route(request, apps, LocalModel))
        }
        assertSame(Route.Unknown, route("Open Maps", apps, RequestModel { null }))
        assertSame(Route.Unknown, route("Open Maps", emptyList(), LocalModel))
    }

    @Test fun malformedOrInventedTargetsFailClosed() = runBlocking {
        for (target in listOf("", " ", calc.label, maps.id, "Maps\nCalculator", """{"app":"Maps"}""")) {
            assertSame(Route.Invalid, route("Open Maps", apps, RequestModel { target }))
        }
        assertSame(Route.Invalid, route("Open Maps Fake", apps, RequestModel { "Maps" }))
        assertSame(Route.Invalid, route("Do not open Maps", apps, RequestModel { "Maps" }))
        assertSame(Route.Invalid, route("Open Maps", apps, RequestModel { throw IllegalArgumentException() }))
    }

    @Test fun transportFailureAndTimeoutAreDistinct() = runBlocking {
        assertSame(Route.Unavailable, route("Open Maps", apps, RequestModel { throw IOException() }))
        assertSame(Route.TimedOut, route("Open Maps", apps, RequestModel { throw SocketTimeoutException() }))
        assertSame(
            Route.TimedOut,
            route("Open Maps", apps, RequestModel { awaitCancellation() }, timeoutMillis = 25),
        )
    }

    @Test fun modelCancellationIsNotAnErrorResult() = runBlocking {
        val cause = CancellationException("Cancelled")
        try {
            route("Open Maps", apps, RequestModel { throw cause })
            fail("Cancellation must propagate")
        } catch (expected: CancellationException) {
            assertEquals(cause.message, expected.message)
        }
    }

    @Test fun callerCancellationCannotDeliverALateLaunch() = runBlocking {
        var delivered: Route? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            delivered = route("Open Maps", apps, RequestModel {
                try {
                    awaitCancellation()
                } catch (_: CancellationException) {
                    "Maps"
                }
            })
        }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertNull(delivered)
    }
}
