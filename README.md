# Amber

Voice dictation for Android that writes into any app. This is the ChromeGenesis fork of
[Amber](https://github.com/EinFabo/amber), focused on server speech recognition: Groq, OpenAI, or
an OpenAI-compatible server of your own such as Amber PC or Amber Server. The app keeps its
Apache 2.0 license and NOTICE.

## Install

1. Download `amber-0.37.0.apk` from the newest entry on
   [Releases](https://github.com/ChromeGenesis/amber/releases/latest). Android 9 or newer.
2. Open it on the phone and allow installing from that source once.
3. Open Amber and follow the setup: allow the microphone, turn on the accessibility service, and
   add a server speech recognition with your API key. Android's own recognizer remains available
   as a basic on-device engine.
4. Tap into any text field - the amber bubble appears. Tap it, speak, tap again.

Check the APK signature before installing; see [Verifying a release APK](#verifying-a-release-apk).

## What this build includes

Speech recognition runs on a server: Groq (Whisper large-v3), OpenAI, or any server with an
OpenAI-compatible `/v1/audio/transcriptions` endpoint, including an Amber PC, Amber Server,
Speaches, LocalAI, or whisper.cpp's server. Add as many servers as you like, with a separate
language list, test connection, and per-app recognition routing.

This fork does not include local Whisper or Parakeet model downloads, Tinfoil's enclave
attestation verifier, or F-Droid builds. Tinfoil hosts are not treated as verified enclaves. The
APK embeds no API key; keys are entered by the user and stored encrypted on the phone.

Other features in this build:

- A bubble over other apps through Amber's accessibility service: tap to dictate, hold for the
  quick menu, drag to move or hide it. Tap, hold, and drag controls are explained in the app.
- Insertion chain: commit text through the input connection, set text and verify, paste, or copy
  to the clipboard. Failed insertions are reported and kept in diagnostics.
- Cleanup with a server chat model: punctuation, filler words, mis-hearings, light or medium
  editing, and a style per app (as spoken, casual, formal, concise) with optional own
  instructions. The system prompt can be viewed in Settings.
- Personal dictionary: names and terms with optional "also written as" forms, context hints or
  "replace every time", search, multi-select delete, and automatic learning from corrections
  typed right after a dictation. Learned candidates promote on a second sighting, are capped at
  50, and decay after 90 days; a short notification offers Undo.
- Snippets: speak a saved trigger phrase alone and its text is inserted as written.
- Spoken layout words such as "new line" and "new paragraph" become real breaks.
- History: recent dictations with text and recordings on the phone, search, playback, insert as
  recognized, retry, remove audio, multi-select delete, and retention controls.
- Statistics counted on the phone only (words, apps, waits, streak, estimated server cost), plus
  diagnostics and a connection test for each engine.
- English and German, following the phone's language. Light and dark themes.

Voice commands are present in the code but hidden in this release. Command mode on selected text
and local offline recognition models are not included.

## Where to look

- `core/` - pure Kotlin/JVM logic: engines, text processing, insertion chain, VAD, settings
  schema, update checks, diagnostics. Unit-tested with `./gradlew :core:test`.
- `app/` - Android code: bubble, accessibility service, capture, Compose UI, encrypted key store.
- `tools/` - reference checks, string checks, signing helper, cleanup eval.
- [`docs/OPEN.md`](docs/OPEN.md) - open items and feature notes.

## How it works

A bubble appears when you tap into a text field and disappears afterwards. Text is typed at the
cursor, with no keyboard switch needed. The bubble is an accessibility overlay, so Amber does not
need the "display over other apps" permission.

Inserting tries `COMMIT_TEXT` on Android 13 and newer, then `SET_TEXT` with a read-back check,
then paste or clipboard fallback when that setting is on. Without clipboard fallback, a dictation
that no field accepts stays in diagnostics. Per-app styles and instructions follow the app whose
field receives the text.

Servers are configured under Settings -> Speech recognition. Each server can be tested without
speaking. Amber's server engine sends the recording after you stop; it is not split into chunks.
Recordings go to an Amber PC or Amber Server compressed as Ogg Opus when the server advertises
that support; other servers receive WAV.

Cleanup is optional and separate from recognition: pick a chat model under Settings -> Cleanup,
or a different model for one app. Claude keys are supported for cleanup through Anthropic's
Messages API; Gemini, Groq, OpenAI, and own servers use the chat endpoint. Gemini's Flash models
are free of charge on Google's free tier (per-project limits, shown in Google AI Studio) and are
called through the OpenAI-compatible endpoint, like the other chat models. If cleanup fails or
changes too much, the dictation is inserted as recognized.

## Updates

A build signed with the release key checks for updates at most once a day, when the home screen
opens or the accessibility service starts. It makes one anonymous request for
`https://api.github.com/repos/ChromeGenesis/amber/releases/latest`, sending only a
User-Agent with the installed version. GitHub sees the IP address, that Amber asks, and the
version. No account, ID, or dictation content is sent. A newer release shows as a notification and
a home card leading to its release page; downloading and installing stay manual. The check can be
switched off under Settings -> Updates. A build signed with any other key, including debug builds,
never checks for updates.

## Building

Requirements: JDK 17, Android SDK platform 35, and Android build-tools. Put the SDK path in
`local.properties` as `sdk.dir=/path/to/android-sdk` or set `ANDROID_HOME`. The old native
submodules are not used by this server-only build.

```bash
./gradlew :core:test
python3 -I tools/check_refs.py
python3 -I tools/check_strings.py
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

`app/build.gradle.kts` reads `keystore.properties` from the repository root when it exists
(`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) and signs the release APK with that key.
Without that file the release build is unsigned. Both `keystore.properties` and
`local.properties` are gitignored and must never be committed.

## Releases

The version lives in `app/build.gradle.kts` (`versionName`, `versionCode`). To make a release:

1. Bump both numbers and commit.
2. Build with `./gradlew :app:assembleRelease` using the release keystore.
3. Tag `v<version>` and publish a GitHub release on
   [ChromeGenesis/amber](https://github.com/ChromeGenesis/amber/releases) with the
   APK attached as `amber-<version>.apk`. The notes should include the APK's SHA-256 and the
   signer fingerprint.

## Verifying a release APK

Public release APKs are signed with `CN=Amber Personal, O=ChromeGenesis, C=DE`. Its SHA-256
certificate fingerprint is:

```
30d01deaa6d5b755e7c5fbb733fd3aba0160a9ad20bb83107439f551a4a6545e
```

Check an APK with `apksigner` from the Android build-tools:

```bash
apksigner verify --print-certs amber-0.37.0.apk | grep "certificate SHA-256"
```

It must print exactly this one signer. Android refuses an update signed with another key. A build
from source signed with a different key works the same on its own, but cannot update this release,
nor the other way round.

## Checking on a device

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb logcat -s Amber:V
```

For a new install: allow the microphone, check dictation in the in-app test field, enable the
accessibility service, then test the bubble in another app. If the test field works but another
app does not receive text, the problem is insertion; diagnostics show the strategy and target app.
If the test field already fails, check the microphone, server address, and key.

## License

Amber is free software under the [Apache License 2.0](LICENSE). What it is built from is listed in
[`NOTICE`](NOTICE) and in the app under Settings -> Licenses. This fork keeps the upstream
copyright and license notices.
