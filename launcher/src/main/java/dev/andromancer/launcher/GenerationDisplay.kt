package dev.andromancer.launcher

import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.util.IdentityHashMap

// All acquisitions run on the UI thread. Preserve the original value until the last user releases it.
private object GenerationDisplayLease {
    private class Entry(val previous: Boolean, var count: Int)
    private val entries = IdentityHashMap<View, Entry>()

    fun acquire(view: View) {
        val entry = entries[view]
        if (entry == null) {
            entries[view] = Entry(view.keepScreenOn, 1)
            view.keepScreenOn = true
        } else entry.count++
    }

    fun release(view: View) {
        val entry = entries[view] ?: return
        if (--entry.count == 0) {
            entries.remove(view)
            view.keepScreenOn = entry.previous
        }
    }
}

@Composable
internal fun GenerationDisplay(active: Boolean) {
    if (!active) return
    val view = LocalView.current
    val lifecycle = (LocalActivity.current as? ComponentActivity)?.lifecycle ?: return
    DisposableEffect(view, lifecycle) {
        var held = false
        fun update() {
            val shouldHold = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (shouldHold && !held) { GenerationDisplayLease.acquire(view); held = true }
            if (!shouldHold && held) { GenerationDisplayLease.release(view); held = false }
        }
        val observer = LifecycleEventObserver { _, _ -> update() }
        lifecycle.addObserver(observer)
        update()
        onDispose {
            lifecycle.removeObserver(observer)
            if (held) GenerationDisplayLease.release(view)
        }
    }
}
