package extmgr

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"strings"

	"github.com/nwverse/persona/server/internal/assistantwire"
	"github.com/nwverse/persona/server/internal/i18n"
	"github.com/nwverse/persona/server/internal/mobilectl"
	"github.com/nwverse/persona/server/internal/proto"
)

// androidExtensionID is the separate, default-off extension for the Android AccessibilityService path. It is
// deliberately distinct from extension.iphone (computer/node bridge): its settings and consent never touch the
// iPhone fields, so an older manager saving its form cannot drop Android grants.
const androidExtensionID = "android"

const (
	androidToolStatus = "android_status"
	androidToolLook   = "android_look"
	androidToolDo     = "android_do"
)

// androidSettings is extension.android's config. Devices are credential ids that consented from the phone's own
// app; only PUT /api/v1/android/consent writes them.
type androidSettings struct {
	On        bool     `json:"-"`
	Devices   []string `json:"devices"`
	SelfApps  []string `json:"self_apps"`
	SelfNames []string `json:"self_names"`
	Confirm   bool     `json:"confirm"`
}

func (h *Manager) android() androidSettings {
	if h.extensions == nil || h.extensions.reg == nil {
		return androidSettings{}
	}
	p := h.extensions.reg.Snapshot(androidExtensionID)
	if p == nil || !p.Record.Enabled {
		return androidSettings{}
	}
	s := androidSettings{On: true}
	_ = json.Unmarshal(h.extensions.reg.Config(p), &s)
	return s
}

func isAndroidTool(name string) bool {
	switch name {
	case androidToolStatus, androidToolLook, androidToolDo:
		return true
	}
	return false
}

// androidTools lists the model tools only when the extension is on. Device/online/feature gating happens at call
// time (the hub knows the live connection); listing while the extension is on matches the iPhone flow.
func (h *Manager) androidTools() []proto.Tool {
	if !h.android().On {
		return nil
	}
	return []proto.Tool{mcpTool(androidToolStatus), mcpTool(androidToolLook), mcpTool(androidToolDo)}
}

// androidCallHub invokes the hub's internal phone.control app.call on the "phone" app (the same app id that owns
// phone.call), so fleetAppCall routes it to the live device. The hub is the only component that knows the live
// connection and the android_control_v1 feature.
func (h *Manager) androidCallHub(ctx context.Context, call proto.MobileControlCall) (proto.MobileControlResult, error) {
	if h.opts.Hub == nil {
		return proto.MobileControlResult{}, errBusOffline
	}
	raw, err := json.Marshal(call)
	if err != nil {
		return proto.MobileControlResult{}, err
	}
	var res proto.MobileControlResult
	if err := h.opts.Hub.Call(ctx, assistantwire.MethodApp, assistantwire.AppCall{
		AppID: assistantwire.AppPhone, Method: assistantwire.PhoneControl, Params: raw,
	}, &res); err != nil {
		return proto.MobileControlResult{}, err
	}
	return res, nil
}

// androidTarget resolves the device id argument against the consented device list. Empty lets the hub pick the
// owner's primary/only online control device; a named id must be consented here too (defense in depth).
func (h *Manager) androidTarget(device string) (string, error) {
	s := h.android()
	device = strings.TrimSpace(device)
	if device == "" {
		if len(s.Devices) == 1 {
			return s.Devices[0], nil
		}
		return "", nil
	}
	for _, d := range s.Devices {
		if d == device {
			return device, nil
		}
	}
	return "", errors.New("that Android phone has not allowed phone control; allow it in Persona on the phone first")
}

// callAndroidTool is the CallTool dispatch for android_*.
func (h *Manager) callAndroidTool(ctx context.Context, machine, sessionID, name string, args json.RawMessage) proto.ToolResult {
	lang := h.userLang()
	if !h.android().On {
		return proto.TextResult(i18n.T(lang, "hub-android.err_off"), true)
	}
	var a struct {
		Device     string          `json:"device"`
		Screenshot *bool           `json:"screenshot"`
		Step       json.RawMessage `json:"step"`
	}
	if len(args) > 0 {
		if err := json.Unmarshal(args, &a); err != nil {
			return proto.TextResult("bad arguments: "+err.Error(), true)
		}
	}
	device, err := h.androidTarget(a.Device)
	if err != nil {
		return proto.TextResult(err.Error(), true)
	}
	switch name {
	case androidToolStatus:
		return h.androidStatus(ctx, device)
	case androidToolLook:
		return h.androidLook(ctx, device, a.Screenshot)
	case androidToolDo:
		return h.androidDo(ctx, machine, sessionID, device, a.Step, a.Screenshot)
	}
	return proto.TextResult("unknown android tool "+name, true)
}

func (h *Manager) androidStatus(ctx context.Context, device string) proto.ToolResult {
	res, err := h.androidCallHub(ctx, proto.MobileControlCall{Device: device, Op: proto.MobileOpStatus})
	if err != nil {
		return proto.TextResult(err.Error(), true)
	}
	if !res.OK {
		return androidErrorText(h.userLang(), res.Error)
	}
	return proto.TextResult(androidStatusText(h.userLang(), res), false)
}

func androidStatusText(l i18n.Lang, res proto.MobileControlResult) string {
	name := res.DeviceRef
	if name == "" {
		name = "Android phone"
	}
	detail := "control service connected"
	if res.Capabilities != nil {
		detail = "tree, screenshot and gesture capabilities reported"
	}
	return i18n.T(l, "hub-android.status_line", i18n.Args{
		"name": name, "state": i18n.T(l, "hub-android.state_ready"), "detail": detail,
	})
}

func (h *Manager) androidLook(ctx context.Context, device string, screenshot *bool) proto.ToolResult {
	wantShot := screenshot == nil || *screenshot
	args, _ := json.Marshal(map[string]any{"screenshot": wantShot, "tree": true})
	res, err := h.androidCallHub(ctx, proto.MobileControlCall{
		Device: device, Op: proto.MobileOpLook, Args: args, DeadlineMS: 20000,
	})
	if err != nil {
		return proto.TextResult(err.Error(), true)
	}
	if !res.OK {
		return androidErrorText(h.userLang(), res.Error)
	}
	return androidLookResult(h.userLang(), res)
}

// androidLookResult converts a device look into the model-facing ToolResult: numbered text first, image block last.
func androidLookResult(l i18n.Lang, res proto.MobileControlResult) proto.ToolResult {
	if res.Screen == nil {
		out := proto.TextResult("The phone returned no element tree; use the screenshot and physical-pixel coordinates.", false)
		if res.Image != nil && res.Image.Data != "" {
			out.Content = append(out.Content, proto.Content{Type: "image", Data: res.Image.Data, MimeType: androidMime(res.Image)})
		}
		return out
	}
	numbering := mobilectl.NumberScreen(res.Screen, nil).Value()
	text := mobilectl.RenderScreen(res.Screen, numbering)
	if !res.Screen.ScreenshotAvailable && (res.Image == nil || res.Image.Data == "") {
		text += "\nNote: screenshot unavailable for the current window (secure window or service limit)."
	}
	out := proto.TextResult(text, false)
	if res.Image != nil && res.Image.Data != "" {
		out.Content = append(out.Content, proto.Content{Type: "image", Data: res.Image.Data, MimeType: androidMime(res.Image)})
	}
	return out
}

func androidMime(img *proto.MobileImage) string {
	if img.Mime != "" {
		return img.Mime
	}
	return "image/jpeg"
}

// toolResultText returns the first text block of a ToolResult (tests and unknown-delivery wording use it).
func toolResultText(r proto.ToolResult) string {
	if len(r.Content) > 0 {
		return r.Content[0].Text
	}
	return ""
}

// androidErrorText maps a device error code to localized, actionable text.
func androidErrorText(l i18n.Lang, e *proto.MobileControlError) proto.ToolResult {
	if e == nil {
		return proto.TextResult(i18n.T(l, "hub-android.err_unknown"), true)
	}
	key := map[string]string{
		proto.MobileErrOffline:            "err_not_connected",
		proto.MobileErrAppUpgrade:         "err_app_upgrade",
		proto.MobileErrAccessibilityOff:  "err_accessibility_off",
		proto.MobileErrConsentRequired:    "err_consent_required",
		proto.MobileErrLocked:            "err_locked",
		proto.MobileErrScreenOff:          "err_locked",
		proto.MobileErrSecureWindow:      "err_secure_window",
		proto.MobileErrTimeout:            "err_timeout",
		proto.MobileErrInvalidArgument:   "err_invalid",
		proto.MobileErrUnavailable:        "err_accessibility_off",
		proto.MobileErrUnsupportedDisplay: "err_unknown",
	}[e.Code]
	if key == "" {
		key = "err_unknown"
	}
	return proto.TextResult(i18n.T(l, "hub-android."+key), true)
}

// ---- do + approval orchestration (phase 2) ----

func (h *Manager) androidDo(ctx context.Context, machine, sessionID, device string, stepRaw json.RawMessage, screenshot *bool) proto.ToolResult {
	l := h.userLang()
	steps, err := mobilectl.ParseSteps(asStepArray(stepRaw))
	if err != nil {
		return proto.TextResult("invalid step: "+err.Error()+"; nothing was sent", true)
	}
	st := steps[0]

	lookArgs, _ := json.Marshal(map[string]any{"screenshot": false, "tree": true})
	look, err := h.androidCallHub(ctx, proto.MobileControlCall{Device: device, Op: proto.MobileOpLook, Args: lookArgs, DeadlineMS: 15000})
	if err != nil {
		return proto.TextResult(err.Error(), true)
	}
	if !look.OK || look.Screen == nil {
		return androidErrorText(l, look.Error)
	}
	prev := mobilectl.NumberScreen(look.Screen, nil)
	node, risks, refused, _, fp := h.androidClassify(look.Screen, st)
	if refused != "" {
		return proto.TextResult("That action is refused: Persona must never operate its own approval surface. Ask the owner to do it.", true)
	}

	confirmEvery := h.android().Confirm
	if len(risks) > 0 || confirmEvery {
		cardSummary, cardInput := androidCard(l, device, st, node, risks, fp)
		by := h.assistantAsker(sessionID, machine)
		if ok, outcome := h.approveOutcome(ctx, by, androidToolDo, cardSummary, cardInput); !ok {
			h.logf("[android] %s refused: %s", androidToolDo, outcome)
			return notApproved(outcome)
		}
		// Re-read after approval and verify the fingerprint before sending.
		recheck, err := h.androidCallHub(ctx, proto.MobileControlCall{Device: device, Op: proto.MobileOpLook, Args: lookArgs, DeadlineMS: 15000})
		if err != nil || !recheck.OK || recheck.Screen == nil {
			return proto.TextResult("Could not re-read the phone after approval; the approved step was not sent. Please look again.", true)
		}
		mobilectl.NumberScreen(recheck.Screen, prev)
		node2, risks2, _, _, fp2 := h.androidClassify(recheck.Screen, st)
		if !fp.SamePage(fp2) || !sameStringSet(risks, risks2) {
			return proto.TextResult("The screen changed after approval (app, target or risk changed); the step was not sent. Look again and ask if needed.", true)
		}
		node = node2
	}

	wireStep := st
	// Default tap path is a coordinate gesture at the element center (GATE0: ACTION_CLICK can silently fail).
	if isTapAction(st.Action) {
		if px, py, ok := androidResolvePoint(look.Screen, st, node); ok {
			wireStep.Action = mobilectl.ActTapPoint
			wireStep.X, wireStep.Y = px, py
		}
	}
	doArgs, _ := json.Marshal(map[string]any{"step": wireStep, "screenshot": screenshot == nil || *screenshot})
	res, err := h.androidCallHub(ctx, proto.MobileControlCall{Device: device, Op: proto.MobileOpDo, Args: doArgs, DeadlineMS: 20000})
	if err != nil {
		return proto.TextResult(err.Error(), true)
	}
	if !res.OK {
		r := res.Error
		if r != nil && r.Sent == proto.MobileUnknown {
			return proto.TextResult(toolResultText(androidErrorText(l, r))+
				" The action may have happened; call android_look to verify and do not repeat it.", true)
		}
		return androidErrorText(l, r)
	}
	out := proto.TextResult(androidDoResultText(res), false)
	if res.Image != nil && res.Image.Data != "" {
		out.Content = append(out.Content, proto.Content{Type: "image", Data: res.Image.Data, MimeType: androidMime(res.Image)})
	}
	return out
}

// asStepArray accepts a bare step object, an array, or a {"steps":[...]} wrapper and returns the strict array form.
func asStepArray(raw json.RawMessage) json.RawMessage {
	trimmed := strings.TrimSpace(string(raw))
	if strings.HasPrefix(trimmed, "[") {
		return raw
	}
	var wrap struct {
		Steps []json.RawMessage `json:"steps"`
	}
	if json.Unmarshal(raw, &wrap) == nil && len(wrap.Steps) > 0 {
		if b, err := json.Marshal(wrap.Steps); err == nil {
			return b
		}
	}
	var single proto.MobileStep
	if json.Unmarshal(raw, &single) == nil {
		if b, err := json.Marshal([]proto.MobileStep{single}); err == nil {
			return b
		}
	}
	return raw
}

func isTapAction(action string) bool {
	switch mobilectl.NormalizeAction(action) {
	case mobilectl.ActTap, mobilectl.ActTapNode, mobilectl.ActTapPoint, mobilectl.ActLongPress:
		return true
	}
	return false
}

func androidResolvePoint(ms *proto.MobileScreen, st proto.MobileStep, node proto.MobileNode) (int, int, bool) {
	if st.Target != nil && st.Target.X != nil && st.Target.Y != nil {
		return *st.Target.X, *st.Target.Y, true
	}
	if st.X != 0 || st.Y != 0 {
		return st.X, st.Y, true
	}
	if px, py, ok := mobilectl.Center(node); ok {
		return px, py, true
	}
	if st.N > 0 {
		if e, ok := mobilectl.FindNumber(ms, st.N); ok {
			return mobilectl.Center(e)
		}
	}
	return 0, 0, false
}

// androidClassify resolves the target node and runs the risk rules.
func (h *Manager) androidClassify(ms *proto.MobileScreen, st proto.MobileStep) (proto.MobileNode, []string, string, []string, mobilectl.Fingerprint) {
	rules := mobilectl.NewRules(h.android().SelfApps, h.android().SelfNames)
	var node proto.MobileNode
	has := false
	switch {
	case st.N > 0:
		if e, ok := mobilectl.FindNumber(ms, st.N); ok {
			node, has = e, true
		}
	case st.Target != nil && st.Target.N > 0:
		if e, ok := mobilectl.FindNumber(ms, st.Target.N); ok {
			node, has = e, true
		}
	case st.Target != nil && st.Target.Label != "":
		for _, e := range ms.Nodes {
			if strings.EqualFold(e.Label, st.Target.Label) || strings.Contains(strings.ToLower(e.Label), strings.ToLower(st.Target.Label)) {
				node, has = e, true
				break
			}
		}
	}
	label := ""
	password := false
	if has {
		label, password = node.Label, node.Password
	} else if st.Action == mobilectl.ActType || st.Action == mobilectl.ActSetText {
		label = st.Text
	}
	contextText := mobilectl.RenderScreen(ms, 0)
	risks, refused, evidence := rules.ClassifyText(label, contextText, ms.App.Package, password)
	if rules.SelfNameHit(ms.App.Label) {
		refused = "persona_self_app"
	}
	if (st.Action == mobilectl.ActTap || st.Action == mobilectl.ActTapPoint) && !has && st.Target == nil && st.X == 0 && st.Y == 0 {
		risks = append(risks, mobilectl.RiskUnchecked)
		evidence = append(evidence, "target not identified")
	}
	fp := mobilectl.NewFingerprint(ms.App.Package, node.Role, node.Label,
		[4]int{node.Frame.X, node.Frame.Y, node.Frame.W, node.Frame.H}, risks, strings.Join(evidence, ";"))
	return node, risks, refused, evidence, fp
}

func sameStringSet(a, b []string) bool {
	if len(a) != len(b) {
		return false
	}
	seen := map[string]int{}
	for _, r := range a {
		seen[r]++
	}
	for _, r := range b {
		seen[r]--
		if seen[r] < 0 {
			return false
		}
	}
	return true
}

func androidCard(l i18n.Lang, device string, st proto.MobileStep, node proto.MobileNode, risks []string, fp mobilectl.Fingerprint) (string, json.RawMessage) {
	phone := deviceDisplayName(device)
	action := androidCardAction(l, st, node)
	summary := i18n.T(l, "hub-android.card_on", i18n.Args{"phone": phone, "action": action})
	var why []string
	for _, r := range risks {
		if k := androidRiskKey(r); k != "" {
			why = append(why, i18n.T(l, "hub-android."+k))
		}
	}
	if len(why) > 0 {
		summary += "\n" + i18n.T(l, "hub-android.card_why", i18n.Args{"reasons": strings.Join(why, i18n.T(l, "hub-android.card_sep"))})
	}
	input, _ := json.Marshal(map[string]any{
		"tool": "android_do", "action": st.Action, "risks": risks,
		"target":      map[string]any{"n": node.Number, "role": node.Role, "label": node.Label},
		"fingerprint": fp.Hash(),
	})
	return summary, input
}

func androidRiskKey(r string) string {
	switch r {
	case mobilectl.RiskPayment:
		return "card_need_payment"
	case mobilectl.RiskDelete:
		return "card_need_delete"
	case mobilectl.RiskSendMessage:
		return "card_need_send_message"
	case mobilectl.RiskPassword:
		return "card_need_password"
	case mobilectl.RiskCall:
		return "card_need_call"
	case mobilectl.RiskSystem:
		return "card_need_system"
	case mobilectl.RiskUnchecked:
		return "card_need_unchecked"
	case mobilectl.RiskConfirm:
		return "card_need_confirm"
	}
	return ""
}

func androidCardAction(l i18n.Lang, st proto.MobileStep, node proto.MobileNode) string {
	targetWord := androidTargetWord(l, node, st)
	switch mobilectl.NormalizeAction(st.Action) {
	case mobilectl.ActType, mobilectl.ActSetText:
		typed := i18n.T(l, "hub-android.card_act_type")
		if node.Password || mobilectl.IsPasswordText(st.Text) {
			typed = i18n.T(l, "hub-android.card_act_type_hidden", i18n.Args{"count": fmt.Sprint(len([]rune(st.Text)))})
		} else if st.Text != "" {
			typed = i18n.T(l, "hub-android.card_act_type_text", i18n.Args{"text": clipRunes(st.Text, 60)})
		}
		if targetWord != "" {
			return i18n.T(l, "hub-android.card_act_type_into", i18n.Args{"typed": typed, "target": targetWord})
		}
		return typed
	case mobilectl.ActLongPress:
		if targetWord != "" {
			return i18n.T(l, "hub-android.card_act_long_press_on", i18n.Args{"target": targetWord})
		}
		return "Long-press"
	case mobilectl.ActSwipe:
		return i18n.T(l, "hub-android.card_act_swipe")
	case mobilectl.ActScroll:
		return i18n.T(l, "hub-android.card_act_scroll")
	case mobilectl.ActKey, mobilectl.ActBack, mobilectl.ActHome:
		key := st.Key
		if st.Action == mobilectl.ActBack {
			key = "back"
		}
		if st.Action == mobilectl.ActHome {
			key = "home"
		}
		return i18n.T(l, "hub-android.card_act_key", i18n.Args{"key": key})
	case mobilectl.ActLaunch:
		return i18n.T(l, "hub-android.card_act_launch", i18n.Args{"app": st.Package})
	case mobilectl.ActWait:
		return i18n.T(l, "hub-android.card_act_wait")
	default:
		if targetWord != "" {
			return i18n.T(l, "hub-android.card_act_tap_on", i18n.Args{"target": targetWord})
		}
		return "Tap"
	}
}

func androidTargetWord(l i18n.Lang, e proto.MobileNode, st proto.MobileStep) string {
	if e.Label != "" {
		return i18n.T(l, "hub-android.card_target_label", i18n.Args{"label": clipRunes(e.Label, 60)})
	}
	if e.Number > 0 {
		return i18n.T(l, "hub-android.card_target_n", i18n.Args{"n": fmt.Sprint(e.Number)})
	}
	if st.X != 0 || st.Y != 0 {
		return i18n.T(l, "hub-android.card_target_at", i18n.Args{"x": fmt.Sprint(st.X), "y": fmt.Sprint(st.Y)})
	}
	return ""
}

func deviceDisplayName(id string) string {
	if id == "" {
		return "Android phone"
	}
	if len(id) > 24 {
		return id[:10] + "…"
	}
	return id
}

func androidDoResultText(res proto.MobileControlResult) string {
	if len(res.Steps) > 0 {
		s := res.Steps[0]
		return fmt.Sprintf("Done: %s (%s).", s.Action, s.Delivery)
	}
	if res.Delivery != "" {
		return "Done (" + res.Delivery + ")."
	}
	return "Done."
}
