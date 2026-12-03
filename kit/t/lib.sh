# Test helpers for Latest First (source me). Read-only unless a function says otherwise.
KIT="$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")/.." && pwd)"
cd "$KIT" || return 1
export MSYS_NO_PATHCONV=1
# Tool paths and the phone serial come from kit/local.env (see local.env.example); a value set there wins over the same env var.
[ -f "$KIT/local.env" ] && . "$KIT/local.env"
[ -n "$TOOLS" ] && [ -n "$SERIAL" ] || echo "lib.sh: set TOOLS and SERIAL in kit/local.env (see local.env.example)." >&2
A="$TOOLS/pt35/platform-tools/adb.exe"
adbs(){ "$A" -s $SERIAL "$@"; }
S=adbs
sh_(){ $S shell "$@" </dev/null; }

# Full notification dump to t/n.txt
ndump(){ sh_ dumpsys notification --noredact > t/n.txt; }

# Our live notifications: one line per record "pkg id key group"
ours(){ ndump; grep -E "^\s+NotificationRecord\(" t/n.txt | grep -E "pkg=app\.latestfirst" | sed -E 's/.*pkg=([^ ]+) user=[^ ]+ id=([-0-9]+) tag=([^ ]*) .*/\1 \2 \3/'; }

# packages (helpers) holding 2+ of our notifications -> merge risk
dupes(){ ours | awk '{print $1}' | sort | uniq -c | awk '$1>1'; }

# Is the shade helper (our accessibility service) on?
acc(){ sh_ settings get secure enabled_accessibility_services; }

# Latest First log
lflog(){ sh_ run-as app.latestfirst cat files/lf.log; }
lftail(){ lflog | tail -${1:-40}; }
lferr(){ lflog | grep -iE "exception|error|fail|refused|crash|\bE/" | tail -${1:-30}; }

# Safe to drive the screen? launcher on top, no call
# (filters run ON THE PHONE: cutting a big adb stream short on the PC side, e.g. "| grep -m1" or "| head", knocks the USB link offline)
idle(){ top=$(sh_ 'dumpsys activity activities | grep -m1 topResumedActivity'); cs=$(sh_ 'dumpsys telephony.registry | grep -m1 mCallState' | tr -d ' \r'); echo "$top | $cs"; echo "$top" | grep -q "com.android.launcher" && [ "$cs" = "mCallState=0" ]; }

# Test apps
CHAT=app.lftest.chat
NEWS=app.lftest.news
# quote every argument for the phone's shell (adb shell joins args with spaces)
q(){ local o="" a e; for a in "$@"; do e=$(printf '%s' "$a" | sed "s/'/'\\\\''/g"); o="$o '$e'"; done; printf '%s' "$o"; }
chat(){ sh_ "am broadcast -n $CHAT/app.lftest.Post$(q "$@")" >/dev/null; }
news(){ sh_ "am broadcast -n $NEWS/app.lftest.Post$(q "$@")" >/dev/null; }

# Pull the shade down, dump what's on screen (text in order) to t/shade.txt, close it again. Only when idle.
shade(){ idle >/dev/null || { echo "PHONE BUSY - skipped"; return 1; }
  sh_ cmd statusbar expand-notifications; sleep 1.5
  sh_ uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; sh_ cat /sdcard/ui.xml | tr '>' '\n' > t/ui.txt
  [ "$1" = keep ] || sh_ cmd statusbar collapse
  grep -oE '(text|content-desc)="[^"]+"' t/ui.txt | sed -E 's/^(text|content-desc)=//' > t/shade.txt; }
# Tap the centre of the first node whose text/desc matches regex (uses last t/ui.txt unless "fresh")
tapnode(){ b=$(grep -E "(text|content-desc)=\"$1" t/ui.txt | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]*' | tr '\n' ' '); set -- $b; [ -z "$1" ] && { echo "node not found"; return 1; }; sh_ input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 )); echo "tapped $(( ($1+$3)/2 )),$(( ($2+$4)/2 ))"; }
since(){ lflog | tail -n +$(( $1 + 1 )); }
mark(){ lflog | wc -l; }
# Records of a package in the last t/n.txt: id, channel, interruption time, intrusive, text
recs(){ awk -v P="$1" '
 /^    NotificationRecord\(/{ if(on) print out; on=0; if(index($0,"pkg=" P " ")>0){on=1; match($0,/id=[-0-9]+/); out=substr($0,RSTART,RLENGTH); if(match($0,/channel=[^ ]+/)) out=out" "substr($0,RSTART,RLENGTH)} }
 on && /mChannel=|channel=/{ if(match($0,/(mId|id)=[a-z_A-Z]+/)) out=out" ch:"substr($0,RSTART+(substr($0,RSTART,3)=="mId"?4:3),RLENGTH)}
 on && /android.title=/{sub(/.*android.title=/,""); out=out" T:"$0}
 on && /android.text=/{sub(/.*android.text=/,""); out=out" X:"$0}
 on && /mInterruptionTimeMs=/{sub(/.*mInterruptionTimeMs=/,""); out=out" int:"$0}
 on && /mRecentlyIntrusive=/{sub(/.*mRecentlyIntrusive=/,""); out=out" intr:"$0}
 END{ if(on) print out }' t/n.txt; }
