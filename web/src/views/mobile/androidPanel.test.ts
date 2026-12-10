import { describe, expect, it } from "vitest";
import { AndroidControlError } from "../../lib/androidControl";
import {
  androidPanelReducer,
  blockingError,
  initialAndroidPanelState,
  statusFacts,
} from "./androidPanel";

const onlineView = {
  online: true,
  device_id: "d1",
  has_feature: true,
  status: {
    v: 1,
    status: "ready",
    service_connected: true,
    accessibility_enabled: true,
    consent: true,
    screen: { interactive: true, locked: false },
    device: { width_px: 1080, height_px: 2400, app_version: "1.2.3" },
    app_version: "1.2.3",
  },
};

describe("androidPanel reducer", () => {
  it("keeps the last frame when a background snapshot fails", () => {
    let s = androidPanelReducer(initialAndroidPanelState, {
      type: "snapshot/ok",
      frame: { url: "data:image/jpeg;base64,AA", width: 10, height: 20 },
      result: { v: 1, ok: true },
      now: 1,
    });
    expect(s.frame?.url).toContain("data:");
    s = androidPanelReducer(s, { type: "snapshot/fail", error: new AndroidControlError("timeout", "slow") });
    expect(s.frame).not.toBeNull();
    expect(s.frameError?.code).toBe("timeout");
    expect(s.initialLoading).toBe(false);
  });

  it("replaces the frame and clears the error on a later success", () => {
    let s = androidPanelReducer(initialAndroidPanelState, {
      type: "snapshot/fail",
      error: new AndroidControlError("locked", "locked"),
    });
    expect(s.frame).toBeNull();
    s = androidPanelReducer(s, {
      type: "snapshot/ok",
      frame: { url: "data:image/jpeg;base64,BB" },
      result: { v: 1, ok: true },
      now: 2,
    });
    expect(s.frameError).toBeNull();
    expect(s.lastUpdatedAt).toBe(2);
  });

  it("tracks the stop lifecycle and auto toggle", () => {
    let s = androidPanelReducer(initialAndroidPanelState, { type: "stop/start" });
    expect(s.stopState).toBe("running");
    s = androidPanelReducer(s, { type: "stop/done" });
    expect(s.stopState).toBe("done");
    s = androidPanelReducer(s, { type: "stop/clear" });
    expect(s.stopState).toBe("idle");
    s = androidPanelReducer(s, { type: "stop/start" });
    s = androidPanelReducer(s, { type: "stop/fail" });
    expect(s.stopState).toBe("failed");
    s = androidPanelReducer(s, { type: "auto/set", on: false });
    expect(s.auto).toBe(false);
  });
});

describe("statusFacts", () => {
  it("renders the healthy device as on/granted/unlocked with resolution and version", () => {
    const facts = statusFacts(onlineView);
    const byId = Object.fromEntries(facts.map((f) => [f.id, f]));
    expect(byId.connection.valueKey).toBe("android-control.value_online");
    expect(byId.accessibility.valueKey).toBe("android-control.value_on");
    expect(byId.consent.valueKey).toBe("android-control.value_granted");
    expect(byId.screen.valueKey).toBe("android-control.value_unlocked");
    expect(byId.app.text).toBe("1.2.3");
    expect(byId.resolution.text).toBe("1080 × 2400");
  });

  it("names locked/off states and unknowns without a status", () => {
    const locked = statusFacts({ online: true, has_feature: true, status: { screen: { interactive: false, locked: true } } });
    expect(Object.fromEntries(locked.map((f) => [f.id, f.valueKey]))).toMatchObject({
      screen: "android-control.value_locked",
    });
    const off = statusFacts({ online: false, has_feature: true });
    expect(off[0]?.valueKey).toBe("android-control.value_offline");
    expect(off.find((f) => f.id === "accessibility")?.valueKey).toBe("android-control.value_unknown");
  });
});

describe("blockingError", () => {
  it("prefers the snapshot error, then offline status, and none once a frame exists", () => {
    const failed = androidPanelReducer(initialAndroidPanelState, {
      type: "snapshot/fail",
      error: new AndroidControlError("accessibility_off", "x"),
    });
    expect(blockingError(failed)?.code).toBe("accessibility_off");
    const offline = androidPanelReducer(initialAndroidPanelState, { type: "status/ok", status: { online: false, has_feature: false } });
    expect(blockingError(offline)?.code).toBe("phone_offline");
    const withFrame = androidPanelReducer(failed, {
      type: "snapshot/ok",
      frame: { url: "data:x" },
      result: { v: 1, ok: true },
      now: 1,
    });
    expect(blockingError(withFrame)).toBeNull();
  });
});
