# RallyDash Android: notes for Claude Code

Read this first. It is the handover from the claude.ai conversation where this project was built (to 2.17.0, 25 Dec
2026), and the standing rules for working on it. `README.md` is the user-facing guide; `CHANGELOG.md` says what
each version did, newest first.

## What this is

Four Android apps from one Gradle project, for rally cars (the owner, Mike, runs a Nissan Micra K11 on UK road and
gravel rallies). The AWS side is a separate repository, **rallydash-cloud**.

| App (module) | On | Does |
|---|---|---|
| RallyDash Controller (`controller`) | a phone hidden on the cage | the ECU (Speeduino or OBD-II), GPS, motion sensors, logging, AWS IoT tracking, S3 log upload; serves the pages the other devices show |
| RallyDash Dash (`dash`) | the driver's tablet | the controller's dashboard, full screen (`display` module) |
| RallyDash Trip (`trip`) | the co-driver's tablet | the trip meter (Terratrip-303-style tools, pacenotes), remote buttons |
| RallyDash Camera (`camera`) | a phone with a USB webcam | streams (MediaMTX on Lightsail) and records locally, with the car's data drawn on |

- `shared/src/main/java/uk/co/rallytracker/dash/core/` is plain Java with no Android in it: `Engine` (the web
  server and nearly every endpoint), `Pairing`, `Trip`, `TripTools`, `Recce` (pacenotes), `Tracker`, `Uploader`,
  `CamEngine`, `Config`, `Motion`, and so on. Most work happens here.
- `controller/src/main/assets/web/` holds the pages the controller serves (`home.html` is its own screen; then
  `dashboard.html`, `trip.html`, `settings.html`, `setup.html`, `design.html`, `pacenotes.html`, `apps.html`).
  Dash pages are on port 8080, trip on 8090. Pages load scripts and styles with `?v=N`: bump N when you change one.
- `display/` is shared by Dash and Trip: `DisplayActivity` (the full-screen WebView, pairing, the menu), `Kiosk`,
  `KioskAdmin`, `WifiStatus`.
- `shared/src/main/assets/web/pair.html` is the pairing page every device sees first.

## The rules (the owner's, not negotiable)

1. **Every change gets a new version.** Never ship changed code under a version number that has been released.
   A version is in five places, all the same:
   - `versionName` and `versionCode` (one more than before) in `controller/`, `dash/`, `trip/` and `camera/`
     `build.gradle`;
   - `Engine.VERSION` in `shared/.../core/Engine.java`;
   - a new `## x.y.z` entry at the top of `CHANGELOG.md`, written for the owner (what changed and why, in plain
     words; what to do to deploy if anything). Patch for fixes, minor for features.
2. **Never commit secrets**: the release key (`*.jks`), `%USERPROFILE%\.rallydash\signing.properties`, car identity
   files, `Secrets*.h`, keys or certificates. `.gitignore` covers them; keep it that way. Never paste a private key
   or password into code, docs or chat.
3. **Security model, keep it:** everything that talks to the controller is paired with it (admin PIN, setup code,
   or 2.16.0's 15-minute "Add tablets" window for the Dash and Trip apps only). A tablet that joined without the
   PIN cannot reset it. Customer tracking data must not be visible to the admin; cars can't move between accounts.
4. **Plain British English** in everything users see, and in comments: short sentences, no jargon where a plain
   word works. Comments say why, not what.
5. The owner works on **Windows 11** (`C:\Users\mike`), with Windows PowerShell 5.1 for scripts. PowerShell treats
   a native program's stderr as an error: wrap such calls in `& { $ErrorActionPreference = "Continue"; ... }`.

## Build, test, release

- **Build for testing:** `.\gradlew.bat assembleDebug` (Java 17, Android SDK in `ANDROID_HOME` or
  `local.properties`). Install with `adb install -r <apk>` (`-r` keeps settings, pairing and logs).
- **Release build:** `.\build-apks.ps1` signs all four with the RallyDash release key (from
  `%USERPROFILE%\.rallydash\signing.properties`; `pull-release-key.ps1` fetches it from S3 on a new PC). Output in
  `apks-<version>\`.
- **Publish to every car:** `.\publish-apks.ps1` (AWS profile `rallytracker`). Controllers fetch it within 30
  minutes; the tablets and camera then update from their controller (never while a stage timer runs).
- **Tests:** `bash devtest/run_tests.sh` (Linux or WSL). Needs Java 17, python3 with botocore, openssl and
  mosquitto. At 2.17.0 it ran **716 checks, 0 failed**. It compares the core with what the original Raspberry Pi
  programs produced: those results are saved in `devtest/fixtures/` (ECU decoding, the tracking message character
  for character, GPS parsing, trip distances), and must keep matching. But the script still **regenerates them
  from pidash, pitrack and pitrip as folders next to this one**, and borrows pitrack's test-certificate helper;
  the owner may not have those folders any more (see the first job below). It also compiles the Android code against stand-ins
  in `devtest/stubs/android/...`: when you use an Android API the stubs don't have, add it there (the smallest
  signature that compiles), or the test run fails.
- What only a real device can check: Bluetooth/USB links, GPS, motion sensors, the camera, kiosk mode, Wi-Fi and
  hotspot behaviour, real AWS. Say so when a change depends on these, and ask the owner to try it.

## Where this meets rallydash-cloud

Change these in step with the other repository and note it in both changelogs: registration
(`POST https://account.rally-tracker.co.uk/api/car/register`, `Registration.java`), the car's IoT identity
(`veh-<guid>`, topic `RALLY/LOC/<thing>`), the tracking message format, log upload (bucket
`rallydash-logs-<account>`, role alias `rallydash-logs`, keys under `rallydash/<thing>/<run>/`), the layout library
and backups, `car.json` (services, video addresses), and the APK publishing.

## State at handover (2.17.0)

Built and passing the computer tests, but **not yet tried on real devices** (ask before relying on them):
- 2.15.0 kiosk mode (device owner, set with `adb shell dpm set-device-owner ...`; see `KIOSK.md`);
- 2.16.0 tablets joining without the PIN in the "Add tablets" window, and simple kiosk mode (home app + pinning);
- 2.17.0 the controller's hotspot helper (detection may differ between phones) and the tablets' Wi-Fi page.

## First job: tests without the Pi folders (2.17.1)

Make `devtest/run_tests.sh` work without pidash, pitrack and pitrip: use the saved `devtest/fixtures/` as they are
(regenerate them only if those folders are there, e.g. with a flag), and make the test certificates for the MQTT
and credentials-provider tests with openssl directly instead of pitrack's `test_pitrack.make_pki`/`raw_style`. Keep
every comparison. Then get the full run passing here (WSL), 716 checks or more. A test-only change still gets a new
version (2.17.1) and a changelog entry.

## Next job: camera recordings to S3

The owner's decision: **always record on the camera phone**, so nothing depends on a connection, **then upload**;
and possibly **also record the live stream** on the video server.

- Today: `CamEngine` records 5-minute MP4 segments into the app's `Movies` folder (`AndroidCam.recordDir()`), and
  deletes the oldest when space runs low (`keep_free_mb`). Nothing is uploaded; MediaMTX doesn't record.
- Wanted: each finished segment uploads to S3, **only on unmetered Wi-Fi** (and ideally only while charging), with
  where it got to kept on the phone (like `Uploader`'s `upload.json`), resuming after a restart. A segment that
  hasn't reached S3 must not be deleted for space before the ones that have.
- Open design question: the camera phone has no AWS identity of its own (it pairs with the controller). Options:
  the controller fetches short-lived credentials from the IoT credentials provider and passes them to its paired
  camera; or the camera hands files to the controller to upload. Work out which with the owner.
- Cloud side (rallydash-cloud): permission for a video prefix (e.g. `video/<thing>/...`), a retention setting or
  lifecycle rule, a list and download (pre-signed links) on the account site, and optionally MediaMTX recording of
  the live stream into S3. Likely part of the Camera service.
