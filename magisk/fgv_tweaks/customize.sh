#!/system/bin/sh
# Runs once while the module is being installed through Magisk.

CONF=/data/adb/fgv_tweaks.conf

ui_print "- Free Global VPN Tweaks"
ui_print "- Every tweak is OFF by default (value 'auto')."

if [ ! -f "$CONF" ]; then
  cp "$MODPATH/config.conf" "$CONF" && ui_print "- Config created: $CONF"
else
  ui_print "- Existing config kept: $CONF"
fi
chmod 0644 "$CONF"
