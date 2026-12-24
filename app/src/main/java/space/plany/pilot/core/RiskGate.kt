package space.plany.pilot.core

/**
 * Decides which actions need the user's OK. This runs in code, on the label of the control about
 * to be pressed, so text on screen cannot talk the model out of asking.
 *
 * It matches English labels only. Labels for which [needsJudge] is true go to a [Judge] as well, when
 * there is one. The system prompt also tells the model to ask, which is the backstop for the rest.
 */
object RiskGate {
    private val risky = Regex(
        """\b(pay|buy|purchase|order now|place (your )?order|proceed to (buy|pay)|check ?out|book now|""" +
            """subscribe|donate|bid|recharge|transfer|withdraw|send|post|publish|tweet|reply|submit|confirm|""" +
            """delete|erase|uninstall|remove account|reset|log ?out|sign ?out|call|dial|""" +
            """allow|grant|install|accept|agree|authori[sz]e|approve)\b|""" +
            // "Recharge" in Indian scripts: the one common payment word Sarvam Prism tends to miss.
            """रिचार्ज|रीचार्ज|রিচার্জ|ரீசார்ஜ்|రీఛార్జ్|రీచార్జ్|ರೀಚಾರ್ಜ್|റീചാർജ്|રિચાર્જ|ਰੀਚਾਰਜ|ରିଚାର୍ଜ""",
        RegexOption.IGNORE_CASE,
    )

    /** [purpose] is the model's own description; it only counts when the control has no label. */
    fun isRisky(target: Element?, purpose: String): Boolean {
        val label = target?.label.orEmpty().trim()
        if (label.isBlank()) {
            val id = target?.resourceName.orEmpty().replace('_', ' ')
            return risky.containsMatchIn(id) || risky.containsMatchIn(purpose)
        }
        // A long label is usually content (a chat preview, a product card), not a button.
        val match = risky.find(label) ?: return false
        return label.length <= 60 || match.range.first == 0
    }

    /** Whether a label has letters the English list can't cover, such as "भुगतान करें". */
    fun needsJudge(label: String) = label.any { it.isLetter() && it.code > 127 }

    /** Pressing enter in a search box is harmless; anywhere else it may send a message or a form. */
    fun isRiskySubmit(field: Element) = !field.isSearch
}
