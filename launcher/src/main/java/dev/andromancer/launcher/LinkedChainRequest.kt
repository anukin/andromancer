package dev.andromancer.launcher

private const val CHAIN_HINT = "Name three screens in order, then describe what each has and any per-screen totals."
private const val ATTACH_HINT = "Try “Add Invoices under Visits. Invoices have label and amount. Total amount per visit.”"

private val createChain = Regex(
    """^(?:(?:can|could|would) you )?(?:please,? )?(?:make|build|create|design|generate) (?:me )?(?:an? )?(?:linked )?app\b"""
)
private val addScreen = Regex("""^(?:(?:can|could|would) you )?(?:please,? )?add """)
private val addField = Regex("""^(?:(?:a|an) )?(?:[a-z]+ )?field\b""")
private val chainHead = Regex("""^(.{1,130}?) with (.{1,32}?), *(.{1,32}?),? and (.{1,32})$""")
private val attachHead = Regex("""^(.{1,32}?) under (.{1,32})$""")
private val screenLabel = Regex("""[a-z][a-z0-9 -]{0,31}""")
private val separator = Regex("""\b(?:and|or|with|have|under)\b""")
private val totalScope = Regex("""^(?:total|sum) .{1,60} per (.{1,32})$""")
private val extraAction = Regex("""\band (?:open|launch|run|remove|create|make|add|export|import)\b""")

private fun sentences(text: String) = text.trim().lowercase().replace(Regex("""\s+"""), " ")
    .removeSuffix(".").split(Regex("""\.(?= [a-z])""")).map { it.trim() }

private fun checkLabel(label: String) {
    require(screenLabel.matches(label) && !separator.containsMatchIn(label)) {
        "Use a short screen name without separators."
    }
}

private fun parsePair(head: String, parent: String, child: String, total: String?): Definition =
    requireNotNull(linkedRequest(listOfNotNull(head, parent, child, total).joinToString(". "))) { CHAIN_HINT }

/** Split a chain into two ordinary linked designs. Nothing is saved or inferred from app data. */
internal fun linkedChainRequest(text: String): Definition? {
    val parts = sentences(text)
    val heading = parts.first()
    val sections = parts.drop(1).count { " have " in it }
    val first = if (sections >= 3 && " app with " in heading) {
        val title = describedChainTitle(heading) ?: return null
        "make an app called $title with " + heading.substringAfter(" with ")
    } else heading
    if (!createChain.containsMatchIn(first)) return null
    val head = chainHead.matchEntire(first)
    // A single-screen prompt may list fields after “with”. Leave those prompts to the form parser.
    val labels = head?.groupValues?.drop(2).orEmpty()
    val likelyScreens = labels.size == 3 && labels.all { it.endsWith('s') } && labels.count(::isLikelyLinkedField) < 2
    val list = first.substringAfter(" with ", "")
    if (sections < 3 && (list.endsWith(" fields") || !likelyScreens && !(sections >= 1 && ',' in list))) return null
    require(text.trim().isDisplayText(512) && head != null && parts.size in 4..6) { CHAIN_HINT }
    require(parts.none { extraAction.containsMatchIn(it) }) { "Describe only the three screens and their totals." }
    val (prefix, parent, middle, detail) = head.destructured
    require(" with " !in prefix) { CHAIN_HINT }
    listOf(parent, middle, detail).forEach(::checkLabel)
    val totals = mutableMapOf<String, String>()
    for (sentence in parts.drop(4)) {
        val match = requireNotNull(totalScope.matchEntire(sentence)) { CHAIN_HINT }
        val key = linkedEntity(match.groupValues[1])
        require(listOf(parent, middle).count { linkedEntity(it) == key } == 1 && totals.put(key, sentence) == null) {
            "Give at most one total per first or second screen and name its scope."
        }
    }
    val outer = parsePair("$prefix with $parent and $middle", parts[1], parts[2], totals[linkedEntity(parent)])
    val inner = parsePair("$prefix with $middle and $detail", parts[2], parts[3], totals[linkedEntity(middle)])
    val spec = requireNotNull(outer.linked)
    val nested = requireNotNull(inner.linked)
    require(spec.children == nested.parents && spec.childFields == nested.parentFields) { CHAIN_HINT }
    return outer.editedLinkedDesign(LinkedEdit.Attach(LinkedDetails(nested.children, nested.childFields, nested.formula)))
}

/** Resolve “under” by the exact saved second-screen name, never by app title or row contents. */
internal fun linkedAttachment(spec: LinkedSpec, text: String): LinkedEdit.Attach? {
    val parts = sentences(text)
    val first = parts.first()
    if (!addScreen.containsMatchIn(first) || " under " !in first) return null
    val head = first.replaceFirst(addScreen, "")
    if (addField.containsMatchIn(head)) return null
    require(text.trim().isDisplayText(512) && parts.size in 2..3 && parts.none { extraAction.containsMatchIn(it) }) {
        ATTACH_HINT
    }
    require(spec.details == null) { "This app already has three screens." }
    val (detail, owner) = requireNotNull(attachHead.matchEntire(head)) { ATTACH_HINT }.destructured
    checkLabel(detail)
    checkLabel(owner)
    require(owner.equals(spec.children, ignoreCase = true)) { "Add the new screen under " + spec.children + "." }
    val pair = parsePair("Make a linked app called Example with $owner and $detail",
        "$owner have name", parts[1], parts.getOrNull(2))
    val parsed = requireNotNull(pair.linked)
    val addition = LinkedDetails(parsed.children, parsed.childFields, parsed.formula)
    spec.copy(details = addition).checked()
    return LinkedEdit.Attach(addition)
}
