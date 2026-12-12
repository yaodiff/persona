package delivered

import (
	"testing"
	"time"
)

func TestOf(t *testing.T) {
	tests := []struct {
		name string
		f    Facts
		want Level
	}{
		{name: "empty open", f: Facts{}, want: None},
		{name: "supervisor accepted user check", f: Facts{UserCheck: true}, want: Delivered},
		{name: "closed wins over stale user check", f: Facts{Done: true, UserCheck: true}, want: Satisfied},
		{name: "done only", f: Facts{Done: true}, want: Satisfied},
		{name: "cancelled excluded", f: Facts{UserCheck: true, Cancelled: true}, want: None},
		{name: "start error excluded", f: Facts{UserCheck: true, StartError: "boom"}, want: None},
		{name: "cancelled done", f: Facts{Done: true, Cancelled: true}, want: None},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			if got := Of(tc.f); got != tc.want {
				t.Fatalf("Of() = %v, want %v", got, tc.want)
			}
			if want := tc.want == Delivered; PendingOwnerCheck(tc.f) != want {
				t.Fatalf("PendingOwnerCheck() = %v, want %v for %+v", PendingOwnerCheck(tc.f), want, tc.f)
			}
		})
	}
}

func TestRoundStampTruncatesMicrosecondsAndZero(t *testing.T) {
	if got := RoundStamp(time.Time{}); got != "" {
		t.Fatalf("zero stamp = %q, want empty", got)
	}
	at := time.Date(2026, 12, 12, 3, 4, 5, 123456789, time.UTC)
	if got := RoundStamp(at); got != "2026-12-12T03:04:05.123456Z" {
		t.Fatalf("RoundStamp() = %q", got)
	}
}

func ucView(id string, at time.Time) View {
	return View{ID: id, Title: id, Facts: Facts{UserCheck: true}, CheckAt: at}
}

func TestAdvisory(t *testing.T) {
	checkAt := time.Date(2026, 12, 12, 2, 0, 0, 0, time.UTC)
	uc := ucView("uc", checkAt)
	done := View{ID: "done", Title: "Closed", Facts: Facts{Done: true}}
	open := View{ID: "open", Title: "Open work", Facts: Facts{}}

	base := Candidate{Eligible: true, After: []string{"uc", "done"}}

	t.Run("all terminal stays silent", func(t *testing.T) {
		c := Candidate{Eligible: true, After: []string{"done"}}
		if _, _, ok := Advisory(c, map[string]View{"done": done}); ok {
			t.Fatal("all satisfied must not raise a delivered advisory")
		}
	})
	t.Run("one user check plus done emits stable key", func(t *testing.T) {
		prereqs, key, ok := Advisory(base, map[string]View{"uc": uc, "done": done})
		if !ok || len(prereqs) != 1 || prereqs[0].ID != "uc" {
			t.Fatalf("Advisory() = %+v %q %v", prereqs, key, ok)
		}
		want := KeyPrefix + "done,uc@uc:uc@2026-12-12T02:00:00Z"
		if key != want {
			t.Fatalf("key = %q, want %q", key, want)
		}
		// Order independence.
		c2 := Candidate{Eligible: true, After: []string{"done", "uc"}}
		if _, key2, _ := Advisory(c2, map[string]View{"uc": uc, "done": done}); key2 != key {
			t.Fatalf("key not order-independent: %q vs %q", key2, key)
		}
	})
	t.Run("strict merged PR edge is resolved but listed", func(t *testing.T) {
		merged := View{ID: "pr", Title: "Merged PR", StrictSatisfied: true}
		c := Candidate{Eligible: true, After: []string{"uc", "pr"}}
		prereqs, key, ok := Advisory(c, map[string]View{"uc": uc, "pr": merged})
		if !ok || len(prereqs) != 1 || prereqs[0].ID != "uc" {
			t.Fatalf("strict-PR edge should be resolved: %+v %q %v", prereqs, key, ok)
		}
		if got := key; !contains(got, "pr") {
			t.Fatalf("key should name the strict edge too: %q", got)
		}
	})
	t.Run("open edge blocks", func(t *testing.T) {
		c := Candidate{Eligible: true, After: []string{"uc", "open"}}
		if _, _, ok := Advisory(c, map[string]View{"uc": uc, "open": open}); ok {
			t.Fatal("an unresolved open prerequisite must block the advisory")
		}
	})
	t.Run("missing view blocks", func(t *testing.T) {
		c := Candidate{Eligible: true, After: []string{"uc", "ghost"}}
		if _, _, ok := Advisory(c, map[string]View{"uc": uc}); ok {
			t.Fatal("a missing prerequisite must block the advisory")
		}
	})
	t.Run("cancelled and failed edges block", func(t *testing.T) {
		cancelled := View{ID: "c", Facts: Facts{UserCheck: true, Cancelled: true}}
		failed := View{ID: "f", Facts: Facts{UserCheck: true, StartError: "boom"}}
		c1 := Candidate{Eligible: true, After: []string{"uc", "c"}}
		if _, _, ok := Advisory(c1, map[string]View{"uc": uc, "c": cancelled}); ok {
			t.Fatal("cancelled edge must block")
		}
		c2 := Candidate{Eligible: true, After: []string{"uc", "f"}}
		if _, _, ok := Advisory(c2, map[string]View{"uc": uc, "f": failed}); ok {
			t.Fatal("failed edge must block")
		}
	})
	t.Run("eligibility and gate", func(t *testing.T) {
		if _, _, ok := Advisory(Candidate{After: []string{"uc"}}, map[string]View{"uc": uc}); ok {
			t.Fatal("ineligible candidate must not advise")
		}
		gated := Candidate{Eligible: true, GateClosed: true, After: []string{"uc"}}
		if _, _, ok := Advisory(gated, map[string]View{"uc": uc}); ok {
			t.Fatal("gated candidate must not advise")
		}
	})
	t.Run("reopen rotates key", func(t *testing.T) {
		reopened := time.Date(2026, 12, 12, 4, 0, 0, 0, time.UTC)
		c := Candidate{Eligible: true, After: []string{"uc"}, ReopenedAt: reopened}
		_, key, ok := Advisory(c, map[string]View{"uc": uc})
		if !ok || key == KeyPrefix+"uc@uc:uc@2026-12-12T02:00:00Z" {
			t.Fatalf("reopen did not rotate key: %q ok=%v", key, ok)
		}
	})
}

func TestDependentsForAndPrefilter(t *testing.T) {
	all := []Candidate{
		{ID: "a", After: []string{"x"}},
		{ID: "b", After: []string{"y", "x"}},
		{ID: "c", After: []string{"z"}},
	}
	got := DependentsFor(all, "x")
	if len(got) != 2 || got[0].ID != "a" || got[1].ID != "b" {
		t.Fatalf("DependentsFor = %+v", got)
	}
	views := map[string]View{"x": ucView("x", time.Now())}
	if !WithUserCheckPrefilter([]string{"z", "x"}, views) {
		t.Fatal("prefilter should detect user_check edge")
	}
	if WithUserCheckPrefilter([]string{"z"}, views) {
		t.Fatal("prefilter should be false without a user_check edge")
	}
}

func contains(s, sub string) bool {
	return len(s) >= len(sub) && (func() bool {
		for i := 0; i+len(sub) <= len(s); i++ {
			if s[i:i+len(sub)] == sub {
				return true
			}
		}
		return false
	})()
}
