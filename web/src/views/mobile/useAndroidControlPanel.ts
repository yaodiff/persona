// The panel's data loop: status once (and refreshed on visibility return), snapshots on a 2 s cadence while the panel is
// mounted, auto-refresh is on and the tab is visible. Re-entrancy is guarded so a frame in flight blocks the next one;
// an unmount or a hidden tab cancels the timer and aborts the in-flight status read. Snapshot failures never stop the
// loop and keep the last frame.
import { useCallback, useEffect, useReducer, useRef, useState } from "react";
import {
  getAndroidControlStatus,
  normalizeAndroidControlError,
  phoneImageURL,
  postAndroidSnapshot,
  postAndroidStop,
  ANDROID_CONTROL_POLL_MS,
  type MobileControlResult,
} from "../../lib/androidControl";
import {
  androidPanelReducer,
  initialAndroidPanelState,
  type AndroidPanelState,
} from "./androidPanel";

export interface AndroidControlPanelApi extends AndroidPanelState {
  refreshNow: () => void;
  setAuto: (on: boolean) => void;
  stopNow: () => Promise<void>;
  dismissStopNotice: () => void;
}

function frameOf(res: MobileControlResult) {
  const url = phoneImageURL(res.image);
  return url ? { url, width: res.image?.width, height: res.image?.height } : null;
}

export function useAndroidControlPanel(): AndroidControlPanelApi {
  const [state, dispatch] = useReducer(androidPanelReducer, initialAndroidPanelState);
  const [visible, setVisible] = useState(() => document.visibilityState === "visible");
  const inflight = useRef(false);
  const mounted = useRef(true);
  const statusAbort = useRef<AbortController | null>(null);
  const snapshotAbort = useRef<AbortController | null>(null);

  const loadStatus = useCallback(async () => {
    statusAbort.current?.abort();
    const ac = new AbortController();
    statusAbort.current = ac;
    dispatch({ type: "status/start" });
    try {
      const status = await getAndroidControlStatus(ac.signal);
      if (!mounted.current) return;
      dispatch({ type: "status/ok", status });
    } catch (e) {
      if (!mounted.current || ac.signal.aborted) return;
      dispatch({ type: "status/fail", error: normalizeAndroidControlError(e) });
    }
  }, []);

  const loadFrame = useCallback(async () => {
    // One frame at a time: if the previous request has not answered, skip this tick rather than pile up frames.
    if (inflight.current) return;
    inflight.current = true;
    snapshotAbort.current?.abort();
    const ac = new AbortController();
    snapshotAbort.current = ac;
    dispatch({ type: "snapshot/start" });
    try {
      const res = await postAndroidSnapshot(undefined, ac.signal);
      if (!mounted.current) return;
      if (res.ok === false && res.error) {
        dispatch({ type: "snapshot/fail", error: normalizeAndroidControlError(res.error) });
      } else {
        dispatch({ type: "snapshot/ok", frame: frameOf(res), result: res, now: Date.now() });
      }
    } catch (e) {
      if (!mounted.current) return;
      // Aborts from unmount arrive as AbortError; the mounted flag already covers them, but be explicit.
      if (e instanceof DOMException && e.name === "AbortError") return;
      dispatch({ type: "snapshot/fail", error: normalizeAndroidControlError(e) });
    } finally {
      inflight.current = false;
    }
  }, []);

  const refreshNow = useCallback(() => {
    void loadStatus();
    void loadFrame();
  }, [loadStatus, loadFrame]);

  const setAuto = useCallback((on: boolean) => {
    dispatch({ type: "auto/set", on });
    // Turning auto back on refreshes at once instead of waiting a full interval.
    if (on && document.visibilityState === "visible") void loadFrame();
  }, [loadFrame]);
  const dismissStopNotice = useCallback(() => dispatch({ type: "stop/clear" }), []);

  const stopNow = useCallback(async () => {
    dispatch({ type: "stop/start" });
    try {
      await postAndroidStop();
      if (!mounted.current) return;
      dispatch({ type: "stop/done" });
      // The device cancels its current generation: pull a fresh frame shortly after so the panel catches the change.
      window.setTimeout(() => {
        if (mounted.current && document.visibilityState === "visible") void loadFrame();
      }, 600);
    } catch (e) {
      if (!mounted.current) return;
      if (e instanceof DOMException && e.name === "AbortError") return;
      dispatch({ type: "stop/fail" });
    }
  }, [loadFrame]);

  // Initial status + first frame.
  useEffect(() => {
    mounted.current = true;
    void loadStatus();
    void loadFrame();
    return () => {
      mounted.current = false;
      statusAbort.current?.abort();
      snapshotAbort.current?.abort();
      inflight.current = false;
    };
  }, [loadStatus, loadFrame]);

  // Track visibility so a hidden tab drops the interval entirely instead of merely skipping ticks.
  useEffect(() => {
    const onVisibility = () => {
      const shown = document.visibilityState === "visible";
      setVisible(shown);
      // Returning to the tab refreshes status and frame at once (the phone may have changed while away).
      if (shown) {
        void loadStatus();
        void loadFrame();
      }
    };
    document.addEventListener("visibilitychange", onVisibility);
    return () => document.removeEventListener("visibilitychange", onVisibility);
  }, [loadStatus, loadFrame]);

  // 2 s cadence, only while auto is on and the tab is visible; re-entrancy is guarded inside loadFrame.
  useEffect(() => {
    if (!state.auto || !visible) return;
    const timer = setInterval(() => void loadFrame(), ANDROID_CONTROL_POLL_MS);
    return () => clearInterval(timer);
  }, [loadFrame, state.auto, visible]);

  return { ...state, refreshNow, setAuto, stopNow, dismissStopNotice };
}
