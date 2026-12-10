package persona.platform.control

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.platform.control.protocol.ControlErrorCode
import persona.platform.control.protocol.ControlMessages
import persona.platform.control.protocol.DeviceInfo
import persona.platform.control.protocol.Frame
import persona.platform.control.protocol.ImagePayload
import persona.platform.control.protocol.NormalizedNode
import persona.platform.control.protocol.ScreenData

class ControlMessagesTest {

    private val device = DeviceInfo(
        widthPx = 1080, heightPx = 2400, density = 2.75f, orientation = "portrait",
        interactive = true, locked = false, sdkInt = 35, appVersion = "1.2.3",
    )

    private val node = NormalizedNode(
        id = 0, parent = -1, depth = 0, role = "button",
        className = "android.widget.Button", identifier = "com.example:id/ok",
        label = "OK", value = "", frame = Frame(1, 2, 3, 4),
        clickable = true, longClickable = false, editable = false,
        checkable = false, checked = false, focused = false, selected = false,
        enabled = true, visible = true, password = false, scrollable = false,
        actions = listOf(16, 21),
    )

    @Test fun resultEnvelopeFieldNames() {
        val json = ControlMessages.resultOk("hex8id", ControlMessages.stepResult(
            persona.platform.control.protocol.StepOutcome("sent", "done", "action", 12)))
        val o = Json.parseToJsonElement(json.toString()).jsonObject
        assertEquals("control_result", o["type"]!!.jsonPrimitive.content)
        assertEquals("hex8id", o["call_id"]!!.jsonPrimitive.content)
        assertTrue(o["ok"]!!.jsonPrimitive.content.toBoolean())
        val result = o["result"]!!.jsonObject
        assertEquals("sent", result["delivery"]!!.jsonPrimitive.content)
        assertEquals("action", result["click_method"]!!.jsonPrimitive.content)
        assertEquals(12, result["elapsed_ms"]!!.jsonPrimitive.content.toInt())
    }

    @Test fun errorEnvelopeCarriesCodeAndSent() {
        val json = ControlMessages.resultError("c1", ControlErrorCode.SECURE_WINDOW, "blocked")
        val o = Json.parseToJsonElement(json.toString()).jsonObject
        assertFalse(o["ok"]!!.jsonPrimitive.content.toBoolean())
        val err = o["error"]!!.jsonObject
        assertEquals("secure_window", err["code"]!!.jsonPrimitive.content)
        assertEquals("no", err["sent"]!!.jsonPrimitive.content)
        assertEquals("blocked", err["message"]!!.jsonPrimitive.content)
    }

    @Test fun errorSentOverrideForUnknownGestures() {
        val json = ControlMessages.resultError("c1", ControlErrorCode.TIMEOUT, "slow",
            sent = ControlErrorCode.SentState.UNKNOWN)
        val err = Json.parseToJsonElement(json.toString()).jsonObject["error"]!!.jsonObject
        assertEquals("unknown", err["sent"]!!.jsonPrimitive.content)
    }

    @Test fun screenShapeMatchesContract() {
        val screen = ScreenData(
            capturedAtMs = 1733000000000L, appPackage = "com.example", appLabel = "Example",
            device = device, treeAvailable = true, screenshotAvailable = true,
            truncated = false, nodes = listOf(node),
        )
        val o = ControlMessages.screenJson(screen)
        assertEquals(0, o["numbering_hint"]!!.jsonPrimitive.content.toInt())
        assertEquals(1733000000000L, o["captured_at_ms"]!!.jsonPrimitive.content.toLong())
        assertEquals("com.example", o["app"]!!.jsonObject["package"]!!.jsonPrimitive.content)
        val d = o["device"]!!.jsonObject
        assertEquals("android", d["platform"]!!.jsonPrimitive.content)
        assertEquals(1080, d["width_px"]!!.jsonPrimitive.content.toInt())
        assertEquals(2.75, d["density"]!!.jsonPrimitive.content.toDouble(), 0.001)
        assertEquals("portrait", d["orientation"]!!.jsonPrimitive.content)
        assertEquals(35, d["sdk_int"]!!.jsonPrimitive.content.toInt())
        assertEquals("1.2.3", d["app_version"]!!.jsonPrimitive.content)
        val n = o["nodes"]!!.jsonArray[0].jsonObject
        assertEquals("button", n["role"]!!.jsonPrimitive.content)
        assertEquals("android.widget.Button", n["class_name"]!!.jsonPrimitive.content)
        assertEquals("com.example:id/ok", n["identifier"]!!.jsonPrimitive.content)
        assertEquals("OK", n["label"]!!.jsonPrimitive.content)
        val f = n["frame"]!!.jsonObject
        assertEquals(1, f["x"]!!.jsonPrimitive.content.toInt())
        assertEquals(3, f["w"]!!.jsonPrimitive.content.toInt())
        val actions = n["actions"]!!.jsonArray.map { it.jsonPrimitive.content.toInt() }
        assertEquals(listOf(16, 21), actions)
    }

    @Test fun imageUsesMimeNotMimeType() {
        val img = ImagePayload("image/jpeg", "AAAA", 10, 20)
        val o = ControlMessages.imageJson(img)
        assertEquals("image/jpeg", o["mime"]!!.jsonPrimitive.content)
        assertEquals("AAAA", o["data"]!!.jsonPrimitive.content)
        assertEquals(10, o["width"]!!.jsonPrimitive.content.toInt())
        assertEquals(20, o["height"]!!.jsonPrimitive.content.toInt())
    }

    @Test fun statusMessageHasControlBlock() {
        val json = ControlMessages.status(
            serviceConnected = true, accessibilityEnabled = true, consent = true, generation = 3,
            device = device, state = "READY")
        val o = Json.parseToJsonElement(json.toString()).jsonObject
        assertEquals("control_status", o["type"]!!.jsonPrimitive.content)
        val s = o["status"]!!.jsonObject
        assertEquals(true, s["service_connected"]!!.jsonPrimitive.content.toBoolean())
        val control = s["control"]!!.jsonObject
        assertEquals(true, control["consent"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(3, control["generation"]!!.jsonPrimitive.content.toLong())
        val caps = s["capabilities"]!!.jsonObject
        assertTrue(caps["gesture"]!!.jsonPrimitive.content.toBoolean())
    }

    @Test fun lookResultOmitsImageWhenNull() {
        val screen = ScreenData(
            capturedAtMs = 1, appPackage = null, appLabel = null, device = device,
            treeAvailable = true, screenshotAvailable = false, truncated = true, nodes = emptyList(),
        )
        val result = ControlMessages.lookResult(screen, null)
        assertFalse(result.containsKey("image"))
        assertTrue(result["screen"]!!.jsonObject["truncated"]!!.jsonPrimitive.content.toBoolean())
    }
}
