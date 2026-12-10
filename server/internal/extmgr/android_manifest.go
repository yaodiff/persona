package extmgr

import (
	"bytes"
	"encoding/json"
	"slices"

	"github.com/nwverse/persona/server/internal/extension"
	"github.com/nwverse/persona/server/internal/i18n"
)

// androidConfig is extension.android's settings schema. Unlike extension.iphone there is no machines list: the
// Android app reaches the hub directly over its own WebSocket. Devices/self fields are owned by the app consent
// route and protected from ordinary settings writes (keepAndroidDevices).
func androidConfig(l i18n.Lang) json.RawMessage {
	t := func(key string) string { return i18n.T(l, "hub-android.manifest_"+key) }
	type field = map[string]any
	devices, _ := json.Marshal(field{"type": "array", "title": t("devices_title"), "description": t("devices_description"),
		"items": field{"type": "string"}, "uniqueItems": true})
	confirm, _ := json.Marshal(field{"type": "boolean", "title": t("confirm_title"), "description": t("confirm_description"), "default": false})
	selfApps, _ := json.Marshal(field{"type": "array", "title": "Self apps", "items": field{"type": "string", "maxLength": 200}, "uniqueItems": true, "maxItems": 16})
	selfNames, _ := json.Marshal(field{"type": "array", "title": "Self names", "items": field{"type": "string", "maxLength": 200}, "uniqueItems": true, "maxItems": 16})
	return json.RawMessage(`{"type":"object","properties":{"devices":` + string(devices) + `,"confirm":` + string(confirm) +
		`,"self_apps":` + string(selfApps) + `,"self_names":` + string(selfNames) + `}}`)
}

func androidManifest(h *Manager) *extension.Manifest {
	return &extension.Manifest{
		ManifestVersion: extension.ManifestVersion, ID: androidExtensionID,
		Name: i18n.T(i18n.En, "hub-android.manifest_name"), Version: h.version,
		Description: i18n.T(i18n.En, "hub-android.manifest_description"),
		Configuration: androidConfig(i18n.En),
	}
}

func androidTranslations() extension.Translations {
	out := extension.Translations{}
	for _, l := range []i18n.Lang{i18n.ZhHans, i18n.Ja} {
		t := func(key string) string { return i18n.T(l, "hub-android.manifest_"+key) }
		out[l] = &extension.Translation{Name: t("name"), Description: t("description"), Configuration: map[string]*extension.FieldText{
			"devices":    {Title: t("devices_title"), Description: t("devices_description")},
			"confirm":    {Title: t("confirm_title"), Description: t("confirm_description")},
			"self_apps":  {Title: "Self apps"},
			"self_names": {Title: "Self names"},
		}}
	}
	return out
}

// androidOwnFields are written only by the phone's own consent route.
const androidDevicesField = "devices"

var androidOwnFields = []string{androidDevicesField, "self_apps", "self_names"}

// keepAndroidDevices protects consent-owned fields from a general settings save, mirroring keepIPhonePhones.
func (h *Manager) keepAndroidDevices(p *extension.Extension, raw json.RawMessage) (json.RawMessage, error) {
	if p == nil || p.Record.ID != androidExtensionID {
		return raw, nil
	}
	next := map[string]json.RawMessage{}
	if len(bytes.TrimSpace(raw)) > 0 {
		if err := json.Unmarshal(raw, &next); err != nil || next == nil {
			return raw, nil
		}
	}
	stored := map[string]json.RawMessage{}
	_ = json.Unmarshal(h.extensions.reg.Config(p), &stored)
	for _, f := range androidOwnFields {
		if v, ok := stored[f]; ok {
			next[f] = v
		} else {
			delete(next, f)
		}
	}
	return json.Marshal(next)
}

func withoutAndroidDevices(p *extension.Extension, form *extension.Schema) *extension.Schema {
	if p == nil || p.Record.ID != androidExtensionID || form == nil {
		return form
	}
	out := *form
	out.Fields = slices.DeleteFunc(slices.Clone(form.Fields), func(f extension.Field) bool {
		return slices.Contains(androidOwnFields, f.Name)
	})
	return &out
}
