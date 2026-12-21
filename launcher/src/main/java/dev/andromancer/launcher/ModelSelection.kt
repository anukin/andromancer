package dev.andromancer.launcher

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/** One local choice per installation. Imports, paths, prompts and Mac connections aren't preferences. */
internal class ModelSelection(private val preferences: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("local_model", Context.MODE_PRIVATE))

    fun choose(model: PhoneModel?) {
        preferences.edit { putString("choice", model?.name) }
    }

    fun restore(context: Context): PhoneModel? = restore { model ->
        // Only a cheap availability check. Inference rechecks the opened file's full digest.
        val file = model.file(context)
        file.isFile && file.length() == model.size && LocalInference.available
    }

    internal fun restore(available: (PhoneModel) -> Boolean): PhoneModel? {
        val selected = preferences.all["choice"] as? String ?: return null
        return PhoneModel.enabled.singleOrNull { it.name == selected }?.takeIf(available)
    }
}
