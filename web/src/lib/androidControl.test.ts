import { afterEach, describe, expect, it, vi } from "vitest";
// api() reads the token from localStorage, which the default node test environment lacks.
vi.hoisted(() => {
  const kept = new Map<string, string>();
  const g = globalThis as unknown as { localStorage: Pick<Storage, "getItem" | "setItem" | "removeItem"> };
  g.localStorage = {
    getItem: (k: string) => kept.get(k) ?? null,
    setItem: (k: string, v: string) => void kept.set(k, v),
    removeItem: (k: string) => void kept.delete(k),
  };
});
import { ApiError } from "./api";
import {
  AndroidControlError,
  normalizeAndroidControlError,
  phoneImageURL,
  postAndroidSnapshot,
  postAndroidStop,
  getAndroidControlStatus,
} from "./androidControl";

afterEach(() => vi.unstubAllGlobals());

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}

describe("phoneImageURL", () => {
  it("builds a data URL from base64 and the mime", () => {
    expect(phoneImageURL({ mime: "image/jpeg", data: "AAA=" })).toBe("data:image/jpeg;base64,AAA=");
  });
  it("defaults to jpeg for a missing or non-image mime", () => {
    expect(phoneImageURL({ mime: "", data: "AA" })).toBe("data:image/jpeg;base64,AA");
    expect(phoneImageURL({ mime: "text/plain", data: "AA" })).toBe("data:image/jpeg;base64,AA");
  });
  it("keeps an already-prefixed data URL and handles no image", () => {
    expect(phoneImageURL({ mime: "image/png", data: "data:image/png;base64,QQ==" })).toBe("data:image/png;base64,QQ==");
    expect(phoneImageURL(undefined)).toBeNull();
    expect(phoneImageURL({ mime: "image/jpeg", data: "" })).toBeNull();
  });
});

describe("normalizeAndroidControlError", () => {
  it("reads the business code from a non-2xx snapshot body", () => {
    const apiError = new ApiError(409, "HTTP 409", { ok: false, error: { code: "locked", sent: "no", message: "locked" } });
    const e = normalizeAndroidControlError(apiError);
    expect(e).toBeInstanceOf(AndroidControlError);
    expect(e.code).toBe("locked");
    expect(e.sent).toBe("no");
  });
  it("falls back to a top-level code and to the status", () => {
    expect(normalizeAndroidControlError(new ApiError(503, "x", { code: "phone_offline" })).code).toBe("phone_offline");
    expect(normalizeAndroidControlError(new ApiError(500, "boom", {})).code).toBe("http_500");
  });
  it("passes AndroidControlError through and names network failures", () => {
    const own = new AndroidControlError("timeout", "slow");
    expect(normalizeAndroidControlError(own)).toBe(own);
    expect(normalizeAndroidControlError(new TypeError("fetch failed")).code).toBe("network");
  });
});

describe("android control API client", () => {
  it("calls the hub phone prefix (not the manager-relayed android prefix)", async () => {
    const fetchMock = vi.fn(async (input: RequestInfo | URL, _init?: RequestInit) => {
      const url = String(input);
      if (url.endsWith("/phone/control/status")) return jsonResponse({ online: false, has_feature: false });
      return jsonResponse({ v: 1, ok: true, image: { mime: "image/jpeg", data: "AA", width: 10, height: 20 } });
    });
    vi.stubGlobal("fetch", fetchMock);
    const status = await getAndroidControlStatus();
    expect(status.online).toBe(false);
    await postAndroidSnapshot("dev-1");
    const urls = fetchMock.mock.calls.map((c) => String(c[0]));
    expect(urls.some((u) => u.includes("/api/v1/phone/control/status"))).toBe(true);
    expect(urls.some((u) => u.includes("/api/v1/phone/control/snapshot"))).toBe(true);
    expect(urls.some((u) => u.includes("/api/v1/android/control"))).toBe(false);
    const snapInit = fetchMock.mock.calls.find((c) => String(c[0]).includes("snapshot"))![1]!;
    expect(JSON.parse(String(snapInit.body))).toEqual({ device_id: "dev-1" });
  });

  it("throws the wired code when stop answers ok:false", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => jsonResponse({ v: 1, ok: false, error: { code: "phone_offline", sent: "no" } }, 200)));
    await expect(postAndroidStop()).rejects.toMatchObject({ code: "phone_offline" });
  });

  it("returns the stop result when ok:true", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => jsonResponse({ v: 1, ok: true, status: "stopped" })));
    await expect(postAndroidStop()).resolves.toMatchObject({ ok: true });
  });
});
