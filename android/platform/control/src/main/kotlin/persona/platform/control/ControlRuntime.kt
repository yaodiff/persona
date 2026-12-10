package persona.platform.control

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import persona.core.contracts.api.ConnectionState
import persona.core.contracts.api.HubConnection
import persona.platform.control.protocol.ControlCallParser
import persona.platform.control.protocol.ControlErrorCode
import persona.platform.control.protocol.ControlMessages
import persona.platform.control.protocol.ControlOp
import persona.platform.control.protocol.ControlProtocol
import persona.platform.control.protocol.ControlStep
import persona.platform.control.protocol.StepOutcome
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns the `control_call` / `control_result` / `control_status` channel for one pairing scope.
 *
 * Independent of [persona.platform.phonetools.PhoneToolsRuntime]: it has its own unbounded channel
 * and a single consumer so calls execute in order, and it is never cancelled by foreground/
 * visibility watchers. Pairing-scope cancellation (close) stops the consumer and cancels device
 * work via [ControlBridge.requestStop].
 *
 * `stop` is handled immediately when it arrives (it must interrupt the call currently running on
 * the serial device executor) rather than queueing behind it. Every call receives at most one
 * terminal result ([CallReply] CAS guard).
 *
 * Every socket Online / new hello advertises a proactive `control_status` (the hub caches latest).
 */
class ControlRuntime(
    private val context: Context,
    private val scope: CoroutineScope,
    private val deviceId: String,
    private val connection: HubConnection,
    private val bridge: ControlBridge,
    private val deviceState: DeviceState = DeviceState(context.applicationContext),
    /** The hub's hello features; `phone_control_v1` gates proactive status registration (§0). */
    private val serverFeatures: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
) : AutoCloseable {

    private val incoming = Channel<JsonObject>(Channel.UNLIMITED)
    private var consumerJob: Job? = null
    private var stateJob: Job? = null
    @Volatile private var closed = false

    init {
        require(deviceId.isNotBlank())
        consumerJob = scope.launch { consume() }
        stateJob = scope.launch {
            // Publish status whenever the socket comes online (every reconnect), and again as soon
            // as hello advertises the control feature (hello can land after the Online transition).
            launch {
                connection.state.collectLatest { state ->
                    if (state == ConnectionState.Online) {
                        bridge.markHeartbeat()
                        sendStatus()
                    }
                }
            }
            serverFeatures.collectLatest { features ->
                if (features.contains(ControlProtocol.HUB_FEATURE)) sendStatus()
            }
        }
    }

    /** Socket hook entry; returns true only for `control_call` (the multiplexer then stops). */
    fun accept(message: JsonObject): Boolean {
        if ((message["type"] as? JsonPrimitive)?.contentOrNull != ControlProtocol.CALL_TYPE) {
            return false
        }
        // stop must preempt the in-flight serial call: handle it directly off the socket thread.
        val opWire = (message["op"] as? JsonPrimitive)?.contentOrNull
        if (opWire == ControlOp.STOP.wire) {
            scope.launch { handleStop(message) }
        } else {
            incoming.trySend(message)
        }
        return true
    }

    private suspend fun consume() {
        for (message in incoming) {
            if (closed) break
            val call = try {
                ControlCallParser.parse(message)
            } catch (e: Exception) {
                val callId = (message["call_id"] as? JsonPrimitive)?.contentOrNull
                if (callId != null) {
                    sendErrorOnce(CallReply(callId), ControlErrorCode.INVALID_ARGUMENT,
                        e.message ?: "invalid control call", ControlErrorCode.SentState.NO)
                }
                continue
            } ?: continue
            val reply = CallReply(call.callId)
            try {
                handle(call, reply)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                sendErrorOnce(reply, ControlErrorCode.UNAVAILABLE,
                    "internal error: ${t.javaClass.simpleName}", ControlErrorCode.SentState.UNKNOWN)
            }
        }
    }

    private class CallReply(val callId: String) {
        val delivered = AtomicBoolean(false)
    }

    private fun sendOkOnce(reply: CallReply, result: JsonObject) {
        if (reply.delivered.compareAndSet(false, true)) {
            connection.send(ControlMessages.resultOk(reply.callId, result))
        }
    }

    private fun sendErrorOnce(
        reply: CallReply,
        code: ControlErrorCode,
        message: String,
        sent: ControlErrorCode.SentState,
    ) {
        if (reply.delivered.compareAndSet(false, true)) {
            connection.send(ControlMessages.resultError(reply.callId, code, message, sent))
        }
    }

    private suspend fun handleStop(message: JsonObject) {
        val callId = (message["call_id"] as? JsonPrimitive)?.contentOrNull
        bridge.requestStop()
        sendStatus()
        if (callId != null) {
            connection.send(ControlMessages.resultOk(callId, ControlMessages.stepResult(
                StepOutcome(delivery = "sent", effect = "stop requested", elapsedMs = 0))))
        }
    }

    private suspend fun handle(call: persona.platform.control.protocol.ControlCall, reply: CallReply) {
        // deadline_ms is a relative bound in milliseconds (the hub clamps and forwards its own wait
        // budget); it is not an absolute epoch timestamp.
        val budget = call.deadlineMs?.takeIf { it > 0 }?.coerceAtMost(60_000L)
        if (budget == null) {
            dispatch(call, reply)
            return
        }
        val completed = withTimeoutOrNull(budget) { dispatch(call, reply); true }
        if (completed == null) {
            // The deadline backstop: cancel device work and answer once. The interrupted op may
            // race to report INTERRUPTED; the CAS guard keeps a single terminal result.
            bridge.requestStop()
            sendErrorOnce(reply, ControlErrorCode.TIMEOUT, "control call exceeded deadline",
                ControlErrorCode.SentState.UNKNOWN)
        }
    }

    private suspend fun dispatch(call: persona.platform.control.protocol.ControlCall, reply: CallReply) {
        // Fail closed: every capability call is rejected without consent or a connected service,
        // including status (the proactive control_status frame still carries the real state for
        // onboarding). The server turns the accessibility_off error into actionable guidance.
        val gate = bridge.readyError()
        if (gate != null) {
            sendGateError(reply, gate)
            return
        }
        when (call.op) {
            ControlOp.STATUS -> sendStatusFor(reply)
            ControlOp.LOOK -> handleLook(call, reply)
            ControlOp.SNAPSHOT -> handleSnapshot(call, reply)
            ControlOp.DO -> handleDo(call, reply)
            ControlOp.STOP -> Unit // handled in accept()
        }
    }

    private suspend fun handleLook(call: persona.platform.control.protocol.ControlCall, reply: CallReply) {
        val options = ControlCallParser.lookOptions(call.args)
        val outcome = try {
            bridge.look(options)
        } catch (e: ControlGateException) {
            sendGateError(reply, e)
            return
        }
        val device = deviceState.deviceInfo()
        val screen = persona.platform.control.protocol.ScreenData(
            capturedAtMs = System.currentTimeMillis(),
            appPackage = outcome.packageName,
            appLabel = deviceState.currentAppLabel(outcome.packageName),
            device = device,
            treeAvailable = outcome.treeAvailable,
            screenshotAvailable = outcome.image != null,
            truncated = outcome.truncated,
            nodes = outcome.nodes,
            screenshotErrorCode = outcome.imageFailure?.code,
        )
        // Partial failure: secure window still returns the tree with screenshot_available=false.
        sendOkOnce(reply, ControlMessages.lookResult(screen, outcome.image))
    }

    private suspend fun handleSnapshot(call: persona.platform.control.protocol.ControlCall, reply: CallReply) {
        val options = ControlCallParser.snapshotOptions(call.args)
        val outcome = try {
            bridge.snapshot(options)
        } catch (e: ControlGateException) {
            sendGateError(reply, e)
            return
        }
        sendOkOnce(reply, ControlMessages.snapshotResult(
            outcome.image, outcome.packageName, outcome.capturedAtMs))
    }

    private suspend fun handleDo(call: persona.platform.control.protocol.ControlCall, reply: CallReply) {
        val steps: List<ControlStep> = try {
            ControlCallParser.steps(call.args)
        } catch (e: Exception) {
            sendErrorOnce(reply, ControlErrorCode.INVALID_ARGUMENT, e.message ?: "invalid steps",
                ControlErrorCode.SentState.NO)
            return
        }
        // The Go orchestrator sends one atomic step per call; the array form runs serially here.
        for (step in steps) {
            val result = try {
                bridge.executeStep(step)
            } catch (e: ControlGateException) {
                sendGateError(reply, e)
                return
            } catch (ce: CancellationException) {
                // Deadline/scope cancellation owns the terminal answer; do not double-send.
                throw ce
            }
            if (result.failed) {
                val code = result.errorCode ?: ControlErrorCode.UNAVAILABLE
                // not_sent pre-dispatch failures are safe to retry; unknown gesture outcomes are not.
                val sent = if (result.delivery == "not_sent") ControlErrorCode.SentState.NO
                else ControlErrorCode.SentState.UNKNOWN
                sendErrorOnce(reply, code, result.errorMessage ?: result.effect, sent)
                return
            }
            sendOkOnce(reply, ControlMessages.stepResult(result.toOutcome()))
        }
    }

    private fun sendStatusFor(reply: CallReply) {
        // The §5 status object is the `result` payload of control_result.
        val inner = (buildStatusJson()["status"] as? JsonObject) ?: return
        sendOkOnce(reply, inner)
    }

    fun sendStatus() {
        // Old hubs without phone_control_v1 do not understand the channel: do not register there.
        if (!serverFeatures.value.contains(ControlProtocol.HUB_FEATURE)) return
        connection.send(buildStatusJson())
    }

    private fun buildStatusJson(): JsonObject {
        val d = bridge.diagnostics.value
        val device = deviceState.deviceInfo()
        return ControlMessages.status(
            serviceConnected = d.serviceConnected,
            accessibilityEnabled = d.accessibilityEnabled,
            consent = d.consent,
            generation = d.generation,
            device = device,
            state = d.state.name,
            lastError = d.lastError,
            lastLookElapsedMs = d.lastLookElapsedMs,
            lastHeartbeatAtMs = d.lastHeartbeatAtMs,
        )
    }

    private fun sendGateError(reply: CallReply, e: ControlGateException) {
        val sent = if (e.code == ControlErrorCode.INTERRUPTED) ControlErrorCode.SentState.UNKNOWN else e.code.sent
        sendErrorOnce(reply, e.code, e.message ?: e.code.wire, sent)
    }

    override fun close() {
        if (closed) return
        closed = true
        incoming.close()
        consumerJob?.cancel()
        stateJob?.cancel()
        bridge.requestStop()
    }
}
