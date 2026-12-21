package dev.andromancer.launcher

import android.view.View
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class GenerationDisplayLifecycleTest {
    @Test fun overlappingRequestsRespectPauseDisposalAndExistingScreenPolicy() {
        val phase = mutableIntStateOf(0)
        val rendered = Array(5) { CountDownLatch(1) }
        lateinit var view: View
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    view = LocalView.current
                    val step = phase.intValue
                    GenerationDisplay(step == 0 || step == 3)
                    GenerationDisplay(step == 0 || step == 1)
                    SideEffect { rendered[step].countDown() }
                }
            }
            fun expect(step: Int, awake: Boolean) {
                scenario.onActivity { phase.intValue = step }
                assertTrue("phase $step did not render", rendered[step].await(10, TimeUnit.SECONDS))
                scenario.onActivity { assertEquals("phase $step", awake, view.keepScreenOn) }
            }
            expect(0, true)
            expect(1, true)
            scenario.moveToState(Lifecycle.State.STARTED)
            scenario.onActivity { assertFalse("pause should release the display", view.keepScreenOn) }
            scenario.moveToState(Lifecycle.State.RESUMED)
            scenario.onActivity { assertTrue("resumed active task", view.keepScreenOn) }
            expect(2, false)
            scenario.onActivity { view.keepScreenOn = true }
            expect(3, true)
            expect(4, true)
            scenario.onActivity { view.keepScreenOn = false }
        }
    }
}
