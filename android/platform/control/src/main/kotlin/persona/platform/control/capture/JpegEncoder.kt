package persona.platform.control.capture

/**
 * Pure image sizing / encoding policy, separated from Android Bitmap so the scaling math and the
 * byte limits can be unit-tested on the JVM. Actual JPEG compression happens in [ScreenCapture].
 */
object JpegEncoder {
    const val DEFAULT_MAX_LONG_EDGE = 1600
    const val DEFAULT_QUALITY = 72
    /** Base64 payload budget: keeps one frame comfortably inside WebSocket message limits. */
    const val MAX_BASE64_CHARS = 8_000_000

    /**
     * Returns the target size keeping aspect ratio, scaling down only when the long edge exceeds
     * [maxLongEdgePx]. Smaller images are never upscaled.
     */
    fun targetSize(width: Int, height: Int, maxLongEdgePx: Int = DEFAULT_MAX_LONG_EDGE): Pair<Int, Int> {
        require(width > 0 && height > 0) { "image dimensions must be positive" }
        val longest = maxOf(width, height)
        if (longest <= maxLongEdgePx) return width to height
        val scale = maxLongEdgePx.toDouble() / longest
        val targetW = (width * scale).toInt().coerceAtLeast(1)
        val targetH = (height * scale).toInt().coerceAtLeast(1)
        return targetW to targetH
    }

    /** Base64 length of [byteCount] raw bytes (with padding). */
    fun base64Length(byteCount: Int): Int = ((byteCount + 2) / 3) * 4

    /**
     * If the encoded bytes would produce a base64 payload over [MAX_BASE64_CHARS], return a lower
     * quality (one step); otherwise keep [quality].
     */
    fun qualityForByteCount(byteCount: Int, quality: Int): Int {
        if (base64Length(byteCount) <= MAX_BASE64_CHARS) return quality
        return (quality * 0.7f).toInt().coerceIn(30, quality)
    }
}
