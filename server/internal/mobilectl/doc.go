// Package mobilectl holds the platform-neutral rules for operating a phone the app reaches directly over
// the hub WebSocket (the Android AccessibilityService path): stable element numbering, strict step
// validation, risk classification, page fingerprints and screen rendering.
//
// The device owns only primitives (tree, screenshot, gestures); every shared product rule lives here so
// Kotlin never re-implements numbering, approval risk or stale-screen checks. The rules are adapted from
// server/internal/modules/phone-extra/iphonectl (points/float there; physical px/int here) and must stay
// in lock-step with its safety semantics.
//
//persona:layer library
package mobilectl
