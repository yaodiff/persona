package persona.platform.control.tree

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Reads the current accessibility windows into plain [RawNode] trees.
 *
 * Iterative DFS (Gate 0 lesson: recursive tree walks overflow the stack on deep third-party
 * trees). Every non-root node obtained through [AccessibilityNodeInfo.getChild] is recycled as
 * soon as its own properties and children have been read; the root is recycled by the caller that
 * obtained it from the window / active-window API. No Android node instance escapes this class.
 */
class AccessibilityTreeReader(private val service: AccessibilityService) {

    /**
     * @param includeInvisible when false, windows/roots that are not visible to the user are skipped.
     * @return roots in window order plus the focused/active package when known.
     */
    fun read(includeInvisible: Boolean = false): RawTree {
        val roots = mutableListOf<RawNode>()
        var packageName: String? = null

        val windows = runCatching { service.windows }.getOrNull().orEmpty()
        if (windows.isNotEmpty()) {
            for (window in windows) {
                val root = runCatching { window.root }.getOrNull() ?: continue
                try {
                    if (!includeInvisible && !root.isVisibleToUser) continue
                    packageName = packageName ?: root.packageName?.toString()
                    roots.add(toRawTree(root, recycleRoot = false))
                } finally {
                    recycleQuietly(root)
                }
            }
        }
        if (roots.isEmpty()) {
            // Some ROMs expose no window list for a service subscribed only to content events;
            // rootInActiveWindow is the documented fallback.
            val active = runCatching { service.rootInActiveWindow }.getOrNull()
            if (active != null) {
                try {
                    if (includeInvisible || active.isVisibleToUser) {
                        packageName = active.packageName?.toString()
                        roots.add(toRawTree(active, recycleRoot = false))
                    }
                } finally {
                    recycleQuietly(active)
                }
            }
        }
        return RawTree(roots, packageName)
    }

    /**
     * Builds the raw tree rooted at [root]. The root instance is never recycled here: the caller
     * owns it (window roots and rootInActiveWindow are both system-obtained and must be recycled
     * by their owner).
     */
    fun toRawTree(root: AccessibilityNodeInfo, recycleRoot: Boolean = false): RawNode {
        data class Frame(val info: AccessibilityNodeInfo, val parent: Builder?)

        val rootBuilder = Builder(root.toRaw())
        val stack = ArrayDeque<Frame>()
        stack.addLast(Frame(root, null))
        while (stack.isNotEmpty()) {
            val frame = stack.removeLast()
            val info = frame.info
            // The builder for this node: the root uses rootBuilder; every other node was created
            // when its parent was expanded and stored via the frame below. We attach children here.
            val builder = frame.parent?.let { it } ?: rootBuilder
            // Fetch children before recycling `info`; each child is an independent obtained instance.
            val childInfos = ArrayList<AccessibilityNodeInfo>(info.childCount)
            for (i in 0 until info.childCount) {
                val child = runCatching { info.getChild(i) }.getOrNull() ?: continue
                childInfos.add(child)
            }
            // This node's own properties were read when its builder was created (at push time for
            // children). Recycle it now that its children are fetched.
            if (info !== root || recycleRoot) recycleQuietly(info)
            // Push reversed so pop order matches screen/read order. Builders are attached to the
            // parent in pop order, which is the correct order.
            for (i in childInfos.lastIndex downTo 0) {
                val child = childInfos[i]
                val childBuilder = Builder(child.toRaw())
                builder.children.add(childBuilder)
                stack.addLast(Frame(child, childBuilder))
            }
        }
        return rootBuilder.build()
    }

    private class Builder(private val template: RawNode) {
        val children = mutableListOf<Builder>()
        fun build(): RawNode = template.copy(children = children.map { it.build() })
    }

    /**
     * Runs [block] on the node whose normalized pre-order id is [id], using the same visibility
     * pruning, depth cap and ordering as [WindowTreeNormalizer]. The node is alive only during
     * [block] (actions run synchronously inside it). Returns null when no node matches.
     */
    fun <T> withNodeAtId(
        id: Int,
        maxDepth: Int = 60,
        includeInvisible: Boolean = false,
        block: (AccessibilityNodeInfo) -> T,
    ): T? {
        val counter = intArrayOf(0)
        val windows = runCatching { service.windows }.getOrNull().orEmpty()
        if (windows.isEmpty()) {
            val active = runCatching { service.rootInActiveWindow }.getOrNull()
            if (active != null) {
                try {
                    return walkForId(active, id, maxDepth, includeInvisible, counter, block)
                } finally {
                    recycleQuietly(active)
                }
            }
            return null
        }
        for (window in windows) {
            val root = runCatching { window.root }.getOrNull() ?: continue
            try {
                val found = walkForId(root, id, maxDepth, includeInvisible, counter, block)
                if (found != null) return found
            } finally {
                recycleQuietly(root)
            }
        }
        return null
    }

    /** Iterative DFS matching the normalizer's id assignment across all roots (shared counter). */
    private fun <T> walkForId(
        root: AccessibilityNodeInfo,
        targetId: Int,
        maxDepth: Int,
        includeInvisible: Boolean,
        counter: IntArray,
        block: (AccessibilityNodeInfo) -> T,
    ): T? {
        data class Frame(val info: AccessibilityNodeInfo, val depth: Int, val isRoot: Boolean)
        val stack = ArrayDeque<Frame>()
        stack.addLast(Frame(root, 0, true))
        while (stack.isNotEmpty()) {
            val frame = stack.removeLast()
            val info = frame.info
            val visible = includeInvisible || info.isVisibleToUser
            if (!visible) {
                if (!frame.isRoot) recycleQuietly(info)
                continue
            }
            val currentId = counter[0]++
            if (currentId == targetId) {
                val result = block(info)
                // Drain/recycle queued obtained children; the matched node itself is owned here
                // unless it is the caller's root.
                stack.forEach { if (!it.isRoot) recycleQuietly(it.info) }
                stack.clear()
                if (!frame.isRoot) recycleQuietly(info)
                return result
            }
            if (frame.depth < maxDepth) {
                val children = ArrayList<AccessibilityNodeInfo>(info.childCount)
                for (i in 0 until info.childCount) {
                    val child = runCatching { info.getChild(i) }.getOrNull() ?: continue
                    children.add(child)
                }
                if (!frame.isRoot) recycleQuietly(info)
                for (i in children.lastIndex downTo 0) {
                    stack.addLast(Frame(children[i], frame.depth + 1, false))
                }
            } else if (!frame.isRoot) {
                recycleQuietly(info)
            }
        }
        return null
    }

    /** Finds the focused input node, else the first visible editable node; the caller recycles. */
    fun findEditableNode(): AccessibilityNodeInfo? {
        val focused = runCatching { service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        if (focused != null && focused.isEditable) return focused
        recycleQuietly(focused)
        val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return null
        try {
            return firstEditable(root)
        } finally {
            recycleQuietly(root)
        }
    }

    private fun firstEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var result: AccessibilityNodeInfo? = null
        data class Frame(val info: AccessibilityNodeInfo)
        val stack = ArrayDeque<Frame>()
        stack.addLast(Frame(root))
        while (stack.isNotEmpty()) {
            val info = stack.removeLast().info
            if (info.isEditable && info.isVisibleToUser) {
                result = AccessibilityNodeInfo.obtain(info)
                stack.forEach { recycleQuietly(it.info) }
                stack.clear()
                recycleQuietly(info)
                return result
            }
            val children = ArrayList<AccessibilityNodeInfo>(info.childCount)
            for (i in 0 until info.childCount) {
                val child = runCatching { info.getChild(i) }.getOrNull() ?: continue
                children.add(child)
            }
            recycleQuietly(info)
            for (i in children.lastIndex downTo 0) stack.addLast(Frame(children[i]))
        }
        return null
    }

    /** Finds the first visible scrollable node; returns an obtained copy the caller recycles. */
    fun findScrollableNode(): AccessibilityNodeInfo? {
        val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return null
        try {
            return firstScrollable(root)
        } finally {
            recycleQuietly(root)
        }
    }

    private fun firstScrollable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var result: AccessibilityNodeInfo? = null
        data class Frame(val info: AccessibilityNodeInfo)
        val stack = ArrayDeque<Frame>()
        stack.addLast(Frame(root))
        while (stack.isNotEmpty()) {
            val info = stack.removeLast().info
            if (info.isScrollable && info.isVisibleToUser) {
                result = AccessibilityNodeInfo.obtain(info)
                stack.forEach { recycleQuietly(it.info) }
                stack.clear()
                recycleQuietly(info)
                return result
            }
            val children = ArrayList<AccessibilityNodeInfo>(info.childCount)
            for (i in 0 until info.childCount) {
                val child = runCatching { info.getChild(i) }.getOrNull() ?: continue
                children.add(child)
            }
            recycleQuietly(info)
            for (i in children.lastIndex downTo 0) stack.addLast(Frame(children[i]))
        }
        return null
    }

    private fun AccessibilityNodeInfo.toRaw(): RawNode {
        val bounds = Rect()
        val _ = runCatching { getBoundsInScreen(bounds) }
        val actionIds = runCatching { actionList }.getOrNull()?.map { it.id }.orEmpty()
        return RawNode(
            className = className?.toString(),
            viewIdResourceName = viewIdResourceName,
            text = text?.toString(),
            contentDescription = contentDescription?.toString(),
            hintText = runCatching { hintText }.getOrNull()?.toString(),
            left = bounds.left,
            top = bounds.top,
            right = bounds.right,
            bottom = bounds.bottom,
            clickable = isClickable,
            longClickable = isLongClickable,
            editable = isEditable,
            checkable = isCheckable,
            checked = isChecked,
            focused = isFocused,
            selected = isSelected,
            enabled = isEnabled,
            visibleToUser = isVisibleToUser,
            password = isPassword,
            scrollable = isScrollable,
            actionIds = actionIds,
        )
    }

    companion object {
        fun recycleQuietly(node: AccessibilityNodeInfo?) {
            node?.let { val _ = runCatching { it.recycle() } }
        }
    }
}
