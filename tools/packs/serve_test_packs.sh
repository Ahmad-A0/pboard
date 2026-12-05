#!/usr/bin/env bash
# Local pack server for testing the online build's downloads on an emulator: builds DEBUG-signed packs (matching debug
# pboard builds; voice and scan with x86_64 code for the emulator), writes their index.json, points a debug pboard on
# the emulator at it, and serves the directory over HTTP until stopped.
#
#   tools/packs/serve_test_packs.sh --serial emulator-5560 [--port 8860] [--translate "de fr"] [--no-build] [--dir DIR]
#
# Needs the voice pack inputs (tools/voice/fetch_voicepack.sh) and the translation pack inputs
# (tools/translate/build_pack.py <lang> tools/translate/.packs). The emulator reaches the host as 10.0.2.2; plain HTTP
# is allowed there only in debug builds (src/debug/res/xml/debug_network_security.xml). Only a debuggable pboard reads
# the override file (no_backup/packs/.index-url, written with adb run-as); `--serial ... --reset` removes it.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
if ! command -v adb >/dev/null 2>&1; then exec nix develop "$ROOT" --command bash "$0" "$@"; fi
cd "$ROOT"
PORT=8860; TRANSLATE="de"; BUILD=1; DIR="$ROOT/build/test-packs"; SERIAL=""; RESET=0
while [ $# -gt 0 ]; do
  case "$1" in
    --port) PORT="$2"; shift ;;
    --translate) TRANSLATE="$2"; shift ;;
    --no-build) BUILD=0 ;;
    --dir) DIR="$2"; shift ;;
    --serial) SERIAL="$2"; shift ;;
    --reset) RESET=1 ;;
    -h|--help) sed -n '2,11p' "$0"; exit 0 ;;
    *) echo "unknown argument $1" >&2; exit 2 ;;
  esac
  shift
done
if [ $RESET = 1 ]; then
  adb -s "${SERIAL:?--serial}" shell run-as dev.pboard rm -f no_backup/packs/.index-url no_backup/packs/.index.json no_backup/packs/.index.etag
  exit 0
fi
if [ $BUILD = 1 ]; then
  G=(--console=plain -q)
  ANDROID_SERIAL=none ./gradlew "${G[@]}" :voicepack:assembleDebug :voicepackaccurate:assembleDebug :scanpack:assembleDebug
  mkdir -p "$DIR"
  cp voicepack/build/outputs/apk/debug/voicepack-debug.apk "$DIR/pboard-voice-en-v1.apk"
  cp voicepackaccurate/build/outputs/apk/debug/voicepackaccurate-debug.apk "$DIR/pboard-voice-en-accurate-v1.apk"
  cp scanpack/build/outputs/apk/debug/scanpack-debug.apk "$DIR/pboard-scan-v1.apk"
  for l in $TRANSLATE; do
    [ -f "tools/translate/.packs/$l/translate/manifest.json" ] || { echo "no translation inputs for $l" >&2; exit 3; }
    ANDROID_SERIAL=none ./gradlew "${G[@]}" :translatepack:assembleDebug -PtranslatePack="$ROOT/tools/translate/.packs/$l" -PtranslatePackId="$l"
    cp translatepack/build/outputs/apk/debug/translatepack-debug.apk "$DIR/pboard-translate-$l-v1.apk"
  done
fi
BT="$(ls -d "$ANDROID_HOME"/build-tools/*/ | sort -V | tail -1)"
: > "$DIR/.packs.tsv"
for apk in "$DIR"/*.apk; do
  f="$(basename "$apk")"; name="${f#pboard-}"; name="${name%-v*.apk}"
  badging="$("${BT}aapt2" dump badging "$apk")"
  pkg="$(sed -n "s/^package: name='\([^']*\)'.*/\1/p" <<<"$badging")"
  vcode="$(sed -n "s/^package: .*versionCode='\([^']*\)'.*/\1/p" <<<"$badging")"
  printf '%s\t%s\t%s\t%s\t%s\n' "$name" "$pkg" "$vcode" "$f" "$(stat -c %s "$apk")" >> "$DIR/.packs.tsv"
done
SIGNER="$("${BT}apksigner" verify --print-certs "$DIR/pboard-scan-v1.apk" | grep -m1 'certificate SHA-256' | awk '{print $NF}')"
python3 -I tools/release/pack_index.py "$DIR/.packs.tsv" "$DIR" "$SIGNER"
if [ -n "$SERIAL" ]; then
  adb -s "$SERIAL" shell "run-as dev.pboard sh -c 'mkdir -p no_backup/packs && echo http://10.0.2.2:$PORT/index.json > no_backup/packs/.index-url'"
  echo "== $SERIAL: debug pboard now reads http://10.0.2.2:$PORT/index.json"
fi
echo "== serving $DIR on port $PORT"
cd "$DIR" && exec python3 -m http.server "$PORT" --bind 127.0.0.1
