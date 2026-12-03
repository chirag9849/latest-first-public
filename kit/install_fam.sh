#!/bin/bash
# Installs every helper in rollout.txt (main helpers and their _xN extras), allows its notifications and links it to Latest First.
# Windows + Git Bash (adb.exe from TOOLS). Run it from any folder.
KIT="$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")" && pwd)"
# Tool paths and the phone serial come from kit/local.env (see local.env.example); a value set there wins over the same env var.
[ -f "$KIT/local.env" ] && . "$KIT/local.env"
# pwd -W gives a Windows path (C:/...): adb.exe needs it for APK paths (path conversion is off below).
W="$(cd "$KIT/.." && { pwd -W 2>/dev/null || pwd; })"
cd "$KIT" || exit 2
export MSYS_NO_PATHCONV=1
A="$TOOLS/pt35/platform-tools/adb.exe"
[ -x "$A" ] || { echo "adb not found at $A. Set TOOLS in kit/local.env (see local.env.example)."; exit 2; }
[ -n "$SERIAL" ] || { echo "No phone serial. Set SERIAL in kit/local.env (adb devices lists it)."; exit 2; }
adbs(){ "$A" -s $SERIAL "$@"; }
S=adbs
waitdev(){ for i in $(seq 1 40); do st=$("$A" devices </dev/null | grep "$SERIAL" | awk '{print $2}'); [ "$st" = device ] && return 0; [ "$st" = offline ] && "$A" reconnect offline </dev/null >/dev/null 2>&1; sleep 3; done; return 1; }
ok=0; fail=0
while read -r f || [ -n "$f" ]; do
  f="${f%$'\r'}"   # a rollout.txt saved with Windows line endings
  [ -z "$f" ] && continue
  p="app.latestfirst.p.$f"
  waitdev || { echo "NO DEVICE at $f"; exit 1; }
  if ! $S shell pm path "$p" </dev/null | grep -q package; then
    r=$($S install -r "$W/apk/fam/$f.apk" </dev/null 2>&1 | tail -1)
    if [ "$r" != "Success" ]; then waitdev; r=$($S install -r "$W/apk/fam/$f.apk" </dev/null 2>&1 | tail -1); fi
    [ "$r" = "Success" ] || { echo "FAIL install $f: $r"; fail=$((fail+1)); continue; }
  fi
  $S shell pm grant "$p" android.permission.POST_NOTIFICATIONS </dev/null >/dev/null 2>&1
  # Setup links the helper to Latest First; it only counts as done when it starts.
  r=$($S shell am start -W -n "$p/app.latestfirst.proxy.Setup" </dev/null 2>&1)
  if [ $? -ne 0 ] || printf '%s' "$r" | grep -q "Error"; then
    echo "FAIL setup $f: $(printf '%s' "$r" | grep -m1 Error)"; fail=$((fail+1)); continue
  fi
  ok=$((ok+1))
  echo "ok $f"
done < rollout.txt
echo "INSTALL DONE ok=$ok fail=$fail"
[ "$fail" -eq 0 ]
