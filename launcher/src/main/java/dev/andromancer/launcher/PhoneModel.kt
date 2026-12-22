package dev.andromancer.launcher

import android.content.Context
import java.io.File
import java.util.Locale
import kotlin.math.ceil

/** These coordinates identify immutable public weights. Never derive a URL or path from a request. */
internal data class HubFile(val repo: String, val revision: String, val artifact: String) {
    val url get() = "https://huggingface.co/$repo/resolve/$revision/$artifact?download=true"
}

private enum class ModelFamily { DROID, QWEN }

/** Enum names and private filenames survive updates. The original 8B import has different bytes. */
internal enum class PhoneModel(
    val label: String, val filename: String, val size: Long, val sha: String,
    private val family: ModelFamily, val source: HubFile?,
) {
    DROID("DroidSenior 7B", "droidsenior.gguf", 4_683_075_232L,
        "c845ca47ae3b2c6e61969b279e6ae7f04622b27d66e6e1a0d32fc79679b59e14",
        ModelFamily.DROID, HubFile("mradermacher/DroidSenior-7B-v3-GGUF",
            "fc32daee8f8d0351e02515bca4b0404abc5a880d", "DroidSenior-7B-v3.Q4_K_M.gguf")),
    QWEN3("Qwen3 8B", "qwen3-8b.gguf", 5_225_374_496L,
        "a3de86cd1c132c822487ededd47a324c50491393e6565cd14bafa40d0b8e686f",
        ModelFamily.QWEN, null),
    QWEN3_1_7B("Qwen3 1.7B", "qwen3-1.7b.gguf", 1_282_439_264L,
        "d2387ca2dbfee2ffabce7120d3770dadca0b293052bc2f0e138fdc940d9bc7b5",
        ModelFamily.QWEN, HubFile("ggml-org/Qwen3-1.7B-GGUF",
            "daeb8e2d528a760970442092f6bf1e55c3b659eb", "Qwen3-1.7B-Q4_K_M.gguf")),
    QWEN3_4B("Qwen3 4B", "qwen3-4b.gguf", 2_497_280_256L,
        "7485fe6f11af29433bc51cab58009521f205840f5b4ae3a32fa7f92e8534fdf5",
        ModelFamily.QWEN, HubFile("Qwen/Qwen3-4B-GGUF",
            "bc640142c66e1fdd12af0bd68f40445458f3869b", "Qwen3-4B-Q4_K_M.gguf")),
    QWEN3_8B_HF("Qwen3 8B · HF", "qwen3-8b-hf.gguf", 5_027_783_488L,
        "d98cdcbd03e17ce47681435b5150e34c1417f50b5c0019dd560e4882c5745785",
        ModelFamily.QWEN, HubFile("Qwen/Qwen3-8B-GGUF",
            "7c41481f57cb95916b40956ab2f0b139b296d974", "Qwen3-8B-Q4_K_M.gguf"));

    companion object {
        val enabled: List<PhoneModel> = if (BuildConfig.QWEN_TRIAL) entries else listOf(DROID)
        val downloads get() = enabled.filter { it.source != null }.sortedBy { it.size }
    }

    val isQwen get() = family == ModelFamily.QWEN
    val sizeLabel get() = String.format(Locale.ROOT, "%.2f GB", size / 1e9)
    val importBytes get() = size + 512L * 1024 * 1024
    val spaceLabel get() = String.format(Locale.ROOT, "%.1f GB", ceil(importBytes / 1e8) / 10)

    fun file(context: Context): File {
        require(this in enabled) { "This build does not include $label." }
        return File(context.filesDir, filename)
    }

    // A listing is only a hint. The inference path rechecks every byte on the opened descriptor.
    fun isPresent(context: Context) = file(context).let { it.isFile && it.length() == size }

    fun customDesignPrompt(message: String) =
        formPrompt(message, if (isQwen) phoneCatalogInstructions(message) else PHONE_FORM_INSTRUCTIONS)

    fun assistantPrompt(prompt: String) = if (isQwen) prompt + "<think>\n\n</think>\n\n" else prompt
}
