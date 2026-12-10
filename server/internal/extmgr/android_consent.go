package extmgr

import (
	"encoding/json"
	"net/http"
	"strings"

	"github.com/nwverse/persona/server/internal/i18n"
)

// putAndroidConsent is the phone's own consent/revoke endpoint (PUT /api/v1/android/consent). It mirrors
// putIPhoneConsent's identity rule: only the owner's own signed-in full device credential may grant or revoke;
// extension tokens and pairing tokens cannot. Revocation is allowed even while the extension is off.
func (h *Manager) putAndroidConsent(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Device  string `json:"device"`
		Allowed bool   `json:"allowed"`
		App     struct {
			Package string `json:"package"`
			Name    string `json:"name"`
		} `json:"app"`
	}
	if err := decodeJSONBody(w, r, &in, 4<<10); err != nil {
		h.writeComputerBodyErr(w, r, err)
		return
	}
	in.Device = strings.TrimSpace(in.Device)
	if !byOwnDevice(r.Context()) || principalOf(r.Context()).Extension != "" {
		writeErr(w, http.StatusForbidden, i18n.Err("hub-android.err_consent_device"))
		return
	}
	if in.Device == "" || len(in.Device) > 200 {
		writeErr(w, http.StatusBadRequest, i18n.Err("hub-android.err_no_device"))
		return
	}
	if !h.android().On && in.Allowed {
		writeErr(w, http.StatusNotFound, i18n.Err("hub-android.err_off"))
		return
	}
	// Remember Persona's own package/name so the control core never taps the approval surface itself.
	if in.Allowed {
		for field, v := range map[string]string{"self_apps": strings.TrimSpace(in.App.Package), "self_names": strings.TrimSpace(in.App.Name)} {
			if v == "" || len(v) > 200 {
				continue
			}
			if err := h.setExtensionList(r.Context(), androidExtensionID, field, v, true); err != nil {
				writeErr(w, http.StatusInternalServerError, err)
				return
			}
		}
	}
	if err := h.setExtensionList(r.Context(), androidExtensionID, androidDevicesField, in.Device, in.Allowed); err != nil {
		writeErr(w, http.StatusInternalServerError, err)
		return
	}
	h.logf("android consent %v from device %s", in.Allowed, principalOf(r.Context()).ID)
	writeJSON(w, map[string]any{"device": in.Device, "allowed": in.Allowed})
}

// getAndroidControl reports the consented devices and the hub's live control status for the Web settings UI.
// The heavy live status is served by the hub's own /api/v1/android/control/status; this manager route returns
// consent state so the settings page can render before/without a hub round trip.
func (h *Manager) getAndroidControl(w http.ResponseWriter, r *http.Request) {
	if principalOf(r.Context()).Role != roleFull && !byOwnDevice(r.Context()) {
		writeErr(w, http.StatusForbidden, i18n.Err("hub-android.err_consent_device"))
		return
	}
	s := h.android()
	writeJSON(w, map[string]any{
		"enabled": s.On,
		"devices": s.Devices,
		"confirm": s.Confirm,
	})
}

var _ = json.Marshal
