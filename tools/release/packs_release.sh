#!/usr/bin/env bash
# Assets of the GitHub release tagged `packs`: every pack APK (voice, accurate voice, scan, every translation language
# with released models), its .sha256, and index.json. The online build reads
# https://github.com/<repo>/releases/download/packs/index.json and downloads the APKs next to it
# (dev.pboard.net.PackDownloads); the same files can be installed by hand. The tag stays `packs`: updating a pack means
# re-running this and replacing the assets (a pack update needs a higher versionCode, e.g. -PtranslatePackVersion).
#
#   tools/release/packs_release.sh [--out DIR=dist/packs-release] [--translate "es fr" | all]
#
# Builds and signs like tools/release/packs.sh (release key + lineage; needs the release key) into a fresh <out>, then
# prints the publishing commands. It never creates or uploads the release itself.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
OUT="$ROOT/dist/packs-release"; TRANSLATE=all
while [ $# -gt 0 ]; do
  case "$1" in
    --out) OUT="$2"; shift ;;
    --translate) TRANSLATE="$2"; shift ;;
    -h|--help) sed -n '2,11p' "$0"; exit 0 ;;
    *) echo "unknown argument $1" >&2; exit 2 ;;
  esac
  shift
done
rm -rf "$OUT"
"$ROOT/tools/release/packs.sh" --translate "$TRANSLATE" --no-repo --out "$OUT"
rm -f "$OUT/.packs.tsv"
count=$(find "$OUT" -maxdepth 1 -name '*.apk' | wc -l)
echo "== $OUT: $count pack APKs + .sha256 + index.json, $(du -sh "$OUT" | cut -f1)"
cat <<EOF

Publish (replaces the assets of the 'packs' release; the tag must point at a commit of the public repo):
  gh release view packs -R Ahmad-A0/pboard >/dev/null 2>&1 || \\
    gh release create packs -R Ahmad-A0/pboard --title "Packs" --notes "Voice typing, Scan text and translation packs for pboard. The online pboard downloads them from here; they can also be installed by hand. See index.json for sizes and SHA-256."
  gh release upload packs -R Ahmad-A0/pboard --clobber $OUT/*.apk $OUT/*.apk.sha256
  gh release upload packs -R Ahmad-A0/pboard --clobber $OUT/index.json    # last, so the index never lists a missing file
Then remove assets the new index no longer lists (older versionCodes) with: gh release delete-asset packs <file> -R Ahmad-A0/pboard
EOF
