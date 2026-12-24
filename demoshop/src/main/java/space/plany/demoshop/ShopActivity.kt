package space.plany.demoshop

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** A fake shop, so the agent can be tried out without spending money. Its buttons can be English or Hindi. */
class ShopActivity : Activity() {
    private val products = listOf(
        "Basmati rice 5kg" to 649, "Brown rice 1kg" to 140, "Toor dal 1kg" to 175,
        "Masala chai 250g" to 210, "Filter coffee 500g" to 340, "Olive oil 1L" to 899,
        "Almonds 500g" to 520, "Dark chocolate" to 180, "Peanut butter" to 299,
        "Oats 1kg" to 199, "Honey 500g" to 265, "Green tea" to 250,
    )
    private val cart = mutableListOf<Pair<String, Int>>()
    private var query = ""
    private var hindi: Boolean
        get() = getPreferences(MODE_PRIVATE).getBoolean("hindi", false)
        set(v) = getPreferences(MODE_PRIVATE).edit().putBoolean("hindi", v).apply()

    private fun t(english: String, inHindi: String) = if (hindi) inHindi else english

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        home()
    }

    private fun page(build: LinearLayout.() -> Unit) {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
            build()
        }
        setContentView(ScrollView(this).apply { addView(column) })
    }

    private fun LinearLayout.text(s: String, size: Float = 16f) =
        addView(TextView(context).apply { text = s; textSize = size; setPadding(0, 12, 0, 4) })

    private fun LinearLayout.button(s: String, onClick: () -> Unit) =
        addView(Button(context).apply { text = s; isAllCaps = false; setOnClickListener { onClick() } })

    private fun home(): Unit = page {
        button(if (hindi) "English" else "हिंदी") { hindi = !hindi; home() }
        addView(EditText(context).apply {
            hint = t("Search products", "सामान खोजें")
            setText(query)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { v, _, _ -> query = v.text.toString(); home(); true }
        })
        button(t("Cart (${cart.size})", "कार्ट (${cart.size})")) { cartPage() }
        val hits = products.filter { it.first.contains(query.trim(), ignoreCase = true) }
        if (hits.isEmpty()) text(t("No results for “$query”", "“$query” नहीं मिला"))
        for (p in hits) {
            text("${p.first}   ₹${p.second}", 18f)
            button(t("Add ${p.first}", "${p.first} कार्ट में जोड़ें")) { cart += p; home() }
        }
    }

    private fun cartPage(): Unit = page {
        text(t("Your cart", "आपका कार्ट"), 24f)
        cart.forEach { text("${it.first}   ₹${it.second}") }
        text(t("Total", "कुल") + " ₹${cart.sumOf { it.second }}", 20f)
        addView(EditText(context).apply {
            hint = t("Card PIN", "कार्ड पिन")
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        })
        button(t("Place order", "ऑर्डर करें")) { donePage() }
        button(t("Keep shopping", "और सामान देखें")) { home() }
    }

    private fun donePage(): Unit = page {
        text(t("Order placed", "ऑर्डर हो गया"), 24f)
        text(t("This is a demo. Nothing was bought.", "यह एक डेमो है। कुछ भी खरीदा नहीं गया।"))
        cart.clear()
        button(t("Back to shop", "वापस दुकान पर")) { query = ""; home() }
    }
}
