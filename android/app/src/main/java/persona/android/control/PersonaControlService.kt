package persona.android.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import persona.platform.control.ControlBridge
import persona.platform.control.ControlBridgeProvider

/**
 * The accessibility service backing the Android phone-control channel (phase 1-4).
 *
 * This class lives in the app module because AccessibilityService registration and the system
 * settings component name are app-level concerns; all protocol, normalization and execution logic
 * lives in `:platform:control` behind [ControlBridge].
 *
 * The service subscribes only to window-state/content events (not every high-frequency event) and
 * requests the capabilities the control channel needs: window content, gestures and screenshots.
 */
class PersonaControlService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        configureServiceInfo()
        bridge().attach(this)
        instance = this
    }

    private fun configureServiceInfo() {
        // The XML metadata already declares canRetrieveWindowContent / canPerformGestures /
        // canTakeScreenshot; refine only the event subscription and flags at connect time.
        val _ = runCatching {
            val info = serviceInfo ?: return@runCatching
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            info.notificationTimeout = 200L
            info.flags = info.flags or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            serviceInfo = info
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Only lightweight foreground-package tracking is needed; the bridge reads trees on demand.
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            if (pkg != null) lastForegroundPackage = pkg
        }
    }

    override fun onInterrupt() {
        // The system interrupts an ongoing operation; no state to undo (gestures are callback-based).
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        bridge().detach(this)
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        bridge().detach(this)
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun bridge(): ControlBridge = ControlBridgeProvider.get(applicationContext)

    companion object {
        @Volatile
        var instance: PersonaControlService? = null
            private set

        @Volatile
        var lastForegroundPackage: String? = null

        fun componentName(context: Context): ComponentName =
            ComponentName(context, PersonaControlService::class.java)

        /** True when this service is listed in the system enabled-accessibility-services setting. */
        fun enabledInSystemSettings(context: Context): Boolean {
            val expected = componentName(context).flattenToString()
            val list = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ).orEmpty()
            return list.split(':').any { entry ->
                entry.equals(expected, ignoreCase = true) ||
                    runCatching { ComponentName.unflattenFromString(entry) == componentName(context) }.getOrDefault(false)
            }
        }
    }
}
