package persona.core.hub

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiplexingMessageHandlerTest {
    private fun msg(type: String) = buildJsonObject { put("type", type) }

    @Test fun firstConsumerThatHandlesOwnsTheMessage() {
        val calls = mutableListOf<String>()
        val mux = MultiplexingMessageHandler(
            listOf(
                { m -> calls.add("phone:${m["type"]}"); m["type"]?.toString() == "\"tool_call\"" },
                { m -> calls.add("control:${m["type"]}"); m["type"]?.toString() == "\"control_call\"" },
            )
        )
        assertTrue(mux(msg("tool_call")))
        assertEquals(listOf("phone:\"tool_call\""), calls)
        assertTrue(mux(msg("control_call")))
        // The phone consumer is consulted first and declines; the control consumer then owns it.
        assertEquals(
            listOf("phone:\"tool_call\"", "phone:\"control_call\"", "control:\"control_call\""),
            calls,
        )
    }

    @Test fun declinesFallThroughToNextConsumer() {
        var controlGot = false
        val mux = MultiplexingMessageHandler(
            listOf(
                { false },
                { controlGot = true; true },
            )
        )
        assertTrue(mux(msg("whatever")))
        assertTrue(controlGot)
    }

    @Test fun allDeclineReturnsFalse() {
        val mux = MultiplexingMessageHandler(listOf({ false }, { false }))
        assertFalse(mux(msg("hello")))
    }

    @Test fun throwingConsumerDoesNotBreakOthers() {
        var reached = false
        val mux = MultiplexingMessageHandler(
            listOf(
                { throw IllegalStateException("boom") },
                { reached = true; true },
            )
        )
        assertTrue(mux(msg("control_call")))
        assertTrue(reached)
    }

    @Test fun addAndRemove() {
        val mux = MultiplexingMessageHandler()
        val token = mux.add { true }
        assertTrue(mux(msg("x")))
        token.close()
        assertFalse(mux(msg("x")))
    }
}
