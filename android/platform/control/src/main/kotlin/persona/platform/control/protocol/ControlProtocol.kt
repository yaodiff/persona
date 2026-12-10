package persona.platform.control.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Wire protocol v1 for the independent Android control channel (`control_call` / `control_result` /
 * `control_status`). All field names are snake_case, coordinates are physical pixels and times are
 * epoch milliseconds. The contract lives outside the repository in the phase 1-4 protocol draft;
 * keep the shapes here in lockstep with it.
 *
 * Parsing is strict about types but lenient about unknown fields: forward-compatible hubs may add
 * fields. Approval semantics never travel over this channel from the model: any `approved` /
 * `allow` / `remember` field inside args is ignored rather than treated as authorization.
 */
object ControlProtocol {
    const val CALL_TYPE = "control_call"
    const val RESULT_TYPE = "control_result"
    const val STATUS_TYPE = "control_status"
    const val FEATURE = "android_control_v1"
    /** Feature the hub advertises in hello.features when it supports the control channel. */
    const val HUB_FEATURE = "phone_control_v1"
    const val PROTOCOL_VERSION = 1

    const val DEFAULT_MAX_NODES = 2000
    const val MAX_DEPTH = 60
    const val MAX_TEXT_RUNES = 300
    const val MAX_STEPS = 50
    const val DEFAULT_DEADLINE_MS = 20_000L
    const val MAX_WAIT_MS = 10_000L

    val json = kotlinx.serialization.json.Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }
}

enum class ControlOp(val wire: String) {
    STATUS("status"),
    LOOK("look"),
    DO("do"),
    STOP("stop"),
    SNAPSHOT("snapshot");

    companion object {
        fun fromWire(value: String?): ControlOp? = entries.firstOrNull { it.wire == value }
    }
}

/** Failure codes of the control channel; [sent] says whether the action may have left the device. */
enum class ControlErrorCode(val wire: String, val sent: SentState) {
    ACCESSIBILITY_OFF("accessibility_off", SentState.NO),
    CONSENT_REQUIRED("accessibility_off", SentState.NO),
    LOCKED("locked", SentState.NO),
    SCREEN_OFF("screen_off", SentState.NO),
    SECURE_WINDOW("secure_window", SentState.NO),
    TIMEOUT("timeout", SentState.UNKNOWN),
    UNAVAILABLE("unavailable", SentState.NO),
    INVALID_ARGUMENT("invalid_argument", SentState.NO),
    UNSUPPORTED_DISPLAY("unsupported_display", SentState.NO),
    INTERRUPTED("interrupted", SentState.UNKNOWN),
    BUSY("busy", SentState.NO),
    ;

    enum class SentState(val wire: String) { NO("no"), UNKNOWN("unknown") }
}

/** Parsed [ControlProtocol.CALL_TYPE] message. */
data class ControlCall(
    val callId: String,
    val op: ControlOp,
    val args: JsonObject,
    val deadlineMs: Long?,
)

/** A validated atomic do-step (one call normally carries exactly one). */
data class ControlStep(
    val action: String,
    val x: Int? = null,
    val y: Int? = null,
    val durationMs: Long? = null,
    val nodeId: Int? = null,
    val text: String? = null,
    val key: String? = null,
    val packageName: String? = null,
    val direction: String? = null,
    val ms: Long? = null,
)

/** Thrown when a call cannot be parsed or its arguments violate the contract. */
class ControlParseException(message: String) : IllegalArgumentException(message)

object ControlCallParser {
    /** Parses a raw inbound JSON object. Returns null when it is not a control_call. */
    fun parse(message: JsonObject): ControlCall? {
        if (string(message, "type") != ControlProtocol.CALL_TYPE) return null
        val callId = string(message, "call_id")?.takeIf { it.isNotBlank() }
            ?: throw ControlParseException("control_call requires a string call_id")
        val opWire = string(message, "op")
        val op = ControlOp.fromWire(opWire)
            ?: throw ControlParseException("unknown control op: $opWire")
        val args = when (val raw = message["args"]) {
            null, kotlinx.serialization.json.JsonNull -> JsonObject(emptyMap())
            is JsonObject -> raw
            else -> throw ControlParseException("args must be a JSON object")
        }
        val deadlineMs = (message["deadline_ms"] as? JsonPrimitive)?.longOrNull
            ?.takeIf { it > 0 }
        return ControlCall(callId, op, args, deadlineMs)
    }

    fun lookOptions(args: JsonObject): LookOptions = LookOptions(
        screenshot = bool(args, "screenshot") ?: true,
        tree = bool(args, "tree") ?: true,
        maxNodes = int(args, "max_nodes")?.coerceIn(1, ControlProtocol.DEFAULT_MAX_NODES * 10)
            ?: ControlProtocol.DEFAULT_MAX_NODES,
        includeInvisible = bool(args, "include_invisible") ?: false,
    )

    fun snapshotOptions(args: JsonObject): SnapshotOptions = SnapshotOptions(
        maxLongEdgePx = int(args, "max_long_edge_px")?.coerceIn(240, 4096) ?: 1600,
    )

    /**
     * Extracts the do-steps. The contract sends one atomic `step`; a legacy/plural `steps` array is
     * accepted for forward compatibility and capped at [ControlProtocol.MAX_STEPS].
     */
    fun steps(args: JsonObject): List<ControlStep> {
        val single = args["step"]?.let { parseStep(it) }
        val array = (args["steps"] as? JsonArray)?.map { parseStep(it) }
        val steps = buildList {
            if (single != null) add(single)
            if (array != null) addAll(array)
        }
        if (steps.isEmpty()) throw ControlParseException("do requires a step object")
        if (steps.size > ControlProtocol.MAX_STEPS) {
            throw ControlParseException("too many steps: ${steps.size} > ${ControlProtocol.MAX_STEPS}")
        }
        return steps
    }

    private fun parseStep(element: kotlinx.serialization.json.JsonElement): ControlStep {
        val o = element as? JsonObject ?: throw ControlParseException("step must be an object")
        val action = string(o, "action") ?: throw ControlParseException("step requires action")
        val step = ControlStep(
            action = action,
            x = int(o, "x"),
            y = int(o, "y"),
            durationMs = long(o, "duration_ms")?.coerceAtLeast(0),
            nodeId = int(o, "node_id"),
            text = string(o, "text"),
            key = string(o, "key"),
            packageName = string(o, "package"),
            direction = string(o, "direction"),
            ms = long(o, "ms"),
        )
        validate(step)
        return step
    }

    private fun validate(step: ControlStep) {
        when (step.action) {
            "tap_point" -> requireCoordinate(step.x, step.y)
            "tap_node", "long_press" -> {
                if (step.nodeId == null && (step.x == null || step.y == null)) {
                    throw ControlParseException("${step.action} needs node_id or x/y")
                }
                if (step.x != null && step.y != null) requireCoordinate(step.x, step.y)
            }
            "swipe" -> {
                if (step.x == null || step.y == null) throw ControlParseException("swipe needs x/y start")
                if (step.ms == null || step.ms <= 0) {
                    // Directional swipe may rely on direction + screen size instead of explicit end.
                    if (step.direction !in setOf("up", "down", "left", "right")) {
                        throw ControlParseException("swipe needs direction or end coordinates")
                    }
                }
            }
            "scroll" -> {
                if (step.direction != null && step.direction !in setOf("up", "down", "left", "right", "forward", "backward")) {
                    throw ControlParseException("bad scroll direction: ${step.direction}")
                }
            }
            "type", "set_text" -> {
                if (step.text == null) throw ControlParseException("${step.action} needs text")
            }
            "key" -> {
                if (step.key !in GLOBAL_KEYS) throw ControlParseException("unsupported key: ${step.key}")
            }
            "launch" -> {
                if (step.packageName.isNullOrBlank()) throw ControlParseException("launch needs package")
            }
            "wait" -> {
                val ms = step.ms ?: step.durationMs ?: 0L
                if (ms < 0 || ms > ControlProtocol.MAX_WAIT_MS) {
                    throw ControlParseException("wait ms must be 0..${ControlProtocol.MAX_WAIT_MS}")
                }
            }
            else -> throw ControlParseException("unknown step action: ${step.action}")
        }
    }

    private fun requireCoordinate(x: Int?, y: Int?) {
        if (x == null || y == null || x < 0 || y < 0) {
            throw ControlParseException("coordinates must be non-negative integers")
        }
    }

    val GLOBAL_KEYS = setOf("back", "home", "recents", "notifications", "quick_settings")
}

data class LookOptions(
    val screenshot: Boolean,
    val tree: Boolean,
    val maxNodes: Int,
    val includeInvisible: Boolean,
)

data class SnapshotOptions(val maxLongEdgePx: Int)

internal fun string(o: JsonObject, key: String): String? =
    (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

internal fun int(o: JsonObject, key: String): Int? = (o[key] as? JsonPrimitive)?.intOrNull

internal fun long(o: JsonObject, key: String): Long? = (o[key] as? JsonPrimitive)?.longOrNull

internal fun bool(o: JsonObject, key: String): Boolean? = (o[key] as? JsonPrimitive)?.booleanOrNull
