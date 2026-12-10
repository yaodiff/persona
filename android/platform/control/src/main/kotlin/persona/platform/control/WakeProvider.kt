package persona.platform.control

/**
 * Placeholder seam for vendor push / wake delivery of control calls (phase 3). The phase 1-4
 * implementation deliberately adds no FCM or vendor-push dependency: the existing HubService
 * foreground connection and ConnectionWatchdog keep the channel reachable. A future extension can
 * implement this to wake the device before a control call; the no-op implementation never sends
 * network traffic.
 */
interface WakeProvider {
    /** Best-effort wake of the app/connection for an incoming control call; no-op by default. */
    fun wake(reason: String = "control_call") {}

    object Noop : WakeProvider
}
