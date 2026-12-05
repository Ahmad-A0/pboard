#!/usr/bin/env bash
# One-command release: the two versioned, release-signed APKs with checksums, changelog and release notes.
#   pboard-<versionName>.apk          online build (-Ppboard.online=true): GIF/sticker search (KLIPY) and in-app pack
#                                     downloads; INTERNET + ACCESS_NETWORK_STATE, nothing else network-related
#   pboard-offline-<versionName>.apk  offline build: no network permission at all
# Same package and key, so a phone can switch between them without losing data (an update either way).
#
#   tools/release.sh [--tag vX.Y.Z] [--allow-debug-key] [--allow-dirty] [--no-repo] [--out DIR]
#
#   --tag vX.Y.Z      create that annotated tag on HEAD first (local only, never pushed); versionName becomes X.Y.Z
#   --allow-debug-key CI fallback when no release key exists: sign with the debug key, labelled "+debugsigned" /
#                     "-DEBUGSIGNED" everywhere. Such an APK can NOT update a release-signed install.
#   --allow-dirty     build with uncommitted changes (versionName gets "-dirty"); otherwise refused
#   --no-repo         do not add the release to the update repo (dist/repo, see tools/release/repo.sh)
#   --out DIR         output directory (default dist/<versionName>)
#
# The online build needs the KLIPY key (env PBOARD_KLIPY_KEY or ~/.config/pboard/klipy.key); refused without one.
#
# Output (dist/ is gitignored): both APKs and their .apk.sha256, RELEASE_NOTES.md (merges since the previous
# tag), CHANGELOG.md (all releases), release.json (version, commit, signer, size, permissions; "apk" is the online
# build, "offline" the other), mapping.txt / mapping-offline.txt (R8, keep for crash traces; not published).
# Signing: docs/release.md. Nothing is uploaded anywhere.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if ! command -v adb >/dev/null 2>&1; then exec nix develop "$ROOT" --command bash "$0" "$@"; fi
cd "$ROOT"
TAG=""; DEBUGKEY=0; DIRTY=0; REPO=1; OUT=""
while [ $# -gt 0 ]; do
  case "$1" in
    --tag) TAG="$2"; shift ;;
    --allow-debug-key) DEBUGKEY=1 ;;
    --allow-dirty) DIRTY=1 ;;
    --no-repo) REPO=0 ;;
    --out) OUT="$2"; shift ;;
    -h|--help) sed -n '2,23p' "$0"; exit 0 ;;
    *) echo "unknown argument $1" >&2; exit 2 ;;
  esac
  shift
done
BT="$(ls -d "$ANDROID_HOME"/build-tools/*/ | sort -V | tail -1)"
APKSIGNER="${BT}apksigner"; AAPT2="${BT}aapt2"
PROPS="${PBOARD_SIGNING_PROPERTIES:-$HOME/.config/pboard/signing.properties}"

# --- preconditions
if [ $DIRTY = 0 ] && [ -n "$(git status --porcelain --untracked-files=no)" ]; then
  echo "refusing: uncommitted changes (commit them, or --allow-dirty for a test build)" >&2; exit 3; fi
branch="$(git rev-parse --abbrev-ref HEAD)"
[ "$branch" = main ] || echo "note: releasing from '$branch', not main (versionCode/changelog follow this branch)" >&2
if [ -n "$TAG" ]; then
  [[ "$TAG" =~ ^v[0-9]+\.[0-9]+\.[0-9]+([-.][0-9A-Za-z.]+)?$ ]] || { echo "tag must look like v1.2.3" >&2; exit 2; }
  git rev-parse -q --verify "refs/tags/$TAG" >/dev/null && { echo "tag $TAG already exists" >&2; exit 2; }
  git tag -a "$TAG" -m "pboard ${TAG#v}"
  echo "== tagged HEAD as $TAG (local; push it yourself if you publish)"
fi
HAVE_KEY=0
{ [ -n "${PBOARD_KEYSTORE:-}" ] || [ -f "$PROPS" ]; } && HAVE_KEY=1
if [ $HAVE_KEY = 0 ] && [ $DEBUGKEY = 0 ]; then
  echo "refusing: no release key ($PROPS); see docs/release.md, or --allow-debug-key for a labelled CI build" >&2; exit 4; fi
if [ -z "${PBOARD_KLIPY_KEY:-}" ] && [ ! -s "$HOME/.config/pboard/klipy.key" ]; then
  echo "refusing: no KLIPY key for the online build (PBOARD_KLIPY_KEY or ~/.config/pboard/klipy.key)" >&2; exit 4; fi

# --- build (no configuration cache: the signing passwords must not be cached; ANDROID_SERIAL: no device tasks run)
GRADLE_ARGS=(--console=plain -q --no-configuration-cache -Ppboard.release=true)
[ $HAVE_KEY = 0 ] && GRADLE_ARGS+=(-Ppboard.allowDebugSigning=true)
prop() { sed -n "s/^$1=//p" "$PROPS" 2>/dev/null | tail -1; }
LINEAGE=""
if [ $HAVE_KEY = 1 ] && [ -z "${PBOARD_KEYSTORE:-}" ] && [ -n "$(prop lineage)" ]; then
  LINEAGE="$(prop lineage)"; [[ "$LINEAGE" = /* ]] || LINEAGE="$(dirname "$PROPS")/$LINEAGE"
fi
SUFFIX=""; [ $HAVE_KEY = 0 ] && SUFFIX="-DEBUGSIGNED"

# build_apk online|offline: builds, signs and checks one APK; sets APK, SIGNER, SIGNER_DN, PERMS, SIZE, VNAME, VCODE.
build_apk() {
  local kind=$1 online=false name=pboard-offline mapping=mapping-offline.txt
  [ "$kind" = online ] && { online=true; name=pboard; mapping=mapping.txt; }
  echo "== building the $kind release APK"
  ANDROID_SERIAL=none ./gradlew "${GRADLE_ARGS[@]}" -Ppboard.online=$online :app:assembleRelease
  local built=app/build/outputs/apk/release/app-release.apk badging
  badging="$("$AAPT2" dump badging "$built")"
  local vname vcode
  vname="$(sed -n "s/^package: .*versionName='\([^']*\)'.*/\1/p" <<<"$badging")"
  vcode="$(sed -n "s/^package: .*versionCode='\([^']*\)'.*/\1/p" <<<"$badging")"
  if [ -n "${VNAME:-}" ] && [ "$vname/$vcode" != "$VNAME/$VCODE" ]; then
    echo "FATAL: the two builds differ in version ($VNAME/$VCODE vs $vname/$vcode)" >&2; exit 5; fi
  VNAME=$vname; VCODE=$vcode
  OUT="${OUT:-dist/$VNAME}"
  mkdir -p "$OUT"
  APK="$OUT/$name-$VNAME$SUFFIX.apk"
  # signing-key rotation lineage (optional, tools/release/make_rotation.sh): re-sign so the APK carries the proof.
  # v3 only (minSdk 29 >= 28, so every device verifies v3): a v2 block would have to be signed by the OLDEST key.
  if [ -n "$LINEAGE" ]; then
    local ks; ks="$(prop storeFile)"; [[ "$ks" = /* ]] || ks="$(dirname "$PROPS")/$ks"
    echo "== re-signing with the key-rotation lineage $(basename "$LINEAGE")"
    PBOARD_KS_PW="$(prop storePassword)" PBOARD_KEY_PW="$(prop keyPassword)" "$APKSIGNER" sign \
      --ks "$ks" --ks-key-alias "$(prop keyAlias)" --ks-pass env:PBOARD_KS_PW --key-pass env:PBOARD_KEY_PW \
      --lineage "$LINEAGE" --rotation-min-sdk-version 28 \
      --v1-signing-enabled false --v2-signing-enabled false --v3-signing-enabled true \
      --out "$APK.part" "$built"
    mv "$APK.part" "$APK"
    rm -f "$APK.idsig" "$APK.part.idsig"
  else
    cp "$built" "$APK"
  fi
  # checks on the final APK
  "$APKSIGNER" verify --min-sdk-version 29 "$APK"
  local certs; certs="$("$APKSIGNER" verify --print-certs -v "$APK")"
  SIGNER="$(grep -m1 -E 'Signer( #1)?: certificate SHA-256 digest|Signer #1 certificate SHA-256 digest' <<<"$certs" | awk '{print $NF}')"
  SIGNER_DN="$(grep -m1 -E 'certificate DN' <<<"$certs" | sed 's/.*certificate DN: //')"
  PERMS="$("$AAPT2" dump permissions "$APK" | sed -n "s/^uses-permission: name='\([^']*\)'.*/\1/p" | sort -u)"
  local net; net="$(grep -iE 'INTERNET|NETWORK|WIFI|BLUETOOTH|NFC|LOCATION|AD_ID' <<<"$PERMS" | tr '\n' ' ' || true)"
  local want=""; [ $kind = online ] && want="android.permission.ACCESS_NETWORK_STATE android.permission.INTERNET "
  if [ "$net" != "$want" ]; then
    echo "FATAL: $kind APK network permissions are [$net], expected [$want]" >&2; rm -f "$APK"; exit 5; fi
  if [ $HAVE_KEY = 1 ] && grep -q 'CN=Android Debug' <<<"$SIGNER_DN"; then
    echo "FATAL: release APK is signed with the debug key" >&2; rm -f "$APK"; exit 5; fi
  # The settings change listener must survive R8 (SharedPreferences holds it weakly; see PboardPrefs.listener).
  # Checked in the dex: R8's mapping does not list members it kept under their own name.
  if ! apkanalyzer dex packages --defined-only "$APK" 2>/dev/null | grep -F >/dev/null \
      'dev.pboard.prefs.PboardPrefs android.content.SharedPreferences$OnSharedPreferenceChangeListener listener'; then
    echo "FATAL: $kind APK lacks PboardPrefs.listener (R8 removed it: settings stop updating after the first GC)" >&2
    rm -f "$APK"; exit 5; fi
  SIZE="$(stat -c %s "$APK")"
  (cd "$OUT" && sha256sum "$(basename "$APK")" > "$(basename "$APK").sha256")
  cp -f app/build/outputs/mapping/release/mapping.txt "$OUT/$mapping" 2>/dev/null || true
}

build_apk offline
OFF_APK=$APK; OFF_SIZE=$SIZE; OFF_PERMS=$PERMS; OFF_SIGNER=$SIGNER
build_apk online
[ "$OFF_SIGNER" = "$SIGNER" ] || { echo "FATAL: the two APKs have different signers" >&2; exit 5; }

# --- checksum, notes, changelog, metadata
python3 -I tools/release/changelog.py --title "pboard $VNAME" > "$OUT/RELEASE_NOTES.md"
python3 -I tools/release/changelog.py --all > "$OUT/CHANGELOG.md"
python3 -I - "$OUT/release.json" <<EOF
import json, sys
json.dump({
  "versionName": "$VNAME", "versionCode": int("$VCODE"), "commit": "$(git rev-parse HEAD)",
  "apk": "$(basename "$APK")", "sha256": "$(cut -d' ' -f1 "$APK.sha256")", "sizeBytes": $SIZE,
  "signerSha256": "$SIGNER", "signerDN": "$SIGNER_DN", "debugSigned": $([ $HAVE_KEY = 0 ] && echo True || echo False),
  "rotationLineage": $([ -n "$LINEAGE" ] && echo True || echo False),
  "permissions": [p for p in """$PERMS""".split() if p],
  "offline": {"apk": "$(basename "$OFF_APK")", "sha256": "$(cut -d' ' -f1 "$OFF_APK.sha256")", "sizeBytes": $OFF_SIZE,
              "permissions": [p for p in """$OFF_PERMS""".split() if p]},
}, open(sys.argv[1], "w"), indent=2)
EOF
[ $REPO = 1 ] && [ $HAVE_KEY = 1 ] && tools/release/repo.sh "$OUT"

echo "== pboard $VNAME (versionCode $VCODE)$([ $HAVE_KEY = 0 ] && echo ' DEBUG-SIGNED')"
echo "   apk:     $APK ($(numfmt --to=iec-i --suffix=B "$SIZE"))  sha256 $(cut -d' ' -f1 "$APK.sha256")"
echo "   offline: $OFF_APK ($(numfmt --to=iec-i --suffix=B "$OFF_SIZE"))  sha256 $(cut -d' ' -f1 "$OFF_APK.sha256")"
echo "   signer:  $SIGNER_DN  sha256 $SIGNER$([ -n "$LINEAGE" ] && echo ' (+ rotation lineage from the debug key)')"
echo "   perms:   ${PERMS//$'\n'/ }"
echo "   offline perms: ${OFF_PERMS//$'\n'/ }"
echo "   notes:   $OUT/RELEASE_NOTES.md"
