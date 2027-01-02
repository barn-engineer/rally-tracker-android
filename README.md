# RallyDash for Android

The Pi's dashboard, trip meter, engine logging and AWS tracker as one Android app. No Raspberry Pi needed.

Four apps, built from this one project. The AWS side (the account site, registration, log upload, the layout
library) is a separate project, **rallydash-cloud**, developed and released separately: see *Where this meets
rallydash-cloud* below.

| App | On | Does |
|---|---|---|
| **RallyDash Controller** | a phone bolted to the shell, out of sight | all the work: ECU, GPS, motion, logging, AWS, and serves the screens |
| **RallyDash Dash** | the driver's tablet | the controller's dashboard, full screen |
| **RallyDash Trip** | the co-driver's tablet | the controller's trip meter, full screen, with the remote buttons |
| **RallyDash Camera** | a phone with a USB webcam | streams and records the car's view with its data drawn on; uploads recordings to your RallyDash account on a Wi-Fi you choose (its page › Upload recordings) |

Everything that connects to the controller is **paired** with it first (like Bluetooth): the tablets, the camera,
and a laptop's browser. See *The admin PIN, and setting up* below.

- **Dashboard**: the same screen as pidash (rev strip, rpm, speed, the eight gauges, ECU / Wi-Fi / GPS / AWS lights).
  The gauges can be changed on the settings page (Dashboard → Gauges): 4, 8 or 12, from engine, motion and GPS
  values, each with its own warn and alarm limits. *Back to stock now* returns to the eight as shipped.
  On a laptop, `https://<controller>:8080/design` is a full designer with a live preview, named layouts and a
  shared library in AWS (run `setup-layout-library.ps1` from rallydash-cloud once to allow it).
- **Trip meter**: the same page as pitrip, on port 8090, shown by RallyDash Trip.
- **Logging**: a run starts when the engine runs or the car moves, and ends once parked. Each run has an engine
  log (pidash's columns, 10 rows a second), a GPS log (every fix), a motion log (accelerometer and gyro 100 times
  a second, in the car's own directions) and, if the stage timer was used, a stage log (when each stage was armed,
  started, finished or cleared). Every row has `t_ms`, UTC milliseconds, to line them up.
- **Log upload**: the logs are copied to S3 every minute while there is a connection, for detailed analysis afterwards.
- **Tracker**: the same message as pitrack and the ESP32, once a second, with the same offline queue. Faster GPS
  fixes go in the message's `pts`, and braking, cornering, jumps, impacts, spins and sudden stops in its `evt`.
  After a possible off (an impact, spin or very sudden stop, then 60 s without moving), the dashboard and trip
  meter show a large **WE'RE OK** button for 60 s; pressing it tells the tracker. To finish for the day, hold the
  dashboard → **End the run**, so the tracker knows the silence afterwards is deliberate.
- **Engine link**: the HC-05 Bluetooth module, a USB serial adapter on an OTG cable, an OBD-II Bluetooth adapter on other cars, or (experimental)
  an ECU's CAN bus through a USB CAN adapter.
  The Speeduino settings stay the same (secondary serial, Generic Fixed List, 115200).

GPS comes from the tablet's own receiver, or from an external one (USB or Bluetooth) for a steadier fix and
more fixes a second. Either way the trip meter gets the receiver's Doppler speed, plus the height above sea
level, the satellite count and the HDOP.

Android 11 or newer.

## Build the APK (Windows 11, VS Code)

You do this once. After that, step 5 alone builds a new version.

1. **Java 17.** In PowerShell:
   `winget install EclipseAdoptium.Temurin.17.JDK`
   Then open a new PowerShell window and check that `java -version` shows 17.

2. **Android SDK command-line tools.**
   - Download "Command line tools only" for Windows from https://developer.android.com/studio (near the bottom of the page).
   - Make the folder `C:\Android\cmdline-tools\latest`. Put what is inside the zip's `cmdline-tools` folder
     (`bin`, `lib` and the rest) into it, so this file exists: `C:\Android\cmdline-tools\latest\bin\sdkmanager.bat`.
   - Set the variable and install the parts the build needs:
     ```powershell
     setx ANDROID_HOME C:\Android
     $env:ANDROID_HOME = "C:\Android"
     C:\Android\cmdline-tools\latest\bin\sdkmanager.bat "platform-tools" "platforms;android-35" "build-tools;35.0.0"
     C:\Android\cmdline-tools\latest\bin\sdkmanager.bat --licenses
     ```
     Answer `y` to each licence.

3. **VS Code extensions.** Install "Extension Pack for Java" (Microsoft) and "Gradle for Java" (Microsoft).
   Neither is required to build, but they give you code navigation and a Gradle panel.

4. **Open the folder.** Unzip the newest `rallydash-<version>.zip`. It makes its own folder; open that folder in VS Code (File › Open Folder). Each version unzips into its own numbered folder, so an update never mixes with older files.

5. **Build.** In VS Code's terminal (Terminal › New Terminal):
   ```powershell
   .\gradlew.bat assembleRelease
   ```
   The first build downloads Gradle and the Android build tools, which takes a few minutes.
   It builds all four apps. The APKs are `controller\build\outputs\apk\release\controller-release.apk`, and
   the same under `dash\`, `trip\` and `camera\`. To build one: `.\gradlew.bat :trip:assembleRelease`.
   Without a release key they are signed with this PC's debug key: fine for your own devices, not for uploading.
   Use `assembleDebug` instead if you prefer; those APKs go to `...\build\outputs\apk\debug\`.

### APKs to upload (the account site, and from there the controllers)

Android installs an update only over an app signed with the **same key**. The APKs you upload are passed on by every
car's controller and install over each other from then on, so they must all be signed with one key, kept for good:
the **RallyDash release key**.

1. **Once, ever:** `powershell -ExecutionPolicy Bypass -File .\make-release-key.ps1`. It asks for a password and
   makes `%USERPROFILE%\.rallydash\rallydash-release.jks` and `signing.properties`. **Back both up** somewhere other
   than this PC: without them, no update can be installed over apps already installed with them. Never put them
   in a version folder, a zip or GitHub. (`signing.gradle` reads them; with them, every build is release-signed.)
   **On your other PCs:** run `push-release-key.ps1` once on the PC that has the key (it goes into a private,
   encrypted, versioned S3 bucket, `rallydash-keys-<account>`), then `pull-release-key.ps1` on each other PC (it
   fetches the key and writes `signing.properties` with that PC's path). Both use your AWS sign-in (profile
   `rallytracker`); anyone with admin access to that AWS account could read the key.
2. **Each version:** `powershell -ExecutionPolicy Bypass -File .\build-apks.ps1`. It builds all four, and puts
   `RallyDash-Controller-<version>.apk`, `-Dash-`, `-Trip-` and `-Camera-` in `apks-<version>\`, with `UPLOAD.txt`.
3. **Upload** each on the account site, Admin › Apps, as its app with the same version number. Or do 2 and 3 in
   one go: `powershell -ExecutionPolicy Bypass -File .\publish-apks.ps1` (builds, asks you to type the version,
   then puts all four up with your AWS sign-in; `-Apps dash,trip` for some only, `-NoBuild` to use what's built).

Apps installed before the release key (from Android Studio or `adb`, signed with a debug key) won't take an update
signed with it: uninstall them once and install the release-signed ones. Uninstalling the **controller** removes its
car identity too: get a *Replacement controller* code for the car on My cars, and register it again (the setup
restores itself from the car's backup).

If the build says it cannot find the SDK, create a file called `local.properties` in the `rallydash` folder with one line:
`sdk.dir=C\:\\Android`

## Install on the phones and tablets

Each device gets one app: the controller phone **controller**, the driver's tablet **dash**, the co-driver's tablet
**trip**, the camera phone **camera**. In Android Studio, pick the app in the run configuration list next to the Run
button, pick the device, and press Run. Or:

- **Over USB:** on the tablet, go to Settings › About › tap Build number 7 times. Then, under Developer options,
  switch on USB debugging. Connect the tablet and run:
  `C:\Android\platform-tools\adb.exe install -r trip\build\outputs\apk\release\trip-release.apk` (and so on)
- **Copy the APK** to the tablet and open it in Files. Allow "Install unknown apps" for Files when Android asks.

`-r` keeps the settings, the certificates, the trip and the logs when you install a newer version.

**Adding a tablet** (2.16.0): the controller's screen shows a QR code for the car's Wi-Fi and one for the apps.
Install RallyDash Dash or Trip from it, open it, and it **joins by itself** (no admin PIN, for 15 minutes after the
controller starts or after *Add a tablet*) and becomes the car's screen in **kiosk mode** (the home screen, pinned).
A locked-down kiosk mode needs one adb command on a freshly reset tablet. See `KIOSK.md`.

**Upgrading from 2.1 or earlier**, where one RallyDash app was both the controller and the displays: RallyDash
Controller replaces it (same app, kept settings) on the controller phone. On each tablet, install RallyDash Dash or
RallyDash Trip, pair it, then uninstall the old RallyDash (it now says *This tablet was a RallyDash display*).

## Adding a car

Each car has its own identity in AWS, so cars' tracks and logs never mix and one car can't write as another.

**With the car's set-up link** (2.7.5 and later, with RallyDash Cloud 1.20.0): add the car at
**account.rally-tracker.co.uk**, choose its services and check out, then *My cars › Set up the controller*. It shows a
QR code (and *Copy link*, *Email the link*) to open on the phone that will be the controller: that page downloads
RallyDash Controller, and its **Register this phone as <car>** button opens the app, which registers itself. The link
carries the car's registration code (like `ABCD-EFGH-JKMN`, single use, 7 days); the code can also be typed into the
Register box on the controller's own screen, or the laptop setup (step 1). The controller makes its own private key
and gets its certificate from AWS, so the key never exists anywhere else, and there's no file to copy or delete. For a
replacement phone in a car that's already registered, *Replacement controller* makes the link for that car: the new
phone takes over, and the old one's certificate is switched off. The car's tablets and camera then get their apps
from the controller (`https://<controller>:8080/apps`).

The account site and registration are in **rallydash-cloud** (`setup-accounts.ps1`; see its `ACCOUNTS.md`). For a
car of your own, its `make-code.ps1 -Name "Mini R56"` makes a code without the site.

**With a car file** (the older way, still works), in PowerShell, in the rallydash-cloud folder:

```powershell
powershell -ExecutionPolicy Bypass -File .\new-vehicle.ps1 -Name "Micra K11"
```

It uses your `rallytracker` profile and eu-west-1, and finds the positions table from the existing `RALLY/LOC`
rule. It writes `Secrets-Micra-K11.h`: import it on that car's controller (setup step 1 › *Or: the car's file*, or
AWS tracker card › Settings › Choose File), then delete it. The ESP32 and the Pi carry on as vehicle `1` on the old
topic.

## Setting up a car's phone

The setup page (on the laptop): the car's registration code (or its file), then engine data,
GPS, the dash and options, each tested as you go. If the car was set up on another phone before, the setup page
offers to restore it from the backup in AWS (the dash, layouts, engine link and adapter, GPS and limits).
Run rallydash-cloud's `setup-layout-library.ps1` once so the cars may keep backups. To run setup again, hold the dashboard →
*Set up this car again, or restore it*.

## Stages on the trip meter

Before the event: trip meter → tap the stage name (or Set → Stages…) → **Edit the list**, and fill in each
stage's name, length and bogey time, or paste lines like `SS1 Chipping, 7.42, 8:45`. On the day: check the
stage shown is the one you're about to do, tap **Arm** at the start line, and go. The timer starts as you move
off (from the minute if you go within 10 s of it), shows the distance to the finish and how you're doing
against bogey pace. Near the stage length it prompts the navigator (and beeps); it never stops by itself: the
navigator presses **Finish** at the flying finish board, and it moves on to the next stage. **Start now** starts it
by hand.

## OBD-II adapters (other cars)

For a car without the Speeduino, plug a Bluetooth ELM327 adapter into the OBD-II port (under the dash, driver's
side) and choose Settings → Engine link → **OBD-II adapter (ELM327)**.

- With the ignition on, tap **Find and pair an OBD-II adapter…** there, then yours in the list, then Save (2.29.0). It tries
  the usual PINs (1234 and 0000) by itself.
- **Classic Bluetooth adapters** (most cheap ones, Vgate iCar Pro "Bluetooth" version) are paired that way. Pairing in
  Android's Bluetooth settings works too.
- **Bluetooth LE adapters** (Vgate iCar Pro BLE, Veepeak BLE, ones sold for iPhone) are in the same list, and aren't
  paired. Don't pair them in Android.
- Close any other OBD app (Torque, Car Scanner): an adapter talks to one app at a time.
- Status page → Engine shows the adapter, the car's protocol and how many values it offers. Expect about
  5–10 readings a second; cars on older K-line protocols are slower.
- Autel MaxiAP AP200: works only with Autel's own app, so it is unlikely to work here.
- Test without a car: Engine link → **OBD-II simulator**.

## CAN bus (other ECUs, experimental)

For a car whose ECU sends its readings on a CAN bus. **Not yet tried with a real adapter and ECU**: check the readings against
the ECU's own software first. RallyDash only listens: it never sends anything to the car.

- **You need** a USB CAN adapter with "slcan" firmware (a CANable, or one that works like a Lawicel CANUSB) on an OTG cable,
  wired to the ECU's CAN high and CAN low. An adapter with candleLight (gs_usb) firmware won't work until it's changed to slcan.
- Settings → Engine link → **CAN bus**, then choose the ECU: **MaxxECU**, **Haltech** or **MegaSquirt**. The page says what to
  turn on in the ECU's own software.
- **Another ECU**: choose *Another ECU (my own list)* and fill in a row for each value from the maker's CAN table, or start
  from a ready-made list and change it. *Messages on the bus now* shows what's arriving.
- Test without a car: Engine link → **CAN bus simulator**.

## The settings page

Each area has its own card: Engine link, GPS, Motion sensors, Logging, AWS tracker, Log upload, Dashboard, Trip
meter and This device. A card shows how that area is doing; its **Settings** button opens just that area's
settings, with their own **Save**. The AWS tracker, Log upload and Motion cards have an On/Off switch that takes
effect straight away. Less-used options sit under *Advanced* in each card.

Changing settings from another device on the Wi-Fi asks for the admin PIN (set it in the This device card); the
device remembers it until the page is closed. On the controller itself no PIN is asked.

## The apps in Android Studio

The run configuration list next to the Run button has **controller**, **dash**, **trip** and **camera**.
`shared/` (the core, finding the controller, pairing, the fonts) and `display/` (what dash and trip share) are
libraries, not apps. Nothing to choose there.

## The admin PIN, and setting up

The controller's own screen shows whether the car is being tracked (with the switch for it), what's connected, and its
address. Everything else is set up from the **dash or trip tablet** (the RallyDash Dash or Trip app), or from a laptop or phone browser, on the car's Wi-Fi. No laptop is
needed: the tablets do it all.

1. **First start.** The controller's screen shows a 6-digit **setup code** (and its address, for a laptop). Its
   notification shows both too, if the screen is off. This is the only time the controller needs looking at.
2. **On the dash or trip tablet**, open RallyDash Dash or Trip. It finds the controller by itself. Give the tablet
   a name and type in the setup code.
   (From a laptop instead: open the address. **The browser warns once** that the connection isn't private. That's
   expected: the controller makes its own certificate, as nobody can issue one for a car's Wi-Fi address. The
   traffic is still encrypted. Continue (Chrome: *Advanced › Proceed*), then the name and the setup code.)
3. Choose the **admin PIN** (6 to 12 digits), twice. A **recovery code** (like `KC2X-SAZT-6MX4`) is shown once
   only: write it down or photograph it, and keep it with the car's paperwork.
4. **The setup.** The tablet asks *Set up this controller?*: *Set it up* goes through the car's registration code,
   engine data, GPS, the dashboard and the options. *Not now* leaves it in the tablet's menu. (A laptop goes
   straight into it.) The setup code stops working once the PIN is set; from then on, other devices pair with the PIN.

**The tablet's menu** (hold the dashboard for 2 s, or on the trip meter *SET* › *This tablet* › *Controller
settings, setup, address…*; or hold the black cover while the controller can't be found) has the controller's
**Settings and status**, **Set up a new car or restore…** (the setup again, or a car's saved setup; *Set up the controller…* until it's done),
**Dashboard design**, *End the run*, the controller's address and *Forgotten the admin PIN…*. The settings and
setup pages have *Back to the dashboard* (or trip meter). Changes need the admin PIN.

The RallyDash apps check the controller's key themselves: they note it the first time, and refuse a different one
afterwards (a display asks before trusting a new one; the camera says so and waits for **Pair again**). The
controller renews its certificate by itself every two years, keeping the same key, so nothing has to be re-trusted.

### Pairing

Nothing on the car's Wi-Fi can see or change anything until it is paired with the controller.

- **With the admin PIN** (the usual way): open RallyDash Dash or Trip on the tablet, or the controller's address
  in a browser, enter a name and the PIN. Done.
- **A new controller** (no PIN yet): with the setup code on its screen, as above.
- **Joining by itself** (2.16.0): the RallyDash Dash and Trip apps on the car's Wi-Fi join with no PIN for 15
  minutes after the controller starts, or after *Add a tablet* (its screen, or Settings › Pairing). A tablet that
  joined this way can't reset the admin PIN. Switch it off in Settings › Pairing › *Tablet options*.
- **Without the PIN**: *No PIN? Ask to be allowed instead* shows a 6-digit code. Allow it after checking the same
  code shows on the controller's notification or status page, or on a paired device (Settings › Pairing).
- The **camera phone** always asks with a code (see `CAMERA-PHONE.md`).

Settings › Pairing lists everything paired (with its type and when it was last seen), and **Remove** cuts one off
straight away. **Browser access** is on to start with; switch it off there to allow only the RallyDash apps.
Wrong PINs: after 5, the controller stops listening for a minute, then 2, 4… up to an hour.

### A forgotten PIN

The controller is usually hidden away, so nothing needs its screen:

- **With the recovery code**: on the pairing page, *Forgot the PIN?*, enter the code and a new PIN. You get a new
  recovery code (the old one stops working).
- **From the trip or dash tablet** (already paired, in RallyDash Trip or Dash): the menu ›
  *Forgotten the admin PIN…*, and enter a new one. It shows a new recovery code. This works only in the RallyDash
  app on a paired tablet, never from a browser.

Every PIN change is sent to the Rally Tracker as an `evt` of type `admin_pin`, so a change you didn't make shows up.

## The controller and the tablets

- **RallyDash Controller**: connects to the ECU and GPS, logs and uploads, and serves the screens. One per car.
  - A used mid-range phone is ideal. It needs a gyroscope, Bluetooth and USB OTG, and preferably a battery
    protection or 85% charge limit option.
  - Bolt it rigidly to the shell, near the middle of the car, for good motion data.
  - Its own screen shows only its status and address (see *The admin PIN, and setting up*).
- **RallyDash Dash** and **RallyDash Trip**: the controller's dashboard or trip meter full screen, with the screen
  kept on.
  - They find the controller on the car's Wi-Fi by themselves. To type its address instead, use the menu's
    *The controller's address…*.
  - The first time, enter the admin PIN to pair (or ask with a code). The name is filled in.
  - Whenever the controller doesn't answer, a black cover says so, instead of leaving frozen numbers on screen.
    Since 2.17.0 it also says what the tablet's Wi-Fi is doing (off, not on a network, or on one with its signal).
  - **Menu › Wi-Fi…** (2.17.0): the tablet's Wi-Fi (the network, signal, band, speed, its address) and whether the
    controller answers, live; *Choose a network* opens Android's Wi-Fi panel over the app (kiosk mode is unlocked
    for it, and comes back afterwards).
  - **The menu**: on Dash, hold the dashboard for 2 seconds. On Trip, *SET* › *This tablet* › *Controller settings,
    address…*. On either, hold the black cover when the controller can't be found. It has the controller's settings,
    End the run, the controller's address and *Forgotten the admin PIN…*.
  - Remote buttons (Bluetooth shutter buttons, keypads, pedals) are paired with the **trip tablet**, in *SET › Remote buttons ›
    Pair a Bluetooth remote…* (2.28.0) or Android's Bluetooth settings: the controller
    is hidden away with its screen off, and Android only passes key presses to the app on screen.

The rest of this section is about setting up the controller.

## Apps and updates, from the controller

The controller fetches the RallyDash apps its car has (from rallydash-cloud's APK bucket, whenever a new version is put
up on the account site's Admin page) and serves them on the car's Wi-Fi at `https://<controller>:8080/apps`.

- **RallyDash Dash and Trip**: they offer an update when they start, or menu › *Apps and updates…*.
- **A new tablet, or the camera phone**: open that address in its browser, pair with the admin PIN, *Download*, install.
- **The controller itself**: its screen shows *Update for this phone* › *Install it*. A new controller phone gets the
  app from the account's install link (Services › Apps to download: a QR code, or email the link to the phone).
- Android always asks to confirm an install, and the first time asks to allow RallyDash (or the browser) to install apps.

## The controller's hotspot instead of a router

The controller phone can be the car's Wi-Fi itself: turn on its **mobile hotspot** (with a SIM and data) and join
the tablets and the camera phone to it. They find the controller by themselves (the controller is the hotspot's
gateway, and it sends its beacon on the hotspot too), and it uses mobile data for RallyDash.

- An app can't switch the hotspot on (Android only lets its own settings do that), so on the controller:
  turn **off** *Turn off hotspot automatically* (or *Timeout*), and use a fixed hotspot name and password.
  Since 2.17.0 the controller's screen shows **Turn on the hotspot** whenever the phone is on neither a Wi-Fi
  network nor its hotspot, with a button that opens Android's hotspot page, and a **Hotspot** light.
- Most phones **don't turn the hotspot back on after a restart**. The controller then shows a notification,
  **Hotspot off: tap to turn it on**, that opens the same page (after a minute, in case it's joining a network).
  On a Samsung, *Auto Hotspot* may do it by itself. A router wired to the car's 12 V comes back by itself.
- Put the hotspot's name and password under **Add a tablet** on the controller's screen (or Settings › Pairing ›
  Tablet options), so it shows a QR code that joins a tablet to it.
- Some phones can keep the hotspot on **while joined to a Wi-Fi router** (Samsung: *Wi-Fi sharing*), which
  gives the tablets the router's internet; others turn the hotspot off when they join one.
- A router with a roof antenna holds a mobile signal better than a phone inside the cage, especially in forest
  stages. Tracking and log upload queue up when there is no signal either way.

## First run (the controller)

1. **Pair the HC-05.** With the ECU powered, use *Find and pair a Bluetooth module…* in the setup or Settings › Engine link
   (2.29.0). Android's Bluetooth settings work too; the PIN is usually 1234.
2. **Open RallyDash Controller.** Allow Location ("While using the app"), Nearby devices and
   Notifications. Its screen shows the address and a setup code.
3. **On the dash or trip tablet** (or a laptop at that address), enter the setup code, set the admin PIN (note the
   recovery code), and go through the setup:
   - Engine link: set the connection to *Bluetooth module*. Pick the HC-05, or leave the first option, which uses the first HC-05 / HC-06 paired.
     For a USB adapter, choose *USB serial adapter*, plug it in and tap *OK* when Android asks.
   - The car: its registration code from account.rally-tracker.co.uk (setup step 1, or AWS tracker card › Settings ›
     Register). Or its `Secrets-<car>.h` file, then delete the file.
   - The status cards at the top show the engine link, GPS, AWS and logging, with the reason when something is wrong.
     The live log at the bottom shows what the app is doing.
4. **External GPS (optional).** In the settings (the tablet's menu › Settings, or the laptop) › GPS, choose *USB GPS receiver* or *Bluetooth GPS receiver*:
   - **USB** (for example the Pi's receiver): plug it in with an OTG cable and tap *OK* when Android asks.
     The speed (baud) is found by itself. To use the ECU's USB adapter as well, use a small OTG hub, ideally one
     with power pass-through so the tablet charges. The app tells the two apart because the GPS talks without
     being asked. If it ever picks the wrong one, choose each by name under *USB adapter* and *USB receiver*.
   - **Bluetooth**: *Find and pair a GPS receiver…*, then Save.
     It can share Bluetooth with the HC-05.
   - The GPS card at the top shows the receiver and its fixes a second. However fast it is, AWS gets one message a
     second (*Messages a second* in the AWS tracker card), with the fixes in between in each message.
5. **Motion sensors.** Mount the controller firmly. It calibrates itself: it levels whenever the car is stopped,
   and learns which way is forward from the GPS as you speed up and slow down on straights (a few minutes of
   normal driving). If the phone moves in its holder, the next stop levels it again. The Motion card says where
   it has got to. To do it by hand instead, press **Calibrate**: keep the car still and level for 3 seconds, then
   brake firmly in a straight line to a stop, from about 20 mph.

   The card shows the live g and yaw. A left-hand bend gives positive cornering g and yaw, and braking gives
   negative accel/brake.
6. **Log upload (optional).** In PowerShell, in the rallydash-cloud folder, run `powershell -ExecutionPolicy Bypass -File .\setup-log-upload.ps1`.
   It creates:
   - a private bucket;
   - a role that can only put logs in it;
   - the IoT role alias and policy for your thing's certificate.

   It uses your `rallytracker` profile and eu-west-1. Copy the four values it prints into the Log upload card's
   **Settings**, press **Save**, and turn on the card's switch. The Log upload card should go to OK within a minute.
7. **Battery.** Go to Android Settings › Apps › RallyDash › Battery and choose *Unrestricted*.
   Otherwise some tablets stop it in the background.

To try everything at home without the car, set the Engine link to *Simulator* and the GPS to *Simulated drive*:
a pretend car laps a 3.4 km loop, so the dashboard, trip meter, logs, AWS tracker and log upload all get data
indoors.

**The gear.** If the ECU doesn't send the gear, RallyDash can work it out from the rpm and speed. It has to learn the car's
gears once: Settings › **Gears** › **Calibrate**, on a clear, flat road with a passenger working the page. Start from a
standstill and hold each gear steady for about 3 seconds at 2,500 rpm or more, from 1st up to top. Do it again after changing
the gearbox, the final drive or the tyre size.

The engine simulator alone: set the connection to *Simulator*. The made-up engine goes through the gears every 36 seconds.

## In the car

- The app keeps running with the screen off or another app in front. A notification shows the engine, GPS and AWS state and the trip meter's address.
  Its **Stop** button ends it, as does **Shut down RallyDash** at the bottom of the controller's own screen.
- **The navigator's phone:** join the car's Wi-Fi and open `http://<tablet address>:8090`.
  The address is on the dashboard's Wi-Fi light and in the notification.
  Give the tablet a fixed address (DHCP reservation) in the router so it never changes. Then add the page to the phone's home screen.
- **Settings from another device:** `http://<tablet address>:8080/settings`. Changing settings from another device needs the admin PIN.
  With no PIN set, settings can only be changed on the tablet itself.
- **Runs:** `http://<tablet address>:8080/logs`, in a laptop's browser, shows each run on a map with graphs, and downloads it as one zip.
  *Save this page to use at home* gives you a copy of the page that opens those zips without the car. The files are also on the tablet in
  `Android/data/uk.co.rallytracker.dash/files/logs` (reachable from a PC over USB).
- **Client ID:** the tablet connects to AWS as `rally_tracker-tablet`, so it doesn't clash with the Pi or the ESP32.
  If AWS shows *connecting* and never *connected*, the thing's IoT policy may only allow certain client IDs.
  In that case, add `rally_tracker-tablet` to the policy's `iot:Connect` resource.
- **Logs in S3:** `s3://<bucket>/rallydash/<thing>/<run>/engine-0001.csv.gz, engine-0002…, gps-0001…, motion-0001…, stage-0001…`.
  Each part holds the lines that were new since the last one. Joined in order, the parts are the whole CSV, and
  gzip files can simply be concatenated. The `g` tracker field (on by default for new set-ups) puts the peak g and
  yaw since the last message into DynamoDB with each position.
- **Upload rate:** one message per GPS fix, unless *At most one message every* is set. Most tablets give 1 fix a second and external receivers often 5–10.
  The dashboard and the logs get 10 Hz from the ECU either way.

## Where this meets rallydash-cloud

The two projects share only these. Change them in step, and note it in both changelogs.

| | Defined in rallydash-cloud | Here |
|---|---|---|
| Registering: `POST https://account.rally-tracker.co.uk/api/car/register` | `REGISTRATION.md` | `Registration.java` (`DEFAULT_URL`), the setup page's step 1 |
| A car's identity (thing `veh-<guid>`, topic `RALLY/LOC/<thing>`) | `registration/`, `new-vehicle.ps1` | the tracker; car files (`Certs.java`) |
| Tracking messages | the *RallyDash data reference* doc | the tracker |
| Log upload (bucket `rallydash-logs-<account>`, role alias `rallydash-logs`) | `setup-log-upload.ps1` | the uploader |
| Layout library and backups | `setup-layout-library.ps1` | settings and setup |

## What is where

| | |
|---|---|
| `shared/src/main/java/.../core/` | Everything that isn't Android-specific: Speeduino decoding, the link, logging, tracker (MQTT over TLS, offline queue), trip meter, web server, pairing, the camera engine and overlay. Plain Java. |
| `shared/src/main/java/.../net/` | Finding the controller on the car's Wi-Fi. |
| `shared/src/main/assets/web/` | The pairing page and the fonts. |
| `controller/src/main/java/.../dash/` | RallyDash Controller's Android parts: service, Bluetooth and USB links, GPS, its status screen. |
| `controller/src/main/assets/web/` | The pages it serves: `home.html` (its own screen), `dashboard.html` (from pidash), `trip.html` (from pitrip), `settings.html`, `setup.html`, `design.html`. |
| `display/` | What RallyDash Dash and Trip share: `DisplayActivity` (the page full screen, pairing, the key, the menu, remote buttons). |
| `dash/`, `trip/` | The two tablet apps: a manifest and an icon each. |
| `camera/` | RallyDash Camera: its service, the USB webcam, streaming, and `camera.html` (its control page). |
| `devtest/` | Tests that run on a computer (Linux or WSL): `devtest/run_tests.sh`. |

## Tests

`devtest/run_tests.sh` checks the app's core against what the Pi programs produced, saved in `devtest/fixtures/`. On
Linux or WSL it needs Java 17, python3 with botocore, openssl and mosquitto (on Ubuntu:
`sudo apt install openjdk-17-jdk-headless python3-botocore openssl mosquitto`). `run_tests.sh --fixtures` makes the saved
results again; only that needs the pidash, pitrack and pitrip folders next to this one.
- It decodes 120 ECU frames and compares each with pidash's decoding.
- It builds 40 AWS messages and checks each matches pitrack's character for character.
- It drives a 600-fix route and checks the distance matches pitrip's.
- It reads 62 GPS sentences and checks the fixes match pitrack's.
- It finds a simulated USB receiver's baud rate and reads it at 10 fixes a second.
- It calibrates the motion sensors on a device mounted at an odd angle, with gyro bias, and checks that
  braking, a left bend and a bump come out right.
- It uploads logs through stand-ins for the IoT credentials provider and S3. The stand-in S3 checks every
  signature with botocore, the AWS SDK's own signer.
- It checks the offline queue across a power cut and the settings.
- It sends to a local broker that wants client certificates, as AWS IoT does.

It also compiles the Android parts against stand-ins for Android's classes.

These parts are only checked on a real tablet:
- the Bluetooth and USB links;
- the tablet's GPS and real external receivers;
- the real motion sensors, the controller beacon and the display's cover;
- the real AWS credentials provider and S3.
- the notification and permissions.
