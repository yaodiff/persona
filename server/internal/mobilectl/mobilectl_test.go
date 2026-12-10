package mobilectl

import (
	"strings"
	"testing"

	"github.com/nwverse/persona/server/internal/proto"
)

func node(id, parent int, role, label, value string, f proto.MobileFrame, password bool) proto.MobileNode {
	return proto.MobileNode{ID: id, Parent: parent, Role: role, Label: label, Value: value,
		Frame: f, Enabled: true, Visible: true, Password: password}
}

func TestNumberScreenNumbersAndPasswordRedaction(t *testing.T) {
	ms := &proto.MobileScreen{
		App:    proto.MobileApp{Package: "com.example", Label: "Example"},
		Device: proto.MobileDeviceInfo{WidthPX: 1080, HeightPX: 2400},
		Nodes: []proto.MobileNode{
			node(0, -1, "container", "", "", proto.MobileFrame{X: 0, Y: 0, W: 1080, H: 2400}, false),
			node(1, 0, "button", "Pay now", "", proto.MobileFrame{X: 100, Y: 200, W: 200, H: 80}, false),
			node(2, 0, "text_field", "", "s3cr3t", proto.MobileFrame{X: 100, Y: 300, W: 800, H: 100}, true),
		},
	}
	n := NumberScreen(ms, nil)
	if len(ms.Nodes) != 2 { // container without words is omitted
		t.Fatalf("want 2 meaningful nodes, got %d", len(ms.Nodes))
	}
	if ms.Nodes[0].Number != 1 || ms.Nodes[0].Label != "Pay now" {
		t.Fatalf("first node wrong: %+v", ms.Nodes[0])
	}
	pw := ms.Nodes[1]
	if pw.Value != hiddenValue {
		t.Fatalf("password value must be redacted, got %q", pw.Value)
	}
	text := RenderScreen(ms, n.value)
	if strings.Contains(text, "s3cr3t") {
		t.Fatalf("rendered text leaks password: %s", text)
	}
	if !strings.Contains(text, "Pay now") || !strings.Contains(text, "numbering 1") {
		t.Fatalf("render text missing content: %s", text)
	}
}

func TestStableNumberingAcrossScroll(t *testing.T) {
	frame := func(y int) proto.MobileFrame { return proto.MobileFrame{X: 0, Y: y, W: 100, H: 40} }
	mk := func(labels []string) *proto.MobileScreen {
		var ns []proto.MobileNode
		for i, l := range labels {
			ns = append(ns, node(i, -1, "button", l, "", frame(i*50), false))
		}
		return &proto.MobileScreen{App: proto.MobileApp{Package: "com.x"}, Device: proto.MobileDeviceInfo{WidthPX: 100, HeightPX: 1000}, Nodes: ns}
	}
	prev := NumberScreen(mk([]string{"A", "B", "C"}), nil)
	cur := mk([]string{"A", "B", "C", "D"})
	NumberScreen(cur, prev)
	byLabel := map[string]int{}
	for _, e := range cur.Nodes {
		byLabel[e.Label] = e.Number
	}
	if byLabel["A"] != 1 || byLabel["B"] != 2 || byLabel["C"] != 3 || byLabel["D"] != 4 {
		t.Fatalf("numbers not stable: %v", byLabel)
	}
}

func TestScreenReplaceRestartsNumbering(t *testing.T) {
	mk := func(pkg string, labels []string) *proto.MobileScreen {
		var ns []proto.MobileNode
		for i, l := range labels {
			ns = append(ns, node(i, -1, "button", l, "", proto.MobileFrame{X: 0, Y: i * 50, W: 100, H: 40}, false))
		}
		return &proto.MobileScreen{App: proto.MobileApp{Package: pkg}, Device: proto.MobileDeviceInfo{WidthPX: 100, HeightPX: 1000}, Nodes: ns}
	}
	prev := NumberScreen(mk("com.a", []string{"A", "B"}), nil)
	cur := mk("com.b", []string{"X", "Y"})
	n := NumberScreen(cur, prev)
	if n.value != 2 {
		t.Fatalf("expected numbering bump to 2 on app change, got %d", n.value)
	}
	if cur.Nodes[0].Number != 1 {
		t.Fatalf("numbers should restart at 1, got %d", cur.Nodes[0].Number)
	}
}

func TestParseStepsRejectsApprovalFields(t *testing.T) {
	if _, err := ParseSteps([]byte(`[{"action":"tap","n":3,"approved":true}]`)); err == nil {
		t.Fatal("unknown approval field must be rejected")
	}
	if _, err := ParseSteps([]byte(`[{"action":"tap"}]`)); err == nil {
		t.Fatal("tap without target must fail validation")
	}
	if _, err := ParseSteps([]byte(`[{"action":"wait","ms":11000}]`)); err == nil {
		t.Fatal("wait over 10s must fail")
	}
	if _, err := ParseSteps([]byte(`[{"action":"type","text":"中文"}]`)); err != nil {
		t.Fatalf("valid Chinese type step rejected: %v", err)
	}
}

func TestRiskClassification(t *testing.T) {
	r := NewRules([]string{"persona.android"}, []string{"Persona"})
	risks, refused, _ := r.ClassifyText("立即支付", "", "com.example.shop", false)
	if !containsRisk(risks, RiskPayment) {
		t.Fatalf("payment label not classified: %+v", risks)
	}
	risks, _, _ = r.ClassifyText("删除", "", "com.example.files", false)
	if !containsRisk(risks, RiskDelete) {
		t.Fatalf("delete not classified: %+v", risks)
	}
	risks, _, _ = r.ClassifyText("发送", "", "com.tencent.mm", false)
	if !containsRisk(risks, RiskSendMessage) {
		t.Fatalf("send not classified: %+v", risks)
	}
	risks, _, _ = r.ClassifyText("", "", "com.example", true)
	if !containsRisk(risks, RiskPassword) {
		t.Fatalf("password node not classified: %+v", risks)
	}
	risks, _, _ = r.ClassifyText("OK", "Payment methods", "com.example", false)
	if containsRisk(risks, RiskPayment) {
		t.Fatalf("context-only payment must not trigger: %+v", risks)
	}
	_, refused, _ = r.ClassifyText("Allow", "", "persona.android", false)
	if refused != "persona_self_app" {
		t.Fatalf("self app not refused: %q", refused)
	}
}

func TestFingerprintChange(t *testing.T) {
	fp := NewFingerprint("com.x", "button", "Pay", [4]int{1, 2, 3, 4}, []string{RiskPayment}, "")
	other := NewFingerprint("com.x", "button", "Pay", [4]int{9, 2, 3, 4}, []string{RiskPayment}, "")
	if fp.SamePage(other) {
		t.Fatal("moved target must invalidate fingerprint")
	}
	if !fp.SamePage(fp) || fp.Hash() != fp.Hash() {
		t.Fatal("identical fingerprint should match and hash equally")
	}
}

func containsRisk(risks []string, want string) bool {
	for _, r := range risks {
		if r == want {
			return true
		}
	}
	return false
}
