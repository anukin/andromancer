package dev.andromancer.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import androidx.core.graphics.createBitmap

internal const val SHORTCUT_UNAVAILABLE = "This shortcut is unavailable. Open the app from My apps."
internal const val PIN_UNSUPPORTED = "Your current launcher doesn’t support pinning. You can still open this app here."
internal const val PIN_FAILED = "Couldn’t request a shortcut. Try again from this app."
internal const val ALREADY_PINNED = "This app already has a shortcut. Remove its icon from Home before pinning it again."
private const val OPEN_SAVED = "dev.andromancer.launcher.OPEN_SAVED"
private const val TARGET = "saved_app_key"
private val shortcutKey = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")

/** Distinct taps on the same icon must produce distinct events. Ignore ordinary launches and recents. */
internal class ShortcutLaunch private constructor(val key: String?) : HomeLaunch {
    companion object {
        fun from(intent: Intent): ShortcutLaunch? {
            if (intent.action != OPEN_SAVED || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) {
                return null
            }
            // The launch activity is exported. Accept no commands, app names, row IDs, URLs or grants.
            val key = try {
                if (intent.data != null || intent.clipData != null || intent.selector != null ||
                    intent.extras?.keySet() != setOf(TARGET)) null
                else intent.getStringExtra(TARGET)?.takeIf { shortcutKey.matches(it) }
            } catch (_: RuntimeException) { null }
            return ShortcutLaunch(key)
        }
    }
}

internal fun shortcutLabel(title: String): String {
    val label = title.take(25).dropLastWhile { it.isHighSurrogate() }.trim()
    return label.takeIf { it.isDisplayText(25) } ?: "My app"
}

// The image derives exclusively from the reviewed public label, even for a sensitive tracker.
internal fun shortcutIcon(label: String): Bitmap = createBitmap(216, 216).also { bitmap ->
    val canvas = Canvas(bitmap)
    val colors = intArrayOf(0xffc3f8ab.toInt(), 0xffabe4ee.toInt(), 0xffffd4ad.toInt(), 0xffd6c9ff.toInt())
    canvas.drawColor(colors[label.hashCode().ushr(1) % colors.size])
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xff14272c.toInt()
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        textSize = 88f
    }
    val glyph = label.codePoints().filter { Character.isLetterOrDigit(it) }.findFirst().orElse('A'.code)
    val letter = String(Character.toChars(Character.toUpperCase(glyph)))
    canvas.drawText(letter, 108f, 108f - (paint.ascent() + paint.descent()) / 2, paint)
}

internal fun savedShortcut(context: Context, activity: ComponentName, key: String, label: String): ShortcutInfo {
    require(activity.packageName == context.packageName && shortcutKey.matches(key) && label.isDisplayText(25))
    val intent = Intent(OPEN_SAVED).setComponent(activity)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(TARGET, key)
    return ShortcutInfo.Builder(context, key).setActivity(activity)
        .setShortLabel(label).setIcon(Icon.createWithAdaptiveBitmap(shortcutIcon(label)))
        .setIntent(intent).build()
}

internal fun Context.hasSavedShortcut(key: String): Boolean = try {
    getSystemService(ShortcutManager::class.java)?.pinnedShortcuts?.any { it.id == key && it.isEnabled } == true
} catch (_: RuntimeException) {
    false
}

internal fun Context.disableSavedShortcut(key: String) {
    check(shortcutKey.matches(key))
    checkNotNull(getSystemService(ShortcutManager::class.java))
        .disableShortcuts(listOf(key), "This saved app was deleted. You can remove this shortcut.")
}
