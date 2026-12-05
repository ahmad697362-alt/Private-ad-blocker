#!/usr/bin/env bash
# Puts EVERY file of the repository into Markdown files (code format, not plain text):
# each file is a "### path" heading followed by its code in a fenced code block with the language
# name (```kotlin, ```xml, ...). The code is copied exactly as it is, nothing is cut or numbered.
#
# Usage:  scripts/make_code_dump.sh [output-file]      (default: code-dump/Saaf-code.md)
#
# Order: all code and config first, then the translated UI texts (values-xx), then the binary files.
# Binary files (pictures, jars, keystores) are base64 text in a ```base64 block, with their sha256.
# To get one back: copy the lines of its block into a file and run   base64 -d that-file > name
#   - Binary files up to BIN_EMBED_MAX bytes (default 100000) are embedded. Bigger ones (the store
#     screenshots in fastlane/, a few MB of base64 that nobody can read) are only listed in a table
#     with size, kind and sha256, so the files stay small. A keystore is always embedded.
# Not included (and listed under "Left out", so nothing disappears silently):
#   - files that may hold a secret (key.properties, local.properties, .env, google-services.json,
#     .pem/.key, ...)
#   - keystores (.p12 .jks .keystore .pfx = the signing key), unless DUMP_INCLUDE_KEYSTORE=1.
#     With that switch they are put in as base64 like any binary file; the file then says so at
#     the top. Only do that when the file goes to someone you trust.
#   - a single file bigger than MAX_FILE_BYTES (2 MB)
# DUMP_PARTS=2 (or 3, ...) cuts the dump into that many files of about the same size, always between
# two files (never in the middle of one): Saaf-code-part1.md, Saaf-code-part2.md, ...
# Together the parts are exactly the whole dump; the script checks that.
# At the end of the run the script checks that the numbers add up and prints the result.
set -uo pipefail

cd "$(dirname "$0")/.."
OUT="${1:-code-dump/Saaf-code.md}"
MAX_FILE_BYTES="${MAX_FILE_BYTES:-2000000}"
BIN_EMBED_MAX="${BIN_EMBED_MAX:-100000}"
mkdir -p "$(dirname "$OUT")"
if [[ "${OUT##*/}" == *.* ]]; then ext="${OUT##*.}"; base="${OUT%.*}"; else ext="md"; base="$OUT"; fi

if [[ "${DUMP_INCLUDE_KEYSTORE:-0}" == "1" ]]; then
  secret_name='(^|/)(key|keystore|local|secrets?|credentials?)\.properties$|\.(pem|key)$|(^|/)google-services\.json$|(^|/)\.env'
else
  secret_name='(^|/)(key|keystore|local|secrets?|credentials?)\.properties$|\.(p12|jks|keystore|pem|pfx|key)$|(^|/)google-services\.json$|(^|/)\.env'
fi
translation_path='/values-[a-z]{2,3}(-r[A-Za-z]{2,3})?/'
keystore_name='\.(p12|jks|keystore|pfx)$'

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

# Language name for the code block, from the file name.
lang_of() {
  local name="${1##*/}" e
  case "$name" in
    Dockerfile) echo dockerfile; return ;;
    Makefile) echo makefile; return ;;
    gradlew) echo bash; return ;;
  esac
  if [[ "$name" != *.* ]]; then echo text; return; fi
  e="${name##*.}"; e="${e,,}"
  case "$e" in
    kt|kts) echo kotlin ;;
    java) echo java ;;
    xml|svg|xsd|plist) echo xml ;;
    gradle) echo groovy ;;
    json) echo json ;;
    md|markdown) echo markdown ;;
    yml|yaml) echo yaml ;;
    sh|bash) echo bash ;;
    py) echo python ;;
    js|mjs) echo javascript ;;
    ts) echo typescript ;;
    html|htm) echo html ;;
    css) echo css ;;
    go) echo go ;;
    c|h) echo c ;;
    cc|cpp|hpp) echo cpp ;;
    properties) echo properties ;;
    toml) echo toml ;;
    *) echo text ;;
  esac
}

# A fence of backticks that is longer than any run of backticks inside the file (at least 3),
# so the code can never close its own block.
fence_for() {
  local longest n
  longest=$(LC_ALL=C grep -ao '`\+' "$1" 2>/dev/null | awk '{ if (length($0) > m) m = length($0) } END { print m + 0 }')
  n=$(( longest + 1 )); (( n < 3 )) && n=3
  printf '%*s' "$n" '' | tr ' ' '`'
}

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/blk"
: > "$work/toc_main"; : > "$work/toc_tr"; : > "$work/toc_bin"; : > "$work/left_out"
: > "$work/bin_list"; : > "$work/listed_rows"
seq=0
BP=""
EXTRA=0
count=0
total_lines=0
bin_embedded=0
bin_listed=0
keystore_in=0
block_problems=0

# Starts a new block file (global BP). The first block of a section also carries the section heading.
start_block() {
  local sec="$1" rank
  case "$sec" in main) rank=1 ;; tr) rank=2 ;; *) rank=3 ;; esac
  seq=$((seq + 1))
  BP="$work/blk/${rank}_$(printf '%06d' "$seq")"
  : > "$BP"
  EXTRA=0
  if [[ ! -e "$work/started_$sec" ]]; then
    : > "$work/started_$sec"
    case "$sec" in
      main) echo "## Code and config" ;;
      tr) echo "## Translated UI texts (values-xx)" ;;
      *) echo "## Binary files (base64)" ;;
    esac >> "$BP"
    echo >> "$BP"
    EXTRA=2
  fi
}

# ---------- text files ----------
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
  if [[ "$f" =~ $translation_path ]]; then sec=tr; else sec=main; fi
  fence=$(fence_for "$f")
  start_block "$sec"
  {
    echo "### \`$f\`"
    echo "${fence}$(lang_of "$f")"
    cat "$f"
    # A file that does not end with a newline: add one, so the closing fence is on its own line.
    if [[ -n "$(tail -c1 "$f")" ]]; then echo; fi
    echo "$fence"
    echo
  } >> "$BP"
  printf '%6d lines  %s\n' "$lines" "$f" >> "$work/toc_$sec"
  # Check: the block must be exactly the file's lines + heading, 2 fence lines and a blank line.
  blines=$(wc -l < "$BP" | tr -d ' ')
  if (( blines != lines + 4 + EXTRA )); then
    block_problems=$((block_problems + 1))
    echo "block problem: $f has $lines lines but its block has $blines" >&2
  fi
  count=$((count + 1))
  total_lines=$((total_lines + lines))
done < <(list_files | sort -z)

# ---------- binary files ----------
while IFS= read -r -d '' f; do
  size=$(wc -c < "$f" | tr -d ' ')
  sha=$(sha256sum "$f" | cut -d' ' -f1)
  desc=""
  if command -v file >/dev/null 2>&1; then desc=$(file -b "$f" 2>/dev/null | cut -c1-150); fi
  [[ -n "$desc" ]] || desc="binary data"
  is_keystore=0
  if [[ "$f" =~ $keystore_name ]]; then is_keystore=1; fi

  if (( is_keystore == 1 || size <= BIN_EMBED_MAX )); then
    start_block bin
    {
      echo "### \`$f\`"
      echo "Binary file, $size bytes, $desc, sha256 $sha"
      echo '```base64'
      base64 -w 76 "$f"
      echo '```'
      echo
    } >> "$BP"
    expect=$(( (size + 56) / 57 + 5 + EXTRA ))
    blines=$(wc -l < "$BP" | tr -d ' ')
    if (( blines != expect )); then
      block_problems=$((block_problems + 1))
      echo "block problem: binary $f has $blines lines, expected $expect" >&2
    fi
    printf '%8d bytes  %s  (embedded as base64)\n' "$size" "$f" >> "$work/toc_bin"
    if (( is_keystore == 1 )); then keystore_in=1; fi
    bin_embedded=$((bin_embedded + 1))
  else
    printf '| %d | `%s` | %s | %s |\n' "$size" "$f" "$desc" "$sha" >> "$work/listed_rows"
    printf '%8d bytes  %s  (only listed, not embedded)\n' "$size" "$f" >> "$work/toc_bin"
    bin_listed=$((bin_listed + 1))
  fi
done < "$work/bin_list"

if (( bin_listed > 0 )); then
  start_block bin
  {
    echo "### Large binary files (only listed, not embedded)"
    echo "These pictures are bigger than $BIN_EMBED_MAX bytes. They are in the repository but not copied here, because as base64 text they would only make this file much bigger."
    echo
    echo "| bytes | file | kind | sha256 |"
    echo "|---:|---|---|---|"
    cat "$work/listed_rows"
    echo
  } >> "$BP"
fi

bin_total=$((bin_embedded + bin_listed))
if (( block_problems == 0 )); then
  check="OK - all $total_lines lines of $count text files are in; $bin_embedded binary files embedded, $bin_listed large ones listed"
else
  check="PROBLEM - $block_problems blocks do not match their file"
fi

# ---------- header (top of part 1) ----------
{
  echo "## About this file"
  echo
  echo "- commit: $(git rev-parse --short HEAD 2>/dev/null || echo unknown) ($(git rev-parse --abbrev-ref HEAD 2>/dev/null || echo unknown))"
  echo "- made: $(date -u '+%Y-%m-%d %H:%M UTC')"
  echo "- files: $count text + $bin_total binary"
  echo "- check: $check"
  if (( keystore_in == 1 )); then
    echo "- WARNING: this file contains the app SIGNING KEY (keystore). Give it only to someone you trust."
  fi
  echo "- Every file is a \`### path\` heading and then its code in a fenced block, copied exactly (no line numbers, nothing cut)."
  echo "- Order: code and config, then the translated UI texts (values-xx), then the binary files."
  echo "- Binary files are base64 in a \`\`\`base64 block. To get one back: copy the lines of the block into a file, then run: base64 -d file > original-name"
  echo
  echo "## File list"
  echo
  echo '```text'
  cat "$work/toc_main"
  echo "----- translated UI texts -----"
  cat "$work/toc_tr"
  echo "----- binary files -----"
  cat "$work/toc_bin"
  echo '```'
  echo
  echo "## Left out (secrets or too big)"
  echo
  echo '```text'
  if [[ -s "$work/left_out" ]]; then cat "$work/left_out"; else echo "(nothing)"; fi
  echo '```'
  echo
} > "$work/header.md"

(( keystore_in == 1 )) && echo "NOTE: the signing key (keystore) is inside the output."

# ---------- put header + blocks into the part files ----------
parts="${DUMP_PARTS:-1}"
if ! [[ "$parts" =~ ^[0-9]+$ ]] || (( parts < 1 )); then parts=1; fi

ls "$work/blk" | sort > "$work/order"
total_bytes=$(wc -c < "$work/header.md" | tr -d ' ')
while read -r b; do
  total_bytes=$(( total_bytes + $(wc -c < "$work/blk/$b" | tr -d ' ') ))
done < "$work/order"
target=$(( total_bytes / parts ))

# Cut after the first block that reaches 1/N, 2/N, ... of the size (always between two files).
idx=1
acc=$(wc -c < "$work/header.md" | tr -d ' ')
cat "$work/header.md" > "$work/part_$idx"
while read -r b; do
  cat "$work/blk/$b" >> "$work/part_$idx"
  acc=$(( acc + $(wc -c < "$work/blk/$b" | tr -d ' ') ))
  if (( idx < parts && acc >= idx * target )); then idx=$((idx + 1)); : > "$work/part_$idx"; fi
done < "$work/order"
nparts=$idx
if [[ ! -s "$work/part_$nparts" && $nparts -gt 1 ]]; then rm -f "$work/part_$nparts"; nparts=$((nparts - 1)); fi

: > "$work/full.md"
cat "$work/header.md" >> "$work/full.md"
while read -r b; do cat "$work/blk/$b" >> "$work/full.md"; done < "$work/order"

part_files=()
for ((i = 1; i <= nparts; i++)); do
  if (( nparts == 1 )); then file="${base}.${ext}"; else file="${base}-part${i}.${ext}"; fi
  {
    echo "# Saaf code - part $i of $nparts"
    echo "All parts one after the other are the whole project; they are cut only between two files. File list and check: top of part 1."
    echo
    cat "$work/part_$i"
  } > "$file"
  part_files+=("$file")
done

# The parts, without their 3 heading lines, must be exactly the whole dump.
for f in "${part_files[@]}"; do tail -n +4 "$f"; done | cmp -s - "$work/full.md" \
  || check="PROBLEM - the parts do not add up to the whole dump"

for f in "${part_files[@]}"; do
  echo "wrote $f: $(wc -c < "$f" | tr -d ' ') bytes"
done
echo "$count text + $bin_total binary files ($bin_embedded embedded, $bin_listed listed) in $nparts part(s)"
echo "check: $check"
case "$check" in PROBLEM*) exit 1 ;; esac
