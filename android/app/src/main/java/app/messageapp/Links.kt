package app.messageapp

/** Web addresses in a text. */
object Links {
    private val address = Regex("""(?<![\p{L}\p{N}@./])(?:https?://|www\.)[^\s<>"“”«»•\u2063]+""", RegexOption.IGNORE_CASE)

    /** Leaves out the full stop or bracket that ends the sentence, not the address. */
    fun find(text: String): List<Span> = address.findAll(text).mapNotNull { m ->
        var end = m.range.last + 1
        while (end > m.range.first) {
            val c = text[end - 1]
            val link = text.substring(m.range.first, end)
            if (c in ".,;:!?'’*_" || (c == ')' && link.count { it == ')' } > link.count { it == '(' }) || (c == ']' && '[' !in link)) end-- else break
        }
        val rest = text.substring(m.range.first, end).replace(Regex("^https?://", RegexOption.IGNORE_CASE), "")
        if (rest.substringBefore('/').removePrefix("www.").any { it.isLetterOrDigit() }) Span(m.range.first, end) else null
    }.toList()

    /** Without the links that go on into text that is still hidden. */
    fun find(text: String, closed: List<Span>) = find(text).filter { l -> closed.none { it.start <= l.end && it.end >= l.start } }

    fun target(link: String) = if (link.startsWith("www.", true)) "https://$link" else link
}
