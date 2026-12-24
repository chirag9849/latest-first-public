#!/usr/bin/env bash
# Puts a build where the phone's updater finds it (Latest First > Settings > Updates): a release of this
# repo with tag "lf<N>" and one file "lf<N>.apk". Run from the repo root on the PC, with gh logged in.
# Uses only GitHub releases, so it works even when GitHub Actions cannot run.
#
#   bash kit/release_update.sh 23 apk/lf23.apk "New messages land on top again"
#
# N must equal versionCode in LatestFirst/app/build.gradle, and the APK must be signed with the same key as the
# phone's install (the phone refuses anything else before offering it).
set -euo pipefail
n="${1:-}"; apk="${2:-}"; notes="${3:-Latest First lf$n}"
[[ "$n" =~ ^[0-9]+$ ]] || { echo "usage: bash kit/release_update.sh <N> <apk> [notes]"; exit 2; }
[ -f "$apk" ] || { echo "no such file: $apk"; exit 2; }
grep -Eq "^[[:space:]]*versionCode $n\$" LatestFirst/app/build.gradle \
  || { echo "LatestFirst/app/build.gradle does not say 'versionCode $n'; build with the right number first"; exit 2; }
if gh release view "lf$n" >/dev/null 2>&1; then echo "release lf$n already exists; raise versionCode and build again"; exit 2; fi
dir="$(mktemp -d)"; trap 'rm -rf "$dir"' EXIT
cp "$apk" "$dir/lf$n.apk"
gh release create "lf$n" "$dir/lf$n.apk" --target "$(git rev-parse HEAD)" --title "Latest First lf$n" --notes "$notes"
echo "lf$n is up. The phone offers it at its next daily check, or now via Updates > Check for updates now."
