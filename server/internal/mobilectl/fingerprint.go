package mobilectl

import (
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"slices"
	"sort"
	"strings"
)

// Fingerprint is the opaque decision-surface facts an approved step was judged against. It has no exported
// fields (the rule library adds no exported records to the domain ratchet); callers build it with NewFingerprint
// and compare/rehash through this package.
type Fingerprint struct {
	pkg      string
	role     string
	label    string
	frame    [4]int
	risks    []string
	evidence string
}

// NewFingerprint captures the facts for one approval decision.
func NewFingerprint(pkg, role, label string, frame [4]int, risks []string, evidence string) Fingerprint {
	return Fingerprint{pkg: pkg, role: role, label: label, frame: frame, risks: risks, evidence: evidence}
}

// Hash returns the stable hex digest. Fields are concatenated in a fixed order with length-prefixed strings so
// labels containing delimiters cannot shift the serialization; risk sets are sorted.
func (f Fingerprint) Hash() string {
	risks := sortedStrings(f.risks)
	var b strings.Builder
	writeField := func(s string) { fmt.Fprintf(&b, "%d:%s|", len(s), s) }
	writeField(f.pkg)
	writeField(f.role)
	writeField(f.label)
	fmt.Fprintf(&b, "%d,%d,%d,%d|", f.frame[0], f.frame[1], f.frame[2], f.frame[3])
	writeField(strings.Join(risks, ","))
	writeField(f.evidence)
	sum := sha256.Sum256([]byte(b.String()))
	return hex.EncodeToString(sum[:16])
}

// SamePage reports whether two fingerprints describe the same target/page: package, role, label and frame must
// match and the risk set must be equal.
func (f Fingerprint) SamePage(other Fingerprint) bool {
	if f.pkg != other.pkg || f.role != other.role || f.label != other.label || f.frame != other.frame {
		return false
	}
	return sameStringSet(f.risks, other.risks)
}

func sortedStrings(s []string) []string {
	out := append([]string(nil), s...)
	sort.Strings(out)
	return out
}

func sameStringSet(a, b []string) bool {
	if len(a) != len(b) {
		return false
	}
	sa, sb := sortedStrings(a), sortedStrings(b)
	return slices.Equal(sa, sb)
}
