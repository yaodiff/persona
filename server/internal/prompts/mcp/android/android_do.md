Perform one bounded action on the user's Android phone after a fresh android_look: tap an element by its number (`{"action":"tap","target":{"n":N}}`), tap a physical-pixel point (`{"action":"tap","x":X,"y":Y}`; coordinates are px from the look frame), long-press, swipe/scroll, type text into the focused or numbered field, press Back/Home/Recents, open an app by package, or wait. Send ONE step per call for anything that may change the screen, then call android_look again to verify; do not chain speculative steps. The default tap path is a coordinate gesture at the element center because some Android buttons ignore ACTION_CLICK; the system tries the accessibility click fast path first and falls back to the gesture. Chinese, Japanese and emoji text is accepted as UTF-8. After typing, re-read before judging because some apps refresh the field late. Payment, purchase, transfer, sending messages, posting, deleting/uninstalling, entering passwords or verification codes, and system permission/install dialogs always pause for the owner's approval card; never assume an approval and never include any approved/allow field. If a call times out or the result is `unknown`, the action may already have happened: re-read the screen and never replay the same input blindly. Stop means stop further steps; an already dispatched gesture cannot be undone.{{template "shared/mcp_language" .}}

```json
{
  "type": "object",
  "properties": {
    "device": {
      "type": "string",
      "description": "device credential id or name from android_status; omit when there is only one Android phone"
    },
    "step": {
      "type": "object",
      "properties": {
        "action": {
          "type": "string",
          "enum": ["tap", "long_press", "swipe", "scroll", "type", "set_text", "key", "launch", "wait"]
        },
        "n": { "type": "integer", "description": "element number from the latest android_look" },
        "x": { "type": "integer", "description": "physical pixel x" },
        "y": { "type": "integer", "description": "physical pixel y" },
        "duration_ms": { "type": "integer" },
        "text": { "type": "string", "description": "text to type (up to 2000 runes); never a password unless the owner approved" },
        "key": { "type": "string", "enum": ["back", "home", "recents", "notifications", "quick_settings"] },
        "package": { "type": "string", "description": "Android package name for launch" },
        "direction": { "type": "string", "enum": ["up", "down", "left", "right"] },
        "ms": { "type": "integer", "description": "wait duration in ms, at most 10000" }
      },
      "required": ["action"],
      "additionalProperties": false
    },
    "screenshot": {
      "type": "boolean",
      "description": "default true; return a screenshot after the action when possible"
    }
  },
  "required": ["step"],
  "additionalProperties": false
}
```
