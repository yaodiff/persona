package proto

import "encoding/json"

// Mobile control wire types (the platform-neutral read/do protocol for phones the app reaches directly
// over the hub WebSocket: Android today; the old IPhone* types stay untouched for the computer/node bridge).
//
// Coordinates are physical pixels (px), matching AccessibilityNodeInfo boundsInScreen, dispatchGesture and
// takeScreenshot bitmaps. The Android app normalizes its node tree; the Go side owns numbering, page
// fingerprints, risk classification and approval state. See docs/extensions/android-control.md (phase 1-4).

// MobileControlCall is one internal phone.control RPC the manager sends to the hub, which forwards it as a
// control_call frame to the connected device. Op is status | look | do | stop | snapshot.
type MobileControlCall struct {
	// Device is the device credential id; empty lets the hub pick the owner's primary/only online Android control device.
	Device string `json:"device,omitempty"`
	// Correlation is the manager's idempotency/correlation id on the wire as call_id (the hub mints its own frame id when empty).
	Correlation string `json:"call_id,omitempty"`
	Op          string `json:"op"`
	Args        json.RawMessage `json:"args,omitempty"`
	// DeadlineMS bounds the device answer; the hub clamps it.
	DeadlineMS int `json:"deadline_ms,omitempty"`
}

// MobileControlResult is the device's answer to one control_call. A transport/device failure is encoded with
// OK=false and Error set rather than as an RPC error so callers can distinguish not-sent from maybe-sent.
type MobileControlResult struct {
	V       int                  `json:"v"`
	OK      bool                 `json:"ok"`
	// DeviceRef is the credential id of the connection that answered (wire device_id); the hub fills it so the
	// manager can check per-device consent without trusting the device's own claim.
	DeviceRef string             `json:"device_id,omitempty"`
	Status  string               `json:"status,omitempty"`
	Screen  *MobileScreen        `json:"screen,omitempty"`
	Image   *MobileImage         `json:"image,omitempty"`
	// Screenshot is the do-step's optional after-action frame (the Android build nests it under "screenshot").
	Screenshot *MobileImage      `json:"screenshot,omitempty"`
	Effect     string             `json:"effect,omitempty"`
	ClickMethod string           `json:"click_method,omitempty"`
	ElapsedMS  int64             `json:"elapsed_ms,omitempty"`
	Error   *MobileControlError  `json:"error,omitempty"`
	Capabilities map[string]bool `json:"capabilities,omitempty"`
	// Delivery is the last action's delivery semantics for op=do: sent | not_sent | unknown.
	Delivery string `json:"delivery,omitempty"`
	// Steps is the per-step outcomes for a do call (usually one step per call in the orchestrated flow).
	Steps []MobileStepResult `json:"steps,omitempty"`
}

// MobileControlError is a refused/failed control call. Sent mirrors IPhoneErrorData: "no" (not sent, safe to
// retry for read-only ops) or "unknown" (an input may have reached the device; never replay automatically).
type MobileControlError struct {
	Code    string `json:"code"`
	Sent    string `json:"sent,omitempty"`
	Message string `json:"message,omitempty"`
}

// MobileControlStatus is the unsolicited/hello state frame ("control_status") the app pushes and the hub caches.
type MobileControlStatus struct {
	V                int              `json:"v"`
	Status           string           `json:"status"`
	ServiceConnected bool             `json:"service_connected"`
	AccessibilityOn  bool             `json:"accessibility_enabled"`
	Consent          bool             `json:"consent"`
	Generation       int64            `json:"generation,omitempty"`
	// Control is the app's nested state block (current Android build sends consent/generation there).
	Control          *MobileControlState `json:"control,omitempty"`
	Capabilities     map[string]bool `json:"capabilities,omitempty"`
	Screen           *MobileDeviceState `json:"screen,omitempty"`
	Device           *MobileDeviceInfo `json:"device,omitempty"`
	AppVersion       string           `json:"app_version,omitempty"`
	UpdatedAtMS      int64            `json:"updated_at_ms,omitempty"`
}

// MobileControlState is the nested "control" object some app builds send.
type MobileControlState struct {
	Consent    bool  `json:"consent"`
	Generation int64 `json:"generation,omitempty"`
	State      string `json:"state,omitempty"`
}

// MobileDeviceState is the screen/lock state.
type MobileDeviceState struct {
	Interactive bool `json:"interactive"`
	Locked      bool `json:"locked"`
}

// MobileDeviceInfo describes the controlled device and its coordinate space.
type MobileDeviceInfo struct {
	Platform    string  `json:"platform,omitempty"`
	WidthPX     int     `json:"width_px,omitempty"`
	HeightPX    int     `json:"height_px,omitempty"`
	Density     float64 `json:"density,omitempty"`
	Orientation string  `json:"orientation,omitempty"`
	DisplayID   int     `json:"display_id,omitempty"`
	SDKInt      int     `json:"sdk_int,omitempty"`
	AppVersion  string  `json:"app_version,omitempty"`
	Interactive bool    `json:"interactive,omitempty"`
	Locked      bool    `json:"locked,omitempty"`
}

// MobileScreen is one normalized read of the active window tree plus its app/device context.
type MobileScreen struct {
	Numbering    int               `json:"numbering,omitempty"`
	CapturedAtMS int64             `json:"captured_at_ms,omitempty"`
	App          MobileApp         `json:"app"`
	Device       MobileDeviceInfo  `json:"device"`
	TreeAvailable bool             `json:"tree_available"`
	ScreenshotAvailable bool      `json:"screenshot_available"`
	Truncated    bool              `json:"truncated,omitempty"`
	Locked       bool              `json:"locked,omitempty"`
	Nodes        []MobileNode      `json:"nodes"`
}

// MobileApp is the foreground app.
type MobileApp struct {
	Package string `json:"package,omitempty"`
	Label   string `json:"label,omitempty"`
}

// MobileFrame is a rectangle in physical pixels, origin top-left.
type MobileFrame struct {
	X int `json:"x"`
	Y int `json:"y"`
	W int `json:"w"`
	H int `json:"h"`
}

// Area is the frame's area; zero/negative frames have none.
func (f MobileFrame) Area() int {
	if f.W <= 0 || f.H <= 0 {
		return 0
	}
	return f.W * f.H
}

// Contains reports whether the physical-pixel point is inside the frame.
func (f MobileFrame) Contains(x, y int) bool {
	return x >= f.X && y >= f.Y && x < f.X+f.W && y < f.Y+f.H
}

// MobileNode is one normalized accessibility node. Fields use omitempty so the wire stays compact.
type MobileNode struct {
	ID            int          `json:"id"`
	Parent        int          `json:"parent"`
	Depth         int          `json:"depth"`
	// Number is the stable model-facing element number assigned by the Go numbering core (not from the device).
	Number        int          `json:"number,omitempty"`
	Role          string       `json:"role"`
	ClassName     string       `json:"class_name,omitempty"`
	Identifier    string       `json:"identifier,omitempty"`
	Label         string       `json:"label,omitempty"`
	Value         string       `json:"value,omitempty"`
	Frame         MobileFrame  `json:"frame"`
	Clickable     bool         `json:"clickable,omitempty"`
	LongClickable bool         `json:"long_clickable,omitempty"`
	Editable      bool         `json:"editable,omitempty"`
	Checkable     bool         `json:"checkable,omitempty"`
	Checked       bool         `json:"checked,omitempty"`
	Focused       bool         `json:"focused,omitempty"`
	Selected      bool         `json:"selected,omitempty"`
	Enabled       bool         `json:"enabled,omitempty"`
	Visible       bool         `json:"visible,omitempty"`
	Password      bool         `json:"password,omitempty"`
	Scrollable    bool         `json:"scrollable,omitempty"`
	Actions       []int        `json:"actions,omitempty"`
}

// MobileImage is a JPEG/PNG frame carried inline in a control result. Data is standard base64.
type MobileImage struct {
	Mime   string `json:"mime"`
	Data   string `json:"data"`
	Width  int    `json:"width,omitempty"`
	Height int    `json:"height,omitempty"`
}

// MobileTarget is a step target: a numbered element, a label match, or physical-pixel coordinates.
type MobileTarget struct {
	N     int    `json:"n,omitempty"`
	Label string `json:"label,omitempty"`
	Role  string `json:"role,omitempty"`
	X     *int   `json:"x,omitempty"`
	Y     *int   `json:"y,omitempty"`
}

// MobileStep is one atomic device action (the manager sends one per control_call in the orchestrated flow).
type MobileStep struct {
	Action      string        `json:"action"`
	N           int           `json:"n,omitempty"`
	X           int           `json:"x,omitempty"`
	Y           int           `json:"y,omitempty"`
	DurationMS  int64         `json:"duration_ms,omitempty"`
	NodeID      int           `json:"node_id,omitempty"`
	Text        string        `json:"text,omitempty"`
	Key         string        `json:"key,omitempty"`
	Package     string        `json:"package,omitempty"`
	Direction   string        `json:"direction,omitempty"`
	MS          int           `json:"ms,omitempty"`
	Target      *MobileTarget `json:"target,omitempty"`
}

// MobileStepResult is one step's outcome from the device.
type MobileStepResult struct {
	Action      string `json:"action"`
	Delivery    string `json:"delivery"`
	Method      string `json:"click_method,omitempty"`
	Effect      string `json:"effect,omitempty"`
	ElapsedMS   int64  `json:"elapsed_ms,omitempty"`
}

// Control error codes shared by the hub, manager and app.
const (
	MobileErrAccessibilityOff   = "accessibility_off"
	MobileErrConsentRequired    = "consent_required"
	MobileErrLocked             = "locked"
	MobileErrScreenOff          = "screen_off"
	MobileErrSecureWindow       = "secure_window"
	MobileErrTimeout            = "timeout"
	MobileErrUnavailable        = "unavailable"
	MobileErrInvalidArgument    = "invalid_argument"
	MobileErrUnsupportedDisplay = "unsupported_display"
	MobileErrInterrupted        = "interrupted"
	MobileErrBusy               = "busy"
	MobileErrOffline            = "phone_offline"
	MobileErrAppUpgrade         = "app_upgrade_required"
	MobileErrHubUpgrade         = "hub_upgrade_required"
)

// Delivery semantics.
const (
	MobileSent    = "sent"
	MobileNotSent = "not_sent"
	MobileUnknown = "unknown"
)

// Control operations.
const (
	MobileOpStatus   = "status"
	MobileOpLook     = "look"
	MobileOpDo       = "do"
	MobileOpStop     = "stop"
	MobileOpSnapshot = "snapshot"
)
