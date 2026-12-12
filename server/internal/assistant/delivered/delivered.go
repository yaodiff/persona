// Package delivered holds the two-level after-dependency readiness rule for the
// owner-verification state.
//
// A prerequisite can be supervisor-accepted and still be open in user_check: the
// owner has not yet tapped Pass and may send the work back for rework. Ordinary
// after edges may receive a *delivered* advisory at that point — "delivered,
// awaiting owner verification" — but that is never final satisfaction. The strict
// gate (DoneAt, merged delivery PRs, request/part_of acceptance, dispatch SQL and
// automatic candidate selection) keeps its own criterion and must not use this
// package. The advisory only reaches the owning supervisor and never starts work.
//
// The package is store-free and port-driven: the root Service projects its to-dos
// into [View]/[Candidate] and supplies a strict-satisfaction fact, so every rule
// and the round key are unit-testable without the assistant root test harness.
//
//persona:layer library
package delivered

import (
	"slices"
	"strings"
	"time"
)

// ReasonUserCheck is the SupervisePrerequisite.Reason value for a prerequisite
// whose delivery is accepted by the supervisor but still awaits the owner's Pass.
const ReasonUserCheck = "user_check"

// KeyPrefix names the advisory round in the signal key / durable outbox round. It
// is deliberately disjoint from the strict "after:" and blocker round namespaces.
const KeyPrefix = "delivered:after:"

// Facts is the small, store-free projection of one prerequisite to-do the rule needs.
type Facts struct {
	// Done is true once the to-do has a terminal closure (DoneAt != nil).
	Done bool
	// Cancelled excludes a prerequisite that can never deliver.
	Cancelled bool
	// StartError is the prerequisite's non-empty failed-start marker ("" when healthy).
	StartError string
	// UserCheck is true while the effective review state is reviewUserCheck
	// (supervisor accepted with user_check, the owner still owes Pass).
	UserCheck bool
}

// PendingOwnerCheck reports whether the prerequisite is delivered but not finally
// closed: it is open, healthy and sitting in owner verification. Such a node may
// only produce a delivered advisory, never strict satisfaction.
func PendingOwnerCheck(f Facts) bool {
	return !f.Done && !f.Cancelled && f.StartError == "" && f.UserCheck
}

// Level is the readiness of one ordinary after edge.
type Level int

const (
	// None means the prerequisite is neither finally satisfied nor delivered.
	None Level = iota
	// Delivered means supervisor-accepted in user_check, pending the owner's Pass.
	Delivered
	// Satisfied means terminal closure or merged delivery (the existing strict rule).
	Satisfied
)

// Of classifies a prerequisite from its projected facts. Strict terminal closure
// wins over the user_check flag (a closed row never stays "delivered").
func Of(f Facts) Level {
	if f.Cancelled || f.StartError != "" {
		return None
	}
	if f.Done {
		return Satisfied
	}
	if f.UserCheck {
		return Delivered
	}
	return None
}

// RoundStamp returns the microsecond-truncated timestamp that names the current
// owner-verification round. A zero time yields the empty string so callers fall
// back to a stable "open" segment rather than formatting the zero instant.
func RoundStamp(at time.Time) string {
	if at.IsZero() {
		return ""
	}
	return at.UTC().Truncate(time.Microsecond).Format(time.RFC3339Nano)
}

// View is one prerequisite projected for the advisory evaluation.
type View struct {
	ID    string
	Title string
	Facts
	// StrictSatisfied is the root strict rule's verdict (DoneAt or merged delivery
	// PR). A strict-satisfied edge is resolved but not listed as delivered.
	StrictSatisfied bool
	// CheckAt names the current user_check round (the accepting review time, or the
	// supervision ledger update). It rotates when the owner rejects and work returns.
	CheckAt time.Time
}

// Candidate is the dependent to-do projected for the advisory gate.
type Candidate struct {
	ID string
	// Eligible carries the cheap root-level exclusions already evaluated: the
	// dependent is open, healthy, not a concern/ask and has no active Agent.
	Eligible bool
	// GateClosed is true when an acceptance gate applies (request gate,
	// RequireAcceptedAfter, gated part_of or a workspace queue). Such edges stay
	// strictly gated and never receive the delivered advisory.
	GateClosed bool
	// After is the merged saved + plan after edge set.
	After []string
	// ReopenedAt starts a fresh candidate generation when set.
	ReopenedAt time.Time
}

// Prerequisite is a delivered edge rendered on the supervision entry.
type Prerequisite struct {
	ID    string
	Title string
}

// Advisory evaluates the ordinary after edges of one dependent.
//
// ok is true only when the candidate is eligible and ungated, every edge is
// resolved either by strict satisfaction or by a delivered user_check round, and at
// least one edge is still in user_check. Missing, open-work, cancelled or failed
// edges make ok false so the caller stays silent (the strict path owns those).
// The returned key is the stable, order-independent idempotency round; the
// user_check stamps make a rejection and re-acceptance a new round.
func Advisory(c Candidate, views map[string]View) (prereqs []Prerequisite, key string, ok bool) {
	if !c.Eligible || c.GateClosed || len(c.After) == 0 {
		return nil, "", false
	}
	ids := make([]string, 0, len(c.After))
	stamps := make([]string, 0, len(c.After))
	for _, rawID := range c.After {
		id := strings.TrimSpace(rawID)
		if id == "" {
			continue
		}
		ids = append(ids, id)
		v, found := views[id]
		if !found {
			return nil, "", false
		}
		if v.StrictSatisfied || Of(v.Facts) == Satisfied {
			continue
		}
		if Of(v.Facts) != Delivered {
			return nil, "", false
		}
		prereqs = append(prereqs, Prerequisite{ID: id, Title: v.Title})
		stamps = append(stamps, id+"@"+RoundStamp(v.CheckAt))
	}
	if len(prereqs) == 0 {
		return nil, "", false
	}
	slices.Sort(ids)
	key = KeyPrefix + strings.Join(ids, ",")
	if !c.ReopenedAt.IsZero() {
		key += "@reopen:" + RoundStamp(c.ReopenedAt)
	}
	slices.Sort(stamps)
	key += "@uc:" + strings.Join(stamps, ",")
	return prereqs, key, true
}

// DependentsFor returns the open dependents in all whose After set names prereqID.
// It is the pure filtering half of the event-driven scan; the root supplies the
// snapshot and copy semantics.
func DependentsFor(all []Candidate, prereqID string) []Candidate {
	var out []Candidate
	for _, c := range all {
		if slices.Contains(c.After, prereqID) {
			out = append(out, c)
		}
	}
	return out
}

// WithUserCheckPrefilter reports whether any after edge's view is in user_check.
// The periodic sweep uses it to skip repository/plan reads for the common case.
func WithUserCheckPrefilter(ids []string, views map[string]View) bool {
	for _, id := range ids {
		if v, ok := views[id]; ok && Of(v.Facts) == Delivered {
			return true
		}
	}
	return false
}

// IsKey reports whether a signal round key belongs to the delivered advisory.
func IsKey(key string) bool { return strings.HasPrefix(key, KeyPrefix) }

// UserCheckRoundAt names the owner-verification round: the accepting user_check
// review timestamp when known, else the supervision ledger update.
func UserCheckRoundAt(acceptReviewAt, ledgerUpdatedAt time.Time) time.Time {
	if !acceptReviewAt.IsZero() {
		return acceptReviewAt
	}
	return ledgerUpdatedAt
}

// GateClosed projects the acceptance-gate exclusions. A request gate on the plan
// or candidate, an explicit RequireAcceptedAfter, a gated part_of parent, or a
// workspace queue all keep the strict owner-Pass requirement and must not receive
// the delivered advisory.
func GateClosed(planRequestGate string, planQueueWorkspace, requireAcceptedAfter, gatedPartOf bool) bool {
	return planRequestGate != "" || planQueueWorkspace || requireAcceptedAfter || gatedPartOf
}
