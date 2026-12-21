package dev.andromancer.launcher

import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable

internal sealed interface HomeLaunch
internal class WidgetLaunch(val key: String?) : HomeLaunch
internal const val WIDGET_UNAVAILABLE = "This widget is inactive. Open the saved app from My apps."

/** Only interactive Personal supplies the Android provider. Store work runs off the main thread. */
internal interface AppointmentWidgets {
    fun launch(intent: Intent): WidgetLaunch?
    fun open(context: Context, store: AppStore, launch: WidgetLaunch): SavedApp
    fun refresh(context: Context): Boolean

    @Composable
    fun Review(activity: ComponentActivity, work: Workspace, source: SavedDesign, close: () -> Unit)
}
