package delivered

import (
	"context"
	"time"
)

// Node is the root projection of one prerequisite.
type Node struct {
	Title   string
	Facts   Facts
	CheckAt time.Time
}

// Load returns a prerequisite projection. A missing node yields ok=false.
type Load func(id string) (Node, bool)

// Strict reports the root strict satisfaction verdict (DoneAt or merged PRs).
type Strict func(ctx context.Context, id string) (bool, error)

// Round runs the full non-strict advisory evaluation for one candidate. It does
// not touch the store: the root supplies projections and the strict verdict.
func Round(ctx context.Context, c Candidate, load Load, strict Strict) ([]Prerequisite, string, bool, error) {
	if !c.Eligible || c.GateClosed || len(c.After) == 0 {
		return nil, "", false, nil
	}
	views := make(map[string]View, len(c.After))
	for _, id := range c.After {
		n, ok := load(id)
		if !ok {
			return nil, "", false, nil
		}
		strictOK, err := strict(ctx, id)
		if err != nil {
			return nil, "", false, err
		}
		views[id] = View{ID: id, Title: n.Title, Facts: n.Facts, CheckAt: n.CheckAt, StrictSatisfied: strictOK}
	}
	ps, key, ok := Advisory(c, views)
	return ps, key, ok, nil
}

// Prefilter reports whether any edge is in user_check using only projections.
func Prefilter(ids []string, load Load) bool {
	for _, id := range ids {
		if n, ok := load(id); ok && Of(n.Facts) == Delivered {
			return true
		}
	}
	return false
}

// ReviewRoundAt chooses the accepting user_check review time or ledger update.
func ReviewRoundAt(acceptAt, updatedAt time.Time) time.Time {
	return UserCheckRoundAt(acceptAt, updatedAt)
}
