package delivered

import (
	"sort"
	"strings"
	"time"
)

// Stamp is the microsecond-truncated RFC3339 form shared by readiness keys.
func Stamp(t time.Time) string { return RoundStamp(t) }

// StrictKey is the canonical strict after-round key for an ordered-independent
// prerequisite set plus the dependent's own reopen generation.
func StrictKey(ids []string, candidateReopened time.Time) string {
	ids = NormalizeIDs(ids)
	key := "after:" + strings.Join(ids, ",")
	if !candidateReopened.IsZero() {
		key += "@reopen:" + Stamp(candidateReopened)
	}
	return key
}

// StrictKeyPtr is StrictKey for the root's *time.Time reopen marker.
func StrictKeyPtr(ids []string, reopened *time.Time) string {
	if reopened == nil {
		return StrictKey(ids, time.Time{})
	}
	return StrictKey(ids, *reopened)
}

// RoundKey appends per-prerequisite reopen generations and the blocker round to
// the strict key. depReopened maps prerequisite id to its reopen instant.
func RoundKey(base string, depReopened map[string]time.Time, blockerRound string) string {
	ids := make([]string, 0, len(depReopened))
	for id := range depReopened {
		ids = append(ids, id)
	}
	sort.Strings(ids)
	for _, id := range ids {
		if t := depReopened[id]; !t.IsZero() {
			base += "@" + id + ":" + Stamp(t)
		}
	}
	if blockerRound != "" {
		base += "@blocker:" + blockerRound
	}
	return base
}

// NormalizeIDs trims, de-duplicates and sorts edge ids.
func NormalizeIDs(ids []string) []string {
	seen := map[string]bool{}
	out := make([]string, 0, len(ids))
	for _, id := range ids {
		id = strings.TrimSpace(id)
		if id == "" || seen[id] {
			continue
		}
		seen[id] = true
		out = append(out, id)
	}
	sort.Strings(out)
	return out
}
