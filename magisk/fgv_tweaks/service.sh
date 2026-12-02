#!/system/bin/sh
# Runs late in boot. Applies only the settings set to something other than "auto".

MODDIR=${0%/*}
CONF=/data/adb/fgv_tweaks.conf
LOG=/data/adb/fgv_tweaks.log

log() { echo "$(date '+%F %T') $*" >> "$LOG"; }

[ -f "$CONF" ] || exit 0

# Wait until Android has finished booting (max ~3 minutes).
i=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ $i -lt 180 ]; do
  sleep 1; i=$((i + 1))
done

# Read a KEY=VALUE line, ignoring comments and blank lines.
get() { grep -E "^$1=" "$CONF" | tail -n 1 | cut -d= -f2- | tr -d '[:space:]'; }

# Convert "1.15" -> 115 (hundredths) using integer math only (no bc on Android).
# Prints nothing if the value is not a plain number.
hundredths() {
  echo "$1" | grep -Eq '^[0-9]+(\.[0-9]{1,2})?$' || return 1
  i=${1%%.*}; f=${1#*.}; [ "$f" = "$1" ] && f=0
  case $i in 0?*) i=${i#0} ;; esac   # "08" -> "8" (avoid octal)
  [ -z "$i" ] && i=0
  case ${#f} in 1) f="${f}0" ;; esac
  case $f in 0?) f=${f#0} ;; esac   # drop leading zero so "05" is not read as octal
  echo $(( i * 100 + f ))
}

DENSITY=$(get DISPLAY_DENSITY)
if [ -n "$DENSITY" ] && [ "$DENSITY" != "auto" ]; then
  if echo "$DENSITY" | grep -Eq '^[0-9]{3}$' && [ "$DENSITY" -ge 160 ] && [ "$DENSITY" -le 640 ]; then
    wm density "$DENSITY" && log "density=$DENSITY"
  else
    log "ignored DISPLAY_DENSITY=$DENSITY (need 160-640)"
  fi
fi

FONT=$(get FONT_SCALE)
if [ -n "$FONT" ] && [ "$FONT" != "auto" ]; then
  H=$(hundredths "$FONT")
  if [ -n "$H" ] && [ "$H" -ge 85 ] && [ "$H" -le 150 ]; then
    settings put system font_scale "$FONT" && log "font_scale=$FONT"
  else
    log "ignored FONT_SCALE=$FONT (need 0.85-1.5)"
  fi
fi

ANIM=$(get ANIMATION_SCALE)
if [ -n "$ANIM" ] && [ "$ANIM" != "auto" ]; then
  H=$(hundredths "$ANIM")
  if [ -n "$H" ] && [ "$H" -ge 0 ] && [ "$H" -le 200 ]; then
    for k in window_animation_scale transition_animation_scale animator_duration_scale; do
      settings put global "$k" "$ANIM"
    done
    log "animation_scale=$ANIM"
  else
    log "ignored ANIMATION_SCALE=$ANIM (need 0-2)"
  fi
fi
