package persona.platform.control

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.platform.control.protocol.ControlCallParser
import persona.platform.control.protocol.ControlOp
import persona.platform.control.protocol.ControlParseException
import persona.platform.control.protocol.ControlProtocol

class ControlProtocolTest {

    private fun msg(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject =
        buildJsonObject(block)

    @Test fun parsesEveryOp() {
        for (op in ControlOp.entries) {
            val call = ControlCallParser.parse(msg {
                put("type", "control_call"); put("call_id", "abc12345"); put("op", op.wire)
            })
            assertEquals(op, call?.op)
            assertEquals("abc12345", call?.callId)
        }
    }

    @Test fun ignoresUnrelatedMessages() {
        assertNull(ControlCallParser.parse(msg { put("type", "tool_call"); put("call_id", "x") }))
        assertNull(ControlCallParser.parse(msg { put("type", "control_result") }))
    }

    @Test fun missingCallIdIsInvalid() {
        assertThrows(ControlParseException::class.java) {
            ControlCallParser.parse(msg { put("type", "control_call"); put("op", "status") })
        }
    }

    @Test fun unknownOpIsInvalid() {
        assertThrows(ControlParseException::class.java) {
            ControlCallParser.parse(msg {
                put("type", "control_call"); put("call_id", "c1"); put("op", "frobnicate")
            })
        }
    }

    @Test fun argsMustBeObject() {
        assertThrows(ControlParseException::class.java) {
            ControlCallParser.parse(msg {
                put("type", "control_call"); put("call_id", "c1"); put("op", "look")
                put("args", "nope")
            })
        }
    }

    @Test fun missingArgsDefaultsToEmpty() {
        val call = ControlCallParser.parse(msg {
            put("type", "control_call"); put("call_id", "c1"); put("op", "status")
        })
        assertNotNull(call)
        assertTrue(call!!.args.isEmpty())
    }

    @Test fun lookOptionsDefaultsAndOverrides() {
        val call = ControlCallParser.parse(msg {
            put("type", "control_call"); put("call_id", "c1"); put("op", "look")
        })!!
        val opts = ControlCallParser.lookOptions(call.args)
        assertTrue(opts.screenshot)
        assertTrue(opts.tree)
        assertEquals(2000, opts.maxNodes)
        assertFalse(opts.includeInvisible)

        val custom = ControlCallParser.lookOptions(buildJsonObject {
            put("screenshot", false); put("tree", false); put("max_nodes", 50)
        })
        assertFalse(custom.screenshot)
        assertEquals(50, custom.maxNodes)
    }

    @Test fun doStepRequiresActionAndValidatesCoordinates() {
        assertThrows(ControlParseException::class.java) {
            ControlCallParser.steps(buildJsonObject { put("step", buildJsonObject { }) })
        }
        assertThrows(ControlParseException::class.java) {
            ControlCallParser.steps(buildJsonObject {
                put("step", buildJsonObject { put("action", "tap_point"); put("x", 10) })
            })
        }
        val steps = ControlCallParser.steps(buildJsonObject {
            put("step", buildJsonObject {
                put("action", "tap_point"); put("x", 100); put("y", 200)
            })
        })
        assertEquals(1, steps.size)
        assertEquals(100, steps.first().x)
    }

    @Test fun setTextRequiresTextAndKeepsUtf8() {
        assertThrows(ControlParseException::class.java) {
            ControlCallParser.steps(buildJsonObject {
                put("step", buildJsonObject { put("action", "set_text") })
            })
        }
        val text = "二手 iPhone 😀"
        val steps = ControlCallParser.steps(buildJsonObject {
            put("step", buildJsonObject { put("action", "set_text"); put("text", text) })
        })
        assertEquals(text, steps.first().text)
    }

    @Test fun keyRejectsUnknownKeys() {
        assertThrows(ControlParseException::class.java) {
            ControlCallParser.steps(buildJsonObject {
                put("step", buildJsonObject { put("action", "key"); put("key", "volume_up") })
            })
        }
        for (key in listOf("back", "home", "recents", "notifications", "quick_settings")) {
            val steps = ControlCallParser.steps(buildJsonObject {
                put("step", buildJsonObject { put("action", "key"); put("key", key) })
            })
            assertEquals(key, steps.first().key)
        }
    }

    @Test fun waitIsBoundedToTenSeconds() {
        assertThrows(ControlParseException::class.java) {
            ControlCallParser.steps(buildJsonObject {
                put("step", buildJsonObject { put("action", "wait"); put("ms", 10_001) })
            })
        }
        val ok = ControlCallParser.steps(buildJsonObject {
            put("step", buildJsonObject { put("action", "wait"); put("ms", 10_000) })
        })
        assertEquals(10_000L, ok.first().ms)
    }

    @Test fun unknownApprovalFieldsAreIgnoredNotAuthorized() {
        // The parser keeps unknown fields in args; the runtime never reads approved/allow/remember
        // as consent. Here we only assert they parse without granting anything.
        val call = ControlCallParser.parse(msg {
            put("type", "control_call"); put("call_id", "c1"); put("op", "do")
            put("args", buildJsonObject {
                put("approved", true)
                put("allow", true)
                put("remember", true)
                put("step", buildJsonObject { put("action", "key"); put("key", "back") })
            })
        })!!
        assertTrue(call.args.containsKey("approved"))
        assertEquals("back", ControlCallParser.steps(call.args).first().key)
    }

    @Test fun deadlineParsed() {
        val call = ControlCallParser.parse(msg {
            put("type", "control_call"); put("call_id", "c1"); put("op", "status")
            put("deadline_ms", 12345L)
        })!!
        assertEquals(12345L, call.deadlineMs)
    }

    @Test fun protocolFeatureNameIsStable() {
        assertEquals("android_control_v1", ControlProtocol.FEATURE)
    }

    private fun assertFalse(value: Boolean) = org.junit.Assert.assertFalse(value)
}
