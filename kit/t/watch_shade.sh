source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
n=0; end=$(( $(date +%s) + 1200 ))
while [ $(date +%s) -lt $end ] && [ $n -lt 6 ]; do
  st=$("$A" devices | grep "$SERIAL" | awk '{print $2}'); [ "$st" = device ] || { "$A" reconnect offline >/dev/null 2>&1; sleep 3; continue; }
  v=$(sh_ dumpsys window windows | grep -A1 "Window #.*NotificationShade" | grep -o "mViewVisibility=0x[0-9a-f]*")
  if [ "$v" = "mViewVisibility=0x0" ]; then
    sleep 1.2; n=$((n+1)); f="t/shots/shade_$(date +%H%M%S).png"
    $S exec-out screencap -p > "$f" </dev/null; echo "shot $f"
    sh_ uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; sh_ cat /sdcard/ui.xml > "${f%.png}.xml"
    sleep 5
  else sleep 1; fi
done; echo "watch done ($n shots)"
