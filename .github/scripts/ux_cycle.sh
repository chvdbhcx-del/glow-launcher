#!/usr/bin/env bash
# One UI/UX review pass: walks through every main Glow surface on a running emulator and
# saves a PNG plus the UI Automator dump (text, bounds) of each screen to screens/.
# Used by .github/workflows/ux-cycle.yml; review happens outside CI.
set -x
OUT=screens
mkdir -p "$OUT"
PKG=${PKG:-app.glowlauncher.debug}
N=0

shot() {
  sleep "${2:-2}"
  adb exec-out screencap -p > "$OUT/$1.png"
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && adb pull /sdcard/ui.xml "$OUT/$1.xml" >/dev/null 2>&1
}
dump() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml ui.xml >/dev/null 2>&1; }

# Taps the first element whose text or description equals (or with SUB=1, contains) $1.
tap_text() {
  dump
  local xy
  xy=$(python3 - "$1" "${SUB:-}" <<'PY'
import re, sys
want, sub = sys.argv[1], sys.argv[2]
xml = open("ui.xml", encoding="utf-8").read()
for node in re.findall(r"<node [^>]*>", xml):
    text = re.search(r' text="([^"]*)"', node)
    desc = re.search(r' content-desc="([^"]*)"', node)
    vals = ((text.group(1) if text else ""), (desc.group(1) if desc else ""))
    if (sub and any(want in v for v in vals)) or want in vals:
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
        x1, y1, x2, y2 = map(int, b.groups())
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
PY
)
  if [ -n "$xy" ]; then
    if [ -n "$LONG" ]; then adb shell input swipe $xy $xy 1200; else adb shell input tap $xy; fi
    return 0
  fi
  echo "not found: $1"; return 1
}
long_text() { LONG=1 tap_text "$1"; }
has_text() { dump; grep -q "$1" ui.xml; }
back() { adb shell input keyevent KEYCODE_BACK; sleep "${1:-1}"; }
home() { adb shell input keyevent KEYCODE_HOME; sleep "${1:-2}"; }

adb install -r glow.apk
adb shell cmd package set-home-activity "$PKG/app.lawnchair.LawnchairLauncher"
adb shell cmd role add-role-holder android.app.role.HOME "$PKG" 0 || true
adb shell svc power stayon true
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell settings put global window_animation_scale 0.5
adb shell settings put global transition_animation_scale 0.5
home 14
shot 00-first-start 1
# Welcome sheet: take the default look and start
tap_text "Start" || back
home 4
shot 01-home 2

SIZE=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1)
W=${SIZE%x*}; H=${SIZE#*x}

# App Library half pulled in (finger held mid-way) and half swiped away
home 2
adb shell input motionevent DOWN $((W * 92 / 100)) $((H / 2))
for x in 85 75 65 55; do adb shell input motionevent MOVE $((W * x / 100)) $((H / 2)); sleep 0.05; done
sleep 0.6
adb exec-out screencap -p > "$OUT/47-library-half-open.png"
adb shell input motionevent UP $((W * 55 / 100)) $((H / 2))
sleep 2
adb exec-out screencap -p > "$OUT/47b-library-open.png"
adb shell input motionevent DOWN $((W * 10 / 100)) $((H / 2))
for x in 20 30 40 50; do adb shell input motionevent MOVE $((W * x / 100)) $((H / 2)); sleep 0.05; done
sleep 0.6
adb exec-out screencap -p > "$OUT/48-library-half-closed.png"
adb shell input motionevent UP $((W * 50 / 100)) $((H / 2))
sleep 2
adb exec-out screencap -p > "$OUT/48b-after-close.png"
home 2

# Folder creation: drop one home icon on another, then one on a dock icon (the first
# folder ever made used to crash the launcher on a phone)
center_of() {
  dump
  python3 - "$@" <<'PY'
import re, sys
xml = open("ui.xml", encoding="utf-8").read()
for want in sys.argv[1:]:
    for node in re.findall(r"<node [^>]*>", xml):
        text = re.search(r' text="([^"]*)"', node)
        desc = re.search(r' content-desc="([^"]*)"', node)
        vals = ((text.group(1) if text else ""), (desc.group(1) if desc else ""))
        if want in vals:
            b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
            x1, y1, x2, y2 = map(int, b.groups())
            print(want, (x1 + x2) // 2, (y1 + y2) // 2)
            break
PY
}
adb logcat -c || true
center_of Chrome Camera Photos Clock Settings Files Gmail YouTube Maps "Play Store" Phone Messages Contacts > icons.txt
cat icons.txt
cp ui.xml "$OUT/40-folder-before.xml"
adb exec-out screencap -p > "$OUT/40-folder-before.png"
mapfile -t ICONS < icons.txt
if [ "${#ICONS[@]}" -ge 2 ]; then
  read -r _ AX AY <<< "${ICONS[0]}"
  read -r _ BX BY <<< "${ICONS[1]}"
  adb shell input draganddrop "$AX" "$AY" "$BX" "$BY" 1500
  shot 41-folder-created 3
  adb logcat -d -b crash > "$OUT/41-crash.txt" || true
  back
  home 3
  shot 42-folder-home 1
  # One more onto a dock icon
  center_of Chrome Camera Photos Clock Settings Files Gmail YouTube Maps "Play Store" Phone Messages Contacts > icons2.txt
  cat icons2.txt
  DOCK_Y=$((H * 85 / 100))
  read -r _ CX CY <<< "$(awk -v d="$DOCK_Y" '$3 < d' icons2.txt | head -1)"
  read -r _ DX DY <<< "$(awk -v d="$DOCK_Y" '$3 >= d' icons2.txt | head -1)"
  if [ -n "$CX" ] && [ -n "$DX" ]; then
    adb shell input draganddrop "$CX" "$CY" "$DX" "$DY" 1500
    shot 43-dock-folder-created 3
    back
    home 3
    shot 44-dock-folder-home 1
  fi
  adb logcat -d -b crash > "$OUT/44-crash.txt" || true
  adb logcat -d -s AndroidRuntime:E Launcher:E > "$OUT/44-errors.txt" || true
  # Open the new folder
  SUB=1 tap_text "Unnamed folder" || SUB=1 tap_text "Folder:"
  shot 45-new-folder-open 3
  # Rename it from the floating title
  tap_text "Folder" || tap_text "Edit Name" || tap_text "Unnamed folder"
  sleep 1
  adb shell input text "Test"
  adb shell input keyevent KEYCODE_ENTER
  shot 46-folder-renamed 2
  back
  home 3
  adb logcat -d -b crash > "$OUT/46-crash.txt" || true
fi

# Long press on a home icon (app popup)
for app in Chrome Camera Photos Clock Settings Files Gmail; do
  if long_text "$app"; then shot 01c-icon-popup 2; back; break; fi
done
# Folder
tap_text "Google" && { shot 01b-folder 2; shot 01b2-folder-later 3; }
back

# Search pill above the dock
tap_text "Search" && shot 10-search 3 && { adb shell input text "ca"; shot 10b-search-typed 2; }
back; back; home

# App Library: swipe left past the last home page
for i in 1 2 3 4; do
  adb shell input swipe $((W * 88 / 100)) $((H / 2)) $((W * 8 / 100)) $((H / 2)) 220
  sleep 3
  if has_text "A–Z"; then break; fi
done
shot 02-app-library 2
adb shell input swipe $((W / 2)) $((H * 75 / 100)) $((W / 2)) $((H * 30 / 100)) 400
shot 02d-app-library-scrolled 2
adb shell input swipe $((W / 2)) $((H * 30 / 100)) $((W / 2)) $((H * 80 / 100)) 400
sleep 1
for app in Chrome Camera Photos Clock Settings Files; do
  if long_text "$app"; then
    shot 02b-app-menu 2
    tap_text "Move to folder" && shot 02c-move-to-folder 2
    back
    break
  fi
done
# Open a category (tap the label of the first category tile)
tap_text "Utilities" || tap_text "Productivity" || tap_text "Other"
shot 02e-category 3
back
tap_text "A–Z" && shot 03-a-z-list 3
back
tap_text "App Library" && { shot 03b-library-search 2; adb shell input text "se"; shot 03c-library-search-typed 2; }
back; back
home 3
adb shell input swipe $((W / 2)) $((H * 70 / 100)) $((W / 2)) $((H * 25 / 100)) 250
shot 04-after-swipe-up 3
home

# Edit mode
edit_menu() {
  home
  adb shell input swipe $((W / 2)) $((H * 30 / 100)) $((W / 2)) $((H * 30 / 100)) 1500
  sleep 2
  tap_text "Edit" || adb shell input tap $((W * 13 / 100)) $((H * 65 / 1000))
  sleep 1
}
adb shell input swipe $((W / 2)) $((H * 30 / 100)) $((W / 2)) $((H * 30 / 100)) 1500
shot 05-long-press 3
tap_text "Edit" || adb shell input tap $((W * 13 / 100)) $((H * 65 / 1000))
shot 06-edit-menu 2
tap_text "Customize" && shot 06b-customize 3
SUB=1 tap_text "Shape" && shot 06c-customize-shape 2
SUB=1 tap_text "Grid" && shot 06d-customize-grid 2
back; home
edit_menu
tap_text "Add widget" && shot 07-widgets 4
adb shell input swipe $((W / 2)) $((H * 75 / 100)) $((W / 2)) $((H * 30 / 100)) 400
shot 07b-widgets-scrolled 2
back; back
edit_menu
SUB=1 tap_text "Wallpaper" && shot 11-themes 4
adb shell input swipe $((W / 2)) $((H * 75 / 100)) $((W / 2)) $((H * 30 / 100)) 400
shot 11b-themes-scrolled 2
back; back
# "Widgets" from an app's menu (bottom sheet)
for app in Chrome Gmail Photos; do
  if long_text "$app"; then tap_text "Widgets" && shot 13-app-widgets 3; back; break; fi
done
# Remove confirmation from the "−" badge in edit mode
home
adb shell input swipe $((W / 2)) $((H * 30 / 100)) $((W / 2)) $((H * 30 / 100)) 1500
sleep 2
# The "−" badge is drawn by the grid (no view of its own): tap the top-left of the icon
dump
xy=$(python3 - <<'PY'
import re
xml = open("ui.xml", encoding="utf-8").read()
for node in re.findall(r"<node [^>]*>", xml):
    if 'content-desc="Photos"' in node:
        x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
        print(x1 + (x2 - x1) * 20 // 100, y1 + (y2 - y1) * 11 // 100)
        break
PY
)
# Fallback: where the Photos badge sits in the default Pixel 6 layout
[ -n "$xy" ] || xy="$((W * 31 / 100)) $((H * 561 / 1000))"
adb shell input tap $xy && shot 14-remove-confirm 2
back; back; home

adb shell am start -n "$PKG/app.lawnchair.ui.preferences.PreferenceActivity"
shot 08-settings 5
adb shell input swipe $((W / 2)) $((H * 80 / 100)) $((W / 2)) $((H * 25 / 100)) 400
shot 08b-settings-scrolled 2
adb shell input swipe $((W / 2)) $((H * 25 / 100)) $((W / 2)) $((H * 85 / 100)) 300
sleep 1
i=0
# Tap the subtitles: titles such as "Home screen" also exist as category headers
for page in "Colors, icon packs, notification dots" "Feed, grid, icons" "Search bar, icon count" "Hidden apps, icons" "Row and column count" "Taps and swipes" "Backup and restore"; do
  i=$((i + 1))
  tap_text "$page" || { adb shell input swipe $((W / 2)) $((H * 80 / 100)) $((W / 2)) $((H * 25 / 100)) 400; sleep 1; tap_text "$page"; }
  if [ $? -eq 0 ]; then
    shot "09-settings-$i" 3
    adb shell input swipe $((W / 2)) $((H * 80 / 100)) $((W / 2)) $((H * 25 / 100)) 400
    shot "09-settings-$i-scrolled" 2
    back 2
    adb shell input swipe $((W / 2)) $((H * 25 / 100)) $((W / 2)) $((H * 85 / 100)) 300
    sleep 1
  fi
done
home

# Swipe down on home (last, the shade otherwise stays in UI dumps)
adb shell input swipe $((W / 2)) $((H * 4 / 100)) $((W / 2)) $((H * 50 / 100)) 300
shot 04b-swipe-down 2
adb shell cmd statusbar collapse
home

# Motion: record the main transitions at 1x animation speed (videos are reviewed frame by
# frame for jumps, pops and double animations; the software GPU makes them slower than a phone)
adb shell settings put global window_animation_scale 1
adb shell settings put global transition_animation_scale 1
adb shell settings put global animator_duration_scale 1
# The software GPU draws ~5-7 fps at full size; a quarter of the pixels (same dp layout)
# lets the recordings show the actual motion instead of dropped frames
DENSITY=$(adb shell wm density | grep -o '[0-9]*' | tail -1)
adb shell wm size $((W / 2))x$((H / 2))
adb shell wm density $((DENSITY / 2))
sleep 4
W=$((W / 2)); H=$((H / 2))
rec() {
  adb shell rm -f /sdcard/rec.mp4
  adb shell screenrecord --time-limit "${2:-4}" --bit-rate 6000000 /sdcard/rec.mp4 &
  REC=$!
  sleep 0.8
}
rec_end() { wait "$REC"; sleep 0.5; adb pull /sdcard/rec.mp4 "$OUT/m-$1.mp4" >/dev/null 2>&1; }
# Coordinates are looked up before recording: a UI dump takes seconds on the emulator
xy_of() { center_of "$1" | head -1 | awk '{print $(NF-1), $NF}'; }
home 3
FOLDER_XY=$(xy_of Google)
APP_XY=$(xy_of Gmail)
if [ -n "$FOLDER_XY" ]; then rec folder; adb shell input tap $FOLDER_XY; sleep 1.6; back 0; rec_end folder; fi
home 2
if [ -n "$APP_XY" ]; then rec popup; adb shell input swipe $APP_XY $APP_XY 900; sleep 1.2; back 0; rec_end popup; fi
home 2
rec library 5
adb shell input swipe $((W * 88 / 100)) $((H / 2)) $((W * 8 / 100)) $((H / 2)) 220
sleep 2
adb shell input swipe $((W * 8 / 100)) $((H / 2)) $((W * 88 / 100)) $((H / 2)) 220
rec_end library
home 2
for i in 1 2 3 4; do
  adb shell input swipe $((W * 88 / 100)) $((H / 2)) $((W * 8 / 100)) $((H / 2)) 220
  sleep 2
  if has_text "A–Z"; then break; fi
done
CAT_XY=$(xy_of Utilities); [ -n "$CAT_XY" ] || CAT_XY=$(xy_of Productivity)
if [ -n "$CAT_XY" ]; then rec category; adb shell input tap $CAT_XY; sleep 1.5; back 0; rec_end category; fi
home 2
rec edit 5
adb shell input swipe $((W / 2)) $((H * 30 / 100)) $((W / 2)) $((H * 30 / 100)) 1500
sleep 1
adb shell input tap $((W * 13 / 100)) $((H * 65 / 1000))
rec_end edit
dump
CUSTOMIZE_XY=$(xy_of Customize); WIDGET_XY=$(xy_of "Add widget")
if [ -n "$CUSTOMIZE_XY" ]; then rec sheet 4; adb shell input tap $CUSTOMIZE_XY; sleep 1.5; back 0; rec_end sheet; fi
back; home 2
edit_menu
WIDGET_XY=$(xy_of "Add widget")
if [ -n "$WIDGET_XY" ]; then rec widgets 4; adb shell input tap $WIDGET_XY; sleep 1.5; back 0; rec_end widgets; fi
back; home 2
adb shell wm size reset
adb shell wm density reset
sleep 4
W=$((W * 2)); H=$((H * 2))
adb shell settings put global window_animation_scale 0.5
adb shell settings put global transition_animation_scale 0.5

# Three-button navigation: nothing may sit under the taller bar
if adb shell cmd overlay enable com.android.internal.systemui.navbar.threebutton; then
  sleep 4
  home 3
  shot 50-3btn-home 1
  tap_text "Google" && { shot 51-3btn-folder 2; back; }
  for i in 1 2 3 4; do
    adb shell input swipe $((W * 88 / 100)) $((H / 2)) $((W * 8 / 100)) $((H / 2)) 220
    sleep 3
    if has_text "A–Z"; then break; fi
  done
  shot 52-3btn-library 1
  edit_menu; tap_text "Customize" && shot 53-3btn-customize 3
  back; home
  edit_menu; tap_text "Add widget" && shot 54-3btn-widgets 4
  back; back; home
  adb shell cmd overlay enable com.android.internal.systemui.navbar.gestural
  sleep 4
  home 3
fi

# Dark mode pass
adb shell cmd uimode night yes
sleep 4
home 3
shot 20-dark-home 2
tap_text "Google" && { shot 20b-dark-folder 3; back; }
adb shell input swipe $((W * 88 / 100)) $((H / 2)) $((W * 8 / 100)) $((H / 2)) 220
shot 20c-dark-library 3
home
adb shell am start -n "$PKG/app.lawnchair.ui.preferences.PreferenceActivity"
shot 21-dark-settings 4
home
adb shell cmd uimode night no

# Russian pass (per-app locale)
adb shell cmd locale set-app-locales "$PKG" --locales ru-RU
sleep 3
adb shell am force-stop "$PKG"
home 8
shot 30-ru-home 2
for i in 1 2 3 4; do
  adb shell input swipe $((W * 88 / 100)) $((H / 2)) $((W * 8 / 100)) $((H / 2)) 220
  sleep 3
  if has_text "А–Я" || has_text "A–Z"; then break; fi
done
shot 31-ru-library 2
home
adb shell input swipe $((W / 2)) $((H * 30 / 100)) $((W / 2)) $((H * 30 / 100)) 1500
shot 32-ru-long-press 3
home
adb shell am start -n "$PKG/app.lawnchair.ui.preferences.PreferenceActivity"
shot 33-ru-settings 5
home
adb logcat -d -b crash > "$OUT/crash.txt" || true
exit 0
