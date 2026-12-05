#!/usr/bin/env bash
# Puts EVERY file of the repository into ONE text file. Text files with every line numbered,
# nothing cut. Pictures, jars and other binary files as base64 text (so they are in the .txt too).
#
# Usage:  scripts/make_code_dump.sh [output-file]      (default: code-dump/Saaf-code.txt)
#
# Order: all code and config first, then the translated UI texts (values-xx), then the binary files.
# To get a binary file back: copy the lines between its two markers into a file and run
#   base64 -d that-file > original-name
# Not included (and listed under LEFT OUT, so nothing disappears silently):
#   - files that may hold a secret (key.properties, local.properties, .env, google-services.json,
#     .pem/.key, ...)
#   - keystores (.p12 .jks .keystore .pfx = the signing key), unless DUMP_INCLUDE_KEYSTORE=1.
#     With that switch they are put in as base64 like any binary file; the file then says so at
#     the top. Only do that when the .txt goes to someone you trust.
#   - a single file bigger than MAX_FILE_BYTES (2 MB)
# DUMP_PARTS=2 (or 3, ...) cuts the dump into that many files of about the same size, always between
# two files (never in the middle of one): Saaf-code-part1.txt, Saaf-code-part2.txt, ...
# Together the parts are exactly the whole dump; the script checks that.
# At the end of the run the script checks that the numbers add up and prints the result.
set -uo pipefail

cd "$(dirname "$0")/.."
OUT="${1:-code-dump/Saaf-code.txt}"
MAX_FILE_BYTES="${MAX_FILE_BYTES:-2000000}"
mkdir -p "$(dirname "$OUT")"

if [[ "${DUMP_INCLUDE_KEYSTORE:-0}" == "1" ]]; then
  secret_name='(^|/)(key|keystore|local|secrets?|credentials?)\.properties$|\.(pem|key)$|(^|/)google-services\.json$|(^|/)\.env'
else
  secret_name='(^|/)(key|keystore|local|secrets?|credentials?)\.properties$|\.(p12|jks|keystore|pem|pfx|key)$|(^|/)google-services\.json$|(^|/)\.env'
fi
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
: > "$work/bin_list"; : > "$work/toc_bin"; : > "$work/body_bin"
bin_count=0
keystore_in=0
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
    printf '%s\0' "$f" >> "$work/bin_list"; continue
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

# Binary files (pictures, jars, ...): base64 text between two markers.
while IFS= read -r -d '' f; do
  size=$(wc -c < "$f" | tr -d ' ')
  sha=$(sha256sum "$f" | cut -d' ' -f1)
  printf '%8d bytes  %s\n' "$size" "$f" >> "$work/toc_bin"
  if [[ "$f" =~ \.(p12|jks|keystore|pfx)$ ]]; then keystore_in=1; fi
  {
    echo "===== BINARY FILE: $f  ($size bytes, sha256 $sha) ====="
    base64 -w 76 "$f"
    echo "===== END BINARY FILE: $f ====="
    echo
  } >> "$work/body_bin"
  bin_count=$((bin_count + 1))
done < "$work/bin_list"

# Check: every file adds exactly 3 extra lines (start, end, blank), so the dump must hold
# total_lines + 3 * count lines in its bodies, and one start marker per file.
body_lines=$(cat "$work/body_main" "$work/body_tr" | wc -l | tr -d ' ')
markers=$(cat "$work/body_main" "$work/body_tr" | grep -c '^===== FILE: ')
expected=$(( total_lines + 3 * count ))
bin_markers=$(grep -c '^===== BINARY FILE: ' "$work/body_bin")
if [[ "$body_lines" == "$expected" && "$markers" == "$count" && "$bin_markers" == "$bin_count" ]]; then
  check="OK - all $total_lines lines of $count text files and all $bin_count binary files are in this file"
else
  check="PROBLEM - expected $expected body lines / $count text files / $bin_count binary, found $body_lines / $markers / $bin_markers"
fi

{
  echo "##### SAAF CODE DUMP #####"
  echo "commit: $(git rev-parse --short HEAD 2>/dev/null || echo unknown) ($(git rev-parse --abbrev-ref HEAD 2>/dev/null || echo unknown))"
  echo "made:   $(date -u '+%Y-%m-%d %H:%M UTC')"
  echo "files:  $count text + $bin_count binary"
  echo "check:  $check"
  if (( keystore_in == 1 )); then
    echo "WARNING: this file contains the app SIGNING KEY (keystore). Give it only to someone you trust."
  fi
  echo "Every text file starts with '===== FILE: <path>'; every line has its number before the '|'. Nothing is cut."
  echo "Order: code and config, then the translated UI texts (values-xx), then the binary files."
  echo "Binary files (pictures, jars) are base64 text between '===== BINARY FILE' and '===== END BINARY FILE'."
  echo "To get one back: copy the lines between the two markers into a file, then run: base64 -d file > original-name"
  echo
  echo "##### FILE LIST #####"
  cat "$work/toc_main"
  echo "----- translated UI texts -----"
  cat "$work/toc_tr"
  echo "----- binary files (base64 at the end) -----"
  cat "$work/toc_bin"
  echo
  echo "##### LEFT OUT (secrets) #####"
  if [[ -s "$work/left_out" ]]; then cat "$work/left_out"; else echo "(nothing)"; fi
  echo
  echo "##### CODE AND CONFIG #####"
  cat "$work/body_main"
  echo "##### TRANSLATED UI TEXTS (values-xx) #####"
  cat "$work/body_tr"
  echo "##### BINARY FILES (base64) #####"
  cat "$work/body_bin"
} > "$work/full.txt"

(( keystore_in == 1 )) && echo "NOTE: the signing key (keystore) is inside this file."

parts="${DUMP_PARTS:-1}"
if ! [[ "$parts" =~ ^[0-9]+$ ]] || (( parts < 1 )); then parts=1; fi

if (( parts == 1 )); then
  cp "$work/full.txt" "$OUT"
  echo "wrote $OUT: $count text + $bin_count binary files, $(wc -c < "$OUT" | tr -d ' ') bytes"
else
  base="${OUT%.txt}"
  total_bytes=$(wc -c < "$work/full.txt" | tr -d ' ')
  total_rows=$(wc -l < "$work/full.txt" | tr -d ' ')
  # Lines where a new part may start: the start of a file block (or the "#####" heading just before it)
  # that lies past the next 1/N of the size.
  cuts=$(LC_ALL=C awk -v n="$parts" -v total="$total_bytes" '
    BEGIN { target = total / n; k = 1; off = 0; prev = "" }
    {
      if ($0 ~ /^===== (BINARY )?FILE: / && k < n && off >= k * target) {
        print (prev ~ /^##### /) ? NR - 1 : NR
        k = int(off / target) + 1
      }
      off += length($0) + 1
      prev = $0
    }' "$work/full.txt")
  starts=(1 $cuts)
  nparts=${#starts[@]}
  part_files=()
  for ((i = 0; i < nparts; i++)); do
    first=${starts[$i]}
    if (( i + 1 < nparts )); then last=$(( ${starts[$((i + 1))]} - 1 )); else last=$total_rows; fi
    file="${base}-part$((i + 1)).txt"
    {
      echo "##### PART $((i + 1)) of $nparts - $(basename "$file") #####"
      echo "All parts one after the other are the whole dump; they are cut only between two files. File list and check: top of part 1."
      echo
      sed -n "${first},${last}p" "$work/full.txt"
    } > "$file"
    part_files+=("$file")
  done
  # The parts, without their 3 heading lines, must be exactly the whole dump.
  for f in "${part_files[@]}"; do tail -n +4 "$f"; done | cmp -s - "$work/full.txt" \
    || check="PROBLEM - the parts do not add up to the whole dump"
  for f in "${part_files[@]}"; do
    echo "wrote $f: $(wc -c < "$f" | tr -d ' ') bytes"
  done
  echo "$count text + $bin_count binary files in $nparts parts"
fi
echo "check: $check"
case "$check" in PROBLEM*) exit 1 ;; esac
