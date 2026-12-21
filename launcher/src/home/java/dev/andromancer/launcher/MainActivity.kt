package dev.andromancer.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*

class MainActivity : ComponentActivity() {
    private val catalog by lazy { AppCatalog(this) }
    private val reports by lazy { schedules(this) }
    private var apps by mutableStateOf<List<AppEntry>?>(null)
    private var defaultHome by mutableStateOf(false)
    private var homePress by mutableIntStateOf(0)
    private var shortcut by mutableStateOf<ShortcutLaunch?>(null)
    private var refresh: Job? = null
    private val packages = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = loadApps()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) shortcut = ShortcutLaunch.from(intent)
        val bar = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bar, navigationBarStyle = bar)
        setContent { Launcher(lifecycle, catalog, apps, defaultHome, homePress, reports, shortcut) }
    }

    private fun loadApps() {
        refresh?.cancel()
        refresh = lifecycleScope.launch {
            apps = withContext(Dispatchers.IO) { catalog.installed() }
        }
    }

    override fun onResume() {
        super.onResume()
        defaultHome = catalog.isHome()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, packages, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        loadApps()
    }

    override fun onPause() {
        unregisterReceiver(packages)
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        shortcut = ShortcutLaunch.from(intent)
        if (shortcut == null) homePress++
    }
}
