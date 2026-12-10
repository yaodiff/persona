package persona.platform.control.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Platform-neutral device facts for the `device` object of a screen. */
data class DeviceInfo(
    val widthPx: Int,
    val heightPx: Int,
    val density: Float,
    val orientation: String,
    val interactive: Boolean,
    val locked: Boolean,
    val sdkInt: Int,
    val appVersion: String,
    val displayId: Int = 0,
)

/** A normalized node ready for the wire. Text has already been clipped and password-masked. */
data class NormalizedNode(
    val id: Int,
    val parent: Int,
    val depth: Int,
    val role: String,
    val className: String?,
    val identifier: String?,
    val label: String,
    val value: String,
    val frame: Frame,
    val clickable: Boolean,
    val longClickable: Boolean,
    val editable: Boolean,
    val checkable: Boolean,
    val checked: Boolean,
    val focused: Boolean,
    val selected: Boolean,
    val enabled: Boolean,
    val visible: Boolean,
    val password: Boolean,
    val scrollable: Boolean,
    val actions: List<Int>,
)

data class Frame(val x: Int, val y: Int, val w: Int, val h: Int)

data class ScreenData(
    val capturedAtMs: Long,
    val appPackage: String?,
    val appLabel: String?,
    val device: DeviceInfo,
    val treeAvailable: Boolean,
    val screenshotAvailable: Boolean,
    val truncated: Boolean,
    val nodes: List<NormalizedNode>,
    /** When the screenshot failed but the tree succeeded (e.g. FLAG_SECURE), the mapped code. */
    val screenshotErrorCode: ControlErrorCode? = null,
    val numberingHint: Int = 0,
)

data class ImagePayload(
    val mime: String,
    val dataBase64: String,
    val width: Int,
    val height: Int,
)

/** Outcome of one do-step, serialized into `result.step` / the result object. */
data class StepOutcome(
    val delivery: String, // sent | not_sent | unknown
    val effect: String,
    val clickMethod: String? = null, // action | gesture | failed
    val elapsedMs: Long,
    val image: ImagePayload? = null,
)

data class ControlCapabilities(
    val tree: Boolean = true,
    val screenshot: Boolean = true,
    val gesture: Boolean = true,
    val text: Boolean = true,
    val globalKey: Boolean = true,
)

/** Builds outbound control-channel JSON. */
object ControlMessages {
    fun resultOk(callId: String, result: JsonObject): JsonObject = buildJsonObject {
        put("type", ControlProtocol.RESULT_TYPE)
        put("call_id", callId)
        put("ok", true)
        put("result", result)
    }

    fun resultError(
        callId: String,
        code: ControlErrorCode,
        message: String,
        sent: ControlErrorCode.SentState? = null,
    ): JsonObject = buildJsonObject {
        put("type", ControlProtocol.RESULT_TYPE)
        put("call_id", callId)
        put("ok", false)
        putJsonObject("error") {
            put("code", code.wire)
            put("sent", (sent ?: code.sent).wire)
            put("message", message.take(500))
        }
    }

    /** The proactive `control_status` message cached by the hub. */
    fun status(
        serviceConnected: Boolean,
        accessibilityEnabled: Boolean,
        consent: Boolean,
        generation: Long,
        device: DeviceInfo?,
        capabilities: ControlCapabilities = ControlCapabilities(),
        state: String = "READY",
        lastError: String? = null,
        lastLookElapsedMs: Long? = null,
        lastHeartbeatAtMs: Long? = null,
    ): JsonObject = buildJsonObject {
        put("type", ControlProtocol.STATUS_TYPE)
        putJsonObject("status") {
            put("v", ControlProtocol.PROTOCOL_VERSION)
            put("status", "ok")
            putJsonObject("capabilities") {
                put("tree", capabilities.tree)
                put("screenshot", capabilities.screenshot)
                put("gesture", capabilities.gesture)
                put("text", capabilities.text)
                put("global_key", capabilities.globalKey)
            }
            put("service_connected", serviceConnected)
            put("accessibility_enabled", accessibilityEnabled)
            putJsonObject("screen") {
                put("interactive", device?.interactive ?: true)
                put("locked", device?.locked ?: false)
            }
            device?.let { d ->
                put("app_version", d.appVersion)
                put("sdk_int", d.sdkInt)
            }
            putJsonObject("control") {
                put("consent", consent)
                put("generation", generation)
                put("state", state)
                lastError?.let { put("last_error", it) }
                lastLookElapsedMs?.let { put("last_look_elapsed_ms", it) }
                lastHeartbeatAtMs?.let { put("last_heartbeat_at_ms", it) }
            }
        }
    }

    fun lookResult(screen: ScreenData?, image: ImagePayload?, delivery: String = "sent"): JsonObject =
        buildJsonObject {
            put("v", ControlProtocol.PROTOCOL_VERSION)
            put("status", "ok")
            screen?.let { put("screen", screenJson(it)) }
            image?.let { put("image", imageJson(it)) }
            put("delivery", delivery)
        }

    fun snapshotResult(image: ImagePayload, appPackage: String?, capturedAtMs: Long): JsonObject =
        buildJsonObject {
            put("v", ControlProtocol.PROTOCOL_VERSION)
            put("status", "ok")
            put("image", imageJson(image))
            appPackage?.let { put("app", it) }
            put("captured_at_ms", capturedAtMs)
        }

    fun stepResult(outcome: StepOutcome): JsonObject = buildJsonObject {
        put("v", ControlProtocol.PROTOCOL_VERSION)
        put("status", "ok")
        put("delivery", outcome.delivery)
        put("effect", outcome.effect)
        outcome.clickMethod?.let { put("click_method", it) }
        put("elapsed_ms", outcome.elapsedMs)
        outcome.image?.let { put("screenshot", imageJson(it)) }
    }

    fun screenJson(screen: ScreenData): JsonObject = buildJsonObject {
        put("numbering_hint", screen.numberingHint)
        put("captured_at_ms", screen.capturedAtMs)
        putJsonObject("app") {
            screen.appPackage?.let { put("package", it) }
            screen.appLabel?.let { put("label", it) }
        }
        put("device", deviceJson(screen.device))
        put("tree_available", screen.treeAvailable)
        put("screenshot_available", screen.screenshotAvailable)
        put("truncated", screen.truncated)
        put("nodes", buildJsonArray { screen.nodes.forEach { add(nodeJson(it)) } })
        screen.screenshotErrorCode?.let { put("screenshot_error", it.wire) }
    }

    fun deviceJson(d: DeviceInfo): JsonObject = buildJsonObject {
        put("platform", "android")
        put("width_px", d.widthPx)
        put("height_px", d.heightPx)
        put("density", d.density)
        put("orientation", d.orientation)
        put("interactive", d.interactive)
        put("locked", d.locked)
        put("sdk_int", d.sdkInt)
        put("app_version", d.appVersion)
        put("display_id", d.displayId)
    }

    fun nodeJson(n: NormalizedNode): JsonObject = buildJsonObject {
        put("id", n.id)
        put("parent", n.parent)
        put("depth", n.depth)
        put("role", n.role)
        n.className?.let { put("class_name", it) }
        n.identifier?.let { put("identifier", it) }
        put("label", n.label)
        put("value", n.value)
        putJsonObject("frame") {
            put("x", n.frame.x); put("y", n.frame.y)
            put("w", n.frame.w); put("h", n.frame.h)
        }
        put("clickable", n.clickable)
        put("long_clickable", n.longClickable)
        put("editable", n.editable)
        put("checkable", n.checkable)
        put("checked", n.checked)
        put("focused", n.focused)
        put("selected", n.selected)
        put("enabled", n.enabled)
        put("visible", n.visible)
        put("password", n.password)
        put("scrollable", n.scrollable)
        put("actions", JsonArray(n.actions.map { JsonPrimitive(it) }))
    }

    fun imageJson(image: ImagePayload): JsonObject = buildJsonObject {
        put("mime", image.mime)
        put("data", image.dataBase64)
        put("width", image.width)
        put("height", image.height)
    }
}
