package persona.platform.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.platform.control.capture.JpegEncoder

class JpegEncoderTest {
    @Test fun keepsSmallImagesUntouched() {
        assertEquals(800 to 600, JpegEncoder.targetSize(800, 600, 1600))
    }

    @Test fun scalesLongEdgeDownKeepingAspectRatio() {
        val (w, h) = JpegEncoder.targetSize(320, 640, 1600)
        assertEquals(320, w); assertEquals(640, h) // long edge 640 < 1600
        val (w2, h2) = JpegEncoder.targetSize(1080, 2400, 1600)
        assertEquals(720, w2)
        assertEquals(1600, h2)
    }

    @Test fun landscapeScalesWidth() {
        val (w, h) = JpegEncoder.targetSize(3000, 1200, 1600)
        assertEquals(1600, w)
        assertEquals(640, h)
    }

    @Test fun neverUpscales() {
        val (w, h) = JpegEncoder.targetSize(100, 200, 1600)
        assertEquals(100, w); assertEquals(200, h)
    }

    @Test fun base64LengthIsPadded() {
        // 1-3 raw bytes each encode to 4 base64 chars (padding included); 4-6 to 8.
        assertEquals(4, JpegEncoder.base64Length(1))
        assertEquals(4, JpegEncoder.base64Length(2))
        assertEquals(4, JpegEncoder.base64Length(3))
        assertEquals(8, JpegEncoder.base64Length(4))
        assertEquals(8, JpegEncoder.base64Length(6))
    }

    @Test fun lowersQualityOnlyWhenBudgetExceeded() {
        assertEquals(72, JpegEncoder.qualityForByteCount(1000, 72))
        val huge = JpegEncoder.MAX_BASE64_CHARS * 2
        val q = JpegEncoder.qualityForByteCount(huge, 72)
        assertTrue(q < 72)
        assertTrue(q >= 30)
    }
}
