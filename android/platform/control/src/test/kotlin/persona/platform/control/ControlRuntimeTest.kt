package persona.platform.control

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import persona.core.contracts.api.ConnectionState
import persona.core.contracts.api.HubConnection
import persona.core.contracts.ServerEvent

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ControlRuntimeTest {

    private class FakeConnection(
        override val state: StateFlow<ConnectionState> = MutableStateFlow(ConnectionState.Connecting),
        override val events: MutableSharedFlow<ServerEvent> = MutableSharedFlow(),
        val sent: MutableList<JsonObject> = mutableListOf(),
    ) : HubConnection {
        override fun reconnect() = Unit
        override fun send(message: JsonObject): Boolean {
            sent.add(message)
            return true
        }
    }

    private fun call(op: String, callId: String = "c1") = buildJsonObject {
        put("type", "control_call"); put("call_id", callId); put("op", op)
    }

    @Test fun acceptsOnlyControlCalls() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val conn = FakeConnection()
        val bridge = ControlBridge(context)
        val scope = TestScope(UnconfinedTestDispatcher(testScheduler))
        val runtime = ControlRuntime(context, scope, "dev-1", conn, bridge,
            deviceState = DeviceState(context), serverFeatures = MutableStateFlow(setOf("phone_control_v1")))
        assertTrue(runtime.accept(call("status")))
        assertFalse(runtime.accept(buildJsonObject { put("type", "tool_call") }))
        runtime.close()
    }

    @Test fun statusCallWithoutConsentFailsClosed() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val conn = FakeConnection()
        val bridge = ControlBridge(context).also { it.setConsent(false) }
        val scope = TestScope(UnconfinedTestDispatcher(testScheduler))
        val runtime = ControlRuntime(context, scope, "dev-1", conn, bridge,
            deviceState = DeviceState(context))
        runtime.accept(call("status"))
        // Let the unlimited-channel consumer process the call.
        testScheduler.advanceUntilIdle()
        val result = conn.sent.lastOrNull()
        assertEquals("control_result", result?.get("type")?.jsonPrimitive?.content)
        assertFalse(result!!["ok"]!!.jsonPrimitive.content.toBoolean())
        val error = result["error"]!!.jsonObject
        assertEquals("accessibility_off", error["code"]!!.jsonPrimitive.content)
        runtime.close()
    }

    @Test fun proactiveStatusNotSentToOldHubWithoutFeature() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val state = MutableStateFlow(ConnectionState.Online)
        val conn = FakeConnection(state = state)
        val bridge = ControlBridge(context)
        val features = MutableStateFlow<Set<String>>(emptySet())
        val scope = TestScope(UnconfinedTestDispatcher(testScheduler))
        val runtime = ControlRuntime(context, scope, "dev-1", conn, bridge,
            deviceState = DeviceState(context), serverFeatures = features)
        testScheduler.advanceUntilIdle()
        assertTrue(conn.sent.none { it["type"]?.jsonPrimitive?.content == "control_status" })
        // Hub upgrades / hello arrives with the feature: status goes out.
        features.value = setOf("phone_control_v1")
        testScheduler.advanceUntilIdle()
        assertTrue(conn.sent.any { it["type"]?.jsonPrimitive?.content == "control_status" })
        runtime.close()
    }
}
