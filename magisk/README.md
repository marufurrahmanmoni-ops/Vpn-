# Free Global VPN Tweaks (Magisk module)

Optional root-only display and system tweaks. Requires Magisk 20.4+ and a rooted device.
The VPN app itself does **not** need root and does not depend on this module.

## Features (all OFF by default, value `auto`)

| Key | Example | What it does |
|---|---|---|
| `DISPLAY_DENSITY` | `420` (160–640) | Sets screen dpi with `wm density`; `reset` on uninstall |
| `FONT_SCALE` | `1.15` (0.85–1.5) | Sets `font_scale` in system settings |
| `ANIMATION_SCALE` | `0.5` (0–2) | Sets window/transition/animator scales (`1.0` = default) |

## Install

1. Build the zip (or use `apk/fgv_tweaks-v1.0.0.zip` if present):
   `sh tools/build-magisk-module.sh`
2. Magisk → Modules → Install from storage → pick the zip → reboot.
3. Edit `/data/adb/fgv_tweaks.conf` (e.g. with a root file manager or `su -c vi`), then reboot.
   Values are applied at boot. Invalid values are ignored and logged to `/data/adb/fgv_tweaks.log`.

## Safety notes

* The module never changes SELinux mode, kernel, VPN, DNS, certificate or firewall settings.
* Everything is reversible: set the value back to `auto` and reboot, or uninstall the module.
* Uninstall resets display density. It does not restore font scale or animation scale if you changed them;
  set those back in Settings or with `settings put`.
* Test on one device first. Display tweaks vary by manufacturer and can make some apps look wrong.

## Status

Scripts pass `sh -n` and the value-range logic was unit-checked on the host. The module has **not yet
been flashed on a real rooted device**; please report results.
