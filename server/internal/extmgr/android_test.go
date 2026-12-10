package extmgr

import (
	"context"
	"encoding/json"
	"testing"
	"strings"

	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/i18n"
	"github.com/nwverse/persona/server/internal/proto"
)

func enableAndroidTest(t *testing.T, h *Manager, devices ...string) {
	t.Helper()
	h.opts.Lang = func() i18n.Lang { return i18n.En }
	if err := h.extensions.reg.SetEnabled(context.Background(), androidExtensionID, true, "test"); err != nil {
		t.Fatal(err)
	}
	cfg, _ := json.Marshal(map[string]any{"devices": devices, "confirm": false, "self_apps": []string{}, "self_names": []string{}})
	if err := h.extensions.reg.SetConfig(context.Background(), androidExtensionID, cfg, "test"); err != nil {
		t.Fatal(err)
	}
}

func TestAndroidToolsGatedByExtension(t *testing.T) {
	h, _ := extensionTestHub(t)
	if got := h.androidTools(); len(got) != 0 {
		t.Fatalf("tools must be absent while off, got %v", got)
	}
	enableAndroidTest(t, h, "dev1")
	got := h.androidTools()
	if len(got) != 3 {
		t.Fatalf("want 3 tools, got %d", len(got))
	}
	if !isAndroidTool("android_look") || isAndroidTool("iphone_look") {
		t.Fatal("tool name classification wrong")
	}
}

func TestAndroidLookRendersNumberedTreeAndImage(t *testing.T) {
	h, _ := extensionTestHub(t)
	enableAndroidTest(t, h, "dev1")
	thAny, _ := testHubs.Load(h)
	th := thAny.(*testHub)
	th.app = func(method string, params json.RawMessage) (any, error) {
		if method != assistantwire.PhoneControl {
			return map[string]any{}, nil
		}
		var call proto.MobileControlCall
		_ = json.Unmarshal(params, &call)
		return proto.MobileControlResult{
			V: 1, OK: true, Status: "ok", DeviceRef: "dev1",
			Screen: &proto.MobileScreen{
				App: proto.MobileApp{Package: "com.example", Label: "Example"},
				Device: proto.MobileDeviceInfo{WidthPX: 1080, HeightPX: 2400},
				Nodes: []proto.MobileNode{
					{ID: 0, Role: "button", Label: "Settings", Frame: proto.MobileFrame{X: 10, Y: 20, W: 100, H: 50}, Enabled: true},
				},
			},
			Image: &proto.MobileImage{Mime: "image/jpeg", Data: "AAAA", Width: 1080, Height: 2400},
		}, nil
	}
	res := h.callAndroidTool(context.Background(), "mac1", "s1", androidToolLook, json.RawMessage(mustJSON(map[string]any{})))
	if res.IsError {
		t.Fatalf("look errored: %v", res.Content)
	}
	text := res.Content[0].Text
	if !strings.Contains(text, "Settings") || !strings.Contains(text, "numbering 1") {
		t.Fatalf("missing numbered tree: %s", text)
	}
	if len(res.Content) != 2 || res.Content[1].Type != "image" || res.Content[1].MimeType != "image/jpeg" {
		t.Fatalf("screenshot block missing: %+v", res.Content)
	}
}

func TestAndroidDoPaymentRequiresCardAndRechecks(t *testing.T) {
	h, _ := extensionTestHub(t)
	enableAndroidTest(t, h, "dev1")
	thAny, _ := testHubs.Load(h)
	th := thAny.(*testHub)
	lookCalls := 0
	th.app = func(method string, params json.RawMessage) (any, error) {
		var call proto.MobileControlCall
		_ = json.Unmarshal(params, &call)
		switch call.Op {
		case "look":
			lookCalls++
			return proto.MobileControlResult{V: 1, OK: true,
				Screen: &proto.MobileScreen{App: proto.MobileApp{Package: "com.shop"},
					Device: proto.MobileDeviceInfo{WidthPX: 1080, HeightPX: 2400},
					Nodes: []proto.MobileNode{{ID: 1, Role: "button", Label: "立即支付",
						Frame: proto.MobileFrame{X: 100, Y: 100, W: 200, H: 80}, Enabled: true}}}}, nil
		case "do":
			return proto.MobileControlResult{V: 1, OK: true, Delivery: "sent", Steps: []proto.MobileStepResult{{Action: "tap_point", Delivery: "sent"}}}, nil
		}
		return map[string]any{}, nil
	}
	step := `{"action":"tap","n":1}`
	args := json.RawMessage(mustJSON(map[string]any{"step": json.RawMessage(step)}))
	res := h.callAndroidTool(context.Background(), "mac1", "s1", androidToolDo, args)
	if res.IsError {
		t.Fatalf("approved do should succeed: %v", res.Content)
	}
	if len(th.pending) != 1 {
		t.Fatalf("want exactly one approval card, got %d", len(th.pending))
	}
	if th.pending[0].ToolName != androidToolDo {
		t.Fatalf("card tool=%s", th.pending[0].ToolName)
	}
	if lookCalls != 2 { // classify look + post-approval recheck
		t.Fatalf("want classify+recheck looks, got %d", lookCalls)
	}
}

func TestAndroidDoDeclinedDoesNotSend(t *testing.T) {
	h, _ := extensionTestHub(t)
	enableAndroidTest(t, h, "dev1")
	thAny, _ := testHubs.Load(h)
	th := thAny.(*testHub)
	th.answer = func(ix proto.Interaction) proto.Resolution {
		no := false
		return proto.Resolution{Allow: &no}
	}
	doCalls := 0
	th.app = func(method string, params json.RawMessage) (any, error) {
		var call proto.MobileControlCall
		_ = json.Unmarshal(params, &call)
		if call.Op == "do" {
			doCalls++
		}
		return proto.MobileControlResult{V: 1, OK: true,
			Screen: &proto.MobileScreen{App: proto.MobileApp{Package: "com.shop"},
				Nodes: []proto.MobileNode{{ID: 1, Role: "button", Label: "Pay now", Frame: proto.MobileFrame{X: 1, Y: 2, W: 3, H: 4}, Enabled: true}}}}, nil
	}
	res := h.callAndroidTool(context.Background(), "mac1", "s1", androidToolDo, json.RawMessage(mustJSON(map[string]any{"step": json.RawMessage(`{"action":"tap","n":1}`)})))
	if !res.IsError {
		t.Fatal("declined card should return an error result")
	}
	if doCalls != 0 {
		t.Fatal("device do must not be called after decline")
	}
}

func TestAndroidOfflineFailsClosed(t *testing.T) {
	h, _ := extensionTestHub(t)
	enableAndroidTest(t, h, "dev1")
	thAny, _ := testHubs.Load(h)
	th := thAny.(*testHub)
	th.app = func(method string, params json.RawMessage) (any, error) {
		return proto.MobileControlResult{V: 1, OK: false, Error: &proto.MobileControlError{Code: proto.MobileErrOffline, Sent: proto.MobileNotSent}}, nil
	}
	res := h.callAndroidTool(context.Background(), "mac1", "s1", androidToolStatus, nil)
	if !res.IsError || !strings.Contains(toolResultText(res), "not connected") {
		t.Fatalf("expected offline guidance, got %+v", res.Content)
	}
}

