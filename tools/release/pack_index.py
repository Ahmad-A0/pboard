#!/usr/bin/env python3
"""Writes the pack index (index.json, format 1) that pboard's online build reads (dev.pboard.packs.PackIndex).

usage: pack_index.py <packs.tsv> <dir with the APKs> <signer sha256> [--out index.json]

packs.tsv lines: name, package, versionCode, file, sizeBytes (tab-separated; written by tools/release/packs.sh and
tools/packs/serve_test_packs.sh). Each APK's SHA-256 and the ABIs of its native code are read from the file itself.
"""
import argparse
import hashlib
import json
import os
import sys
import zipfile

ABOUT = {
    "voice-en": "Voice typing: on-device speech recogniser (X-ASR streaming, English) - needed for the mic key",
    "voice-en-accurate": "Optional: more accurate final text for voice typing (parakeet-110m, CC-BY-4.0)",
    "scan": "Scan text: on-device OCR (Tesseract, English)",
}
ORDER = {"voice-en": 0, "voice-en-accurate": 1, "scan": 2}


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def abis(path):
    with zipfile.ZipFile(path) as z:
        return sorted({n.split("/")[1] for n in z.namelist() if n.startswith("lib/") and n.count("/") >= 2 and n.endswith(".so")})


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("tsv")
    ap.add_argument("dir")
    ap.add_argument("signer")
    ap.add_argument("--out")
    a = ap.parse_args()
    packs = []
    for line in open(a.tsv):
        if not line.strip():
            continue
        name, pkg, vcode, apk, size = line.rstrip("\n").split("\t")
        path = os.path.join(a.dir, apk)
        if os.path.getsize(path) != int(size):
            sys.exit("%s: size changed" % apk)
        lang = name[len("translate-"):] if name.startswith("translate-") else None
        p = {"name": name, "package": pkg, "versionCode": int(vcode), "file": apk, "sizeBytes": int(size),
             "sha256": sha256(path), "signerSha256": a.signer,
             "about": ABOUT.get(name) or "Translation pack: English <-> %s (Firefox Translations models, MPL-2.0)" % lang}
        native = abis(path)
        if native:
            p["abis"] = native
        packs.append(p)
    packs.sort(key=lambda p: (ORDER.get(p["name"], 3), p["name"]))
    out = a.out or os.path.join(a.dir, "index.json")
    with open(out + ".tmp", "w") as f:
        json.dump({"format": 1, "packs": packs}, f, indent=2)
    os.replace(out + ".tmp", out)
    print("== %s: %d pack(s)" % (out, len(packs)))


if __name__ == "__main__":
    main()
