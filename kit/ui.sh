export MSYS_NO_PATHCONV=1
KIT="$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")" && pwd)"
# Tool paths and the phone serial come from kit/local.env (see local.env.example); a value set there wins over the same env var.
[ -f "$KIT/local.env" ] && . "$KIT/local.env"
adbs(){ "$TOOLS/pt35/platform-tools/adb.exe" -s $SERIAL "$@"; }
S=adbs
# ui.txt lives next to this script, whatever the current folder is
UITXT="$KIT/ui.txt"
dumpui(){ $S shell uiautomator dump /sdcard/ui.xml </dev/null >/dev/null 2>&1; $S shell cat /sdcard/ui.xml </dev/null | tr '>' '\n' > "$UITXT"; }
# tapText <regex on text attr>: taps the centre of the first node whose text matches
tapText(){ dumpui; b=$(grep -E "text=\"$1" "$UITXT" | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]*' | tr '\n' ' '); set -- $b; [ -z "$1" ] && { echo "not found"; return 1; }; x=$(( ($1+$3)/2 )); y=$(( ($2+$4)/2 )); echo "tap $x $y"; $S shell input tap $x $y </dev/null; }
order(){ dumpui; grep -o 'text="[^"]*"' "$UITXT" | sed 's/text=//' | grep -v '^""$' | head -${1:-30} | tr '\n' '|'; echo; }
