package dev.andromancer.launcher

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*

/** An ordinary foreground app. No Android app catalog, Home role, or report scheduler. */
class PersonalActivity : ComponentActivity() {
    private var shortcut by mutableStateOf<HomeLaunch?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) shortcut = ShortcutLaunch.from(intent) ?: personalWidgets?.launch(intent)
        val bar = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bar, navigationBarStyle = bar)
        setContent { Launcher(lifecycle, shortcut = shortcut, widgets = personalWidgets) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        shortcut = ShortcutLaunch.from(intent) ?: personalWidgets?.launch(intent)
    }
}
