// The phone's control refusal codes (server/internal/proto/mobile_control.go MobileErr*) mapped to plain words in the
// interface language. The panel shows a title and the one next step; codes stay out of the everyday view.
import { t } from "../../i18n";
import type { AndroidControlError } from "../../lib/androidControl";

export interface AndroidControlCopy {
  title: string;
  hint: string;
}

/** Copy for a normalized control error; unknown codes get the generic title/hint rather than the raw code. */
export function androidControlErrorCopy(error: AndroidControlError | null | undefined): AndroidControlCopy {
  const code = error?.code ?? "unknown";
  switch (code) {
    case "phone_offline":
      return { title: t("android-control.err_offline_title"), hint: t("android-control.err_offline_hint") };
    case "app_upgrade_required":
      return { title: t("android-control.err_app_upgrade_title"), hint: t("android-control.err_app_upgrade_hint") };
    case "hub_upgrade_required":
      return { title: t("android-control.err_hub_upgrade_title"), hint: t("android-control.err_hub_upgrade_hint") };
    case "locked":
      return { title: t("android-control.err_locked_title"), hint: t("android-control.err_locked_hint") };
    case "screen_off":
      return { title: t("android-control.err_screen_off_title"), hint: t("android-control.err_screen_off_hint") };
    case "accessibility_off":
      return { title: t("android-control.err_accessibility_off_title"), hint: t("android-control.err_accessibility_off_hint") };
    case "consent_required":
      return { title: t("android-control.err_consent_required_title"), hint: t("android-control.err_consent_required_hint") };
    case "secure_window":
      return { title: t("android-control.err_secure_window_title"), hint: t("android-control.err_secure_window_hint") };
    case "timeout":
      return { title: t("android-control.err_timeout_title"), hint: t("android-control.err_timeout_hint") };
    case "busy":
      return { title: t("android-control.err_busy_title"), hint: t("android-control.err_busy_hint") };
    case "unavailable":
      return { title: t("android-control.err_unavailable_title"), hint: t("android-control.err_unavailable_hint") };
    case "interrupted":
      return { title: t("android-control.err_interrupted_title"), hint: t("android-control.err_interrupted_hint") };
    case "unsupported_display":
      return { title: t("android-control.err_unsupported_display_title"), hint: t("android-control.err_unsupported_display_hint") };
    case "invalid_argument":
      return { title: t("android-control.err_invalid_argument_title"), hint: t("android-control.err_invalid_argument_hint") };
    case "network":
    case "http_500":
    case "http_502":
    case "http_503":
    case "http_504":
      return { title: t("android-control.err_network_title"), hint: t("android-control.err_network_hint") };
    default:
      return { title: t("android-control.err_unknown_title"), hint: t("android-control.err_unknown_hint") };
  }
}
