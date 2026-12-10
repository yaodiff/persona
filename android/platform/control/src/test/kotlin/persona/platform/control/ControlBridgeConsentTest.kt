package persona.platform.control

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import persona.platform.control.protocol.ControlErrorCode

/** Fail-closed consent behavior: default false, and no device call may proceed without it. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class ControlBridgeConsentTest {

    private fun bridge(): ControlBridge =
        ControlBridge(ApplicationProvider.getApplicationContext<Context>()).also { it.setConsent(false) }

    @Test fun consentDefaultsToFalseAndGateBlocks() {
        val b = bridge()
        assertFalse(b.consent.value)
        val error = b.readyError()
        assertNotNull(error)
        assertEquals(ControlErrorCode.ACCESSIBILITY_OFF, error!!.code)
    }

    @Test fun grantingConsentWithoutServiceStillReportsNotConnected() {
        val b = bridge()
        b.setConsent(true)
        assertEquals(true, b.consent.value)
        // No service attached in the Robolectric process: still fail closed.
        val error = b.readyError()
        assertNotNull(error)
        assertEquals(ControlErrorCode.ACCESSIBILITY_OFF, error!!.code)
    }

    @Test fun clearingConsentRevokes() {
        val b = bridge()
        b.setConsent(true)
        b.clearConsent()
        assertFalse(b.consent.value)
        assertNotNull(b.readyError())
    }

    @Test fun lookFailsClosedWithoutConsent() = runTest {
        val b = bridge()
        val result = runCatching {
            b.look(persona.platform.control.protocol.LookOptions(
                screenshot = false, tree = true, maxNodes = 10, includeInvisible = false))
        }
        val error = result.exceptionOrNull()
        assertTrue(error is ControlGateException)
        assertEquals(ControlErrorCode.ACCESSIBILITY_OFF, (error as ControlGateException).code)
    }

    private fun assertTrue(value: Boolean) = org.junit.Assert.assertTrue(value)
}
