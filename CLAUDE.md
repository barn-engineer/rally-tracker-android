# RallyDash Android: notes for Claude Code

Read this first. It is the handover from the claude.ai conversation where this project was built (to 2.17.0, 25 Dec
2026), and the standing rules for working on it. `README.md` is the user-facing guide; `CHANGELOG.md` says what
each version did, newest first.

## What this is

Four Android apps from one Gradle project, for rally cars (the owner, Mike, runs a Nissan Micra K11 on UK road and
gravel rallies). The AWS side is a separate repository, **rallydash-cloud**.

All need Android 11 or newer (`minSdk 30`, the owner's decision, 30 Dec 2026).

| App (module) | On | Does |
|---|---|---|
| RallyDash Controller (`controller`) | a phone hidden on the cage | the ECU (Speeduino, OBD-II or CAN bus), GPS, motion sensors, logging, AWS IoT tracking, S3 log upload; serves the pages the other devices show |
| RallyDash Dash (`dash`) | the driver's tablet | the controller's dashboard, full screen (`display` module) |
| RallyDash Trip (`trip`) | the co-driver's tablet | the trip meter (Terratrip-303-style tools, pacenotes), remote buttons |
| RallyDash Camera (`camera`) | a phone with a USB webcam | streams (MediaMTX on Lightsail) and records locally, with the car's data drawn on |

- `shared/src/main/java/uk/co/rallytracker/dash/core/` is plain Java with no Android in it: `Engine` (the web
  server and nearly every endpoint), `Pairing`, `Trip`, `TripTools`, `Recce` (pacenotes), `Tracker`, `Uploader`,
  `CamEngine`, `Config`, `Motion`, and so on. Most work happens here.
- `controller/src/main/assets/web/` holds the pages the controller serves (`home.html` is its own screen; then
  `dashboard.html`, `trip.html`, `settings.html`, `setup.html`, `design.html`, `pacenotes.html`, `apps.html`, and `runs.html`, the Runs page at `/logs`).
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
   or 2.16.0's 15-minute "Add a tablet" window for the Dash and Trip apps only). A tablet that joined without the
   PIN cannot reset it. Customer tracking data must not be visible to the admin; cars can't move between accounts.
   AWS and video server addresses go only to RallyDash's admin (`Engine.statusFor`, 2.18.1): the account service says
   who that is (`"admin"` in the request to the car). Leave them out of the answer, don't just hide them on the page.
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
  mosquitto. At 2.27.3 it ran **963 checks, 0 failed**. It compares the core with what the original Raspberry Pi
  programs produced: those results are saved in `devtest/fixtures/` (ECU decoding, the tracking message character
  for character, GPS parsing, trip distances), and must keep matching. `--fixtures` makes them again, only with the
  pidash, pitrack and pitrip folders next to this one. On the owner's PC they run in
  `rallydash-test`, an Ubuntu 22.04 on **WSL 1** with those four packages (`wsl -d rallydash-test -u root`), and take
  about 80 seconds. Not in Docker: the PC blue-screened during or just after a Docker test run (30 Dec 2026; the cause isn't
  proven). Run them on a copy inside Linux, with the `devtest/*.sh` files' Windows line endings taken out (`sed -i 's/\r$//'`),
  and one run at a time, as WSL 1 shares its network ports. It also compiles the Android code against stand-ins
  in `devtest/stubs/android/...`: when you use an Android API the stubs don't have, add it there (the smallest
  signature that compiles), or the test run fails.
- What only a real device can check: Bluetooth/USB links, GPS, motion sensors, the camera, kiosk mode, Wi-Fi and
  hotspot behaviour, real AWS. Say so when a change depends on these, and ask the owner to try it.

## Where this meets rallydash-cloud

Change these in step with the other repository and note it in both changelogs: registration
(`POST https://account.rally-tracker.co.uk/api/car/register`, `Registration.java`), the car's IoT identity
(`veh-<guid>`, topic `RALLY/LOC/<thing>`), the tracking message format, log upload (bucket
`rallydash-logs-<account>`, role alias `rallydash-logs`, keys under `rallydash/<thing>/<run>/`: `engine-`, `gps-`, `motion-` and, from 2.20.0, `stage-0001.csv.gz`), camera recordings (`car.json` › `video` › `upload`, `POST /api/video/upload`, keys
under `video/<thing>/`), the layout library
and backups, `car.json` (services, video addresses), and the APK publishing.

The logs' columns are part of this too, as the cloud's stage analysis will read them (`docs/ANALYSIS-SPEC.md` in
rallydash-cloud). From 2.20.0: the stage log is `time,t_ms,event,stage_name,len_m,elapsed_s,dist_m` (`StageLog.java`;
event is armed, start, finish, cleared or edited; `t_ms` is on the phone's clock, as in the other logs), and the motion
log ends with `mounted` (1/0; a log without it counts as mounted). New columns only ever go at the end.

## Not yet tried on real devices

Built and passing the computer tests, but **not yet tried on real devices** (ask before relying on them):
- 2.15.0 kiosk mode (device owner, set with `adb shell dpm set-device-owner ...`; see `KIOSK.md`);
- 2.16.0 tablets joining without the PIN in the "Add a tablet" window, and simple kiosk mode (home app + pinning);
- 2.17.0 the controller's hotspot helper (detection may differ between phones) and the tablets' Wi-Fi page;
- 2.18.0 uploading recordings: reading the Wi-Fi's name with the screen off and after a restart, a recording cut off by
  a real power cut, and a real upload to S3;
- 2.20.0 the stage log and the `mounted` column on a real drive, and how many motion readings a second the phone gives;
- 2.21.0 a real camera phone's battery on the dashboard and trip meter (the tablets' and controller's work: owner, 30 Dec 2026);
- 2.22.0 the controller's new screen: switching tracking off and on, and what it says as the phone loses signal or GPS;
- 2.23.0 the CAN bus link: no real adapter or ECU has been tried (the owner has none); and the "are you sure?" boxes on the
  controller's own pages (`MainActivity` had no `WebChromeClient`, so Android never showed them and answered no);
- 2.25.0 the controller's Shut down button, and the notification's Stop: that each closes the app, clears the notification and starts cleanly again;
- 2.26.0 the gear worked out from rpm and speed (`Gears`): calibrating on a real road, and how quickly and surely it follows
  gear changes, above all with the GPS's speed;
- 2.26.1 the controller's screen starting again by itself after it freezes or Android closes its page (`MainActivity`);
- 2.27.3 in the car: learning which way is forward from bends too (`Motion.gpsFix`), and when a run starts and ends without engine
  data (`DataLogger.gps`). Both were tried on a computer with the readings of a real 15-mile drive (30 Dec 2026), which showed the
  faults. The Runs page works with that drive, downloaded from the real phone. It had no engine data;
- 2.28.0 pairing a Bluetooth remote from the Trip app (`RemotePair`): that Android's question shows, the remote connects by itself
  afterwards, and kiosk mode's lock comes back. The owner has a Norwii N27 on order (1 Jan 2027);
- 2.29.0 finding and pairing an OBD-II adapter, HC-05 or GPS from the controller's pages (`BtPairing`, `BtRadio`): that Android takes
  the PIN without showing its own question, and that the search finds classic and Bluetooth LE adapters.

## The Runs page (2.27.0)

`runs.html` is one file with no scripts or styles of its own elsewhere (only the fonts), as people save it and open downloaded runs with it (`file:`). Keep it so.
- It reads the logs in the browser, a byte at a time: motion files are 50 MB or more. Unknown columns are passed over and missing ones left out, so old and new logs both open.
- **No `download` attribute on a link to the controller, on any page (2.27.1).** Chrome and Edge then check the car's own certificate
  afresh, refuse it and stop. Send `Content-Disposition` instead. When trying pages in a browser, use https with a self-made
  certificate and go past the warning; don't tell the browser to ignore certificate errors, as that hides this.
- It works out `long_g` and `lat_g` again from the raw readings (`redirect`, 2.27.3), the same way as `Motion.gpsFix`: change both together.
  The files keep what the phone worked out at the time, so anything else that reads them (the stage analysis) should do the same.
- It shows the data only. Comparing runs and advice belong to the paid stage analysis (`docs/ANALYSIS-SPEC.md` in rallydash-cloud).
- Through the account site it only lists the runs; the controller's own screen can view but not download.
- The street map is OpenStreetMap's own server: fine for a few users, and it must keep its credit. **Its rules don't allow heavy use: choose another
  before there are many customers.** It refuses pages that don't say where they're from, so not in the saved copy.

## Locks (2.26.1)

GPS, tracking and the screens stopped for good because two locks waited for each other. So:
- Never call out (a listener, a saver, `sessionEnd`) while holding a lock of `DataLogger`, `Motion`, `Gears` or `Trip`: use
  another thread.
- What the tracking messages and `dashSnapshot` need must not take the `Engine`'s own lock: a settings change holds it while it
  takes the others'.
- `Health` (`app-health.txt`) notes what is stuck and where. Look there first when a car "froze".

## CAN bus (2.23.0)

`CanLink` (the adapter), `CanMap` (which message holds which value, by ECU) and `SimCanTransport`. Rules:
- It only listens. Never add anything that sends on a car's bus, and never open an adapter that can't be opened listening only.
- A ready-made list goes in only from the ECU maker's own figures (say where from in the code), with a test worked out by
  hand from them. Link isn't in: its Generic Dash layout couldn't be confirmed. The owner's own list covers the rest.
- Engine data has the same names as a Speeduino's or an OBD-II car's, so gauges, logs and tracking need nothing new.

## Camera recordings (2.18.0, with rallydash-cloud 1.45.0)

The owner's decisions (25 Dec 2026). They replace the earlier "always record":

- Recording starts only when a user switches it on (`RecSwitch`). The camera controls on the Dash and Trip stay.
- Cars are always on mobile internet (a separate router or the phone's hotspot), so recordings upload only on a Wi-Fi
  the owner names (`CamUploader`), never on the car's.
- The camera holds no AWS keys: one-file links from the account service, asked for with the car's upload key.
- Files are kept, moving to Glacier Instant Retrieval at 90 days. Storage is counted, and will be charged for later.
- Left out: recording the live stream on the video server.
