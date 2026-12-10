package hub

import (
	"context"
	"encoding/json"
	"errors"
	"time"

	"github.com/nwverse/persona/server/internal/proto"
)

// phoneControlWait is how long the hub waits for one control_call answer. Looks include a screenshot and a
// tree read; the app bounds each op itself (screenshot 15 s). The manager may pass a shorter deadline.
var phoneControlWait = 25 * time.Second

// controlCallResult is the channel payload for one pending control_call.
type controlCallResult struct {
	result proto.MobileControlResult
}

// controlClientLocked finds a connected phone that advertised android_control_v1. credential "" picks the
// automatic order (real devices before simulators, most recently active). Caller holds h.mu.
func (h *Hub) controlClientLocked(credential string) *client {
	var best *client
	for c := range h.clients {
		select {
		case <-c.done:
			continue
		default:
		}
		if !c.phone || !c.has(proto.FeatureAndroidControlV1) {
			continue
		}
		if credential != "" && c.device != credential {
			continue
		}
		if best == nil || (best.sim && !c.sim) || (best.sim == c.sim &&
			(c.activeAt.After(best.activeAt) || (c.activeAt.Equal(best.activeAt) && c.since.After(best.since)))) {
			best = c
		}
	}
	return best
}

// callPhoneControl forwards one internal phone.control call to the device and waits for its control_result.
// It never falls back to the ordinary phone.call channel: a device without the control feature, or an old hub
// path, gets an explicit upgrade/offline error instead of exposing raw primitives as model tools.
func (h *Hub) callPhoneControl(ctx context.Context, call proto.MobileControlCall) (proto.MobileControlResult, error) {
	if call.Op == "" {
		call.Op = proto.MobileOpStatus
	}
	if !validControlOp(call.Op) {
		return proto.MobileControlResult{V: 1, OK: false, Error: &proto.MobileControlError{
			Code: proto.MobileErrInvalidArgument, Sent: proto.MobileNotSent, Message: "unknown control op " + call.Op,
		}}, nil
	}
	h.mu.Lock()
	c := h.controlClientLocked(call.Device)
	h.mu.Unlock()
	if c == nil {
		// Distinguish "some Android phone is connected but its app is too old" from "no phone at all".
		if h.hasAndroidClientWithoutControl(call.Device) {
			return proto.MobileControlResult{V: 1, OK: false, Error: &proto.MobileControlError{
				Code: proto.MobileErrAppUpgrade, Sent: proto.MobileNotSent,
				Message: "the connected Android app does not support phone control yet; update Persona on the phone",
			}}, nil
		}
		return proto.MobileControlResult{V: 1, OK: false, Error: &proto.MobileControlError{
			Code: proto.MobileErrOffline, Sent: proto.MobileNotSent,
			Message: "the Android phone is not connected; open Persona on it and retry",
		}}, nil
	}

	id := randomHex(8)
	ch := make(chan controlCallResult, 1)
	h.mu.Lock()
	h.controlCalls[id] = ch
	h.mu.Unlock()
	defer func() {
		h.mu.Lock()
		delete(h.controlCalls, id)
		h.mu.Unlock()
	}()

	deadline := phoneControlWait
	if call.DeadlineMS > 0 {
		if d := time.Duration(call.DeadlineMS) * time.Millisecond; d < deadline {
			deadline = d
		}
	}
	ctx, cancel := context.WithTimeout(ctx, deadline)
	defer cancel()

	frame := map[string]any{
		"type":        "control_call",
		"call_id":     id,
		"op":          call.Op,
		"args":        call.Args,
		"deadline_ms": deadline.Milliseconds(), // relative budget, the app treats it as a duration
	}
	if len(call.Args) == 0 {
		frame["args"] = map[string]any{}
	}
	c.sendJSON(frame)

	select {
	case r := <-ch:
		if r.result.DeviceRef == "" {
			r.result.DeviceRef = c.device
		}
		return r.result, nil
	case <-ctx.Done():
		// The answer may still arrive later (the device keeps working); classify as unknown for mutating ops so
		// nothing replays an input. Read-only ops are safe to retry.
		sent := proto.MobileUnknown
		if call.Op == proto.MobileOpStatus || call.Op == proto.MobileOpLook || call.Op == proto.MobileOpSnapshot {
			sent = proto.MobileNotSent
		}
		return proto.MobileControlResult{V: 1, OK: false, Delivery: sent, Error: &proto.MobileControlError{
			Code: proto.MobileErrTimeout, Sent: sent,
			Message: "timed out waiting for the phone; the action may have happened, check the screen before retrying",
		}}, nil
	}
}

func validControlOp(op string) bool {
	switch op {
	case proto.MobileOpStatus, proto.MobileOpLook, proto.MobileOpDo, proto.MobileOpStop, proto.MobileOpSnapshot:
		return true
	}
	return false
}

// hasAndroidClientWithoutControl reports a connected Android phone (optionally one credential) that lacks the
// android_control_v1 feature: an old app that needs upgrading.
func (h *Hub) hasAndroidClientWithoutControl(credential string) bool {
	h.mu.Lock()
	defer h.mu.Unlock()
	for c := range h.clients {
		select {
		case <-c.done:
			continue
		default:
		}
		if !c.phone || c.meta.Platform != "android" || c.has(proto.FeatureAndroidControlV1) {
			continue
		}
		if credential != "" && c.device != credential {
			continue
		}
		return true
	}
	return false
}

// controlResult delivers a device control_result frame to its pending call. The frame is
// {"type":"control_result","call_id":…,"ok":bool,"result":{…},"error":{…}}; a failure may carry the error at
// top level instead of inside result.
func (h *Hub) controlResult(id string, raw json.RawMessage) {
	var env struct {
		OK     bool                    `json:"ok"`
		Result proto.MobileControlResult `json:"result"`
		Error  *proto.MobileControlError `json:"error"`
	}
	if err := json.Unmarshal(raw, &env); err != nil {
		return
	}
	r := env.Result
	if r.V == 0 {
		r.V = 1
	}
	if !env.OK && r.Error == nil && env.Error != nil {
		r.OK = false
		r.Error = env.Error
	} else if env.OK {
		r.OK = true
	}
	h.mu.Lock()
	ch := h.controlCalls[id]
	h.mu.Unlock()
	if ch != nil {
		select {
		case ch <- controlCallResult{result: r}:
		default:
		}
	}
}

// storeControlStatus caches the latest unsolicited control_status frame per device credential. The Android
// app nests consent/generation under "control" and lock state under "device"; promote those to the flat view
// the HTTP API and manager read.
func (h *Hub) storeControlStatus(device string, raw json.RawMessage) {
	var env struct {
		Status json.RawMessage `json:"status"`
	}
	_ = json.Unmarshal(raw, &env)
	body := raw
	if len(env.Status) > 0 {
		body = env.Status
	}
	var st proto.MobileControlStatus
	if err := json.Unmarshal(body, &st); err != nil {
		return
	}
	if st.Control != nil {
		if !st.Consent {
			st.Consent = st.Control.Consent
		}
		if st.Generation == 0 {
			st.Generation = st.Control.Generation
		}
	}
	if st.Screen == nil && st.Device != nil {
		st.Screen = &proto.MobileDeviceState{Interactive: st.Device.Interactive, Locked: st.Device.Locked}
	}
	if st.UpdatedAtMS == 0 {
		st.UpdatedAtMS = time.Now().UnixMilli()
	}
	if device == "" {
		device = "unknown"
	}
	h.mu.Lock()
	if h.controlStatus == nil {
		h.controlStatus = map[string]proto.MobileControlStatus{}
	}
	h.controlStatus[device] = st
	h.mu.Unlock()
}

// latestControlStatus returns the cached status for a credential (or the newest Android control device's).
func (h *Hub) latestControlStatus(credential string) (proto.MobileControlStatus, bool) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if st, ok := h.controlStatus[credential]; ok && credential != "" {
		return st, true
	}
	var best proto.MobileControlStatus
	var bestTime int64
	found := false
	for id, st := range h.controlStatus {
		if credential != "" && id != credential {
			continue
		}
		if st.UpdatedAtMS >= bestTime {
			best, bestTime, found = st, st.UpdatedAtMS, true
		}
	}
	return best, found
}

// controlStatusView is the HTTP-facing status plus live connection/feature state.
type controlStatusView struct {
	Online       bool                      `json:"online"`
	DeviceID     string                    `json:"device_id,omitempty"`
	HasFeature   bool                      `json:"has_feature"`
	Status       *proto.MobileControlStatus `json:"status,omitempty"`
}

// controlStatusForHTTP builds the owner-facing status view for one optional credential.
func (h *Hub) controlStatusForHTTP(credential string) controlStatusView {
	h.mu.Lock()
	var live *client
	if credential != "" {
		live = h.controlClientLocked(credential)
	} else {
		live = h.controlClientLocked("")
	}
	view := controlStatusView{}
	if live != nil {
		view.Online = true
		view.DeviceID = live.device
		view.HasFeature = true
	} else if h.hasAndroidClientWithoutControl(credential) {
		view.HasFeature = false
	}
	st, ok := h.latestControlStatusLocked(credential)
	h.mu.Unlock()
	if ok {
		stCopy := st
		view.Status = &stCopy
	}
	return view
}

func (h *Hub) latestControlStatusLocked(credential string) (proto.MobileControlStatus, bool) {
	if st, ok := h.controlStatus[credential]; ok && credential != "" {
		return st, true
	}
	var best proto.MobileControlStatus
	var bestTime int64
	found := false
	for id, st := range h.controlStatus {
		if credential != "" && id != credential {
			continue
		}
		if st.UpdatedAtMS >= bestTime {
			best, bestTime, found = st, st.UpdatedAtMS, true
		}
	}
	return best, found
}

var errControlNoDevice = errors.New("no android control device")
