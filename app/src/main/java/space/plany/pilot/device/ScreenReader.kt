package space.plany.pilot.device

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import space.plany.pilot.core.Box
import space.plany.pilot.core.Element
import space.plany.pilot.core.Screen

/** Turns Android's accessibility tree into a compact [Screen], and remembers which node each number means. */
class ScreenReader(private val service: AccessibilityService) {
    /** Element number to the live node behind it, for the last [read]. */
    val nodes = HashMap<Int, AccessibilityNodeInfo>()

    private val elements = mutableListOf<Element>()
    private var scale = 1f
    private var bounds = Rect()

    /** [scale] converts device pixels to screenshot pixels. */
    fun read(display: Rect, scale: Float, jpeg: ByteArray?, extraNotes: List<String>): Screen {
        nodes.clear()
        elements.clear()
        this.scale = scale
        bounds = display

        val notes = extraNotes.toMutableList()
        val windows = service.windows
        val active = windows.firstOrNull { it.isActive && it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
        // The active window plus whatever sits on top of it (menus, suggestions). Anything below is covered.
        val visible = windows
            .filter { active == null || it.layer >= active.layer }
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION || it.type == AccessibilityWindowInfo.TYPE_SYSTEM }
            .filter { it.type != AccessibilityWindowInfo.TYPE_SYSTEM || it.isActive || heightOf(it) > display.height() / 3 }
            .sortedByDescending { it.layer }
        if (windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }) notes += "The keyboard is open."

        val roots = visible.mapNotNull { it.root }.ifEmpty { listOfNotNull(service.rootInActiveWindow) }
        val pkg = (active?.root ?: roots.firstOrNull())?.packageName?.toString().orEmpty()
        if (pkg == service.packageName) {
            // The agent has no business in its own settings.
            notes += "This is Pilot, the app you run in. Use open_app or press home."
        } else {
            roots.forEach { visit(it, 0) }
        }
        return Screen(
            app = label(pkg),
            width = (display.width() * scale).toInt(),
            height = (display.height() * scale).toInt(),
            elements = elements.toList(),
            notes = notes,
            jpeg = jpeg,
        )
    }

    private fun visit(node: AccessibilityNodeInfo, depth: Int) {
        if (depth > 60 || !node.isVisibleToUser) return
        val r = Rect().also(node::getBoundsInScreen)
        val onScreen = r.intersect(bounds)

        val actionable = node.isClickable || node.isLongClickable || node.isEditable || node.isCheckable
        var ownText = ownLabel(node)
        if (onScreen && (actionable || node.isScrollable || ownText.isNotEmpty())) {
            if (ownText.isEmpty() && actionable) ownText = childText(node)
            val duplicate = !actionable && !node.isScrollable && ownText.length > 1 &&
                elements.lastOrNull()?.let { it.id != null && it.label.contains(ownText) && it.box.contains(scaled(r).centerX, scaled(r).centerY) } == true
            if (!duplicate) {
                val id = if (actionable || node.isScrollable) nodes.size + 1 else null
                id?.let { nodes[it] = node }
                elements += Element(id, role(node, actionable), ownText, resourceName(node), scaled(r), flags(node))
            }
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it, depth + 1) }
    }

    /** The label [read] would give this node now; used to check it hasn't been reused for something else. */
    fun currentLabel(node: AccessibilityNodeInfo): String =
        ownLabel(node).ifEmpty { if (node.isScrollable && !node.isClickable) "" else childText(node) }

    private fun ownLabel(node: AccessibilityNodeInfo): String {
        if (node.isPassword) return (node.hintText ?: node.contentDescription ?: "").toString().trim()
        val text = node.text?.toString()?.trim().orEmpty()
        val description = node.contentDescription?.toString()?.trim().orEmpty()
        val hint = node.hintText?.toString()?.trim().orEmpty()
        return when {
            node.isEditable && node.isShowingHintText -> hint
            node.isEditable && hint.isNotEmpty() && text.isNotEmpty() -> "$hint: $text"
            text.isNotEmpty() -> text
            description.isNotEmpty() -> description
            else -> hint
        }
    }

    /** Text inside a clickable row, stopping at anything that is separately clickable. */
    private fun childText(node: AccessibilityNodeInfo): String {
        val parts = LinkedHashSet<String>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 8 || parts.size >= 8) return
            for (i in 0 until n.childCount) {
                val child = n.getChild(i) ?: continue
                if (!child.isVisibleToUser || child.isClickable || child.isEditable) continue
                ownLabel(child).takeIf { it.isNotEmpty() }?.let { parts += it }
                walk(child, depth + 1)
            }
        }
        walk(node, 0)
        return parts.joinToString(" · ")
    }

    private fun role(node: AccessibilityNodeInfo, actionable: Boolean): String {
        val cls = node.className?.toString().orEmpty().substringAfterLast('.')
        return when {
            node.isEditable -> "field"
            !actionable && node.isScrollable -> "scrollable"
            !actionable -> "text"
            cls.contains("Switch") || cls.contains("Toggle") -> "switch"
            cls.contains("CheckBox") -> "checkbox"
            cls.contains("RadioButton") -> "radio"
            cls.contains("Button") -> "button"
            cls.contains("Image") -> "icon"
            else -> "item"
        }
    }

    private fun flags(node: AccessibilityNodeInfo) = buildSet {
        if (node.isCheckable) add(if (node.isChecked) "checked" else "unchecked")
        if (node.isSelected) add("selected")
        if (node.isFocused) add("focused")
        if (!node.isEnabled) add("disabled")
        if (node.isPassword) add("password")
        if (node.isScrollable) add("scrollable")
    }

    private fun resourceName(node: AccessibilityNodeInfo) = node.viewIdResourceName?.substringAfterLast('/').orEmpty()

    private fun scaled(r: Rect) = Box(
        (r.left * scale).toInt(), (r.top * scale).toInt(), (r.right * scale).toInt(), (r.bottom * scale).toInt(),
    )

    private fun heightOf(w: AccessibilityWindowInfo) = Rect().also(w::getBoundsInScreen).height()

    private fun label(pkg: String): String = runCatching {
        val pm = service.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)
}
