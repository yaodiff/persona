List the user's Android phones that Persona may operate directly over their own connection: each phone's name, whether the Persona app is connected, whether the independent Phone control accessibility service is on and the user consented, whether the screen is locked or off, and which read/action capabilities are available (window tree, screenshot, gestures, text). The tool is read-only and changes nothing. If no phone is ready, tell the user plainly what to do on the phone: open Persona, allow Phone control in Settings, and turn on the Persona accessibility service. `phone_offline` means the app is not connected (ask them to open Persona); `app_upgrade_required` means the installed app is too old.{{template "shared/mcp_language" .}}

```json
{
  "type": "object",
  "properties": {
    "device": {
      "type": "string",
      "description": "device credential id or name from android_status; omit when there is only one Android phone"
    }
  }
}
```
