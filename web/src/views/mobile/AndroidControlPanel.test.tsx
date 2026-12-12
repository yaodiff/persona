// @vitest-environment jsdom
// The Android screen panel: offline and locked branches name the next step, a frame renders with its resolution, the
// manual refresh and stop buttons work, and concurrent ticks never overlap (the hook skips a tick while a frame is out).
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

vi.hoisted(() => {
  const kept = new Map<string, string>();
  const g = globalThis as unknown as { localStorage: Pick<Storage, "getItem" | "setItem" | "removeItem"> };
  g.localStorage = {
    getItem: (k: string) => kept.get(k) ?? null,
    setItem: (k: string, v: string) => void kept.set(k, v),
    removeItem: (k: string) => void kept.delete(k),
  };
});

const mocks = vi.hoisted(() => ({
  status: vi.fn(),
  snapshot: vi.fn(),
  stop: vi.fn(),
}));

vi.mock("../../lib/androidControl", async (original) => ({
  ...(await original<typeof import("../../lib/androidControl")>()),
  getAndroidControlStatus: (...a: unknown[]) => mocks.status(...a),
  postAndroidSnapshot: (...a: unknown[]) => mocks.snapshot(...a),
  postAndroidStop: (...a: unknown[]) => mocks.stop(...a),
}));

import { AndroidControlPanel } from "./AndroidControlPanel";
import { t } from "../../i18n";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let host: HTMLDivElement;
let root: Root;
const healthyStatus = {
  online: true,
  device_id: "d1",
  has_feature: true,
  status: {
    accessibility_enabled: true,
    consent: true,
    screen: { interactive: true, locked: false },
    device: { width_px: 1080, height_px: 2400 },
    app_version: "2.0.0",
  },
};
const frame = {
  v: 1,
  ok: true,
  image: { mime: "image/jpeg", data: "QUJD", width: 1080, height: 2400 },
};
const flush = async (n = 5) => {
  for (let i = 0; i < n; i++) await act(async () => { await Promise.resolve(); await Promise.resolve(); });
};
const click = async (el: Element | null) => {
  expect(el).toBeTruthy();
  await act(async () => (el as HTMLElement).click());
  await flush();
};

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["setInterval", "clearInterval", "setTimeout", "clearTimeout"] });
  mocks.status.mockResolvedValue(healthyStatus);
  mocks.snapshot.mockResolvedValue(frame);
  mocks.stop.mockResolvedValue({ v: 1, ok: true });
  host = document.createElement("div");
  document.body.append(host);
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  document.body.innerHTML = "";
  vi.useRealTimers();
  vi.clearAllMocks();
});

describe("AndroidControlPanel", () => {
  it("shows the locked next step when the first snapshot refuses locked", async () => {
    const { AndroidControlError } = await import("../../lib/androidControl");
    mocks.snapshot.mockRejectedValueOnce(new AndroidControlError("locked", "locked"));
    act(() => root.render(<AndroidControlPanel />));
    await flush();
    expect(host.textContent).toContain(t("android-control.err_locked_title"));
    expect(host.textContent).toContain(t("android-control.err_locked_hint"));
    expect(host.querySelector('[role="alert"]')).toBeTruthy();
  });

  it("renders the frame without waiting for an image load event", async () => {
    act(() => root.render(<AndroidControlPanel />));
    await flush();
    const img = host.querySelector("img")!;
    expect(img.getAttribute("src")).toBe("data:image/jpeg;base64,QUJD");
    expect(img.classList.contains("opacity-0")).toBe(false);
    expect(host.textContent).toContain(t("android-control.frame_resolution", { width: 1080, height: 2400 }));
    expect(host.textContent).toContain(t("android-control.value_online"));
    expect(host.textContent).toContain("2.0.0");
    expect(host.getAttribute("aria-label") ?? host.querySelector("section")?.getAttribute("aria-label")).toBeTruthy();
  });

  it("keeps the last frame with a stale notice after a later failure", async () => {
    act(() => root.render(<AndroidControlPanel />));
    await flush();
    mocks.snapshot.mockRejectedValueOnce(new Error("boom"));
    await click(host.querySelector('[data-testid="android-refresh"]'));
    expect(host.querySelector("img")).toBeTruthy();
    expect(host.textContent).toContain(t("android-control.stale_notice"));
  });

  it("stops on the stop button and says the sent-tap caveat", async () => {
    act(() => root.render(<AndroidControlPanel />));
    await flush();
    const stopBtn = [...host.querySelectorAll("button")].find((b) => b.textContent?.includes(t("android-control.stop")))!;
    await click(stopBtn);
    expect(mocks.stop).toHaveBeenCalled();
    expect(host.textContent).toContain(t("android-control.stop_done"));
  });

  it("does not overlap requests: a slow frame blocks interval ticks", async () => {
    let resolveFirst: (v: unknown) => void = () => {};
    mocks.snapshot.mockImplementationOnce(() => new Promise((res) => { resolveFirst = res; }));
    act(() => root.render(<AndroidControlPanel />));
    await flush();
    // the initial call is the one held; advance several intervals while it is in flight
    await act(async () => { vi.advanceTimersByTime(5000); });
    expect(mocks.snapshot).toHaveBeenCalledTimes(1);
    await act(async () => { resolveFirst(frame); });
    await flush();
    await act(async () => { vi.advanceTimersByTime(2000); });
    // after the first settles the interval may start a second; never two concurrently is asserted by call cadence
    expect(mocks.snapshot.mock.calls.length).toBeGreaterThanOrEqual(2);
  });
});
