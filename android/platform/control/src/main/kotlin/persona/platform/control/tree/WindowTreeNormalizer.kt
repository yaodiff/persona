package persona.platform.control.tree

import persona.platform.control.protocol.ControlProtocol
import persona.platform.control.protocol.Frame
import persona.platform.control.protocol.NormalizedNode

/** Result of normalization: flat nodes in reading order plus the truncation flag. */
data class NormalizedTree(
    val nodes: List<NormalizedNode>,
    val truncated: Boolean,
)

/**
 * Pure normalization of [RawNode] trees into the contract's flat node list.
 *
 * - Iterative DFS (never recursive): Gate 0 found deep third-party trees overflowing the stack.
 * - IDs are pre-order indices; `parent` is the parent's index (-1 for roots); `depth` is 0-based.
 * - Password text is masked in both `value` and `label`, so the secret never reaches the JSON.
 * - Limits (node count / depth / text runes) only grow [truncated]; callers map it to the wire flag.
 */
object WindowTreeNormalizer {

    fun normalize(
        roots: List<RawNode>,
        maxNodes: Int = ControlProtocol.DEFAULT_MAX_NODES,
        maxDepth: Int = ControlProtocol.MAX_DEPTH,
        maxTextRunes: Int = ControlProtocol.MAX_TEXT_RUNES,
        includeInvisible: Boolean = false,
    ): NormalizedTree {
        val out = ArrayList<NormalizedNode>(minOf(maxNodes, 4096))
        var truncated = false

        data class Frame(val node: RawNode, val parent: Int, val depth: Int)

        // Stack of pending frames; roots and children are pushed reversed so pop order is reading
        // order (the first root/child is emitted first).
        val stack = ArrayDeque<Frame>()
        for (i in roots.lastIndex downTo 0) stack.addLast(Frame(roots[i], -1, 0))

        while (stack.isNotEmpty()) {
            if (out.size >= maxNodes) {
                truncated = true
                break
            }
            val frame = stack.removeLast()
            val node = frame.node
            if (!includeInvisible && !node.visibleToUser) continue

            val id = out.size
            out.add(toNode(node, id, frame.parent, frame.depth, maxTextRunes))

            if (frame.depth >= maxDepth) {
                if (node.children.any { it.visibleToUser || includeInvisible }) truncated = true
                continue
            }
            val visibleChildren = if (includeInvisible) node.children else node.children.filter { it.visibleToUser }
            // Reverse so the first child is popped first.
            for (i in visibleChildren.lastIndex downTo 0) {
                stack.addLast(Frame(visibleChildren[i], id, frame.depth + 1))
            }
        }
        // Anything left on the stack was dropped by the node cap.
        if (stack.isNotEmpty()) truncated = true
        return NormalizedTree(out, truncated)
    }

    internal fun toNode(
        node: RawNode,
        id: Int,
        parent: Int,
        depth: Int,
        maxTextRunes: Int,
    ): NormalizedNode {
        val role = roleOf(node)
        val isPassword = node.password
        val rawText = node.text.orEmpty()
        val clippedText = clipRunes(rawText, maxTextRunes)
        val contentDesc = clipRunes(node.contentDescription.orEmpty(), maxTextRunes)
        val hint = clipRunes(node.hintText.orEmpty(), maxTextRunes)

        // Label priority: contentDescription > text > hintText. For password nodes the raw text is
        // the secret itself and must never appear anywhere in the output, so it is skipped.
        val label = when {
            contentDesc.isNotEmpty() -> contentDesc
            !isPassword && clippedText.isNotEmpty() -> clippedText
            else -> hint
        }
        val value = when {
            isPassword -> PASSWORD_MASK
            else -> clippedText
        }
        val identifier = node.viewIdResourceName?.takeIf { it.isNotBlank() }
        val actions = node.actionIds.distinct().take(32)
        return NormalizedNode(
            id = id,
            parent = parent,
            depth = depth,
            role = role,
            className = node.className?.takeIf { it.isNotBlank() },
            identifier = identifier,
            label = label,
            value = value,
            frame = Frame(node.left, node.top, node.width, node.height),
            clickable = node.clickable,
            longClickable = node.longClickable,
            editable = node.editable,
            checkable = node.checkable,
            checked = node.checked,
            focused = node.focused,
            selected = node.selected,
            enabled = node.enabled,
            visible = node.visibleToUser,
            password = isPassword,
            scrollable = node.scrollable,
            actions = actions,
        )
    }

    /** Maps an Android class name + state to the contract's closed role set. */
    internal fun roleOf(node: RawNode): String {
        val name = node.className.orEmpty()
        val simple = name.substringAfterLast('.', name)
        // Order matters: compound buttons are subclasses of Button.
        return when {
            node.editable || simple.contains("EditText") -> "text_field"
            simple.contains("CheckBox") -> "checkbox"
            simple.contains("Switch") || simple == "ToggleButton" -> "switch"
            simple.contains("RadioButton") -> "radio"
            simple.contains("ImageButton") -> "image"
            simple.contains("ImageView") -> "image"
            simple.contains("Button") -> "button"
            simple.contains("RecyclerView") || simple.contains("ListView") -> "list"
            simple.contains("ScrollView") || simple.contains("NestedScrollView") -> "scroll_view"
            simple.contains("TabLayout") || simple.contains("TabWidget") || simple == "Tab" -> "tab"
            simple.contains("TextView") -> "text"
            node.scrollable -> "scroll_view"
            isContainer(simple) -> "container"
            else -> "unknown"
        }
    }

    private fun isContainer(simple: String): Boolean =
        simple == "View" || simple == "ViewGroup" || simple.endsWith("Layout") ||
            simple == "FrameLayout" || simple == "LinearLayout" || simple == "RelativeLayout" ||
            simple == "ConstraintLayout" || simple == "CoordinatorLayout" || simple == "FragmentContainerView"

    /** Truncates at [max] Unicode code points (not UTF-16 chars) so emoji stay intact-ish. */
    internal fun clipRunes(text: String, max: Int): String {
        if (max <= 0 || text.isEmpty()) return ""
        var count = 0
        var index = 0
        while (index < text.length) {
            val cp = text.codePointAt(index)
            count++
            if (count > max) return text.substring(0, index)
            index += Character.charCount(cp)
        }
        return text
    }

    const val PASSWORD_MASK = "(hidden)"
}
