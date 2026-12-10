package persona.platform.control

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import persona.platform.control.protocol.DeviceInfo

/** Reads the lightweight device facts the protocol's `device` object and lock checks need. */
class DeviceState(private val context: Context) {

    fun isInteractive(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return runCatching { pm.isInteractive }.getOrDefault(true)
    }

    fun isLocked(): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
        return runCatching { km.isKeyguardLocked || km.isDeviceLocked }.getOrDefault(false)
    }

    fun orientation(): String {
        val config = context.resources.configuration
        return if (config.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) "landscape" else "portrait"
    }

    fun screenSizePx(): Pair<Int, Int> {
        val metrics = context.resources.displayMetrics
        // Prefer the current window metrics on API 30+; displayMetrics already reflects the real
        // default display size in the common case and needs no extra permission.
        return metrics.widthPixels to metrics.heightPixels
    }

    fun appVersion(): String = runCatching {
        val pm = context.packageManager
        val info = pm.getPackageInfo(context.packageName, 0)
        info.versionName ?: "unknown"
    }.getOrDefault("unknown")

    fun deviceInfo(displayId: Int = 0): DeviceInfo {
        val (w, h) = screenSizePx()
        return DeviceInfo(
            widthPx = w,
            heightPx = h,
            density = context.resources.displayMetrics.density,
            orientation = orientation(),
            interactive = isInteractive(),
            locked = isLocked(),
            sdkInt = Build.VERSION.SDK_INT,
            appVersion = appVersion(),
            displayId = displayId,
        )
    }

    /** Best-effort foreground package from the accessibility service is supplied by the bridge. */
    fun currentAppLabel(packageName: String?): String? {
        if (packageName == null) return null
        return runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
        }.getOrNull()
    }
}
