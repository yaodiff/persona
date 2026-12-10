package proto

// Mobile phone control (the Android AccessibilityService path, docs/extensions/android-control.md).
// The app advertises FeatureAndroidControlV1 in client_hello.features; the hub advertises
// FeaturePhoneControlV1 in its hello. Both are additive: an old peer simply does not list the flag.
const (
	// FeatureAndroidControlV1: the Android app hosts the independent control service and answers
	// control_call frames (status/look/do/stop/snapshot).
	FeatureAndroidControlV1 = "android_control_v1"
	// FeaturePhoneControlV1: this hub accepts the internal phone.control app.call and forwards
	// control_call frames to a connected device.
	FeaturePhoneControlV1 = "phone_control_v1"
)

func init() {
	Features = append(Features, FeatureAndroidControlV1, FeaturePhoneControlV1)
}
