// Owner-only live Android phone screen surface (hub routes /api/v1/phone/control/*; the /api/v1/android/* prefix is
// relayed to the manager and must not carry live frames). The wire shapes mirror server/internal/proto/mobile_control.go:
// the hub answers snapshot with a MobileControlResult and refusals with a non-2xx body {ok:false,error:{code,sent,message}}.
import { ApiError, HubTimeoutError, api } from "./api";

export const ANDROID_CONTROL_POLL_MS = 2000;

export interface MobileImage {
  mime: string;
  /** Base64 payload without the data: prefix. */
  data: string;
  width?: number;
  height?: number;
}

export interface MobileControlErrorWire {
  code: string;
  /** no = not sent (safe to retry); unknown = an input may have reached the phone. */
  sent?: string;
  message?: string;
}

export interface MobileDeviceState {
  interactive?: boolean;
  locked?: boolean;
}

export interface MobileDeviceInfo {
  platform?: string;
  width_px?: number;
  height_px?: number;
  density?: number;
  orientation?: string;
  sdk_int?: number;
  app_version?: string;
}

export interface MobileControlStatus {
  v?: number;
  status?: string;
  service_connected?: boolean;
  accessibility_enabled?: boolean;
  consent?: boolean;
  generation?: number;
  capabilities?: Record<string, boolean>;
  screen?: MobileDeviceState;
  device?: MobileDeviceInfo;
  app_version?: string;
  updated_at_ms?: number;
}

export interface AndroidControlStatusView {
  online: boolean;
  device_id?: string;
  has_feature: boolean;
  status?: MobileControlStatus;
}

export interface MobileScreen {
  app?: { package?: string; label?: string };
  device?: MobileDeviceInfo;
  tree_available?: boolean;
  screenshot_available?: boolean;
  captured_at_ms?: number;
}

export interface MobileControlResult {
  v: number;
  ok: boolean;
  status?: string;
  image?: MobileImage;
  screen?: MobileScreen;
  error?: MobileControlErrorWire;
}

/** A business refusal the UI can name in the person's language. `code` is the hub/device code. */
export class AndroidControlError extends Error {
  code: string;
  sent?: string;
  constructor(code: string, message: string, sent?: string) {
    super(message);
    this.name = "AndroidControlError";
    this.code = code || "unknown";
    this.sent = sent;
  }
}

const CONTROL_PREFIX = "/phone/control";

/** GET status; an AbortSignal cancels the read when the panel closes. */
export function getAndroidControlStatus(signal?: AbortSignal): Promise<AndroidControlStatusView> {
  return api<AndroidControlStatusView>(`${CONTROL_PREFIX}/status`, { signal });
}

/** One screenshot frame. The hub's own deadline is 12 s; give the HTTP call a little more room. */
export function postAndroidSnapshot(deviceId?: string, signal?: AbortSignal): Promise<MobileControlResult> {
  return api<MobileControlResult>(`${CONTROL_PREFIX}/snapshot`, {
    method: "POST",
    json: { device_id: deviceId || undefined },
    timeout: 20_000,
    signal,
  });
}

/** Best-effort stop of the current generation. The device still answers 200 with ok:false when nothing ran. */
export async function postAndroidStop(deviceId?: string, signal?: AbortSignal): Promise<MobileControlResult> {
  const res = await api<MobileControlResult>(`${CONTROL_PREFIX}/stop`, {
    method: "POST",
    json: { device_id: deviceId || undefined },
    timeout: 10_000,
    signal,
  });
  if (res.ok === false && res.error) throw new AndroidControlError(res.error.code, res.error.message ?? "", res.error.sent);
  return res;
}

/** Turns the base64 JPEG/PNG payload into an <img> source. Accepts an already-prefixed data URL defensively. */
export function phoneImageURL(image: Pick<MobileImage, "mime" | "data"> | undefined): string | null {
  if (!image || typeof image.data !== "string" || !image.data) return null;
  if (image.data.startsWith("data:")) return image.data;
  const mime = image.mime && /^image\//.test(image.mime) ? image.mime : "image/jpeg";
  return `data:${mime};base64,${image.data}`;
}

/** Reads the business code out of a failed snapshot body ({error:{code}}), an ApiError code, or a network failure. */
export function normalizeAndroidControlError(e: unknown): AndroidControlError {
  if (e instanceof AndroidControlError) return e;
  if (e instanceof ApiError) {
    const body = e.body as { error?: MobileControlErrorWire; code?: unknown } | undefined;
    const wired = body?.error && typeof body.error === "object" ? body.error : undefined;
    const code = wired?.code || (typeof body?.code === "string" ? body.code : undefined) || `http_${e.status}`;
    return new AndroidControlError(code, wired?.message || e.message, wired?.sent);
  }
  if (e instanceof DOMException && e.name === "AbortError") throw e;
  // The client's own read deadline fired before the hub answered: the phone did not respond in time.
  if (e instanceof HubTimeoutError) return new AndroidControlError("timeout", e.message);
  const msg = e instanceof Error ? e.message : String(e);
  return new AndroidControlError("network", msg);
}
