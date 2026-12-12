package delivered

import (
	"context"
	"strings"
)

// UpstreamTodo is the prerequisite projection the URL collector reads.
type UpstreamTodo struct {
	PRStatusURL string
	PRURL       string
	PRs         []string
	OtherPRURLs []string
}

// UpstreamBlocker is one satisfied blocker row relevant to upstream links.
type UpstreamBlocker struct {
	Kind      string // "pr_merged" or "todo_done"
	TargetRef string
	PrereqID  string
}

// UpstreamPorts are the root-backed reads the collector needs.
type UpstreamPorts struct {
	// DedupKey canonicalizes a PR URL for de-duplication (scheme/host aware).
	DedupKey func(string) string
	// ExclusionKey canonicalizes a URL against role/receipt exclusion keys.
	ExclusionKey func(string) string
	// Todo loads a prerequisite projection.
	Todo func(id string) (UpstreamTodo, bool)
	// Exclusions returns delivery URLs/keys removed by role/receipt evidence.
	Exclusions func(ctx context.Context, todoID string) (map[string]bool, error)
	// Blockers lists satisfied blockers for the dependent to-do.
	Blockers func(ctx context.Context, todoID string) ([]UpstreamBlocker, error)
}

// CollectUpstream gathers de-duplicated upstream PR URLs observed on prerequisite
// to-dos and resolved external_pr blockers so readiness wakes expose links. It is
// a pure aggregation over injected ports; the root Service owns store access.
func CollectUpstream(ctx context.Context, todoID string, extraPRs []string, p UpstreamPorts) []string {
	seen := map[string]struct{}{}
	var out []string
	addURL := func(raw string) {
		u := strings.TrimRight(strings.TrimSpace(raw), "/")
		if u == "" {
			return
		}
		key := p.DedupKey(u)
		if key == "" {
			return
		}
		if _, dup := seen[key]; dup {
			return
		}
		seen[key] = struct{}{}
		out = append(out, u)
	}
	seenDep := map[string]struct{}{}
	addDep := func(depID string) {
		depID = strings.TrimSpace(depID)
		if depID == "" {
			return
		}
		if _, dup := seenDep[depID]; dup {
			return
		}
		seenDep[depID] = struct{}{}
		dep, ok := p.Todo(depID)
		if !ok {
			return
		}
		excluded, err := p.Exclusions(ctx, depID)
		if err != nil {
			return
		}
		addDelivery := func(raw string) {
			if !excluded[p.ExclusionKey(raw)] {
				addURL(raw)
			}
		}
		if dep.PRStatusURL != "" {
			addDelivery(dep.PRStatusURL)
		}
		addDelivery(dep.PRURL)
		for _, u := range dep.PRs {
			addDelivery(u)
		}
		for _, u := range dep.OtherPRURLs {
			addDelivery(u)
		}
	}

	for _, u := range extraPRs {
		addURL(u)
	}
	if p.Blockers != nil {
		if rows, err := p.Blockers(ctx, todoID); err == nil {
			for _, r := range rows {
				switch r.Kind {
				case "pr_merged":
					addURL(r.TargetRef)
				case "todo_done":
					addDep(r.PrereqID)
				}
			}
		}
	}
	return out
}
