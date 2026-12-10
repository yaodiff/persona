// Package mobilectl holds the platform-neutral rules for operating a phone the app reaches directly over
// the hub WebSocket (the Android AccessibilityService path): stable element numbering, strict step
// validation, risk classification, page fingerprints and screen rendering.
//
// The device owns only primitives (tree, screenshot, gestures); every shared product rule lives here so
// Kotlin never re-implements numbering, approval risk or stale-screen checks. The rules are adapted from
// server/internal/modules/phone-extra/iphonectl (points/float there; physical px/int here).
//
// The package is a pure rule library: it carries no exported records of its own. All data shapes are the
// contract types in internal/proto (MobileScreen/MobileNode/MobileStep), and numbering state is the
// unexported Numbering handle returned by NumberScreen.
//
//persona:layer library
package mobilectl

import (
	"fmt"
	"sort"
	"strings"

	"github.com/nwverse/persona/server/internal/proto"
)

// Numbering is the stable-number state of the previous read. It is opaque to callers; pass the result of the
// previous NumberScreen back as prev (nil for the first read).
type Numbering struct {
	value int
	next  int
	app   string
	// signatures of the previous meaningful nodes, in reading order.
	sigs []nodeSig
}

// Value is the current numbering generation shown to the model.
func (n *Numbering) Value() int {
	if n == nil {
		return 1
	}
	return n.value
}

type nodeSig struct {
	n          int
	role       string
	identifier string
	label      string
	frame      proto.MobileFrame
}

// replacedBelow is the share of elements two reads must have in common, of the larger read, for numbers to stay
// (same rule as iphonectl).
const replacedBelow = 0.3

// NumberScreen assigns stable model-facing numbers to the meaningful nodes of ms (writing Node.Number) and
// returns the state to pass to the next read. It also sorts nodes into reading order.
func NumberScreen(ms *proto.MobileScreen, prev *Numbering) *Numbering {
	if ms == nil {
		return &Numbering{value: 1, next: 1}
	}
	els := meaningfulNodes(ms.Nodes)
	els = readingOrder(els)
	app := ms.App.Package

	out := &Numbering{value: 1, next: 1, app: app}
	if prev != nil && prev.app != "" && prev.app != app {
		// Changed app is a replaced page: bump the generation so an old number is refused (iphonectl semantics).
		out.value = prev.value + 1
	}
	if prev != nil && prev.app != "" && prev.app == app {
		match := matchNodes(prev.sigs, els)
		larger := max(len(prev.sigs), len(els))
		if larger == 0 || float64(len(match)) >= replacedBelow*float64(larger) {
			out.value, out.next = prev.value, prev.next
			for i, n := range els {
				if oldN, ok := match[i]; ok {
					n.Number = oldN
				} else {
					n.Number = out.next
					out.next++
				}
				els[i] = n
			}
			ms.Nodes = replaceNodes(ms.Nodes, els)
			out.sigs = signatures(els)
			return out
		}
		out.value = prev.value + 1 // replaced page: old numbers are refused
	}
	for i := range els {
		els[i].Number = out.next
		out.next++
	}
	ms.Nodes = replaceNodes(ms.Nodes, els)
	out.sigs = signatures(els)
	return out
}

// meaningfulNodes returns the nodes the model may reference: pure layout containers without words/identity are
// dropped (the full wire tree stays on ms.Nodes for hit testing).
func meaningfulNodes(nodes []proto.MobileNode) []proto.MobileNode {
	out := make([]proto.MobileNode, 0, len(nodes))
	for _, n := range nodes {
		label := strings.TrimSpace(n.Label)
		value := strings.TrimSpace(n.Value)
		if n.Password {
			value = hiddenValue
		}
		if isContainerRole(n.Role) && label == "" && value == "" && n.Identifier == "" {
			continue
		}
		n.Label, n.Value = label, value
		out = append(out, n)
	}
	return out
}

// replaceNodes writes the numbered meaningful nodes back into the wire list, preserving any dropped containers
// is unnecessary for rendering; the model only reads numbered nodes, so the numbered list becomes the screen.
func replaceNodes(_ []proto.MobileNode, numbered []proto.MobileNode) []proto.MobileNode {
	return numbered
}

func signatures(els []proto.MobileNode) []nodeSig {
	out := make([]nodeSig, len(els))
	for i, e := range els {
		out[i] = nodeSig{n: e.Number, role: e.Role, identifier: e.Identifier, label: e.Label, frame: e.Frame}
	}
	return out
}

func isContainerRole(role string) bool {
	switch role {
	case "container", "list", "scroll_view", "tab", "unknown":
		return true
	}
	return false
}

// readingOrder sorts top-to-bottom then left-to-right with a row tolerance.
func readingOrder(els []proto.MobileNode) []proto.MobileNode {
	out := append([]proto.MobileNode(nil), els...)
	sort.SliceStable(out, func(i, j int) bool {
		ai, aj := out[i].Frame, out[j].Frame
		if ai.Y/24 != aj.Y/24 {
			return ai.Y < aj.Y
		}
		return ai.X < aj.X
	})
	return out
}

func matchNodes(prev []nodeSig, cur []proto.MobileNode) map[int]int {
	used := map[int]bool{}
	match := map[int]int{}
	for i, e := range cur {
		best, bestScore := -1, 0
		for j, p := range prev {
			if used[j] {
				continue
			}
			score := identityScore(p, e)
			if score > bestScore {
				bestScore, best = score, j
			}
		}
		if best >= 0 && bestScore >= 2 {
			used[best] = true
			match[i] = prev[best].n
		}
	}
	return match
}

func identityScore(p nodeSig, e proto.MobileNode) int {
	s := 0
	if p.identifier != "" && p.identifier == e.Identifier {
		s += 3
	}
	if p.role == e.Role {
		s++
	}
	if p.label != "" && p.label == e.Label {
		s += 2
	}
	if p.frame.Area() > 0 && p.frame == e.Frame {
		s++
	}
	return s
}

// FindNumber returns the node carrying model number n.
func FindNumber(ms *proto.MobileScreen, n int) (proto.MobileNode, bool) {
	if ms == nil {
		return proto.MobileNode{}, false
	}
	for _, e := range ms.Nodes {
		if e.Number == n {
			return e, true
		}
	}
	return proto.MobileNode{}, false
}

// AtPoint returns the innermost node whose frame contains the physical-pixel point.
func AtPoint(ms *proto.MobileScreen, x, y int) (proto.MobileNode, bool) {
	if ms == nil {
		return proto.MobileNode{}, false
	}
	var best proto.MobileNode
	found := false
	for _, e := range ms.Nodes {
		if a := e.Frame.Area(); a > 0 && e.Frame.Contains(x, y) && (!found || a < best.Frame.Area()) {
			best, found = e, true
		}
	}
	return best, found
}

// Center returns the physical-pixel center of a node's frame.
func Center(e proto.MobileNode) (int, int, bool) {
	if e.Frame.W <= 0 || e.Frame.H <= 0 {
		return 0, 0, false
	}
	return e.Frame.X + e.Frame.W/2, e.Frame.Y + e.Frame.H/2, true
}

// hiddenValue stands for a secure field's value.
const hiddenValue = "(hidden)"

// RenderScreen renders the numbered screen for the model: compact lines with numbers, role and text.
func RenderScreen(ms *proto.MobileScreen, numbering int) string {
	if ms == nil {
		return "(no screen)"
	}
	var b strings.Builder
	app := ms.App.Label
	if app != "" && ms.App.Package != "" {
		app = app + " (" + ms.App.Package + ")"
	} else if ms.App.Package != "" {
		app = ms.App.Package
	}
	if app == "" {
		app = "home screen or lock screen"
	}
	fmt.Fprintf(&b, "App: %s\n", app)
	if ms.Locked {
		b.WriteString("Screen: locked\n")
	}
	fmt.Fprintf(&b, "Screen: %dx%d px, numbering %d", ms.Device.WidthPX, ms.Device.HeightPX, numbering)
	if ms.Truncated {
		b.WriteString(" (tree truncated)")
	}
	b.WriteByte('\n')
	for _, e := range ms.Nodes {
		line := fmt.Sprintf("%d. [%s]", e.Number, e.Role)
		if e.Label != "" {
			line += " " + clipRunes(e.Label, 160)
		}
		if e.Value != "" && e.Value != e.Label {
			line += " = " + clipRunes(e.Value, 160)
		}
		var flags []string
		if e.Clickable {
			flags = append(flags, "tap")
		}
		if e.Editable {
			flags = append(flags, "input")
		}
		if e.Focused {
			flags = append(flags, "focused")
		}
		if !e.Enabled {
			flags = append(flags, "disabled")
		}
		if e.Frame.W > 0 {
			flags = append(flags, fmt.Sprintf("(%d,%d %dx%d)", e.Frame.X, e.Frame.Y, e.Frame.W, e.Frame.H))
		}
		if len(flags) > 0 {
			line += " {" + strings.Join(flags, ", ") + "}"
		}
		b.WriteString(line)
		b.WriteByte('\n')
	}
	return strings.TrimRight(b.String(), "\n")
}

func clipRunes(s string, n int) string {
	r := []rune(s)
	if len(r) <= n {
		return s
	}
	return string(r[:n]) + "…"
}
