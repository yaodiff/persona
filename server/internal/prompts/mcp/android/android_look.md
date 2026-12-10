Look at the current screen of the user's Android phone and return the foreground app, a numbered element tree and, by default, a screenshot. Coordinates and frames are physical pixels (px), matching the screenshot and the numbers in android_do. Use element numbers as `{"n": N}` in android_do while the numbering stays valid; when the page changes the numbering changes, so re-read after navigation. The tree lists role, label, value, frame and state (clickable/editable/focused); password fields are shown as `(hidden)` and never reveal their text. A screen marked secure (FLAG_SECURE, e.g. some login or payment pages) may return the tree without an image: say so and rely on the text. A locked or screen-off phone fails with `locked`/`screen_off`: ask the user to unlock it; never try to bypass the lock screen. This call only reads and changes nothing. If the phone is offline, report that instead of waiting or retrying repeatedly.{{template "shared/mcp_language" .}}

```json
{
  "type": "object",
  "properties": {
    "device": {
      "type": "string",
      "description": "device credential id or name from android_status; omit when there is only one Android phone"
    },
    "screenshot": {
      "type": "boolean",
      "description": "default true; false returns the element tree only"
    }
  }
}
```
