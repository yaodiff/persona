package persona.platform.control

import persona.platform.control.protocol.ControlErrorCode
import persona.platform.control.protocol.StepOutcome

/**
 * Outcome of one atomic do-step. [delivery] mirrors the wire vocabulary; when the step was
 * rejected before leaving the device [error] is set and the runtime maps it to a control_result
 * error (the step result itself is then replaced by the failure envelope).
 */
data class ActionResult(
    val delivery: String, // sent | not_sent | unknown
    val effect: String,
    val clickMethod: String? = null,
    val elapsedMs: Long = 0,
    val errorCode: ControlErrorCode? = null,
    val errorMessage: String? = null,
) {
    fun toOutcome(): StepOutcome = StepOutcome(
        delivery = delivery,
        effect = effect,
        clickMethod = clickMethod,
        elapsedMs = elapsedMs,
    )

    val failed: Boolean get() = errorCode != null
}
