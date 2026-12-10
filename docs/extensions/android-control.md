# Android phone control (AccessibilityService)

The `android` extension lets the assistant see and operate the owner's Android phone directly through the
Persona app's authenticated hub WebSocket. It is separate from `extension.iphone`, which reaches iPhones through
a paired computer and the node bridge.

The feature is **off by default**. It is intended for the owner's own device and private/sideloaded builds; the
model-driven accessibility use is not presented as an accessibility aid.

## Parts

- **Android app** (`android/platform/control`, `PersonaControlService` in the app module): an independent
  `AccessibilityService` that reads the normalized window tree, takes API 30+ screenshots, and performs gestures,
  text and global actions. It is a separate service from the capsule keeper, which deliberately reads no window
  content.
- **Hub** (`server/internal/hub/phone_control*.go`): the internal `phone.control` app.call routes to the live
  device connection that advertised `android_control_v1`; it caches `control_status` and serves the owner-only
  `GET /api/v1/phone/control/status`, `POST /api/v1/phone/control/snapshot` and `…/stop` routes.
- **Manager** (`server/internal/extmgr/android*.go`, `server/internal/mobilectl`): the default-off
  `extension.android`, consent storage, the `android_status` / `android_look` / `android_do` tools, stable element
  numbering, risk classification, approval cards and stale-screen fingerprint checks.

## Protocol

The WS frames are `control_call` / `control_result` / `control_status`, documented in
[protocol.md](../protocol/protocol.md) ("WebSocket /api/v1/ws"). Coordinates are physical pixels. The device
normalizes nodes; the Go core owns numbering and safety rules. Capability negotiation is additive:

- new app → old hub: the app does not send `android_control_v1`;
- new hub → old app: `android_status` returns `app_upgrade_required`;
- no live control connection: `phone_offline` (fast failure, no long wait).

## Consent and fail-closed behavior

- The phone's own signed-in full device credential calls `PUT /api/v1/android/consent`; extension tokens and
  pairing tokens cannot consent. Revocation is allowed even while the extension is off.
- General extension settings writes preserve the consent-owned `devices` / `self_apps` / `self_names` fields.
- The app additionally stores its own consent and requires the system accessibility service to be connected; with
  either missing, calls return `accessibility_off` / `consent_required`.
- Locked / screen-off devices fail closed (`locked` / `screen_off`); the lock screen is never bypassed and no
  password or biometric input is simulated.
- `FLAG_SECURE` windows may still expose the tree but screenshots fail with `secure_window`; this is reported as a
  partial result, never bypassed.

## Actions and approval

Phase 1 ships read-only `status` / `look`; phase 2 adds one-step `do` with coordinate-gesture-first taps (the
gate tests showed `ACTION_CLICK` can return success without effect on some apps), text, back/home/recents, launch
and scroll. The server classifies payment, deletion, outgoing messages, passwords/OTP, calls and system-permission
targets and opens the same hub permission card used for iPhone control; Web and the phone can resolve the one
card. After approval the server re-reads and compares a page/target fingerprint before sending. Timeouts and
disconnects classify mutating actions as `unknown`; such actions are never replayed automatically.

## Web panel

The Web phone panel polls `POST /api/v1/phone/control/snapshot` every two seconds while visible, pauses when the
tab is hidden, and shows the status/error reasons in plain language. `android_look` images are classified as phone
screenshots in the turn image strip.

## Validation notes

Gate 0 experiments (synthetic fixture and an unlogged third-party app on a blank API 35 emulator) established:
iterative tree export handles deep trees, `takeScreenshot` works outside secure windows, `ACTION_SET_TEXT` works
for Chinese but needs delayed readback, coordinate gestures are reliable where `ACTION_CLICK` is not, and secure
windows black the screenshot while keeping the tree. Those are single-run emulator observations, not ROM or
real-device guarantees; see the phase-1/2 acceptance checklist.
