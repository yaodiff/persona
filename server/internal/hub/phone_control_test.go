package hub

import (
	"context"
	"encoding/json"
	"testing"
	"time"

	"github.com/nwverse/persona/server/internal/proto"
)

func newControlTestHub(t *testing.T, withFeature bool) (*Hub, *client) {
	t.Helper()
	h := &Hub{
		clients:       map[*client]struct{}{},
		controlCalls:  map[string]chan controlCallResult{},
		controlStatus: map[string]proto.MobileControlStatus{},
	}
	done := make(chan struct{})
	c := &client{
		hub:      h,
		phone:    true,
		device:   "dev_android_1",
		role:     roleFull,
		out:      make(chan []byte, 8),
		done:     done,
		meta:     clientMeta{Platform: "android", features: map[string]bool{}},
	}
	if withFeature {
		c.meta.features[proto.FeatureAndroidControlV1] = true
	}
	h.clients[c] = struct{}{}
	t.Cleanup(func() { close(done) })
	return h, c
}

func readControlFrame(t *testing.T, c *client) map[string]any {
	t.Helper()
	select {
	case b := <-c.out:
		var m map[string]any
		if err := json.Unmarshal(b, &m); err != nil {
			t.Fatalf("bad frame %q: %v", b, err)
		}
		return m
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for control_call frame")
		return nil
	}
}

func TestCallPhoneControlRoutesAndReturnsResult(t *testing.T) {
	h, c := newControlTestHub(t, true)
	done := make(chan proto.MobileControlResult, 1)
	go func() {
		r, err := h.callPhoneControl(context.Background(), proto.MobileControlCall{Op: proto.MobileOpLook})
		if err != nil {
			t.Errorf("call: %v", err)
		}
		done <- r
	}()
	frame := readControlFrame(t, c)
	if frame["type"] != "control_call" || frame["op"] != "look" || frame["call_id"] == "" {
		t.Fatalf("unexpected frame: %v", frame)
	}
	if dl, _ := frame["deadline_ms"].(float64); dl <= 0 {
		t.Fatalf("control_call must carry a relative deadline_ms, got %v", frame["deadline_ms"])
	}
	callID := frame["call_id"].(string)
	raw, _ := json.Marshal(map[string]any{
		"type": "control_result", "call_id": callID, "ok": true,
		"result": map[string]any{"v": 1, "ok": true, "status": "ok",
			"screen": map[string]any{"app": map[string]any{"package": "com.example"}, "nodes": []any{}}},
	})
	h.controlResult(callID, raw)
	select {
	case r := <-done:
		if !r.OK || r.DeviceRef != "dev_android_1" {
			t.Fatalf("bad result: %+v", r)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("call did not return")
	}
}

func TestCallPhoneControlOfflineAndUpgrade(t *testing.T) {
	h, _ := newControlTestHub(t, false) // android client without feature
	r, err := h.callPhoneControl(context.Background(), proto.MobileControlCall{Op: proto.MobileOpStatus})
	if err != nil {
		t.Fatal(err)
	}
	if r.OK || r.Error.Code != proto.MobileErrAppUpgrade {
		t.Fatalf("want app_upgrade_required, got %+v", r)
	}

	h2 := &Hub{clients: map[*client]struct{}{}, controlCalls: map[string]chan controlCallResult{}}
	r2, _ := h2.callPhoneControl(context.Background(), proto.MobileControlCall{Op: proto.MobileOpStatus})
	if r2.OK || r2.Error.Code != proto.MobileErrOffline {
		t.Fatalf("want phone_offline, got %+v", r2)
	}
}

func TestCallPhoneControlTimeoutClassifiesMutatingUnknown(t *testing.T) {
	h, c := newControlTestHub(t, true)
	ctx, cancel := context.WithTimeout(context.Background(), 200*time.Millisecond)
	defer cancel()
	start := time.Now()
	r, _ := h.callPhoneControl(ctx, proto.MobileControlCall{Op: proto.MobileOpDo})
	if time.Since(start) > 3*time.Second {
		t.Fatal("timeout took too long")
	}
	if r.Error == nil || r.Error.Code != proto.MobileErrTimeout || r.Error.Sent != proto.MobileUnknown {
		t.Fatalf("do timeout must be unknown, got %+v", r.Error)
	}
	_ = readControlFrame(t, c)
}

func TestControlStatusCaching(t *testing.T) {
	h, _ := newControlTestHub(t, true)
	raw, _ := json.Marshal(map[string]any{"service_connected": true, "accessibility_enabled": true, "consent": true})
	h.storeControlStatus("dev_android_1", raw)
	view := h.controlStatusForHTTP("dev_android_1")
	if !view.Online || !view.HasFeature || view.Status == nil || !view.Status.Consent {
		t.Fatalf("bad status view: %+v", view)
	}
}
