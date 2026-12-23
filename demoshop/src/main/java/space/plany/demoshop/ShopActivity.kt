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

/** A fake shop, so the agent can be tried out without spending money. */
class ShopActivity : Activity() {
    private val products = listOf(
        "Basmati rice 5kg" to 649, "Brown rice 1kg" to 140, "Toor dal 1kg" to 175,
        "Masala chai 250g" to 210, "Filter coffee 500g" to 340, "Olive oil 1L" to 899,
        "Almonds 500g" to 520, "Dark chocolate" to 180, "Peanut butter" to 299,
        "Oats 1kg" to 199, "Honey 500g" to 265, "Green tea" to 250,
    )
    private val cart = mutableListOf<Pair<String, Int>>()
    private var query = ""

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
        addView(EditText(context).apply {
            hint = "Search products"
            setText(query)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { v, _, _ -> query = v.text.toString(); home(); true }
        })
        button("Cart (${cart.size})") { cartPage() }
        val hits = products.filter { it.first.contains(query.trim(), ignoreCase = true) }
        if (hits.isEmpty()) text("No results for “$query”")
        for (p in hits) {
            text("${p.first}   ₹${p.second}", 18f)
            button("Add ${p.first}") { cart += p; home() }
        }
    }

    private fun cartPage(): Unit = page {
        text("Your cart", 24f)
        cart.forEach { text("${it.first}   ₹${it.second}") }
        text("Total ₹${cart.sumOf { it.second }}", 20f)
        addView(EditText(context).apply {
            hint = "Card PIN"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        })
        button("Place order") { donePage() }
        button("Keep shopping") { home() }
    }

    private fun donePage(): Unit = page {
        text("Order placed", 24f)
        text("This is a demo. Nothing was bought.")
        cart.clear()
        button("Back to shop") { query = ""; home() }
    }
}
