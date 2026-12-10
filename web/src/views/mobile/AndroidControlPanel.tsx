// The owner's live Android screen panel (phase 4): a near-real-time screenshot refreshed every 2 s while the tab is
// visible and auto-refresh is on, plain-language device status, one manual refresh and a low-key emergency stop. It is a
// read-only surface here: taps and typing stay with the Agent tools and their approvals (docs/extensions/iphone-control.md
// family). All words come from the android-control catalog; the error code mapping lives in androidControlText.ts.
import { useEffect, useState } from "react";
import { t } from "../../i18n";
import { Button, cx, IconButton, Spinner, Switch } from "../../ui/atoms";
import { Icon } from "../../ui/icons";
import { androidControlErrorCopy } from "./androidControlText";
import { blockingError, statusFacts } from "./androidPanel";
import { useAndroidControlPanel } from "./useAndroidControlPanel";

const checker = {
  backgroundImage: "conic-gradient(var(--field) 25%, var(--inset) 0 50%, var(--field) 0 75%, var(--inset) 0)",
  backgroundSize: "20px 20px",
};

function StatusDot({ tone }: { tone: "ok" | "need" | "plain" | "unknown" }) {
  const cls = tone === "ok" ? "bg-green" : tone === "need" ? "bg-orange" : tone === "unknown" ? "bg-ink-3" : "bg-ink-2";
  return <span aria-hidden className={cx("inline-block size-1.5 shrink-0 rounded-full", cls)} />;
}

function StatusCard({ state }: { state: ReturnType<typeof useAndroidControlPanel> }) {
  const facts = statusFacts(state.status);
  return (
    <section aria-label={t("android-control.title")} className="overflow-hidden rounded-card bg-surface shadow-card">
      <ul className="divide-y divide-line">
        {facts.map((f) => (
          <li key={f.id} className="flex items-center gap-2.5 px-4 py-2">
            <StatusDot tone={f.tone} />
            <span className="min-w-0 flex-1 truncate text-label text-ink-3">{t(f.labelKey)}</span>
            <span className="flex min-w-0 items-center gap-1.5 text-label text-ink">
              {f.text !== undefined ? (
                <span className="truncate font-mono text-submeta">{f.text}</span>
              ) : f.valueKey ? (
                <span className="truncate">{t(f.valueKey)}</span>
              ) : null}
            </span>
          </li>
        ))}
      </ul>
    </section>
  );
}

function ErrorBlock({ code, onRetry }: { code: Parameters<typeof androidControlErrorCopy>[0]; onRetry: () => void }) {
  const copy = androidControlErrorCopy(code);
  return (
    <div role="alert" className="flex h-full flex-col items-center justify-center gap-3 px-6 py-10 text-center">
      <span className="flex size-11 items-center justify-center rounded-full bg-orange-tint text-orange">
        <Icon name="alertCircle" size={22} />
      </span>
      <div className="min-w-0">
        <p className="text-card-title font-medium text-ink">{copy.title}</p>
        <p className="mx-auto mt-1 max-w-sm text-meta leading-relaxed text-ink-3">{copy.hint}</p>
      </div>
      <Button tone="secondary" icon="retry" onClick={onRetry}>{t("android-control.retry")}</Button>
    </div>
  );
}

function ScreenStage({ api }: { api: ReturnType<typeof useAndroidControlPanel> }) {
  const blocked = blockingError(api);
  const [imgLoaded, setImgLoaded] = useState(false);
  useEffect(() => {
    setImgLoaded(false);
  }, [api.frame?.url]);

  if (api.initialLoading && !api.frame) {
    return (
      <div className="flex min-h-[320px] flex-1 flex-col items-center justify-center gap-3 rounded-card bg-surface shadow-card">
        <Spinner />
        <p className="text-meta text-ink-3">{t("android-control.loading")}</p>
      </div>
    );
  }
  if (blocked && !api.frame) {
    return (
      <div className="min-h-[320px] flex-1 rounded-card bg-surface shadow-card">
        <ErrorBlock code={blocked} onRetry={api.refreshNow} />
      </div>
    );
  }
  return (
    <div className="flex min-h-0 flex-1 flex-col gap-2">
      <div className="relative flex min-h-[280px] flex-1 items-center justify-center overflow-hidden rounded-card shadow-card" style={checker}>
        {api.frame?.url ? (
          <>
            {!imgLoaded && api.snapshotLoading && (
              <div className="absolute inset-0 flex items-center justify-center bg-surface/40">
                <Spinner />
              </div>
            )}
            <img
              src={api.frame.url}
              alt={t("android-control.title")}
              onLoad={() => setImgLoaded(true)}
              className={cx("max-h-full max-w-full object-contain", imgLoaded ? "opacity-100" : "opacity-0")}
              style={{ maxHeight: "min(70vh, 760px)" }}
            />
          </>
        ) : null}
        {api.snapshotLoading && api.frame ? (
          <span className="absolute right-3 top-3 inline-flex items-center gap-1.5 rounded-full bg-surface/90 px-2.5 py-1 text-submeta text-ink-2 shadow-hairline">
            <Spinner size={10} />
            {t("android-control.refreshing")}
          </span>
        ) : null}
      </div>
      <div className="flex flex-wrap items-center gap-x-3 gap-y-1 px-1">
        {api.frame?.width && api.frame?.height ? (
          <span className="text-submeta text-ink-3">{t("android-control.frame_resolution", { width: api.frame.width, height: api.frame.height })}</span>
        ) : null}
        {api.frameError && api.frame ? (
          <span role="status" className="inline-flex items-center gap-1 text-submeta text-orange">
            <Icon name="warning" size={12} />
            {t("android-control.stale_notice")}
          </span>
        ) : null}
      </div>
    </div>
  );
}

function StopNotice({ api }: { api: ReturnType<typeof useAndroidControlPanel> }) {
  if (api.stopState === "idle") return null;
  const failed = api.stopState === "failed";
  const running = api.stopState === "running";
  return (
    <div role="status" className={cx("flex items-start gap-2 rounded-control px-3 py-2 text-label", failed ? "bg-red-tint text-red" : "bg-accent-tint text-accent-ink")}>
      <Icon name={failed ? "alertCircle" : "stop"} size={14} className="mt-0.5 shrink-0" />
      <p className="min-w-0 flex-1 leading-relaxed">
        {running ? t("android-control.stop_running") : failed ? t("android-control.stop_failed") : t("android-control.stop_done")}
      </p>
      {!running ? (
        <IconButton icon="x" label={t("common.cancel")} size={22} iconSize={12} onClick={api.dismissStopNotice} />
      ) : null}
    </div>
  );
}

/** The panel body: embedded in the /android-control page and, later, any overlay. */
export function AndroidControlPanel() {
  const api = useAndroidControlPanel();
  const stopBusy = api.stopState === "running";

  return (
    <div role="region" aria-label={t("android-control.panel_aria_label")} className="mx-auto flex w-full max-w-[880px] flex-col gap-3 px-4 py-5 sm:px-8">
      <div className="flex flex-wrap items-center gap-2">
        <Button tone="secondary" icon="retry" busy={api.snapshotLoading && !api.frame} onClick={api.refreshNow} testId="android-refresh">
          {t("android-control.refresh")}
        </Button>
        <div className="flex min-h-8 select-none items-center gap-2 rounded-control px-1.5 text-label text-ink-2">
          <Switch on={api.auto} onChange={api.setAuto} label={t("android-control.auto_refresh")} />
          <span className="whitespace-nowrap" aria-hidden>{t("android-control.auto_refresh")}</span>
        </div>
        <span className="flex-1" />
        <Button tone="danger" icon="stop" busy={stopBusy} disabled={stopBusy} onClick={() => void api.stopNow()} className="whitespace-nowrap">
          {t("android-control.stop")}
        </Button>
      </div>
      <StopNotice api={api} />
      <StatusCard state={api} />
      <ScreenStage api={api} />
      <p className="px-1 text-submeta leading-relaxed text-ink-3">{t("android-control.stop_note")}</p>
    </div>
  );
}
