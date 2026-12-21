package dev.andromancer.launcher

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private data class SampleTrialCase(
    val name: String,
    val prompt: String,
    val previous: Definition?,
    val expected: Definition,
)

internal suspend fun sampleTrial(
    generate: suspend (String, Definition?) -> Definition,
    onStatus: (String) -> Unit,
): String {
    val counter = localDefinition("lap counter")
    val cases = listOf(
        SampleTrialCase("Lap counter", "Make a lap counter", null, counter),
        SampleTrialCase(
            "Undo last lap", "Add a button to undo the last lap", counter, localDefinition("Add undo", counter),
        ),
        SampleTrialCase("Shopping list", "Make a shopping list", null, localDefinition("shopping list")),
    )
    val lines = mutableListOf<String>()
    var passes = 0
    for (case in cases) {
        currentCoroutineContext().ensureActive()
        onStatus("Running ${case.name}…")
        val start = System.nanoTime()
        val prediction = generate(case.prompt, case.previous)
        val milliseconds = (System.nanoTime() - start) / 1_000_000
        currentCoroutineContext().ensureActive()
        val passed = prediction == case.expected && (case.previous == null ||
            applyAction(prediction, AppData(count = 2), "undo").count == 1)
        if (passed) passes++
        val result = if (passed) "Pass" else "Miss"
        lines += "${case.name} · $result · $milliseconds ms"
    }
    lines += "Trial complete · $passes/${cases.size}"
    return lines.joinToString("\n")
}
