#!/system/bin/sh
# Runs when the module is removed. Restores display density; user config is kept
# only if you leave /data/adb/fgv_tweaks.conf in place (delete it to remove everything).

wm density reset 2>/dev/null
rm -f /data/adb/fgv_tweaks.log
