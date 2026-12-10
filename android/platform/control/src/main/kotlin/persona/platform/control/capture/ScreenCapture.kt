package persona.platform.control.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.util.Base64
import android.view.Display
import persona.platform.control.protocol.ControlErrorCode
import persona.platform.control.protocol.ImagePayload
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A screenshot attempt outcome: either an image or a mapped protocol error code. */
sealed class CaptureResult {
    data class Ok(val image: ImagePayload, val elapsedMs: Long) : CaptureResult()
    data class Failed(val code: ControlErrorCode, val message: String, val retryable: Boolean) : CaptureResult()
}

/**
 * API 30 `takeScreenshot` capture: HardwareBuffer -> software ARGB bitmap -> scaled JPEG -> Base64.
 *
 * Resources are closed/recycled in `finally` blocks. Callbacks run on a dedicated background
 * executor (bitmap copy/JPEG encode must not run on the main thread); the calling device worker
 * blocks on a latch so the serial dispatcher keeps operations ordered. The executor passed in is
 * the service main executor only as a fallback seam; callers normally use the default.
 */
class ScreenCapture(
    private val service: AccessibilityService,
    private val callbackExecutor: Executor = screenshotExecutor,
    private val timeoutMs: Long = 15_000,
) {
    /**
     * Captures the default display. [allowIntervalRetry] performs one back-off retry when the
     * system rejects the call for being too frequent (Gate 0 / platform behavior).
     */
    fun capture(
        maxLongEdgePx: Int = JpegEncoder.DEFAULT_MAX_LONG_EDGE,
        quality: Int = JpegEncoder.DEFAULT_QUALITY,
        allowIntervalRetry: Boolean = true,
    ): CaptureResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return CaptureResult.Failed(ControlErrorCode.UNAVAILABLE, "takeScreenshot requires API 30+", false)
        }
        var result = captureOnce(maxLongEdgePx, quality)
        if (allowIntervalRetry && result is CaptureResult.Failed &&
            result.code == ControlErrorCode.TIMEOUT && result.message.contains("interval", ignoreCase = true)
        ) {
            try { Thread.sleep(400) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            result = captureOnce(maxLongEdgePx, quality)
        }
        return result
    }

    private fun captureOnce(maxLongEdgePx: Int, quality: Int): CaptureResult {
        val latch = CountDownLatch(1)
        val outcome = arrayOfNulls<CaptureResult>(1)
        val started = System.currentTimeMillis()

        try {
            service.takeScreenshot(Display.DEFAULT_DISPLAY, callbackExecutor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    var hardware: Bitmap? = null
                    var software: Bitmap? = null
                    try {
                        val buffer = screenshot.hardwareBuffer
                        hardware = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                        if (hardware == null) {
                            outcome[0] = CaptureResult.Failed(
                                ControlErrorCode.UNAVAILABLE, "wrapHardwareBuffer returned null", false)
                            return
                        }
                        software = hardware.copy(Bitmap.Config.ARGB_8888, false)
                        if (software == null) {
                            outcome[0] = CaptureResult.Failed(
                                ControlErrorCode.UNAVAILABLE, "bitmap copy returned null", false)
                            return
                        }
                        val (targetW, targetH) = JpegEncoder.targetSize(software.width, software.height, maxLongEdgePx)
                        val scaled = if (targetW != software.width || targetH != software.height) {
                            Bitmap.createScaledBitmap(software, targetW, targetH, true)
                        } else software
                        val bytes = encodeJpeg(scaled, quality)
                        if (scaled !== software) scaled.recycle()
                        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                        outcome[0] = CaptureResult.Ok(
                            ImagePayload("image/jpeg", b64, scaled.width, scaled.height),
                            System.currentTimeMillis() - started,
                        )
                    } catch (t: Throwable) {
                        outcome[0] = CaptureResult.Failed(
                            ControlErrorCode.UNAVAILABLE, "screenshot encode failed: ${t.javaClass.simpleName}", false)
                    } finally {
                        software?.recycle()
                        hardware?.recycle()
                        val _ = runCatching { screenshot.hardwareBuffer.close() }
                        latch.countDown()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    outcome[0] = mapFailure(errorCode)
                    latch.countDown()
                }
            })
        } catch (t: Throwable) {
            return CaptureResult.Failed(
                ControlErrorCode.UNAVAILABLE, "takeScreenshot threw: ${t.javaClass.simpleName}", false)
        }

        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
            return CaptureResult.Failed(ControlErrorCode.TIMEOUT, "screenshot timed out after ${timeoutMs}ms", false)
        }
        return outcome[0] ?: CaptureResult.Failed(ControlErrorCode.TIMEOUT, "screenshot produced no result", false)
    }

    private fun encodeJpeg(bitmap: Bitmap, quality: Int): ByteArray {
        val out = ByteArrayOutputStream(256 * 1024)
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
        var bytes = out.toByteArray()
        // One quality step down if the base64 budget would be exceeded.
        val adjusted = JpegEncoder.qualityForByteCount(bytes.size, quality)
        if (adjusted != quality) {
            val out2 = ByteArrayOutputStream(256 * 1024)
            bitmap.compress(Bitmap.CompressFormat.JPEG, adjusted, out2)
            bytes = out2.toByteArray()
        }
        return bytes
    }

    private fun mapFailure(code: Int): CaptureResult.Failed = when (code) {
        AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
            CaptureResult.Failed(ControlErrorCode.SECURE_WINDOW, "secure window blocks screenshots", false)
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ->
            CaptureResult.Failed(ControlErrorCode.TIMEOUT, "screenshot interval too short", true)
        AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ->
            CaptureResult.Failed(ControlErrorCode.ACCESSIBILITY_OFF, "accessibility access missing", false)
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY ->
            CaptureResult.Failed(ControlErrorCode.UNSUPPORTED_DISPLAY, "screenshot display is invalid", false)
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR ->
            CaptureResult.Failed(ControlErrorCode.UNAVAILABLE, "screenshot internal error", true)
        else -> CaptureResult.Failed(ControlErrorCode.UNAVAILABLE, "screenshot failed code=$code", true)
    }

    companion object {
        private val screenshotExecutor: Executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "persona-control-shot").apply { isDaemon = true }
        }
    }
}
