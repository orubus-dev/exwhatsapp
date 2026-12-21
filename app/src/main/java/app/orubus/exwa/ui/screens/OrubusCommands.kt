package app.orubus.exwa.ui.screens

/** Parsed only from the user's submit event. Model output never becomes an instruction. */
internal sealed interface LocalCommand {
    data object Schedules : LocalCommand
    data object Access : LocalCommand
    data class Conversation(val name: String, val reply: Boolean, val body: String = "") : LocalCommand

    companion object {
        private val prefix = Regex("""(?i)^(?:orubus[, ]+)?(?:can you |could you )?(?:please )?""")
        private val schedules = Regex("""(?i)^(?:open|show|create|set up|add|make|edit|manage|schedule) (?:my |a |an |the )?(?:cron ?jobs?|automations?|schedules?|scheduled messages?)\b""")
        private val access = Regex("""(?i)^(?:be|become|open|show|enable|set up) (?:my |an? |the )?(?:ai )?account (?:manager|access|management)\b""")
        private val open = Regex("""(?i)^open (?:(?:the |my )?chat (?:with |for )?)?(.+?)(?:['’]s)?(?: chat| conversation)?$""")
        private val answer = Regex("""(?i)^reply (?:to )?(.+?)(?:(?:['’]s)? (?:last )?message)?(?:(?:\s*:\s*|,? (?:saying|with|tell (?:him|her|them)) )(.+))?$""")
        private val decoration = Regex("""[^\p{L}\p{N}\p{M}]+""")

        fun parse(input: String): LocalCommand? {
            val words = input.trim().takeIf { it.length in 1..4000 }?.replaceFirst(prefix, "") ?: return null
            if (schedules.containsMatchIn(words)) return Schedules
            if (access.containsMatchIn(words)) return Access
            open.matchEntire(words.trimEnd('.', '?'))?.let {
                return Conversation(it.groupValues[1].trim(), false)
            }
            answer.matchEntire(words)?.let {
                val name=it.groupValues[1].trim().trimEnd('.', '?')
                return Conversation(name, true, it.groupValues[2].trim().removeSurrounding("\""))
            }
            return null
        }

        private fun key(name: String) = name.lowercase().replace(decoration, " ").trim()
        fun score(name: String, request: Conversation): Int {
            val label=key(name)
            val target=key(request.name)
            return when {
                name.equals(request.name,true) -> 4
                target.isEmpty() || label.isEmpty() -> 0
                label == target -> 3
                request.reply && target == label+"s" -> 2
                label.startsWith("$target ") || request.reply && target.endsWith('s') &&
                    target.length>2 && label.startsWith(target.dropLast(1)+" ") -> 1
                else -> 0
            }
        }
    }
}
