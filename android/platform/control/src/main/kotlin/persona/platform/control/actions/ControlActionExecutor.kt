package persona.platform.control.actions

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import persona.platform.control.ActionResult
import persona.platform.control.protocol.ControlErrorCode
import persona.platform.control.protocol.ControlStep
import persona.platform.control.tree.AccessibilityTreeReader
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Executes one atomic do-step against an [AccessibilityService].
 *
 * All methods must be called on the bridge's single serial worker: device operations are ordered
 * and gesture callbacks are awaited there. Delivery semantics follow the contract:
 * - rejected before dispatch -> `not_sent` (+ error code);
 * - gesture callback timeout/cancel -> `unknown` (the gesture may have reached the screen);
 * - completed callback / accepted action -> `sent`.
 *
 * The executor never reads back state to judge business effect: Go re-looks after each step.
 */
class ControlActionExecutor(
    private val service: AccessibilityService,
    private val reader: AccessibilityTreeReader,
    private val launchPackageOverride: ((String) -> Boolean)? = null,
) {
    private val launchPackage: (String) -> Boolean = launchPackageOverride ?: { pkg -> launchApp(pkg) }
    private val mainHandler = Handler(Looper.getMainLooper())

    fun execute(step: ControlStep): ActionResult {
        val started = System.currentTimeMillis()
        return try {
            val result = when (step.action) {
                "tap_point" -> tapPoint(requireNotNull(step.x), requireNotNull(step.y), step.durationMs ?: TAP_DURATION_MS)
                "tap_node" -> tapNode(step)
                "long_press" -> longPress(step)
                "swipe" -> swipe(step)
                "scroll" -> scroll(step)
                "type", "set_text" -> setText(requireNotNull(step.text))
                "key" -> globalKey(requireNotNull(step.key))
                "launch" -> launch(requireNotNull(step.packageName))
                "wait" -> wait(step.ms ?: step.durationMs ?: 0L)
                else -> ActionResult("not_sent", "unknown action ${step.action}",
                    errorCode = ControlErrorCode.INVALID_ARGUMENT, errorMessage = step.action)
            }
            result.copy(elapsedMs = System.currentTimeMillis() - started)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            ActionResult("unknown", "interrupted while executing ${step.action}",
                elapsedMs = System.currentTimeMillis() - started,
                errorCode = ControlErrorCode.INTERRUPTED, errorMessage = "interrupted")
        } catch (t: Throwable) {
            ActionResult("unknown", "${step.action} failed: ${t.javaClass.simpleName}",
                elapsedMs = System.currentTimeMillis() - started,
                errorCode = ControlErrorCode.UNAVAILABLE, errorMessage = t.message?.take(200))
        }
    }

    // ---- gestures -----------------------------------------------------------

    fun tapPoint(x: Int, y: Int, durationMs: Long): ActionResult {
        val duration = durationMs.coerceIn(1, 2000)
        val outcome = dispatchGesture(
            path = Path().apply { moveTo(x.toFloat(), y.toFloat()) },
            durationMs = duration,
            label = "tap",
        )
        return when (outcome) {
            GestureOutcome.Dispatched -> ActionResult("sent", "tap at $x,$y completed")
            GestureOutcome.Rejected -> ActionResult("not_sent", "gesture dispatch rejected at $x,$y",
                errorCode = ControlErrorCode.UNAVAILABLE, errorMessage = "dispatchGesture returned false")
            GestureOutcome.Cancelled -> ActionResult("unknown", "tap gesture cancelled at $x,$y")
            GestureOutcome.Timeout -> ActionResult("unknown", "tap gesture timed out at $x,$y",
                errorCode = ControlErrorCode.TIMEOUT)
        }
    }

    private fun longPress(step: ControlStep): ActionResult {
        val duration = (step.durationMs ?: LONG_PRESS_MS).coerceIn(300, 5000)
        val coords = resolveNodeCenter(step) ?: return ActionResult(
            "not_sent", "long_press target not found",
            errorCode = ControlErrorCode.UNAVAILABLE, errorMessage = "node/coords unavailable")
        val outcome = dispatchGesture(Path().apply { moveTo(coords.first.toFloat(), coords.second.toFloat()) }, duration, "long_press")
        return when (outcome) {
            GestureOutcome.Dispatched -> ActionResult("sent", "long press at ${coords.first},${coords.second} completed")
            GestureOutcome.Rejected -> ActionResult("not_sent", "long press dispatch rejected",
                errorCode = ControlErrorCode.UNAVAILABLE, errorMessage = "dispatchGesture returned false")
            GestureOutcome.Cancelled -> ActionResult("unknown", "long press cancelled")
            GestureOutcome.Timeout -> ActionResult("unknown", "long press timed out",
                errorCode = ControlErrorCode.TIMEOUT)
        }
    }

    private fun swipe(step: ControlStep): ActionResult {
        val x = requireNotNull(step.x); val y = requireNotNull(step.y)
        val duration = (step.ms ?: step.durationMs ?: SWIPE_DURATION_MS).coerceIn(50, 5000)
        // The wire swipe carries a start point and a direction; derive the end point from the
        // screen metrics (distance ~45% of the axis, matching Gate 0's scroll swipe).
        val endX: Int; val endY: Int
        val metrics = service.resources.displayMetrics
        val dx = metrics.widthPixels; val dy = metrics.heightPixels
        when (step.direction) {
            "up" -> { endX = x; endY = (y - dy * SWIPE_FRACTION).toInt().coerceAtLeast(0) }
            "down" -> { endX = x; endY = (y + dy * SWIPE_FRACTION).toInt().coerceAtMost(dy) }
            "left" -> { endX = (x - dx * SWIPE_FRACTION).toInt().coerceAtLeast(0); endY = y }
            "right" -> { endX = (x + dx * SWIPE_FRACTION).toInt().coerceAtMost(dx); endY = y }
            else -> {
                // No direction: caller must have supplied end through duration? The wire shape has
                // no end fields, so direction is required for swipe.
                return ActionResult("not_sent", "swipe needs a direction",
                    errorCode = ControlErrorCode.INVALID_ARGUMENT, errorMessage = "missing direction")
            }
        }
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()); lineTo(endX.toFloat(), endY.toFloat()) }
        val outcome = dispatchGesture(path, duration, "swipe")
        return when (outcome) {
            GestureOutcome.Dispatched -> ActionResult("sent", "swipe ${step.direction} completed")
            GestureOutcome.Rejected -> ActionResult("not_sent", "swipe dispatch rejected",
                errorCode = ControlErrorCode.UNAVAILABLE, errorMessage = "dispatchGesture returned false")
            GestureOutcome.Cancelled -> ActionResult("unknown", "swipe cancelled")
            GestureOutcome.Timeout -> ActionResult("unknown", "swipe timed out",
                errorCode = ControlErrorCode.TIMEOUT)
        }
    }

    // ---- node actions --------------------------------------------------------

    private fun tapNode(step: ControlStep): ActionResult {
        val nodeId = step.nodeId
        if (nodeId == null) {
            // Coordinate-only tap encoded as tap_node.
            val x = step.x; val y = step.y
            if (x == null || y == null) {
                return ActionResult("not_sent", "tap_node needs node_id",
                    errorCode = ControlErrorCode.INVALID_ARGUMENT, errorMessage = "node_id missing")
            }
            return tapPoint(x, y, step.durationMs ?: TAP_DURATION_MS).copy(clickMethod = "gesture")
        }
        // Fast path: ACTION_CLICK on the node. Gate 0 proved it can return true without effect;
        // we only report dispatch, Go re-looks and retries with coordinates.
        val actionSent = reader.withNodeAtId(nodeId) { node ->
            val clicked = runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
            clicked
        }
        if (actionSent == true) {
            return ActionResult("sent", "ACTION_CLICK dispatched for node $nodeId", clickMethod = "action")
        }
        if (actionSent == null) {
            return ActionResult("not_sent", "node $nodeId not found", clickMethod = "failed",
                errorCode = ControlErrorCode.UNAVAILABLE, errorMessage = "node id not found in current tree")
        }
        // ACTION_CLICK returned false: coordinate gesture at the node center.
        val center = reader.withNodeAtId(nodeId) { node ->
            val rect = android.graphics.Rect()
            node.getBoundsInScreen(rect)
            rect.centerX() to rect.centerY()
        } ?: return ActionResult("not_sent", "node $nodeId vanished before gesture", clickMethod = "failed",
            errorCode = ControlErrorCode.UNAVAILABLE, errorMessage = "node bounds unavailable")
        val gesture = tapPoint(center.first, center.second, TAP_DURATION_MS)
        return gesture.copy(clickMethod = if (gesture.delivery == "sent") "gesture" else "failed")
    }

    private fun scroll(step: ControlStep): ActionResult {
        val forward = when (step.direction) {
            "up", "forward", null -> true // content moves up / forward
            "down", "backward" -> false
            "left" -> true
            "right" -> false
            else -> true
        }
        val scroller = reader.findScrollableNode()
        val performed = if (scroller == null) false else try {
            val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            runCatching { scroller.performAction(action) }.getOrDefault(false)
        } finally {
            AccessibilityTreeReader.recycleQuietly(scroller)
        }
        if (performed) {
            return ActionResult("sent", "scroll action ${if (forward) "forward" else "backward"} dispatched",
                clickMethod = "action")
        }
        // Fallback: coordinate swipe across the middle of the screen.
        val metrics = service.resources.displayMetrics
        val x = metrics.widthPixels / 2
        val y = metrics.heightPixels / 2
        val fake = ControlStep(
            action = "swipe", x = x, y = y, direction = if (forward) "up" else "down",
            ms = SCROLL_SWIPE_MS,
        )
        val swipeResult = swipe(fake)
        return swipeResult.copy(clickMethod = if (swipeResult.delivery == "sent") "gesture" else "failed",
            effect = "scroll ${if (forward) "forward" else "backward"} via ${if (swipeResult.delivery == "sent") "swipe" else "failed"}")
    }

    // ---- text / keys / launch / wait ----------------------------------------

    private fun setText(text: String): ActionResult {
        if (text.isEmpty()) {
            return ActionResult("not_sent", "empty text",
                errorCode = ControlErrorCode.INVALID_ARGUMENT, errorMessage = "text is empty")
        }
        val target = reader.findEditableNode()
            ?: return ActionResult("not_sent", "no editable node",
                errorCode = ControlErrorCode.UNAVAILABLE, errorMessage = "no focused or visible editable field")
        val accepted = try {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (t: Throwable) {
            false
        } finally {
            AccessibilityTreeReader.recycleQuietly(target)
        }
        // Deliberately no immediate read-back (Gate 0: Flutter refresh lag gives false negatives).
        return if (accepted) ActionResult("sent", "SET_TEXT dispatched (${text.codePointCount(0, text.length)} code points)")
        else ActionResult("not_sent", "ACTION_SET_TEXT returned false",
            errorCode = ControlErrorCode.UNAVAILABLE, errorMessage = "field rejected SET_TEXT")
    }

    private fun globalKey(key: String): ActionResult {
        val action = when (key) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            else -> return ActionResult("not_sent", "unsupported key $key",
                errorCode = ControlErrorCode.INVALID_ARGUMENT, errorMessage = key)
        }
        val done = runCatching { service.performGlobalAction(action) }.getOrDefault(false)
        return if (done) ActionResult("sent", "global $key dispatched")
        else ActionResult("not_sent", "global action $key rejected",
            errorCode = ControlErrorCode.UNAVAILABLE, errorMessage = "performGlobalAction returned false")
    }

    private fun launch(packageName: String): ActionResult {
        val ok = launchPackage(packageName)
        return if (ok) ActionResult("sent", "launch intent sent for $packageName")
        else ActionResult("not_sent", "no launch intent for $packageName",
            errorCode = ControlErrorCode.UNAVAILABLE, errorMessage = "getLaunchIntentForPackage returned null")
    }

    private fun wait(ms: Long): ActionResult {
        Thread.sleep(ms.coerceIn(0, MAX_WAIT_MS))
        return ActionResult("sent", "waited ${ms}ms")
    }

    // ---- gestures plumbing ---------------------------------------------------

    private sealed interface GestureOutcome {
        data object Dispatched : GestureOutcome
        data object Rejected : GestureOutcome
        data object Cancelled : GestureOutcome
        data object Timeout : GestureOutcome
    }

    private fun dispatchGesture(path: Path, durationMs: Long, label: String): GestureOutcome {
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val latch = CountDownLatch(1)
        val cancelled = booleanArrayOf(false)
        val dispatched = try {
            service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gesture: GestureDescription?) { latch.countDown() }
                override fun onCancelled(gesture: GestureDescription?) {
                    cancelled[0] = true
                    latch.countDown()
                }
            }, mainHandler)
        } catch (t: Throwable) {
            return GestureOutcome.Rejected
        }
        if (!dispatched) return GestureOutcome.Rejected
        val finished = latch.await(GESTURE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        if (!finished) return GestureOutcome.Timeout
        return if (cancelled[0]) GestureOutcome.Cancelled else GestureOutcome.Dispatched
    }

    private fun resolveNodeCenter(step: ControlStep): Pair<Int, Int>? {
        if (step.x != null && step.y != null) return step.x to step.y
        val id = step.nodeId ?: return null
        return reader.withNodeAtId(id) { node ->
            val rect = android.graphics.Rect()
            node.getBoundsInScreen(rect)
            rect.centerX() to rect.centerY()
        }
    }

    private fun launchApp(packageName: String): Boolean {
        val intent = service.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching { service.startActivity(intent); true }.getOrDefault(false)
    }

    private companion object {
        const val TAP_DURATION_MS = 16L
        const val LONG_PRESS_MS = 600L
        const val SWIPE_DURATION_MS = 350L
        const val SCROLL_SWIPE_MS = 350L
        const val GESTURE_TIMEOUT_MS = 5_000L
        const val SWIPE_FRACTION = 0.45f
        const val MAX_WAIT_MS = 10_000L
    }
}
