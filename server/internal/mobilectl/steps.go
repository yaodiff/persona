package mobilectl

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"strings"
	"unicode/utf8"

	"github.com/nwverse/persona/server/internal/proto"
)

// Android step action vocabulary.
const (
	ActTapPoint  = "tap_point"
	ActTapNode   = "tap_node"
	ActTap       = "tap" // accepted alias: target {n} or {x,y}
	ActLongPress = "long_press"
	ActSwipe     = "swipe"
	ActScroll    = "scroll"
	ActType      = "type"
	ActSetText   = "set_text"
	ActKey       = "key"
	ActLaunch    = "launch"
	ActWait      = "wait"
	ActBack      = "back"
	ActHome      = "home"
)

const (
	MaxSteps   = 50
	MaxTextLen = 2000
	MaxWaitMS  = 10000
)

// ParseSteps strictly decodes a steps array into proto.MobileStep: unknown fields are rejected and the whole
// array must be one JSON value. This is the first line of defense against model-supplied approval flags.
func ParseSteps(raw json.RawMessage) ([]proto.MobileStep, error) {
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.DisallowUnknownFields()
	var steps []proto.MobileStep
	if err := dec.Decode(&steps); err != nil {
		return nil, fmt.Errorf("steps: %w", err)
	}
	if _, err := dec.Token(); err != io.EOF {
		return nil, errors.New("steps: one JSON array and nothing after it")
	}
	if err := ValidateSteps(steps); err != nil {
		return nil, err
	}
	return steps, nil
}

// ValidateSteps checks every step before any is sent, so a bad later step cannot leave earlier side effects.
func ValidateSteps(steps []proto.MobileStep) error {
	if len(steps) == 0 {
		return errors.New("steps must not be empty")
	}
	if len(steps) > MaxSteps {
		return fmt.Errorf("at most %d steps per do call", MaxSteps)
	}
	for i, st := range steps {
		if err := ValidateStep(st); err != nil {
			return fmt.Errorf("step %d: %w", i+1, err)
		}
	}
	return nil
}

// ValidateStep checks one action.
func ValidateStep(st proto.MobileStep) error {
	switch NormalizeAction(st.Action) {
	case ActTapPoint, ActTapNode, ActTap, ActLongPress:
		if st.N <= 0 && st.NodeID <= 0 && st.Target == nil && st.X == 0 && st.Y == 0 {
			return errors.New("tap needs a numbered element (n), node_id, target, or x/y")
		}
		if st.Target != nil {
			if err := ValidateTarget(st.Target); err != nil {
				return err
			}
		}
	case ActSwipe:
		if st.Direction == "" && st.Target == nil {
			return errors.New("swipe needs direction (up/down/left/right) or target coordinates")
		}
		if st.Direction != "" && !containsString([]string{"up", "down", "left", "right"}, st.Direction) {
			return errors.New("direction must be up, down, left or right")
		}
	case ActScroll:
		if st.Direction != "" && !containsString([]string{"up", "down", "left", "right", "forward", "backward"}, st.Direction) {
			return errors.New("scroll direction must be up/down/left/right/forward/backward")
		}
	case ActType, ActSetText:
		if utf8.RuneCountInString(st.Text) == 0 {
			return errors.New("type needs non-empty text")
		}
		if utf8.RuneCountInString(st.Text) > MaxTextLen {
			return fmt.Errorf("text is longer than %d runes", MaxTextLen)
		}
	case ActKey, ActBack, ActHome:
		if st.Action == ActKey && !containsString([]string{"back", "home", "recents", "notifications", "quick_settings"}, st.Key) {
			return errors.New("key must be one of back, home, recents, notifications, quick_settings")
		}
	case ActLaunch:
		if strings.TrimSpace(st.Package) == "" {
			return errors.New("launch needs a package name")
		}
	case ActWait:
		if st.MS <= 0 || st.MS > MaxWaitMS {
			return fmt.Errorf("wait ms must be 1..%d", MaxWaitMS)
		}
	default:
		return fmt.Errorf("unknown action %q", st.Action)
	}
	return nil
}

// ValidateTarget checks a target shape.
func ValidateTarget(t *proto.MobileTarget) error {
	if t.N <= 0 && t.Label == "" && (t.X == nil || t.Y == nil) {
		return errors.New("target needs n, label, or x/y")
	}
	return nil
}

// NormalizeAction maps model aliases to the canonical wire action.
func NormalizeAction(a string) string {
	switch a {
	case "click":
		return ActTap
	case "input", "enter_text":
		return ActType
	case "press_back", "back":
		return ActBack
	case "press_home", "home":
		return ActHome
	default:
		return a
	}
}

func containsString(xs []string, s string) bool {
	for _, x := range xs {
		if x == s {
			return true
		}
	}
	return false
}
