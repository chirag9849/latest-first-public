#!/bin/bash
# Reconnects the phone over adb and says what (if anything) the user must do. Windows + Git Bash only.
# VID_22D9 below is OnePlus's USB vendor ID; change it for another phone brand.
KIT="$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")/../kit" && pwd)"
# Tool paths and the phone serial come from kit/local.env (see local.env.example); a value set there wins over the same env var.
[ -f "$KIT/local.env" ] && . "$KIT/local.env"
A="$TOOLS/pt35/platform-tools/adb.exe"
[ -x "$A" ] || { echo "adb 35 missing at $A. Set TOOLS in kit/local.env (see local.env.example)."; exit 2; }
[ -n "$SERIAL" ] || { echo "No phone serial. Set SERIAL in kit/local.env (adb devices lists it)."; exit 2; }
SER="$SERIAL"
state(){ "$A" devices </dev/null | grep "$SER" | awk '{print $2}'; }

echo "== Windows sees:"
powershell -NoProfile -Command "Get-PnpDevice -PresentOnly | Where-Object { \$_.InstanceId -match 'VID_22D9' } | ForEach-Object { '{0,-6} {1,-22} {2}' -f \$_.Status, \$_.FriendlyName, \$_.InstanceId }"
pnp=$(powershell -NoProfile -Command "(Get-PnpDevice -PresentOnly | Where-Object { \$_.InstanceId -match 'VID_22D9' } | ForEach-Object { \$_.Status + ' ' + \$_.InstanceId }) -join ';'")

# A phone whose USB link is hung shows up as VID_0000 (no maker code), not as VID_22D9.
bad=$(powershell -NoProfile -Command "(Get-PnpDevice -PresentOnly | Where-Object { \$_.InstanceId -match 'VID_0000' -and \$_.Status -eq 'Error' } | ForEach-Object { \$_.FriendlyName + ' ' + \$_.InstanceId }) -join '; '")

st=$(state)
if [ "$st" != device ]; then
  "$A" kill-server >/dev/null 2>&1; sleep 2; "$A" start-server >/dev/null 2>&1; sleep 5
  for i in 1 2 3 4 5 6; do st=$(state); [ "$st" = device ] && break; "$A" reconnect offline >/dev/null 2>&1; sleep 4; done
fi
echo "== adb: ${st:-not listed}"
if [ "$st" = device ]; then echo "OK - connected"; exit 0; fi

echo "== What the user needs to do on the phone:"
if echo "$pnp" | grep -q "PID_2769"; then
  echo "Phone is in 'Charging only' (Code 10). -> Tap the USB notification -> File transfer. Replug if needed."
elif echo "$pnp" | grep -q "Error.*PID_2765"; then
  echo "File transfer but stuck. -> Unplug 3 s, replug, tap Allow (Always allow). If no prompt: Developer options -> USB debugging off/on."
elif [ -z "$pnp" ] && [ -n "$bad" ]; then
  echo "Something is plugged in but its USB handshake fails (Code 43, 'Device Descriptor Request Failed'):"
  echo "  $bad"
  echo "The phone's USB link is hung (a port reset from the PC did not help on 25 Dec). -> Unplug, wait 10 s,"
  echo "plug into a different USB port with the phone unlocked. Still failing: restart the phone, or try another cable."
elif [ -z "$pnp" ]; then
  echo "Windows doesn't see the phone. -> Replug / try the other USB port."
else
  echo "Windows looks fine but adb can't open it. -> Replug and tap Allow if asked; USB debugging off/on if not."
fi
exit 1
