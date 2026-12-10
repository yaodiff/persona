package persona.platform.control.tree

/**
 * Platform-neutral snapshot of one accessibility node. The Android reader builds these from
 * `AccessibilityNodeInfo`; normalization is pure and unit-tested against hand-built trees.
 *
 * Children are ordered in screen/read order. The reader must not keep Android node instances past
 * the extraction call.
 */
data class RawNode(
    val className: String? = null,
    val viewIdResourceName: String? = null,
    val text: String? = null,
    val contentDescription: String? = null,
    val hintText: String? = null,
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val editable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val focused: Boolean = false,
    val selected: Boolean = false,
    val enabled: Boolean = true,
    val visibleToUser: Boolean = true,
    val password: Boolean = false,
    val scrollable: Boolean = false,
    val actionIds: List<Int> = emptyList(),
    val children: List<RawNode> = emptyList(),
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

/** Flattened extraction result before normalization. */
data class RawTree(
    val roots: List<RawNode>,
    val packageName: String?,
)
