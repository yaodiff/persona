// /android-control: the full-screen home of the Android live screen panel, reached from Settings › Devices. The panel
// itself (AndroidControlPanel) is also embeddable in an overlay; the page only supplies the shell and the back control.
import { t } from "../../i18n";
import { IconButton } from "../../ui/atoms";
import { Icon } from "../../ui/icons";
import { navigate } from "../../lib/router";
import { AndroidControlPanel } from "./AndroidControlPanel";

export function AndroidControlPage({ onToggleSidebar }: { onToggleSidebar: () => void }) {
  return (
    <div className="flex h-full flex-col bg-page">
      <header className="flex h-14 shrink-0 items-center gap-2 border-b border-line px-3 sm:px-4">
        <IconButton icon="sidebar" label={t("app.sidebar")} onClick={onToggleSidebar} className="lg:hidden" />
        <IconButton icon="arrowLeft" label={t("android-control.back")} onClick={() => navigate({ name: "settings" })} />
        <span className="flex size-7 shrink-0 items-center justify-center rounded-[8px] bg-field text-ink-2">
          <Icon name="phone" size={14} />
        </span>
        <h1 className="min-w-0 truncate text-card-title font-semibold text-ink">{t("android-control.title")}</h1>
      </header>
      <div className="min-h-0 flex-1 overflow-y-auto">
        <AndroidControlPanel />
      </div>
    </div>
  );
}
