package persona.platform.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.platform.control.tree.RawNode
import persona.platform.control.tree.WindowTreeNormalizer

class WindowTreeNormalizerTest {

    private fun node(
        className: String? = "android.view.View",
        text: String? = null,
        desc: String? = null,
        hint: String? = null,
        id: String? = null,
        password: Boolean = false,
        editable: Boolean = false,
        clickable: Boolean = false,
        scrollable: Boolean = false,
        visible: Boolean = true,
        left: Int = 0, top: Int = 0, right: Int = 0, bottom: Int = 0,
        children: List<RawNode> = emptyList(),
    ) = RawNode(
        className = className, text = text, contentDescription = desc, hintText = hint,
        viewIdResourceName = id, password = password, editable = editable, clickable = clickable,
        scrollable = scrollable, visibleToUser = visible,
        left = left, top = top, right = right, bottom = bottom, children = children,
    )

    @Test fun mapsRoles() {
        val cases = listOf(
            "android.widget.Button" to "button",
            "android.widget.ImageButton" to "image",
            "android.widget.ImageView" to "image",
            "android.widget.EditText" to "text_field",
            "android.widget.CheckBox" to "checkbox",
            "android.widget.Switch" to "switch",
            "android.widget.SwitchCompat" to "switch",
            "android.widget.ToggleButton" to "switch",
            "android.widget.RadioButton" to "radio",
            "android.widget.TextView" to "text",
            "androidx.recyclerview.widget.RecyclerView" to "list",
            "android.widget.ListView" to "list",
            "android.widget.ScrollView" to "scroll_view",
            "android.widget.LinearLayout" to "container",
            "com.example.CustomWidget" to "unknown",
        )
        val tree = WindowTreeNormalizer.normalize(cases.map { (cn, _) -> node(className = cn) })
        cases.forEachIndexed { i, (_, role) -> assertEquals("case $i", role, tree.nodes[i].role) }
    }

    @Test fun labelPriorityDescriptionTextHint() {
        val both = node(className = "android.widget.TextView", text = "Text", desc = "Desc", hint = "Hint")
        assertEquals("Desc", WindowTreeNormalizer.normalize(listOf(both)).nodes[0].label)
        val textHint = node(className = "android.widget.EditText", text = "T", hint = "H")
        assertEquals("T", WindowTreeNormalizer.normalize(listOf(textHint)).nodes[0].label)
        val hintOnly = node(className = "android.widget.EditText", hint = "H")
        assertEquals("H", WindowTreeNormalizer.normalize(listOf(hintOnly)).nodes[0].label)
    }

    @Test fun passwordValueAndLabelAreMaskedAndSecretNeverAppears() {
        val secret = "p@ssw0rd-SECRET-9f3k"
        val pwd = node(
            className = "android.widget.EditText", text = secret, hint = "Password",
            password = true, editable = true,
        )
        val tree = WindowTreeNormalizer.normalize(listOf(pwd))
        val n = tree.nodes[0]
        assertEquals("(hidden)", n.value)
        assertTrue(n.password)
        // Label falls back to hint because the password text is never used as a label.
        assertEquals("Password", n.label)
        val json = persona.platform.control.protocol.ControlMessages.nodeJson(n).toString()
        assertFalse("secret leaked into JSON: $json", json.contains(secret))
        assertFalse(json.contains("p@ssw0rd"))
    }

    @Test fun identifierKeptVerbatimIncludingPackage() {
        val n = node(id = "com.example:id/ok")
        val normalized = WindowTreeNormalizer.normalize(listOf(n)).nodes[0]
        assertEquals("com.example:id/ok", normalized.identifier)
        val empty = node(id = "")
        assertEquals(null, WindowTreeNormalizer.normalize(listOf(empty)).nodes[0].identifier)
    }

    @Test fun frameComputedFromRect() {
        val n = node(left = 100, top = 200, right = 300, bottom = 280)
        val frame = WindowTreeNormalizer.normalize(listOf(n)).nodes[0].frame
        assertEquals(100, frame.x); assertEquals(200, frame.y)
        assertEquals(200, frame.w); assertEquals(80, frame.h)
    }

    @Test fun preOrderIdsParentAndDepth() {
        val root = node(children = listOf(
            node(className = "android.widget.Button"),
            node(className = "android.widget.LinearLayout", children = listOf(
                node(className = "android.widget.TextView"),
            )),
        ))
        val nodes = WindowTreeNormalizer.normalize(listOf(root)).nodes
        assertEquals(listOf(0, 1, 2, 3), nodes.map { it.id })
        assertEquals(-1, nodes[0].parent)
        assertEquals(0, nodes[0].depth)
        assertEquals(0, nodes[1].parent)
        assertEquals(1, nodes[1].depth)
        assertEquals(0, nodes[2].parent)
        assertEquals(1, nodes[2].depth)
        assertEquals(2, nodes[3].parent)
        assertEquals(2, nodes[3].depth)
    }

    @Test fun readingOrderIsScreenOrder() {
        val root = node(children = listOf(node(text = "first"), node(text = "second"), node(text = "third")))
        val texts = WindowTreeNormalizer.normalize(listOf(root)).nodes.map { it.label }
        assertEquals(listOf("", "first", "second", "third"), texts)
    }

    @Test fun invisibleNodesFilteredByDefaultButKeptOnRequest() {
        val root = node(children = listOf(node(text = "visible", visible = true), node(text = "hidden", visible = false)))
        val default = WindowTreeNormalizer.normalize(listOf(root))
        assertEquals(2, default.nodes.size) // root + visible child
        assertTrue(default.nodes.none { it.label == "hidden" })
        val all = WindowTreeNormalizer.normalize(listOf(root), includeInvisible = true)
        assertEquals(3, all.nodes.size)
    }

    @Test fun nodeCountLimitTruncates() {
        val many = List(50) { node(text = "n$it") }
        val tree = WindowTreeNormalizer.normalize(many, maxNodes = 10)
        assertEquals(10, tree.nodes.size)
        assertTrue(tree.truncated)
    }

    @Test fun depthLimitTruncates() {
        // Chain of 100 levels.
        var chain = node(text = "deep")
        repeat(100) { chain = node(className = "android.widget.LinearLayout", children = listOf(chain)) }
        val tree = WindowTreeNormalizer.normalize(listOf(chain), maxDepth = 5)
        assertTrue(tree.nodes.all { it.depth <= 5 })
        assertTrue(tree.truncated)
    }

    @Test fun textClippedToRunes() {
        val long = "a".repeat(500)
        val n = node(text = long)
        val normalized = WindowTreeNormalizer.normalize(listOf(n), maxTextRunes = 300).nodes[0]
        assertEquals(300, normalized.value.length)
    }

    @Test fun emojiCountedAsCodePointsNotUtf16() {
        val s = "😀".repeat(200) // 400 UTF-16 units, 200 code points
        val clipped = WindowTreeNormalizer.clipRunes(s, 100)
        assertEquals(100, clipped.codePointCount(0, clipped.length))
        assertTrue(clipped.contains("😀"))
    }

    @Test fun deepTreeOverThousandLevelsDoesNotOverflowStack() {
        // Build a 1500-level chain and normalize iteratively. Recursive implementation would stack
        // overflow on the JVM default stack; this must return.
        var chain = node(text = "leaf")
        repeat(1500) { chain = node(className = "android.widget.LinearLayout", children = listOf(chain)) }
        val tree = WindowTreeNormalizer.normalize(listOf(chain), maxDepth = 2000)
        assertEquals(1501, tree.nodes.size)
        assertFalse(tree.truncated)
        // IDs and parents remain consistent at the deepest level.
        val last = tree.nodes.last()
        assertEquals(1500, last.id)
        assertEquals(1499, last.parent)
        assertNotEquals(-1, last.parent)
    }

    @Test fun actionsDistinctAndCapped() {
        val n = node().copy(actionIds = listOf(16, 16, 21, 4096))
        val actions = WindowTreeNormalizer.normalize(listOf(n)).nodes[0].actions
        assertEquals(listOf(16, 21, 4096), actions)
    }
}
