package persona.platform.control

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import persona.platform.control.actions.ControlActionExecutor
import persona.platform.control.capture.CaptureResult
import persona.platform.control.capture.ScreenCapture
import persona.platform.control.protocol.ControlErrorCode
import persona.platform.control.protocol.ControlStep
import persona.platform.control.protocol.ImagePayload
import persona.platform.control.protocol.LookOptions
import persona.platform.control.protocol.NormalizedNode
import persona.platform.control.protocol.SnapshotOptions
import persona.platform.control.tree.AccessibilityTreeReader
import persona.platform.control.tree.WindowTreeNormalizer
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong

/** Coarse state machine from the phase 3 design. */
enum class ControlState { DISCONNECTED, SERVICE_OFF, READY, BUSY }

data class ControlDiagnostics(
    val state: ControlState,
    val serviceConnected: Boolean,
    val accessibilityEnabled: Boolean,
    val consent: Boolean,
    val generation: Long,
    val lastHeartbeatAtMs: Long? = null,
    val lastLookElapsedMs: Long? = null,
    val lastLookNodeCount: Int? = null,
    val lastError: String? = null,
)

/** Outcome of a look operation: the normalized screen pieces plus optional image. */
data class LookOutcome(
    val nodes: List<NormalizedNode>,
    val truncated: Boolean,
    val treeAvailable: Boolean,
    val packageName: String?,
    val image: ImagePayload?,
    val imageFailure: CaptureResult.Failed?,
    val elapsedMs: Long,
)

data class SnapshotOutcome(
    val image: ImagePayload,
    val packageName: String?,
    val capturedAtMs: Long,
)

/**
 * Process-wide owner of the accessibility control service state, consent and the device-level
 * serial lock. The thin app `PersonaControlService` attaches/detaches its instance; the WS runtime
 * and the settings page call the suspend operations here.
 *
 * Safety contract:
 * - consent defaults to false and every control operation fails closed while it is false;
 * - generation changes on every attach/detach so stale work from an old binding cannot report;
 * - all device work runs on one single-thread executor (look and actions share the lock);
 * - no secret text is ever logged; diagnostics keep counts and error codes only.
 */
class ControlBridge(private val appContext: Context) {

    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _consent = MutableStateFlow(prefs.getBoolean(KEY_CONSENT, false))
    val consent: StateFlow<Boolean> = _consent.asStateFlow()

    private val _diagnostics = MutableStateFlow(
        ControlDiagnostics(
            state = ControlState.SERVICE_OFF,
            serviceConnected = false,
            accessibilityEnabled = isAccessibilityEnabledInSettings(),
            consent = _consent.value,
            generation = 0L,
        ),
    )
    val diagnostics: StateFlow<ControlDiagnostics> = _diagnostics.asStateFlow()

    @Volatile private var service: AccessibilityService? = null
    private val generationCounter = AtomicLong(0)
    val generation: Long get() = generationCounter.get()

    private val deviceExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "persona-control-device").apply { isDaemon = true }
    }
    @Volatile private var currentFuture: Future<*>? = null
    @Volatile private var busy = false
    /** Serializes submit/get pairs so a stop cancels the operation actually running. */
    private val deviceLock = Mutex()

    fun setConsent(value: Boolean) {
        prefs.edit().putBoolean(KEY_CONSENT, value).apply()
        _consent.value = value
        publish()
    }

    /** Revoke consent and drop any in-flight device work (fail closed). */
    fun clearConsent() {
        setConsent(false)
        requestStop()
    }

    fun isAccessibilityEnabledInSettings(): Boolean {
        val component = ComponentName(appContext, CONTROL_SERVICE_CLASS)
        val flat = component.flattenToString()
        val list = Settings.Secure.getString(
            appContext.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ).orEmpty()
        return list.split(':').any { entry ->
            entry.equals(flat, ignoreCase = true) ||
                runCatching { ComponentName.unflattenFromString(entry) == component }.getOrDefault(false)
        }
    }

    fun attach(service: AccessibilityService) {
        this.service = service
        val g = generationCounter.incrementAndGet()
        publish(generation = g)
    }

    fun detach(service: AccessibilityService) {
        if (this.service === service) this.service = null
        val g = generationCounter.incrementAndGet()
        requestStop()
        publish(generation = g)
    }

    /** Asks the in-flight operation to stop; dispatched gestures cannot be recalled. */
    fun requestStop() {
        val _ = runCatching { currentFuture?.cancel(true) }
    }

    fun markHeartbeat() {
        _diagnostics.value = _diagnostics.value.copy(lastHeartbeatAtMs = System.currentTimeMillis())
    }

    private fun publish(generation: Long? = null) {
        val svc = service
        val systemEnabled = isAccessibilityEnabledInSettings()
        val state = when {
            svc == null && !systemEnabled -> ControlState.SERVICE_OFF
            svc == null -> ControlState.DISCONNECTED
            busy -> ControlState.BUSY
            else -> ControlState.READY
        }
        _diagnostics.value = currentDiagnostics(state, generation ?: generationCounter.get())
    }

    private fun currentDiagnostics(state: ControlState, generation: Long?): ControlDiagnostics =
        ControlDiagnostics(
            state = state,
            serviceConnected = service != null,
            accessibilityEnabled = isAccessibilityEnabledInSettings(),
            consent = _consent.value,
            generation = generation ?: generationCounter.get(),
            lastHeartbeatAtMs = _diagnostics.value.lastHeartbeatAtMs,
            lastLookElapsedMs = _diagnostics.value.lastLookElapsedMs,
            lastLookNodeCount = _diagnostics.value.lastLookNodeCount,
            lastError = _diagnostics.value.lastError,
        )

    private fun requireReady(): AccessibilityService {
        return readyService() ?: throw (readyError() ?: ControlGateException(
            ControlErrorCode.ACCESSIBILITY_OFF, "phone control unavailable"))
    }

    /** Returns the gate failure (consent/service) or null when calls may proceed. */
    fun readyError(): ControlGateException? = when {
        !_consent.value -> ControlGateException(
            ControlErrorCode.ACCESSIBILITY_OFF, "Consent not granted for phone control")
        service == null -> ControlGateException(
            ControlErrorCode.ACCESSIBILITY_OFF,
            "Persona control accessibility service is not connected")
        else -> null
    }

    fun readyService(): AccessibilityService? = if (_consent.value) service else null

    /**
     * Runs [block] on the single device thread. A coroutine Mutex serializes callers; the wait
     * polls so coroutine cancellation (deadline / close) and [requestStop] cancel the future and
     * interrupt a blocking gesture latch or sleep promptly. Returns the value or throws
     * [ControlGateException].
     */
    private suspend fun <T> runDevice(block: () -> T): T {
        return deviceLock.withLock {
            busy = true
            publish()
            val future = deviceExecutor.submit<T> { block() }
            currentFuture = future
            try {
                var result: T? = null
                while (result == null) {
                    try {
                        @Suppress("UNCHECKED_CAST")
                        result = future.get(POLL_MS, java.util.concurrent.TimeUnit.MILLISECONDS) as T?
                    } catch (_: java.util.concurrent.TimeoutException) {
                        currentCoroutineContext().ensureActive()
                    } catch (e: java.util.concurrent.ExecutionException) {
                        val cause = e.cause
                        if (cause is ControlGateException) throw cause
                        throw cause ?: e
                    } catch (e: java.util.concurrent.CancellationException) {
                        throw ControlGateException(ControlErrorCode.INTERRUPTED, "device operation stopped")
                    }
                }
                @Suppress("UNCHECKED_CAST")
                result as T
            } catch (ce: kotlinx.coroutines.CancellationException) {
                future.cancel(true)
                throw ce
            } finally {
                busy = false
                currentFuture = null
                publish()
            }
        }
    }

    suspend fun look(options: LookOptions): LookOutcome {
        val svc = requireReady()
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runDevice {
                val started = System.currentTimeMillis()
                val reader = AccessibilityTreeReader(svc)
                val raw = if (options.tree) reader.read(options.includeInvisible) else persona.platform.control.tree.RawTree(emptyList(), null)
                val normalized = WindowTreeNormalizer.normalize(
                    raw.roots,
                    maxNodes = options.maxNodes,
                    includeInvisible = options.includeInvisible,
                )
                var image: ImagePayload? = null
                var imageFailure: CaptureResult.Failed? = null
                if (options.screenshot) {
                    when (val shot = ScreenCapture(svc).capture()) {
                        is CaptureResult.Ok -> image = shot.image
                        is CaptureResult.Failed -> imageFailure = shot
                    }
                }
                val elapsed = System.currentTimeMillis() - started
                _diagnostics.value = _diagnostics.value.copy(
                    lastLookElapsedMs = elapsed,
                    lastLookNodeCount = normalized.nodes.size,
                    lastError = imageFailure?.let { it.code.wire },
                )
                LookOutcome(
                    nodes = normalized.nodes,
                    truncated = normalized.truncated,
                    treeAvailable = options.tree,
                    packageName = raw.packageName,
                    image = image,
                    imageFailure = imageFailure,
                    elapsedMs = elapsed,
                )
            }
        }
    }

    suspend fun snapshot(options: SnapshotOptions): SnapshotOutcome {
        val svc = requireReady()
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runDevice {
                val shot = ScreenCapture(svc).capture(maxLongEdgePx = options.maxLongEdgePx)
                when (shot) {
                    is CaptureResult.Ok -> {
                        val pkg = runCatching { AccessibilityTreeReader(svc).read().packageName }.getOrNull()
                        SnapshotOutcome(shot.image, pkg, System.currentTimeMillis())
                    }
                    is CaptureResult.Failed -> throw ControlGateException(shot.code, shot.message)
                }
            }
        }
    }

    suspend fun executeStep(step: ControlStep): persona.platform.control.ActionResult {
        val svc = requireReady()
        // Do not inject input while the screen is off or locked: fail closed with the contract's
        // explicit codes rather than dispatching into a locked device. Read-only look is allowed
        // to report the state (and the tree may still be available on some builds).
        val screenGate = when {
            !DeviceState(appContext).isInteractive() ->
                persona.platform.control.ActionResult(
                    delivery = "not_sent", effect = "screen is off",
                    errorCode = ControlErrorCode.SCREEN_OFF, errorMessage = "screen off")
            DeviceState(appContext).isLocked() ->
                persona.platform.control.ActionResult(
                    delivery = "not_sent", effect = "device is locked",
                    errorCode = ControlErrorCode.LOCKED, errorMessage = "device locked")
            else -> null
        }
        if (screenGate != null && step.action != "wait") return screenGate
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runDevice {
                val reader = AccessibilityTreeReader(svc)
                val executor = ControlActionExecutor(svc, reader)
                val result = executor.execute(step)
                if (result.failed && result.errorCode != null) {
                    _diagnostics.value = _diagnostics.value.copy(lastError = result.errorCode.wire)
                }
                result
            }
        }
    }

    /** Settings page test: a read-only look with a small node cap. */
    suspend fun testLook(): LookOutcome = look(LookOptions(
        screenshot = true, tree = true, maxNodes = 300, includeInvisible = false,
    ))

    fun shutdown() {
        deviceExecutor.shutdownNow()
    }

    companion object {
        private const val POLL_MS = 200L
        const val PREFS_NAME = "persona-control"
        const val KEY_CONSENT = "consent"
        // The service class lives in the app module; the component name is stable for the settings
        // page's secure-setting detection and must match PersonaControlService.
        const val CONTROL_SERVICE_CLASS = "persona.android.control.PersonaControlService"
    }
}

/** Fail-closed gate error carrying the wire code. */
class ControlGateException(val code: ControlErrorCode, message: String) : RuntimeException(message)

/**
 * Process-wide bridge singleton shared by the app service, the WS runtime and the settings page so
 * consent and the device serial executor are global across pairing scopes.
 */
object ControlBridgeProvider {
    @Volatile
    private var bridge: ControlBridge? = null

    fun get(context: Context): ControlBridge {
        return bridge ?: synchronized(this) {
            bridge ?: ControlBridge(context.applicationContext).also { bridge = it }
        }
    }
}
