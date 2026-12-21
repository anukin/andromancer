package dev.andromancer.launcher

import android.view.View
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Test

class GenerationDisplayBehaviorTest {
    @Test fun pendingPhoneRequestKeepsDisplayOnUntilCancelled() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        // Hold the request before execution, so no model or device inference is involved.
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
        }
        val scope = CoroutineScope(Job() + dispatcher)
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        lateinit var work: Workspace
        lateinit var view: View
        AppStore(context, null).use { store ->
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            val callback = ActivityLifecycleCallback { activity, stage ->
                if (activity is MainActivity && stage == Stage.CREATED) {
                    work = Workspace(store, scope, PreferenceMemory(instrumentation.context), null, context)
                    work.phone = PhoneModel.DROID
                    work.create("", false)
                    work.custom = true
                    work.prompt = "Make an expense tracker"
                    work.propose(false)
                    activity.setContent {
                        view = LocalView.current
                        val waiting = work.waiting
                        GeneratedScreen(work, false) {}
                        SideEffect { if (waiting) started.countDown() else cancelled.countDown() }
                    }
                }
            }
            monitor.addLifecycleCallback(callback)
            try {
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    assertTrue("request did not render", started.await(10, TimeUnit.SECONDS))
                    scenario.onActivity { assertTrue("pending request must keep display awake", view.keepScreenOn) }
                    scenario.onActivity { work.cancelRequest() }
                    assertTrue("cancellation did not render", cancelled.await(10, TimeUnit.SECONDS))
                    scenario.onActivity { assertFalse("cancelled request must release display", view.keepScreenOn) }
                }
            } finally {
                monitor.removeLifecycleCallback(callback)
                scope.coroutineContext[Job]?.cancel()
            }
        }
    }
}
