#!/usr/bin/env bash
# Puts EVERY text file of the repository into ONE text file, every line numbered, nothing cut.
#
# Usage:  scripts/make_code_dump.sh [output-file]      (default: code-dump/Saaf-code.txt)
#
# Order: all code and config first, the translated UI texts (values-xx) at the very end.
# Not included (and listed under LEFT OUT, so nothing disappears silently):
#   - binary files (pictures, jars, keystores, ...)
#   - files that may hold a secret (key.properties, local.properties, .env, google-services.json, ...)
#   - a single file bigger than MAX_FILE_BYTES (2 MB) - that is data, not code
# At the end of the run the script checks that the numbers add up and prints the result.
set -uo pipefail

cd "$(dirname "$0")/.."
OUT="${1:-code-dump/Saaf-code.txt}"
MAX_FILE_BYTES="${MAX_FILE_BYTES:-2000000}"
mkdir -p "$(dirname "$OUT")"

secret_name='(^|/)(key|keystore|local|secrets?|credentials?)\.properties$|\.(p12|jks|keystore|pem|pfx|key)$|(^|/)google-services\.json$|(^|/)\.env'
translation_path='/values-[a-z]{2,3}(-r[A-Za-z]{2,3})?/'

list_files() {
  if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    git ls-files -z
  else
    # Not a git checkout (local test): skip folders that only hold build output.
    find . -type f -not -path './.git/*' -not -path '*/build/*' -not -path '*/.gradle/*' \
      -not -path '*/.idea/*' -not -path '*/node_modules/*' -not -path "./$(dirname "$OUT")/*" \
      -print0 | sed -z 's|^\./||'
  fi
}

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
: > "$work/toc_main"; : > "$work/toc_tr"; : > "$work/body_main"; : > "$work/body_tr"; : > "$work/left_out"
count=0
total_lines=0

while IFS= read -r -d '' f; do
  [[ -f "$f" ]] || continue
  if [[ "$f" =~ $secret_name ]]; then
    echo "$f  (may hold secrets)" >> "$work/left_out"; continue
  fi
  size=$(wc -c < "$f" | tr -d ' ')
  if (( size > MAX_FILE_BYTES )); then
    echo "$f  (too big: $size bytes)" >> "$work/left_out"; continue
  fi
  # A file with a NUL byte is binary.
  if [[ "$(tr -d '\000' < "$f" | wc -c | tr -d ' ')" != "$size" ]]; then
    echo "$f  (binary)" >> "$work/left_out"; continue
  fi

  lines=$(awk 'END { print NR }' "$f")
  if [[ "$f" =~ $translation_path ]]; then part=tr; else part=main; fi
  printf '%6d lines  %s\n' "$lines" "$f" >> "$work/toc_$part"
  {
    echo "===== FILE: $f  ($lines lines, $size bytes) ====="
    awk '{ printf "%5d| %s\n", NR, $0 }' "$f"
    echo "===== END FILE: $f ====="
    echo
  } >> "$work/body_$part"
  count=$((count + 1))
  total_lines=$((total_lines + lines))
done < <(list_files | sort -z)

# Check: every file adds exactly 3 extra lines (start, end, blank), so the dump must hold
# total_lines + 3 * count lines in its bodies, and one start marker per file.
body_lines=$(cat "$work/body_main" "$work/body_tr" | wc -l | tr -d ' ')
markers=$(cat "$work/body_main" "$work/body_tr" | grep -c '^===== FILE: ')
expected=$(( total_lines + 3 * count ))
if [[ "$body_lines" == "$expected" && "$markers" == "$count" ]]; then
  check="OK - all $total_lines source lines of $count files are in this file"
else
  check="PROBLEM - expected $expected body lines / $count files, found $body_lines / $markers"
fi

{
  echo "##### SAAF CODE DUMP #####"
  echo "commit: $(git rev-parse --short HEAD 2>/dev/null || echo unknown) ($(git rev-parse --abbrev-ref HEAD 2>/dev/null || echo unknown))"
  echo "made:   $(date -u '+%Y-%m-%d %H:%M UTC')"
  echo "files:  $count"
  echo "check:  $check"
  echo "Every file starts with '===== FILE: <path>'; every line has its number before the '|'. Nothing is cut."
  echo "Code and config come first; the translated UI texts (values-xx) are at the very end."
  echo
  echo "##### FILE LIST #####"
  cat "$work/toc_main"
  echo "----- translated UI texts -----"
  cat "$work/toc_tr"
  echo
  echo "##### LEFT OUT (binary or secret, not text/code) #####"
  if [[ -s "$work/left_out" ]]; then cat "$work/left_out"; else echo "(nothing)"; fi
  echo
  echo "##### CODE AND CONFIG #####"
  cat "$work/body_main"
  echo "##### TRANSLATED UI TEXTS (values-xx) #####"
  cat "$work/body_tr"
} > "$OUT"

echo "wrote $OUT: $count files, $(wc -c < "$OUT" | tr -d ' ') bytes"
echo "check: $check"
case "$check" in PROBLEM*) exit 1 ;; esac
