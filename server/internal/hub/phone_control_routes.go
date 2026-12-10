package hub

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"strings"
	"time"

	"github.com/nwverse/persona/server/internal/proto"
)

// phoneControlRoutes exposes the owner-only read/snapshot surface for the Android control channel
// (docs/extensions/android-control.md). The model-facing tools reach the device through the internal
// phone.control app.call; these HTTP routes serve the Web panel and status UI. Only a full owner credential
// may read a screen that can contain chat, balances or codes.
func (h *Hub) phoneControlRoutes(api *http.ServeMux) {
	api.HandleFunc("GET /api/v1/phone/control/status", func(w http.ResponseWriter, r *http.Request) {
		if !h.ownerFull(r) {
			writeErr(w, http.StatusForbidden, errors.New("owner access required"))
			return
		}
		cred := strings.TrimSpace(r.URL.Query().Get("device_id"))
		writeControlJSON(w, http.StatusOK, h.controlStatusForHTTP(cred))
	})

	api.HandleFunc("POST /api/v1/phone/control/snapshot", func(w http.ResponseWriter, r *http.Request) {
		if !h.ownerFull(r) {
			writeErr(w, http.StatusForbidden, errors.New("owner access required"))
			return
		}
		var body struct {
			DeviceID  string `json:"device_id"`
			TimeoutMS int    `json:"timeout_ms"`
		}
		_ = decodeJSONBody(w, r, &body, 4<<10)
		timeout := 12 * time.Second
		if body.TimeoutMS > 0 {
			if d := time.Duration(body.TimeoutMS) * time.Millisecond; d >= time.Second && d <= 30*time.Second {
				timeout = d
			}
		}
		ctx, cancel := context.WithTimeout(r.Context(), timeout)
		defer cancel()
		res, err := h.callPhoneControl(ctx, proto.MobileControlCall{
			Device:     strings.TrimSpace(body.DeviceID),
			Op:         proto.MobileOpSnapshot,
			DeadlineMS: int(timeout.Milliseconds()),
		})
		if err != nil {
			writeErr(w, http.StatusInternalServerError, err)
			return
		}
		if !res.OK {
			code := http.StatusConflict
			if res.Error != nil {
				switch res.Error.Code {
				case proto.MobileErrOffline, proto.MobileErrAppUpgrade:
					code = http.StatusServiceUnavailable
				case proto.MobileErrLocked, proto.MobileErrScreenOff:
					code = http.StatusLocked
				}
			}
			writeControlJSON(w, code, res)
			return
		}
		writeControlJSON(w, http.StatusOK, res)
	})

	// control/stop asks the device to cancel the current generation. Best effort: a dispatched gesture cannot
	// be recalled; the response says so through the device result.
	api.HandleFunc("POST /api/v1/phone/control/stop", func(w http.ResponseWriter, r *http.Request) {
		if !h.ownerFull(r) {
			writeErr(w, http.StatusForbidden, errors.New("owner access required"))
			return
		}
		var body struct {
			DeviceID string `json:"device_id"`
		}
		_ = decodeJSONBody(w, r, &body, 4<<10)
		ctx, cancel := context.WithTimeout(r.Context(), 8*time.Second)
		defer cancel()
		res, err := h.callPhoneControl(ctx, proto.MobileControlCall{
			Device: strings.TrimSpace(body.DeviceID),
			Op:     proto.MobileOpStop,
		})
		if err != nil {
			writeErr(w, http.StatusInternalServerError, err)
			return
		}
		writeControlJSON(w, http.StatusOK, res)
	})
}

// ownerFull reports whether the request carries the owner's full role (the hub token or a full device
// credential). Answer-only/scoped/extension credentials never read control screens.
func (h *Hub) ownerFull(r *http.Request) bool {
	p := principalOf(r.Context())
	return p.Role == roleFull && p.Extension == ""
}

func writeControlJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}
