package space.plany.pilot.core

data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
    val width get() = right - left
    val height get() = bottom - top
    fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
}

/** One line of the screen. Elements the agent can act on have an [id]; plain text has none. */
data class Element(
    val id: Int?,
    val role: String,
    val label: String,
    /** Resource id such as "send_button"; often the only clue to what an icon does. */
    val resourceName: String,
    val box: Box,
    val flags: Set<String> = emptySet(),
) {
    val isPassword get() = "password" in flags
    val isSearch get() = SEARCH.containsMatchIn("$label ${resourceName.replace('_', ' ')}")
    val name get() = label.ifBlank { resourceName }

    private companion object {
        // "Search" in English, then Hindi, Marathi, Bengali, Tamil, Telugu, Kannada, Malayalam, Gujarati, Punjabi and Odia.
        val SEARCH = Regex("""\b(search|find|url|address bar|query)|खोज|ढूंढ|ढूँढ|सर्च|शोधा|খুঁজ|খোঁজ|অনুসন্ধান|সার্চ|தேடு|தேடல்|వెతక|శోధ|""" +
            """ಹುಡುಕ|തിരയ|શોધ|ਖੋਜ|ଖୋଜ""", RegexOption.IGNORE_CASE)
    }
}

/**
 * What the agent sees. Coordinates are in screenshot pixels ([width] x [height]), not device
 * pixels, so a position read off the image means the same thing as one read from the text.
 */
class Screen(
    val app: String,
    val width: Int,
    val height: Int,
    val elements: List<Element>,
    val notes: List<String> = emptyList(),
    val jpeg: ByteArray? = null,
) {
    val isBlank get() = elements.isEmpty() && notes.isEmpty()

    fun byId(id: Int) = elements.firstOrNull { it.id == id }

    /** The smallest actionable element at a point. */
    fun at(x: Int, y: Int) = elements
        .filter { it.id != null && it.box.contains(x, y) && it.role != "scrollable" }
        .minByOrNull { it.box.width.toLong() * it.box.height }

    fun describe(): String = buildString {
        append("App: $app  Size: ${width}x$height\n")
        notes.forEach { append("Note: $it\n") }
        elements.take(MAX_LINES).forEach { e ->
            if (e.id != null) append("[${e.id}] ${e.role} ")
            append('"').append(e.name.replace('\n', ' ').take(MAX_LABEL)).append('"')
            if (e.flags.isNotEmpty()) append(e.flags.sorted().joinToString(",", " {", "}"))
            append(" @${e.box.centerX},${e.box.centerY}\n")
        }
        if (elements.size > MAX_LINES) append("(${elements.size - MAX_LINES} more not listed; scroll to reach them)\n")
        if (elements.isEmpty()) append("(no readable elements; use the screenshot and tap_xy)\n")
    }

    private companion object {
        const val MAX_LINES = 200
        const val MAX_LABEL = 160
    }
}
