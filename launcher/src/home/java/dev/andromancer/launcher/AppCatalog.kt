package dev.andromancer.launcher

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.provider.Settings
import androidx.core.graphics.createBitmap
import java.text.Collator
import kotlin.math.roundToInt

internal class AppCatalog(private val context: Context) : DeviceApps {
    private val packages = context.packageManager

    // Query the launcher filter even when checking one component. An explicit intent
    // alone could address an exported activity that never opted into the launcher.
    @Suppress("DEPRECATION") // The integer flags overload also works on Android 9–12.
    private fun entries(packageName: String? = null): List<AppEntry> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setPackage(packageName)
        return packages.queryIntentActivities(intent, 0).mapNotNull { result ->
            val info = result.activityInfo ?: return@mapNotNull null
            if (!info.exported || info.packageName == context.packageName) return@mapNotNull null
            val permission = info.permission
            if (!permission.isNullOrEmpty() &&
                context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED
            ) return@mapNotNull null
            val id = ComponentName(info.packageName, info.name).flattenToString()
            val label = fromAndroid(info.packageName) {
                result.loadLabel(packages).toString().trim().ifEmpty { info.packageName }
            }
            AppEntry(id, label)
        }.distinctBy { it.id }
    }

    /** Call off the UI thread, as both activity discovery and labels can require IPC. */
    fun installed(): List<AppEntry> = fromAndroid(emptyList()) {
        val locale = context.resources.configuration.locales[0]
        val labels = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
        entries().sortedWith(compareBy<AppEntry, String>(labels) { it.label }.thenBy { it.id })
    }

    /** Rasterize launcher icons off the UI thread, including adaptive and vector drawables. */
    override fun icon(app: AppEntry): Bitmap? = fromAndroid(null) {
        val component = ComponentName.unflattenFromString(app.id) ?: return@fromAndroid null
        val drawable = try {
            packages.getActivityIcon(component)
        } catch (_: PackageManager.NameNotFoundException) {
            return@fromAndroid null
        }
        val size = (56 * context.resources.displayMetrics.density).roundToInt().coerceIn(1, 224)
        val bitmap = createBitmap(size, size)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(Canvas(bitmap))
        bitmap
    }

    override fun launch(app: AppEntry): Boolean = fromAndroid(false) {
        val component = ComponentName.unflattenFromString(app.id) ?: return@fromAndroid false
        if (app !in entries(component.packageName)) return@fromAndroid false
        start(Intent.makeMainActivity(component).addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
    }

    override fun dialer(): Boolean = start(Intent(Intent.ACTION_DIAL))

    override fun settings(): Boolean = start(Intent(Settings.ACTION_SETTINGS))

    override fun homeSettings(): Boolean = start(Intent(Settings.ACTION_HOME_SETTINGS)) ||
        start(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) || settings()

    @Suppress("DEPRECATION")
    fun isHome(): Boolean = fromAndroid(false) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_HOME) == true
        } else {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            packages.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName == context.packageName
        }
    }

    private fun start(intent: Intent): Boolean = fromAndroid(false) {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }

    // Packages can disappear, be disabled or lose permission between discovery and use.
    private inline fun <T> fromAndroid(fallback: T, operation: () -> T): T =
        try {
            operation()
        } catch (_: RuntimeException) {
            fallback
        }
}
