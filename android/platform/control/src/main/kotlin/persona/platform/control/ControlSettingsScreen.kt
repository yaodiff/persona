package persona.platform.control

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import persona.core.designsystem.GroupPosition
import persona.core.designsystem.JButton
import persona.core.designsystem.JButtonKind
import persona.core.designsystem.JButtonSize
import persona.core.designsystem.JGroupItem
import persona.core.designsystem.JNotice
import persona.core.designsystem.JRow
import persona.core.designsystem.JSectionHeader
import persona.core.designsystem.JSwitchRow
import persona.core.designsystem.JListPage
import persona.core.designsystem.PersonaTheme
import persona.core.designsystem.Status
import persona.core.designsystem.Tokens
import persona.core.designsystem.dense
import persona.core.navigation.Navigator
import persona.platform.control.protocol.ControlErrorCode

@Serializable
@SerialName("persona.platform.control.ControlSettingsRoute")
data object ControlSettingsRoute : NavKey

/** One test-look result rendered on the page. */
private data class TestView(
    val nodeCount: Int,
    val truncated: Boolean,
    val imageBase64: String?,
    val secureBlocked: Boolean,
    val error: String?,
)

/**
 * Owner-facing setup and diagnostics for phone control. The four plain-language steps explain what
 * the capability does, where data goes, the approval boundary and how to enable the system
 * service. Consent is stored by [ControlBridge] and defaults to false; revoking clears it and the
 * runtime fails closed.
 */
@Composable
fun ControlSettingsScreen(
    bridge: ControlBridge,
    navigator: Navigator,
    hubSupportsControl: Boolean = true,
) {
    val context = LocalContext.current
    val diagnostics by bridge.diagnostics.collectAsStateWithLifecycle()
    val consent by bridge.consent.collectAsStateWithLifecycle()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var test by remember { mutableStateOf<TestView?>(null) }
    var testing by remember { mutableStateOf(false) }
    var showRevokeConfirm by remember { mutableStateOf(false) }

    fun openAccessibilitySettings() {
        val _ = runCatching {
            context.startActivity(
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    JListPage(title = stringResource(R.string.control_title), onBack = navigator::back) {
        item {
            Text(
                stringResource(R.string.control_intro),
                Modifier.padding(bottom = Tokens.Space.m.dense),
                style = PersonaTheme.type.callout,
                color = PersonaTheme.palette.ink2,
            )
        }
        if (!hubSupportsControl) {
            item {
                JNotice(stringResource(R.string.control_hub_required), status = Status.NeedsYou)
            }
        }

        item { JSectionHeader(stringResource(R.string.control_step_what_title)) }
        item { JGroupItem(GroupPosition.Single) { InfoLine(stringResource(R.string.control_step_what_body)) } }
        item { JSectionHeader(stringResource(R.string.control_step_privacy_title)) }
        item { JGroupItem(GroupPosition.Single) { InfoLine(stringResource(R.string.control_step_privacy_body)) } }
        item { JSectionHeader(stringResource(R.string.control_step_safety_title)) }
        item { JGroupItem(GroupPosition.Single) { InfoLine(stringResource(R.string.control_step_safety_body)) } }
        item { JSectionHeader(stringResource(R.string.control_step_enable_title)) }
        item { JGroupItem(GroupPosition.Single) { InfoLine(stringResource(R.string.control_step_enable_body)) } }

        item {
            Row(
                Modifier.fillMaxWidth().padding(vertical = Tokens.Space.s.dense),
                horizontalArrangement = Arrangement.spacedBy(Tokens.Space.s.dense),
            ) {
                if (!consent) {
                    JButton(
                        stringResource(R.string.control_allow_continue),
                        onClick = {
                            bridge.setConsent(true)
                            openAccessibilitySettings()
                        },
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    JButton(
                        stringResource(R.string.control_open_accessibility),
                        onClick = { openAccessibilitySettings() },
                        modifier = Modifier.weight(1f),
                        kind = JButtonKind.Secondary,
                    )
                }
            }
        }
        item {
            JSwitchRow(
                title = stringResource(R.string.control_consent_switch),
                checked = consent,
                onCheckedChange = { value ->
                    if (value) {
                        bridge.setConsent(true)
                        openAccessibilitySettings()
                    } else {
                        showRevokeConfirm = true
                    }
                },
                subtitle = stringResource(
                    if (consent) R.string.control_status_consent_on else R.string.control_status_consent_off),
            )
        }
        if (showRevokeConfirm) {
            item {
                JNotice(
                    stringResource(R.string.control_revoke_confirm),
                    status = Status.NeedsYou,
                    actionLabel = stringResource(R.string.control_revoke),
                    onAction = {
                        bridge.clearConsent()
                        showRevokeConfirm = false
                    },
                )
            }
        }

        item { JSectionHeader(stringResource(R.string.control_status_header)) }
        item {
            JGroupItem(GroupPosition.of(0, 2)) {
                JRow(
                    stringResource(R.string.control_consent_label),
                    value = stringResource(if (consent) R.string.control_status_consent_on
                    else R.string.control_status_consent_off),
                )
            }
        }
        item {
            JGroupItem(GroupPosition.of(1, 2)) {
                JRow(
                    stringResource(R.string.control_service_label),
                    value = stringResource(if (diagnostics.accessibilityEnabled) R.string.control_status_service_on
                    else R.string.control_status_service_off),
                )
            }
        }
        item {
            JGroupItem(GroupPosition.Single) {
                JRow(
                    stringResource(R.string.control_status_connected),
                    value = stringResource(if (diagnostics.serviceConnected) R.string.control_status_connected
                    else R.string.control_status_disconnected),
                )
            }
        }
        item {
            JGroupItem(GroupPosition.Single) {
                JRow(stringResource(R.string.control_status_generation, diagnostics.generation))
            }
        }

        item { JSectionHeader(stringResource(R.string.control_test_header)) }
        item {
            JButton(
                text = stringResource(if (testing) R.string.control_test_running else R.string.control_test_look),
                onClick = {
                    if (testing) return@JButton
                    testing = true
                    scope.launch {
                        val result = runCatching { bridge.testLook() }
                        testing = false
                        test = result.fold(
                            onSuccess = { look ->
                                TestView(
                                    nodeCount = look.nodes.size,
                                    truncated = look.truncated,
                                    imageBase64 = look.image?.dataBase64,
                                    secureBlocked = look.imageFailure?.code == ControlErrorCode.SECURE_WINDOW,
                                    error = null,
                                )
                            },
                            onFailure = { e ->
                                val code = (e as? ControlGateException)?.code?.wire ?: "unavailable"
                                TestView(0, false, null, false, code)
                            },
                        )
                    }
                },
                enabled = !testing && consent,
                kind = JButtonKind.Secondary,
                size = JButtonSize.Medium,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        test?.let { view ->
            item {
                JNotice(
                    when {
                        view.error != null -> stringResource(R.string.control_test_failed, view.error)
                        else -> stringResource(R.string.control_test_nodes, view.nodeCount)
                    },
                    status = if (view.error != null) Status.NeedsYou else Status.Idle,
                )
            }
            if (view.truncated) {
                item { JNotice(stringResource(R.string.control_test_truncated)) }
            }
            if (view.secureBlocked) {
                item { JNotice(stringResource(R.string.control_test_secure), status = Status.Unknown) }
            }
            view.imageBase64?.let { b64 ->
                item {
                    val bitmap = remember(b64) {
                        runCatching {
                            val bytes = android.util.Base64.decode(b64, android.util.Base64.NO_WRAP)
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        }.getOrNull()
                    }
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = stringResource(R.string.control_test_look),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(Tokens.Size.box280)
                                .clip(RoundedCornerShape(Tokens.Radius.card)),
                        )
                    }
                }
            }
        }

        item { JSectionHeader(stringResource(R.string.control_diagnostic_header)) }
        diagnostics.lastLookElapsedMs?.let { elapsed ->
            item {
                JGroupItem(GroupPosition.Single) {
                    JRow(stringResource(
                        R.string.control_last_look,
                        elapsed,
                        diagnostics.lastLookNodeCount ?: 0,
                    ))
                }
            }
        }
        diagnostics.lastError?.let { error ->
            item {
                JGroupItem(GroupPosition.Single) {
                    JRow(stringResource(R.string.control_last_error, error))
                }
            }
        }
        item {
            Text(
                stringResource(R.string.control_background_note),
                Modifier.padding(top = Tokens.Space.s.dense),
                style = PersonaTheme.type.caption,
                color = PersonaTheme.palette.ink3,
            )
        }
    }
}

@Composable
private fun InfoLine(text: String) {
    Text(
        text,
        Modifier
            .fillMaxWidth()
            .padding(
                horizontal = Tokens.Space.m.dense,
                vertical = Tokens.Space.sm.dense,
            ),
        style = PersonaTheme.type.callout,
        color = PersonaTheme.palette.ink2,
    )
}

/** Opens the app details settings page (kept for future deep links / diagnostics). */
@Suppress("unused")
private fun openAppDetails(context: android.content.Context) {
    val _ = runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
