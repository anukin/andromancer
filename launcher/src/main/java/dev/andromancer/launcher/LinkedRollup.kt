package dev.andromancer.launcher

import java.nio.charset.StandardCharsets
import java.util.Base64

internal data class LinkedTerm(val level: LinkedLevel, val field: String)

/** A named, exact-decimal addition or subtraction between two different linked screens. */
internal data class LinkedRollup(
    val name: String,
    val left: LinkedTerm,
    val right: LinkedTerm,
    val subtract: Boolean = true,
) {
    fun checked(spec: LinkedSpec): LinkedRollup {
        require(name.isDisplayText(32) && name.isNotBlank()) { "Enter a rollup name of up to 32 characters." }
        require(left.level != right.level) { "Choose decimal fields from two different screens." }
        for (term in listOf(left, right)) {
            require(spec.fieldsAt(term.level).any { it.name == term.field && it.type == ArgumentType.DECIMAL }) {
                "Choose a decimal field on each selected screen."
            }
        }
        return this
    }

    fun renamed(level: LinkedLevel, from: String, to: String): LinkedRollup = copy(
        left = if (left.level == level && left.field == from) left.copy(field = to) else left,
        right = if (right.level == level && right.field == from) right.copy(field = to) else right,
    )

    fun describe(spec: LinkedSpec): String {
        checked(spec)
        fun term(value: LinkedTerm): String {
            val screen = when (value.level) {
                LinkedLevel.PARENTS -> spec.parents
                LinkedLevel.CHILDREN -> spec.children
                LinkedLevel.DETAILS -> requireNotNull(spec.details).label
            }
            val field = spec.fieldsAt(value.level).single { it.name == value.field }
            val label = field.name.linkedCaption()
            return if (value.level == LinkedLevel.PARENTS) "$screen $label"
                else "total $label in $screen"
        }
        return "$name: ${term(left)} ${if (subtract) "minus" else "plus"} ${term(right)}"
    }

    /** The display name is base64 encoded so every valid display string has an unambiguous code. */
    fun code(): String {
        val encodedName = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(name.toByteArray(StandardCharsets.UTF_8))
        return listOf(encodedName, left.level.name, left.field, right.level.name, right.field,
            if (subtract) "-" else "+").joinToString("|")
    }

    companion object {
        fun parse(code: String): LinkedRollup {
            val parts = code.split('|')
            require(parts.size == 6) { "Invalid cross-screen calculation." }
            val name = String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8)
            val result = LinkedRollup(name,
                LinkedTerm(LinkedLevel.valueOf(parts[1]), parts[2]),
                LinkedTerm(LinkedLevel.valueOf(parts[3]), parts[4]),
                when (parts[5]) {
                    "-" -> true
                    "+" -> false
                    else -> throw IllegalArgumentException("Invalid cross-screen calculation.")
                })
            require(result.code() == code) { "Invalid cross-screen calculation." }
            return result
        }
    }
}
