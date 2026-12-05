# pboard

A privacy preserving Gboard alternative.

![demo](docs/media/demo.gif)

Android keyboard with on-device autocorrect, prediction and glide typing. What you type stays on the phone.
English (UK/US) only for now.

## Install

Each [release](https://github.com/Ahmad-A0/pboard/releases) has two APKs of the same app:

- `pboard-<version>.apk`: GIF and sticker search, and voice typing, translation and text scanning downloaded from
  inside the app. Uses the network for those and nothing else.
  [Add it to Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22dev.pboard%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FAhmad-A0%2Fpboard%22%2C%22author%22%3A%22Ahmad-A0%22%2C%22name%22%3A%22pboard%22%2C%22additionalSettings%22%3A%22%7B%5C%22apkFilterRegEx%5C%22%3A%5C%22%5Epboard-%5B0-9%5D%5C%22%2C%5C%22invertAPKFilter%5C%22%3Afalse%2C%5C%22includePrereleases%5C%22%3Afalse%7D%22%7D).
- `pboard-offline-<version>.apk`: no `INTERNET` permission. Voice typing, translation and text scanning are separate
  APKs on the [packs release](https://github.com/Ahmad-A0/pboard/releases/tag/packs), installed by hand.
  [Add it to Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22dev.pboard%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FAhmad-A0%2Fpboard%22%2C%22author%22%3A%22Ahmad-A0%22%2C%22name%22%3A%22pboard%22%2C%22additionalSettings%22%3A%22%7B%5C%22apkFilterRegEx%5C%22%3A%5C%22%5Epboard-offline-%5B0-9%5D%5C%22%2C%5C%22invertAPKFilter%5C%22%3Afalse%2C%5C%22includePrereleases%5C%22%3Afalse%7D%22%7D).

Both are signed with the same key, so you can switch between them in either direction without losing learned words.

## Accuracy

Top-1 word accuracy, replaying recorded human typing through each keyboard on a device:

| Set | pboard | Gboard 18.6 | FUTO Keyboard 0.1.30 |
|---|---|---|---|
| FUTO swipe | 92.8% | 86.0% | 93.0% |
| How We Swipe | 79.3% | 75.8% | 79.3% |
| VTAP (taps) | 95.8% | 96.2% | 93.0% |
| TSI (taps) | 93.1% | 92.4% | 79.2% |

Harness: `tools/bench`. Method: `docs/bench/README.md`. FUTO Keyboard run: `docs/bench/futo-keyboard`.

## Privacy

- Typing, learned words and voice audio never leave the phone.
- `pboard` connects only to search GIFs and stickers (the search text and a random ID that you can reset go to
  [KLIPY](https://klipy.com); off with one switch) and to download packs from this repository's releases.
- `pboard-offline` has no network permission. Its build fails if one appears in the manifest.
- Learned words stay in app storage and are excluded from Android backup. Nothing is learned in password fields.
- Optional permissions: microphone (voice typing) and contacts (name suggestions, off by default).

## Missing

- Languages other than English.
- GIF and sticker search (needs network).

## Build

```
nix develop --command ./gradlew :app:assembleDebug
nix develop --command ./gradlew :engine:test :translate:test :app:testDebugUnitTest
```

Or without Nix: JDK 17, Android SDK platform 36, build-tools 37. See [CONTRIBUTING.md](CONTRIBUTING.md).

## Licence

MIT. AOSP-derived parts are Apache-2.0 and the language model data is CC BY-SA 4.0; see [NOTICE](NOTICE).
