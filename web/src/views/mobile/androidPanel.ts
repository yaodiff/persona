// Pure state machine for the Android phone screen panel: the latest status view, the last frame, the latest refusal and
// the poll switch. The React hook owns timers and re-entrancy; this module owns every transition so the polling branch
// can be tested without jsdom or fetch.
import { AndroidControlError } from "../../lib/androidControl";
import type { AndroidControlStatusView, MobileControlResult } from "../../lib/androidControl";

export interface PhoneFrame {
  url: string;
  width?: number;
  height?: number;
}

export type StopState = "idle" | "running" | "done" | "failed";

export interface AndroidPanelState {
  status: AndroidControlStatusView | null;
  statusLoading: boolean;
  statusError: AndroidControlError | null;
  frame: PhoneFrame | null;
  /** A snapshot request is on the wire (the first one or a later refresh). */
  snapshotLoading: boolean;
  /** The first frame has not arrived yet: the main area shows the big loading state. */
  initialLoading: boolean;
  /** The latest snapshot refusal; the previous frame stays on screen when present. */
  frameError: AndroidControlError | null;
  /** Auto polling on/off (default on; the hook still gates on document visibility). */
  auto: boolean;
  stopState: StopState;
  lastUpdatedAt: number | null;
}

export const initialAndroidPanelState: AndroidPanelState = {
  status: null,
  statusLoading: true,
  statusError: null,
  frame: null,
  snapshotLoading: false,
  initialLoading: true,
  frameError: null,
  auto: true,
  stopState: "idle",
  lastUpdatedAt: null,
};

export type AndroidPanelAction =
  | { type: "status/start" }
  | { type: "status/ok"; status: AndroidControlStatusView }
  | { type: "status/fail"; error: AndroidControlError }
  | { type: "snapshot/start" }
  | { type: "snapshot/ok"; frame: PhoneFrame | null; result: MobileControlResult; now: number }
  | { type: "snapshot/fail"; error: AndroidControlError }
  | { type: "auto/set"; on: boolean }
  | { type: "stop/start" }
  | { type: "stop/done" }
  | { type: "stop/fail" }
  | { type: "stop/clear" };

export function androidPanelReducer(state: AndroidPanelState, action: AndroidPanelAction): AndroidPanelState {
  switch (action.type) {
    case "status/start":
      return { ...state, statusLoading: true };
    case "status/ok":
      return { ...state, statusLoading: false, statusError: null, status: action.status };
    case "status/fail":
      return { ...state, statusLoading: false, statusError: action.error };
    case "snapshot/start":
      return { ...state, snapshotLoading: true };
    case "snapshot/ok":
      return {
        ...state,
        snapshotLoading: false,
        initialLoading: false,
        frameError: null,
        frame: action.frame ?? state.frame,
        lastUpdatedAt: action.now,
      };
    case "snapshot/fail":
      // A failed background refresh keeps the last frame; the error is shown as a notice under it.
      return { ...state, snapshotLoading: false, initialLoading: false, frameError: action.error };
    case "auto/set":
      return { ...state, auto: action.on };
    case "stop/start":
      return { ...state, stopState: "running" };
    case "stop/done":
      return { ...state, stopState: "done" };
    case "stop/fail":
      return { ...state, stopState: "failed" };
    case "stop/clear":
      return { ...state, stopState: "idle" };
    default:
      return state;
  }
}

export type StatusTone = "ok" | "need" | "plain" | "unknown";

export interface StatusFact {
  id: string;
  /** i18n key of the row label, under the android-control namespace. */
  labelKey: string;
  /** i18n key of a translated value, when the value is one of the closed states. */
  valueKey?: string;
  /** A raw value (app version, resolution) shown as-is. */
  text?: string;
  tone: StatusTone;
}

/** The plain-language status rows the panel draws from the cached control status. */
export function statusFacts(view: AndroidControlStatusView | null): StatusFact[] {
  const st = view?.status;
  const facts: StatusFact[] = [];
  facts.push({
    id: "connection",
    labelKey: "android-control.row_connection",
    valueKey: view?.online ? "android-control.value_online" : "android-control.value_offline",
    tone: view?.online ? "ok" : "need",
  });
  const accessibility = st?.accessibility_enabled;
  facts.push({
    id: "accessibility",
    labelKey: "android-control.row_accessibility",
    valueKey: accessibility === undefined ? "android-control.value_unknown" : accessibility ? "android-control.value_on" : "android-control.value_off",
    tone: accessibility ? "ok" : accessibility === undefined ? "unknown" : "need",
  });
  const consent = st?.consent;
  facts.push({
    id: "consent",
    labelKey: "android-control.row_consent",
    valueKey: consent === undefined ? "android-control.value_unknown" : consent ? "android-control.value_granted" : "android-control.value_not_granted",
    tone: consent ? "ok" : consent === undefined ? "unknown" : "need",
  });
  const screen = st?.screen;
  if (screen?.locked) {
    facts.push({ id: "screen", labelKey: "android-control.row_screen", valueKey: "android-control.value_locked", tone: "need" });
  } else if (screen && screen.interactive === false) {
    facts.push({ id: "screen", labelKey: "android-control.row_screen", valueKey: "android-control.value_screen_off", tone: "need" });
  } else if (screen) {
    facts.push({ id: "screen", labelKey: "android-control.row_screen", valueKey: "android-control.value_unlocked", tone: "ok" });
  } else {
    facts.push({ id: "screen", labelKey: "android-control.row_screen", valueKey: "android-control.value_unknown", tone: "unknown" });
  }
  const appVersion = st?.app_version || st?.device?.app_version;
  facts.push({
    id: "app",
    labelKey: "android-control.row_app",
    text: appVersion || undefined,
    valueKey: appVersion ? undefined : "android-control.value_unknown",
    tone: appVersion ? "plain" : "unknown",
  });
  const w = st?.device?.width_px;
  const h = st?.device?.height_px;
  facts.push({
    id: "resolution",
    labelKey: "android-control.row_resolution",
    text: w && h ? `${w} × ${h}` : undefined,
    valueKey: w && h ? undefined : "android-control.value_unknown",
    tone: w && h ? "plain" : "unknown",
  });
  return facts;
}

/** The blocking copy for the main area when no frame exists yet: the latest refusal wins, then offline status. */
export function blockingError(state: AndroidPanelState): AndroidControlError | null {
  if (state.frame) return null;
  if (state.frameError) return state.frameError;
  if (state.status && !state.status.online) return new AndroidControlError("phone_offline", "status says offline");
  return null;
}
