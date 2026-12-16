#!/bin/bash
# Writes Play "What's new" text from the commits since the last release uploaded to Play
# (tag play/<versionCode>), or the last 10 if there is none. Only commits that touch the
# app (android/, FORMAT.md) count.
#
# A commit can give its own user-facing line with a trailer:  Release-note: Map shows ...
# (several allowed; "Release-note: none" leaves the commit out). Otherwise its subject is
# used, split at "; " into separate points. Play allows at most 500 characters.
set -euo pipefail
out=${1:-android/whatsnew/whatsnew-en-US}
mkdir -p "$(dirname "$out")"

last=$(git describe --tags --abbrev=0 --match 'play/*' 2>/dev/null || true)
if [ -n "$last" ]; then range="$last..HEAD"; else range="-10"; fi

git log --no-merges --format="%H" $range -- android FORMAT.md | while read -r c; do
  notes=$(git log -1 --format='%(trailers:key=Release-note,valueonly)' "$c" | sed '/^\s*$/d')
  if [ -n "$notes" ]; then
    echo "$notes" | grep -vix 'none' || true
  else
    git log -1 --format='%s' "$c" | sed 's/; /\n/g'
  fi
done | sed 's/^\s*//; s/\s*$//' | awk 'NF && !seen[tolower($0)]++' \
  | awk '{ line = "• " toupper(substr($0,1,1)) substr($0,2);
           if (len + length(line) + 1 > 480) exit; print line; len += length(line) + 1 }' > "$out"

[ -s "$out" ] || echo "• Bug fixes and improvements" > "$out"
echo "What's new (since ${last:-start}):"; cat "$out"
