package dev.andromancer.launcher

/** Only resolve collisions for which the description or a typed field supplies the answer. */
internal fun BusinessPlanner.review(raw: String): BusinessDraft {
    val proposed = interpret(raw)
    val provided = setOf("status", "date") + (brief.calculation?.fields ?: proposed.price.fields) +
        if (brief.policy.hasRule) setOf("net") else emptySet()
    // Validate before any replacement. Hiding a forbidden suggestion is not a successful repair.
    proposed.checkTextFields(provided)
    val covered = if (brief.invoices) provided + setOf("invoice", "invoices") else provided
    val room = MAX_FIELDS - 1 - provided.size
    require(room >= 0) { "Use fewer numeric fields for this calculation." }
    val changes = mutableListOf<String>()
    val grouping = businessDimension.findAll(brief.request.lowercase()).map { it.groupValues[1] }.toSet()
    require(grouping.size <= 1) { "Choose one field for the breakdown." }
    val dimension = grouping.singleOrNull()
    // A full price rule can leave room for just one text field. Prefer the model's useful
    // second suggestion over discarding it while introducing a generic description.
    val promoted = proposed.extra?.takeIf {
        proposed.label in covered && it !in covered && dimension == null && room == 0
    }
    val label = when {
        dimension != null && dimension !in listOf(proposed.label, proposed.extra) -> {
            changes += "Used $dimension as the entry label for your breakdown."
            dimension
        }
        promoted != null -> {
            changes += "Used $promoted as the entry label because ${proposed.label} is already included."
            promoted
        }
        proposed.label in covered -> {
            changes += "Used a description because ${proposed.label} is already included."
            "description"
        }
        else -> proposed.label
    }
    val extra = proposed.extra?.takeUnless { it == promoted }?.let {
        when {
            it in covered && it !in provided -> {
                changes += "Left out the $it field because the Invoices screen already tracks it."
                null
            }
            it in provided || it == label -> {
                changes += "Kept one $it field instead of a duplicate."
                null
            }
            room == 0 -> {
                if (it != dimension) changes += "Left out the suggested $it field so the pricing rule fits."
                null
            }
            else -> it
        }
    }
    // A requested dimension can be the proposed extra in a full schema.
    val first = if (dimension != null && dimension != extra && dimension != label) {
        changes += "Used $dimension for your breakdown."
        dimension
    } else label
    val corrected = proposed.copy(label = first, extra = extra)
    return BusinessDraft(brief.design(corrected), true, brief.policy.confirmEligibility, changes.toList())
}
