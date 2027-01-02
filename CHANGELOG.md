# Changelog

## 2.29.1

**A clearer menu on the Dash and Trip tablets.** "Settings" and "Set up the controller" looked like the same thing.

- **Settings and status** is at the top: for checking or changing one thing.
- **Set up a new car or restore…** is now at the bottom: the step-by-step setup, for a new car or a replacement phone. Until a
  controller's setup has been finished it's still called **Set up the controller…**, and is at the top.
- On Trip, **Pair a Bluetooth remote…** and **Wi-Fi…** have moved up, above the things needed less often. Wi-Fi has on Dash too.
- The pages themselves are as they were.

To deploy: publish the apps. Nothing is needed in RallyDash Cloud.

## 2.29.0

**Find and pair the car's Bluetooth adapter from RallyDash**, without Android's Bluetooth settings on the controller phone.

- In **Settings › Engine link** and in the setup: **Find and pair an OBD-II adapter…** (or the Bluetooth module, or the GPS
  receiver). Tap yours in the list, then Save. It works from a tablet or laptop too, so a controller hidden in the car
  can stay there.
- It tries the usual PINs, 1234 and 0000, by itself. If neither works, it asks for the adapter's own.
- Bluetooth LE adapters are in the same list. They don't need pairing, so one tap chooses them.
- The likely ones show first, by name. Anything else nearby is under **Show the other…**.
- While it searches or pairs, an engine or GPS link that isn't connected waits, as its tries would stop the search.
- Android may still ask on the phone's own screen for the few adapters without a PIN: the page says so. Bluetooth itself must
  be on, and RallyDash allowed to use it (**Nearby devices**): the page says if not.
- Changing these still needs the admin PIN, as for any setting.

To deploy: publish the apps. Nothing is needed in RallyDash Cloud. **Not yet tried with a real adapter.**

## 2.28.0

**Pair a Bluetooth remote from the Trip app**, without looking for Android's Bluetooth settings.

- On the trip tablet: **SET › Remote buttons › Pair a Bluetooth remote…** (also in the menu, which works without the
  controller). Put the remote in pairing mode, tap it in the list, and tap Pair if Android asks.
- It then shows each button as you press it, so you know straight away whether the remote is a kind RallyDash can use. It
  says so if the remote only acts as a mouse or a finger on the screen.
- What each button does is chosen as before, on the same Remote buttons screen.
- The first time, Android asks to allow **Nearby devices**. On Android 11 it asks for **Location** instead, which must also be
  switched on to search: that's Android's rule, and the app doesn't use where the tablet is.
- Android doesn't let an app connect or forget a remote, only pair it. It normally connects by itself. If it doesn't,
  **Android's Bluetooth…** is a button in the same box.
- In kiosk mode the screen is unlocked while the remote pairs, as Android may have a question to show, then locked again.
  Android's own Bluetooth page asks for the PIN in the locked-down kind.

To deploy: publish the apps, and update both the controller and the trip tablet. Nothing is needed in RallyDash Cloud. **Not yet
tried with a real remote.**

## 2.27.3

**Braking and cornering are measured the right way round much sooner, and runs end when the drive does.** Both came from
looking at a real 15-mile drive.

- **Which way is forward.** The controller works out which way its phone points in the car. It learned that from braking and
  speeding up only. On the real drive the phone had been put back a quarter turn round, and it took 1½ minutes to notice, then
  was about 20 degrees out until 9 minutes. It now learns from bends as well. On the same drive it's right in under a minute,
  and it corrects smaller errors.
- **Your older runs too.** The Runs page works out braking and cornering again from the raw readings, and says so when that
  made a difference. For runs you've already downloaded, press **Save this page to use at home** again for the new page. The
  files themselves aren't changed.
- **Runs end 5 minutes after you park**, as they should. A parked phone's GPS jumping about kept that drive's run going for
  another half an hour, as it drifted at up to 10 mph for 8 seconds at a time. To start a run, or keep one going, the car must
  now do 5 mph for 10 seconds, or 10 mph for 3 seconds (with your own **Moving above** speed, that and twice that). The GPS
  readings from before a run starts are still kept.

To deploy: publish the apps. Nothing is needed in RallyDash Cloud. Tried on the real drive's readings on a computer. **Not yet
tried in the car.**

## 2.27.2

**A parked car no longer records runs of nothing.**

- With no engine data, one GPS reading of 5 mph started a run. A parked phone's GPS can jump that much for a moment, and each
  jump made a 5-minute run, filling the list and the space. The car must now be moving for 3 seconds.
- The GPS readings from those 3 seconds are kept, and go in the run. The motion sensors start 3 seconds later than before.
- With engine data, nothing changes: recording starts as soon as the engine runs.
- The speed is still yours to choose: Settings, **Moving above (mph)**.

To deploy: publish the apps. Nothing is needed in RallyDash Cloud. **Not yet tried on a real drive.**

## 2.27.1

**Fixed: Download run stopped straight away with "Check internet connection".**

- It wasn't your internet. The controller has its own certificate, which the browser warns you about once. The way the
  download links were written made the browser check it again, refuse it, and stop before anything was sent. The links on
  the Runs page are now plain ones, which use the connection you've already accepted.
- The same fault is fixed in **Save this page to use at home**, the separate files on the Runs page, and **Download CSV** on
  the trip meter.

To deploy: publish the apps. Nothing is needed in RallyDash Cloud. The fault and the fix were both tried in a browser on a
computer, with a certificate like the controller's.

## 2.27.0

**See your runs on a map, and download each one in one go.** There's a new Runs page. In a laptop's browser on the car's
Wi-Fi, open Settings, then **Runs**.

- **Download run** gives one zip with everything from that run: GPS, motion, engine and stage timer, and a note of what the
  columns mean. The separate files are still there, under each run.
- **View** shows the route on a map, coloured by speed, by braking and accelerating, or by cornering.
- **Graphs** of speed, braking and accelerating, cornering, bumps and turning, with rpm and throttle if there's engine data.
  Drag across one to zoom in. Point at a graph and the map shows where the car was, and the other way round.
- **Grip used** shows how hard the car was braked and cornered at the same time.
- **The main figures** (distance, top and average speed, hardest braking and cornering, biggest bump) are for whatever part
  you're looking at. If you used the stage timer, you can go straight to a stage.
- **At home, without the car:** press **Save this page to use at home** once. Open that file on your computer, and give it the
  runs you downloaded. They stay on your computer. It shows the route without the street map, as OpenStreetMap doesn't
  allow its map in a page saved on a computer.
- On the controller, the street map needs internet, and asks OpenStreetMap for the area shown. You can switch it off.
- Motion readings from while the phone was handled or out of place are left out.
- **Fixed:** asking for a long log through the RallyDash website read all of it into the phone's memory before refusing it as
  too big. It now stops early.

To deploy: publish the apps. Nothing is needed in RallyDash Cloud. Tried on a computer with made-up runs, up to 2 hours long.
**Not yet tried with a real drive, or with a real phone sending the files.**

## 2.26.1

**Fixed: the controller could stop tracking once the car was parked.**

- After 5 minutes parked with the engine off, the run's logs are closed. Two parts of the app could then wait for each other
  for ever: the logging and the motion sensors. The app looked as if it was running, but **GPS and tracking had stopped, and
  the controller's screen didn't answer**, until the app was closed and opened again. It didn't happen every time.
- Settings changes can no longer hold up tracking or the screens either.

**The controller looks after itself better:**

- **If its screen freezes, or Android closes it to save memory, it starts again by itself** in under a minute. Tracking isn't
  touched. Before, Android closing the screen's page closed the whole app.
- **If the web server that the tablets use has an error, it carries on.** Before, it stopped until the app was restarted.
- **A history of troubles**, kept when the app closes: gaps in tracking, restarts, and anything stuck. It's at the bottom of
  Settings (*History*), and in `app-health.txt` next to the logs.

To deploy: publish the apps. Nothing is needed in RallyDash Cloud. The parking fault was made to happen on a computer, and
doesn't now. **The screen starting itself again hasn't been tried on a real phone yet.**

## 2.26.0

**The gear on the dashboard, for a car whose ECU doesn't say which gear it's in.**

- RallyDash works the gear out from the engine's rpm and the car's speed. In any one gear, those two always go up and down
  together, so each gear can be told from the others.
- **It learns your car's gears once.** In Settings, find **Gears** and press **Calibrate**. Start from a standstill on a clear,
  flat road, then hold each gear steady for about 3 seconds at 2,500 rpm or more, from 1st up to top. It goes on to the next
  gear by itself. Have a passenger work the page. *Undo the last gear* takes one back.
- **It uses the ECU's own speed if there is one, or else the GPS.** You can choose which.
- **It never guesses.** With the clutch down, in neutral, with the wheels spinning or nearly stopped, it shows a dash. It can't
  tell neutral from a dipped clutch, so it doesn't show N.
- The gear also goes in the engine log and on the camera's picture, and the calibration is kept in the car's backup.
- Until you calibrate, nothing changes: the dashboard shows the ECU's own gear, if it sends one. **Forget** goes back to that.
- For Claude Code: the tests now run in Ubuntu on WSL 1, not Docker (`CLAUDE.md`).

To deploy: publish the apps. Nothing is needed in RallyDash Cloud. **Not yet tried in a real car**: after calibrating, check
the gear shown against the one you're in, above all just after a gear change and under hard acceleration.

## 2.25.0

**A Shut down button on the controller's own screen.**

- **Shut down RallyDash** is at the very bottom of the controller app's screen, away from everything else. It asks "are you
  sure?" first.
- It stops the dashboard, trip meter, logging and tracking, saves the log so far, tells RallyDash the app was closed, and
  closes the app. To start again, open RallyDash Controller on the phone.
- It's only on the phone itself, not in a browser, as only the phone can start it again.
- **Fixed: the notification's *Stop* button left the app's screen open**, saying it had lost touch. It now closes it.
- Shutting down also clears the "Hotspot off" notification, which used to stay behind.
- **All four apps now need Android 11 or newer** (it was Android 8). On Android 8.1 the controller's pages didn't load at all.
  A device on an older Android keeps the version it has: this one won't install on it.

To deploy: publish the apps. The website says which Android is needed: RallyDash Cloud 1.48.1.

## 2.24.0

**Every screen says which version it is.**

- **Trip meter:** press *Set*. The top line gives this tablet's app and the controller, for example
  *This tablet 2.24.0 · Controller 2.24.0*. It said "pitrip android" before, at the very bottom.
- **Dashboard:** the bottom line gives the same for the first 10 seconds after it opens, then goes back to the lights and
  buttons.
- In a web browser only the controller's version is shown, as there's no app. The controller's own screen and the camera's
  already gave theirs.
- **Fixed: an open trip meter kept its old screen after the controller was updated**, until it was closed and opened again. It
  now loads the new one by itself, as the dashboard does. This starts with the update after this one: for this one, close
  the trip meter and open it again.

To deploy: publish the apps. Nothing is needed in RallyDash Cloud.

## 2.23.1

**The trip meter's Settings show how things are set now.**

- **Units and screen:** *km* and *Miles* are now two buttons side by side, with the one in use lit. *Day* and *Night* are the
  same. Before, one button switched between them and didn't say which was on.
- **Done stays in view** at the bottom of Settings, Functions and Remote buttons, so there's no scrolling down to find it.

To deploy: publish the apps. Nothing is needed in RallyDash Cloud.

## 2.23.0

**CAN bus, as another way to get engine data** (experimental). It's for cars whose ECU sends its readings on a CAN bus, through
a USB CAN adapter on the controller phone. The gauges, alarms, logs and tracking then work as they do now. A Speeduino or
OBD-II car carries on exactly as before.

- **It only listens.** RallyDash never sends anything on the car's CAN bus, and won't use an adapter that can't just listen.
- **Ready-made lists for MaxxECU, Haltech and MegaSquirt.** CAN is a standard way to send messages, but each make of ECU puts
  different things in them. MaxxECU's list leaves out oil and fuel pressure, as MaxxECU doesn't say how they're measured.
- **Any other ECU: your own list.** In Settings, fill in which message holds each value, or start from a ready-made list and
  change it. The page also shows the messages arriving now.
- **A CAN bus simulator**, to see it on the dash without any hardware.
- A value whose message stops arriving goes blank, rather than showing its last reading.

**Fixed: "are you sure?" questions on the controller's own screen.** The app never showed them, so buttons such as deleting a
layout or clearing the calibration did nothing there. (They worked from a tablet or a laptop.)

To deploy: publish the apps; nothing is needed in RallyDash Cloud. To try it: Settings, Engine link, **CAN bus simulator**, and
look at the dashboard; then change it back. **Not yet tried with a real adapter and ECU**: until it has been, check every
reading against the ECU's own software.

## 2.22.0

**The controller's own screen is simpler, and says plainly whether the car is being tracked.**

- **Tracking is at the top, with one big word** in a coloured box: *Sending* (green), *Starting* or *No GPS signal*
  (yellow), *Not connected* (red) or *Off*. It only says *Sending* when RallyDash has confirmed that it received a
  position in the last few seconds. Before, it said *Being sent* whenever tracking was switched on, even with no signal.
- **When there's no internet**, it says how many updates the phone is keeping to send later.
- **An Off / On switch replaces the stop and start button.** The lit half is how it's set now.
- **Turning tracking off works from this screen.** The old Stop button asked "are you sure?" in a pop-up box, which the
  app never showed, so nothing happened. It now asks on the page itself.
- **What's connected is in words**: RallyDash, GPS, engine data, Wi-Fi or hotspot, and camera.
- The rest (settings and set-up, adding a tablet, services, about) is folded away: press a line to open it. *End the
  run* only shows during a run.
- If the screen loses touch with the app behind it, it says so rather than going on showing the last answer.

To deploy: publish the apps. Nothing is needed in RallyDash Cloud. To try it on the phone: turn tracking off and on, then
turn mobile data off for a minute and back on, and check that it says *Not connected*, then *Sending*.

## 2.21.0

**The dashboard and the trip meter show the batteries of the car's devices**: the controller phone, the tablets and the
camera phones, each with its charge and a lightning bolt while it's plugged in.

- **A low battery turns red and comes first**: at 20% or less, or at 10% or less even while charging, as a weak car
  charger can say it's charging while the battery still runs down.
- Only devices connected now are shown. A tablet with both apps on it is shown once, and two cameras are *Cam 1* and
  *Cam 2*.
- On the dashboard they're on a line above the speed and gear, or beside the speed with twelve gauges. On the trip meter
  they're beside the *Intermediate* heading.

To deploy: publish the apps. A tablet or camera shows its battery once its own app has updated too. Not yet tried on real
devices: check that each one's percentage matches what the device itself says, and that the bolt goes when it's unplugged.

## 2.20.0

**The logs now record what stage analysis will need** (with RallyDash Cloud 1.47.0). Nothing looks different in the
car. Anything not recorded on the first real drive can't be added afterwards, so this comes before the analysis itself.

- **A stage log for each run**, next to the engine, GPS and motion logs. It has a line each time the stage timer is
  armed, started, finished or cleared, or the stage's name or length is changed while it's in use. If the stage was
  armed before the run began, or a new run begins in the middle of a stage, the new log says so at its start.
- It's uploaded with the others (`stage-0001.csv.gz`), listed on the Logs page to download, and cleared out with its run.
- **The motion log says when the phone was properly mounted**: a new last column, `mounted`, is 0 while the phone is
  being handled or has moved in its holder. Those readings can then be left out.

To deploy: publish the apps. RallyDash Cloud 1.47.0 isn't needed first: the log bucket already takes the new file.
Then try a short drive with a stage armed, started and finished, and check that the run has all four logs. Look at
Settings for how many motion readings a second the phone really gives (it should be about 100).

## 2.19.0

- **Set-up: press any step in the bar at the top** (*1 Car*, *2 Engine data*...) to go straight to it, as well as Back
  and Next. If you've changed something without pressing its *Use* button, it asks before leaving it.
- **The website reaches the controller more reliably.** It was intermittent for two reasons, both fixed:
  - The Settings page asked the car for everything every second, without waiting for the last answer. From the website
    that swamped the car's mobile internet. It now waits for each answer, and asks less often from the website.
  - When the phone's mobile connection died quietly, the controller could go on believing it was connected for minutes.
    It now checks, and reconnects within about half a minute.
- **When the controller doesn't answer, the page says so**, and how old the settings shown are, and keeps trying. The
  Set-up page waits for its first answer rather than coming up blank.
- **While the car is off, the website shows its settings** as last saved to AWS (RallyDash Cloud 1.46.0).
- Settings › Online tracking says how many times the connection has been lost, and why the last time.

To deploy: publish the apps, and RallyDash Cloud 1.46.0.

## 2.18.1

- **Settings › Pairing shows what's connected now.** It used to say *10 paired*, which looked like ten devices connected.
  It was every tablet, phone and browser ever paired, as nothing cleared the old ones. The number is now what is
  connected at this moment. The rest are folded away under *Paired before, not connected now*, with when each was
  last used, and **Remove all of these** clears them in one go.
- **A tablet that's paired again replaces its old entry**, instead of adding another (reinstalled, for example). This
  is for RallyDash Dash and Trip. Entries from before this version have to be removed once by hand.
- **Adding a tablet is clearer.** *Add tablets for 15 minutes* is now **Add a tablet**. The page says what to do next:
  open RallyDash Dash or Trip on the tablet, and it connects by itself with no PIN. The controller still stops taking
  new tablets after 15 minutes, for safety, but there's no countdown to puzzle over. The button is hidden while it's
  already ready for one. *Tablets and Wi-Fi* is now *Tablet options*.
- **AWS and video addresses are gone from the pages**: the server, client ID, log bucket, the live video address and
  their settings, and from the messages and the log. The controller doesn't send them, so they aren't just hidden.
  Only RallyDash's admin gets them, for diagnostics: signed in on the website with two-factor on, managing their own
  car. There they're marked *(admin)*. Your own video server's address, if you typed one in, stays in Settings › Live
  video.

To deploy: publish the apps, and RallyDash Cloud 1.45.1 for the admin's view and the website's list.

## 2.18.0

**Camera recordings upload to your RallyDash account** (with RallyDash Cloud 1.45.0).

- **RallyDash Camera › Upload recordings:** join a Wi-Fi with its own broadband, such as at home, and press **Upload on
  this Wi-Fi**. Finished recordings then go to the account site (My cars › Recordings) whenever the camera phone is on
  that Wi-Fi, and either charging or over 50%. **Upload now** doesn't wait for the battery.
- **Never on the car's Wi-Fi.** Every car's Wi-Fi is mobile data, and Android can't be relied on to know. So nothing is
  uploaded until you choose a network, only that one is used, the car's own is refused, and the upload is tied to the
  Wi-Fi so Android can't move it to mobile data. Android asks for **Location** when you choose: it won't name a Wi-Fi
  without it. RallyDash Camera doesn't read where the phone is.
- **Recording starts only when someone switches it on:** the REC button on the Dash or Trip, the controller's Settings ›
  Live video, or the camera's own page. It used to come back on by itself if it was left on. Now it carries on after
  a break of up to 30 minutes (a power cut), and after longer it's off until switched on. A backup doesn't switch it on.
- **To the right car.** Each recording belongs to the car it was filmed in, even if the phone has moved to another car
  since. If that can't be known for certain, it isn't uploaded.
- When space runs low, uploaded recordings are deleted first, then the oldest of the rest.
- A recording cut off by a power cut is marked damaged, and stays on the phone. So do recordings from before this
  version.
- The camera phone holds no AWS keys: the controller passes it the car's upload key, and the account service gives it
  a link for one file at a time.

To deploy: RallyDash Cloud 1.45.0 first, then publish the apps. The controller and the camera both need this version.

## 2.17.1

- **The tests run without the Raspberry Pi programs.** Nothing changes in the apps. `devtest/run_tests.sh` compares
  with the results saved in `devtest/fixtures/`, so the pidash, pitrack and pitrip folders aren't needed. With those
  folders there, `run_tests.sh --fixtures` makes the saved results again.
- The tests make their own throwaway certificates (`devtest/make_pki.sh`), and run whatever language the computer is
  set to. Every comparison is still made: 716 checks, 0 failed, on Ubuntu 20.04 and 24.04.

## 2.17.0

- **The controller's hotspot.** Android doesn't let apps switch it on, so the controller helps: its screen shows
  **Turn on the hotspot** when the phone is on neither a Wi-Fi network nor its hotspot, with a button that opens
  Android's hotspot page and what to set there. After a restart with the hotspot off, a notification (**Hotspot
  off: tap to turn it on**) opens the same page. A **Hotspot** light joins the others when the hotspot is the car's
  Wi-Fi. The car's Wi-Fi name and password can be entered on the controller's screen, for the tablets' QR code.
- **Wi-Fi on the Dash and Trip tablets.** Menu › **Wi-Fi…** shows the tablet's Wi-Fi (on, the network, signal,
  band, speed, its address) and whether the controller answers, live, and **Choose a network** opens Android's
  Wi-Fi panel over the app (kiosk mode is unlocked for it, and back afterwards). The device-owner kind can also
  join a network by name. The black cover says what the Wi-Fi is doing when the controller can't be found.

## 2.16.0

- **Tablets join by themselves.** RallyDash Dash and Trip on the car's Wi-Fi join the controller without the admin
  PIN for 15 minutes after it starts, or after **Add tablets** (on the controller's screen, or Settings › Pairing).
  Only the RallyDash tablet apps can, and a tablet that joined this way can't reset the admin PIN. A new
  controller's first tablet joins too, then sets the PIN.
- **Add a tablet** on the controller's screen: a QR code that joins the car's Wi-Fi (once its name and password
  are in Settings › Pairing › Tablets and Wi-Fi) and one for the apps, with how long tablets can still join.
- **Simple kiosk mode**, with no computer or device owner: a tablet that joins becomes the car's screen by itself
  (Android asks once to make it the home app, and to pin it). It starts with the tablet, Home comes back to it,
  and it's unpinned for an update's install and pinned again afterwards. Menu › Kiosk mode turns it off. Settings
  › Pairing can stop tablets becoming kiosks. The locked-down kind (2.15.0) is still there for device owners.
- The pairing page says it's joining, rather than asking for the PIN, while a tablet joins.

## 2.15.0

- **Kiosk mode for the Dash and Trip tablets** (see KIOSK.md). The app becomes the tablet's home screen: it starts
  when the tablet is switched on and can't be left by accident (Android's lock task mode: no status bar, Home or
  recent-apps buttons; the power menu still works). No lock screen, the screen stays on while charging, Android's
  own updates wait, and the app's updates from the controller install without asking (never mid-stage) and the
  screen comes back by itself.
- It needs the app to be the tablet's device owner, set once with one adb command on a freshly reset tablet with
  no accounts. The menu shows the command, and walks through the rest.
- Menu › **Kiosk mode…**, behind a kiosk PIN: Android's settings (unlocked until you come back), joining a Wi-Fi
  network from the app, turning kiosk mode off, and stopping being the device owner.
- Nothing changes on a tablet where the app isn't the device owner.

## 2.14.2

- **The Dash and Trip apps stay paired** when the controller turns up at a different address, which is what made
  them ask for the admin PIN again (after an update or a restart): a phone's hotspot can change its addresses each
  time it's turned on, and the pairing was a cookie that belonged to the old address. The tablet now keeps its
  pairing key with the controller's own key and puts it back for wherever the controller is found. It's still only
  given to the controller it was paired with (its key is checked first), and *Trust the new controller* still pairs
  afresh. Updating the controller app, or the Dash or Trip app itself, keeps the pairing.
- Needs pairing once more after installing 2.14.2 only if the tablet has already lost it.

## 2.14.1

- **Clear** on the trip meter's main screen, beside Arm, Start now and Finish: hold it to put the stage timer back to
  zero (the stage stays chosen). It's greyed out when there's nothing to clear. *Reset timer* and *Hold: clear stage*
  are gone from Settings; clearing the stage as well (no stage chosen) is still in Stages.

## 2.14.0

**Pacenotes** (the new Pacenotes service, with RallyDash Cloud 1.38.0; it goes with the Trip meter). Recce only.

- **Notes** on the trip meter's top bar (with the service) opens *Pacenotes*: on the trip tablet, the controller's
  own screen, and from the account site (Manage controller › Pacenotes).
- **Record recce**: at the start line, choose the stage (from the stage list, or a new one), Record, drive it, Stop
  at the finish. It refuses with the stage timer running. The notes are drafted from:
  - how the car turned: the yaw rate from the motion sensors (or, without them, the change of GPS course), over the
    speed, which gives each corner's radius along the road;
  - each corner's tightest radius graded **1 (slowest) to 6**, flat beyond; hairpins and squares; long, very long,
    tightens, opens; one bend straight into another split ("R hairpin into R4 tightens");
  - distances between calls from where each ends and the next begins: into, and, 30, 50, 150, 200…;
  - crests and jumps where the car went light (the motion sensors).
- **Check pass**: on the next pass the notes follow the distance, the one coming up highlighted, with ±10 m to line
  it up. Tap a note to correct it: left/right, grade, hairpin/square/flat, long, tightens, opens, don't cut, cut,
  narrows, bumps, slippy, caution, double caution, into/and/distance, words, where it starts and ends; add or delete
  notes. Save keeps them (edited notes are marked; recording the stage again asks before replacing them).
- **Print**: the stage's pacenote book, two columns, large type.
- **Corner scale**: the radius for each grade can be changed; *Re-grade* grades a stage again from what was
  measured (each note keeps its tightest radius, angle and length).
- Kept in pacenotes.json on the controller.

## 2.13.0

**Trip meter: the functions of a Terratrip 303 Plus V4** (alongside what it already had: total and intermediate,
zero, undo, freeze, ±10 m, set, count down to an instruction, calibrate, the stage timer and time controls).

- **Fn** (top bar) opens *Functions*:
  - **Stopwatch**: start, stop, carry on, reset. Stopping it freezes the time of day too ("stopped at 14:32:07.4"),
    to check an official's time. The stage result also notes the time of day it finished.
  - **Countdown** timer: set (like 5:00), start, pause, reset; three beeps at zero.
  - **Regularity**: a target average speed; seconds late (+, too slow) or early (−, too fast) against it. A new
    target set on the way counts from that point (what's done so far is banked). Start now, from the stage start, or
    with every stage timer start. On the main screen: **seven lights** (slow red-yellow-yellow-green-yellow-yellow-red
    fast) and the seconds early or late; the steps for the lights adjustable (default 1, 3, 6 s).
  - **Performance timers**: on, then stop and go: 0-60, 0-100 and 0-a speed of your own (in the units shown), and
    braking from the highest of them back to a stop. A false start isn't recorded; the last 8 runs are kept. From GPS
    speed, so as precise as its fixes are frequent.
  - **Two calibrations** (say gravel and tarmac): switching counts from there on; what's done stays. Calibrate… and
    Set change the one in use; "CAL 2" shows on the intermediate while it's in use.
  - **Maximum speed** since the intermediate's zero (and a reset).
- The **Average** box on the main screen is now a **Function** box: tap it for average, maximum speed, stopwatch or
  countdown (the choice is kept on the tablet).
- **Remote buttons** can now also do: stopwatch start/stop, countdown start/pause, regularity start/stop, calibration 1/2.
- All of it is kept through restarts (trip.json).

## 2.12.0

- **RallyDash Camera updates itself from the controller**, as Dash and Trip do (nothing from the internet).
  - The camera phone asks the controller for a newer version soon after finding it, then every 15 minutes.
  - When there is one: a notification on the phone, "RallyDash Camera 2.x is ready: tap to install", and a banner
    on its control page with an **Install** button. Android asks on the phone to confirm (the first time it may
    want RallyDash Camera allowed to install apps). From another device's browser, the page says to install it on
    the phone.
- **Dash and Trip** ask the controller every 15 minutes as well as when the page opens, and never offer an update
  while a stage timer is running (the next check asks).

## 2.11.0

- **Camera buttons on the Dash and Trip screens**, only when the car has the Camera service:
  - **Cam**: live video on or off. It reads *Cam live* when a camera is streaming, *Cam …* while waiting for one.
  - **Rec**: recording on the camera phones on or off. It turns red (*● Rec*) while one is recording.
  - Both cameras follow the buttons (they set Settings › Live video for Camera 1 and Camera 2 together). With both
    off the cameras stay ready but neither stream nor record ("Off" is also in that list now).
  - A camera phone set to its own choice on its own page (not "As set on the car's controller") ignores them.

## 2.10.0

- **Two cameras per car** (with RallyDash Cloud 1.35.0; both included in the Camera service).
  - On each camera phone's page, *Stream › This is the car's*: **Camera 1** or **Camera 2** (say, the road ahead and
    in the car). Each streams to its own address: RallyDash gives the car one for each.
  - Controller **Settings › Live video**: what each camera does (stream, record or both) and, if wanted, camera 2's
    own address. Status shows a card for each camera phone; the dashboard's camera light is on when all are working
    (streaming, or recording when set to record only).
  - Each camera's state goes to RallyDash (`video` for camera 1, `video2` for camera 2).

## 2.9.2

- **The camera streams, records, or both: your choice.** Recording to the phone is no longer on from the start.
  - Controller **Settings › Live video › The camera phone**: *Streams live only* (the default), *Records to the phone
    only*, or *Streams live and records*. Also from the account site's Manage controller › Settings.
  - The camera phone follows it (its page › Recording › *What the camera does*: "As set on the car's controller"),
    or can be set to its own choice there. Its page says what it's doing now.
  - Camera phones updated from an earlier version stop recording and follow the controller.

## 2.9.1

- **Apps page on the controller's own screen:** the tablets' and camera phone's apps no longer have a Download button
  there (a download inside the controller app went nowhere: it flashed a percentage and stopped). Instead the page
  says they're installed on those devices, and shows the address to open on each one, with its QR code.
- **Inside RallyDash Dash or Trip**, Download hands the app to the app itself again (it fetches and installs it),
  rather than the browser-only download, which the apps can't take.

## 2.9.0

- **Live video address from the controller** (with RallyDash Cloud 1.34.0: one private stream per car).
  - The controller reads its car's live video address from RallyDash (in the car's file, with the Camera service)
    and gives it to the camera phone with the overlay data (`/api/camera` › `video_url`).
  - **Settings › Live video** (new, and so also from the account site's Manage controller) shows where the video
    goes: RallyDash's address for this car, or one of your own set there (rtsp://, srt:// or rtmp://), which then
    goes to the camera instead. The password is hidden on the page.
- **The camera phone uses the controller's address** when its own *Server address* is empty (the default now),
  and switches straight away when it changes. An address typed on the camera phone itself still wins.
  With none anywhere: "No live video address…: recording only".

## 2.8.6

- **Fix: crew messages from the trip meter went nowhere with "Send the car's location" off** (since 2.8.1, where
  that switch is off when installed). The switch stopped everything the controller sends to the Rally Tracker;
  now it stops only the car's position every fix. Crew messages (and the other events that go at once) are sent
  whenever the car has the Tracking service, each with where the car last was, as before, so rally control can
  find it.
- With the switch off, Settings › Online tracking says "The car's location isn't being sent… Crew messages still
  go" (it wrongly said Tracking wasn't subscribed).

## 2.8.5

- The controller's screen has an **Apps and updates** link (top right): the Apps page, with *Check for new versions*,
  the car's apps, and this phone's own update. Before, it wasn't reachable from the controller's screen.

## 2.8.4

- **Downloads from the Apps page no longer sit at "Download pending" on Android tablets.** Chrome on Android passed
  the download to Android's download service, which fetches the file again itself, won't accept the controller's own
  certificate (the one you continue past in the browser), and waits for ever. The page now fetches the app itself,
  over the connection already accepted, showing the progress on the button, and hands the browser the finished
  file (named e.g. `RallyDash-Dash-2.8.4.apk`); then open it from the downloads or the notification and tap Install.

## 2.8.3

- **The Apps page shows what checking with RallyDash found**, instead of sitting on "Checking for new versions":
  "Checking with RallyDash…" until the answer arrives, then e.g. "No apps put up yet", "Up to date", "Fetched 2
  apps" or "Couldn't check with RallyDash: <why>", with the time it checked. It looks again by itself while a check
  or a download is under way.
- A refused list of apps now points to `deploy.ps1 -Steps library` (the step that lets the cars read the apps).

## 2.8.2

- **The Apps page (`https://<controller>:8080/apps`) is open to any tablet or phone on the car's network**: no
  pairing, and no "set the admin PIN" first. It's how the tablets and camera phone get their apps, before anything
  is paired; the admin PIN is set later, in the set-up or Settings. (Only the page, its list, and the Dash, Trip and
  Camera apps are open: everything else still needs pairing.)
- **No more empty (0 KB) downloads.** An app that hasn't reached the controller showed a greyed *Download* link that
  saved the controller's "not here yet" message as the `.apk`. Now it says *Not here yet* (no link) and why: "Not
  available from RallyDash yet" (not put up: `publish-apks.ps1`) or "Version x is on its way"; the page looks again
  every 10 s while one is missing.
- **The controller's own app isn't offered on the Apps page** (only on the controller itself, for its updates), and
  `/apps/controller.apk` is refused to anything but the controller: it comes from the car's set-up link.
- A refused list of apps (403: the car's access, fixed by `deploy.ps1 -Steps library`) is now reported as such, not as "No apps put up yet".

## 2.8.1

- **The car's location isn't sent until someone turns it on.** A new setting, *Send the car's location*
  (`send_location`), is off when the controller is installed and when it registers. Before, registering switched on
  the connection to RallyDash, and the location went with it straight away.
  - Turn it on (or off) on the controller's own screen (*Car's location* › *Send the location*), in Settings ›
    *Online tracking*, or from the account site (Manage controller › Status, with RallyDash Cloud 1.30.0).
  - Positions go only with this switch on **and** the Tracking service.
  - The connection itself stays on, so the controller can still be managed from the account site and get its
    services; log upload was already off until turned on.
  - A controller already sending its location (set up before 2.8.1) carries on sending after the update.

## 2.8.0

- **Managed from the RallyDash account site, from anywhere, within seconds** (with RallyDash Cloud 1.29.0). The
  controller listens on its existing AWS IoT connection for its owner's requests (RALLY/CMD/<thing>, which only it
  may read) and answers on RALLY/REPLY/<thing>. Each request is one of its own web requests, run as if from its own
  screen (`Manage.java`), so the website shows its own Status data, Settings, Set-up and Apps pages, the trip meter's
  stage list, pairing and the admin PIN, always matching this version. Live streams aren't relayed; answers go in
  parts of at most 90,000 characters; requests over 2 minutes old are refused.
- The MQTT client subscribes and receives (`Mqtt.subscribe`, incoming PUBLISH with PUBACK, `publish0`).
- It needs the controller connected to RallyDash: registered, *Online tracking* on (as registering sets it), and
  signal. It works whether or not the car has the Tracking service (that still decides whether positions are sent).
- The controller's screen says whether the account can manage it ("Your RallyDash account can manage this
  controller").
- The set-up page navigates through the website when shown there (`RD_GO`).

## 2.7.9

- **The controller screen says what comes next, in the right order.** Once the phone is registered (and until a
  tablet has set it up), it shows "Next: the tablets and camera phone":
  1. connect each tablet and the camera phone to the car's Wi-Fi (or this phone's hotspot);
  2. on each, open the controller's Apps page in the browser (the address, and a QR code to scan) and install
     RallyDash Dash, Trip or Camera, whichever the car has ("still arriving" while the controller fetches them);
  3. open Dash or Trip, which finds the controller: enter the 6-digit setup code, choose the admin PIN, *Set it up*.

  Before, it said "open RallyDash Dash or Trip on a tablet" when the tablets didn't have the apps yet.
- That card isn't shown until the phone is registered (the car's apps come with registering): before, only the
  Register box.
- After registering it says "Registered: this phone is now <car>'s controller" (not the car's name twice).
- The controller serves the QR code library (`/qrcode.js`, MIT, the same as the account site's).

## 2.7.8

- **The controller fills in its registration code by itself.** RallyDash Cloud 1.23.0's set-up page copies the code
  when its *Download* button is tapped; a controller that isn't registered yet finds it on the clipboard when it opens
  ("Found the registration code from your set-up page. Tap Register.") and takes it off the clipboard once it has
  registered. Only text shaped like a code is used.
- **The tablet set-up no longer asks for a code once the phone is registered.** Step 1 says which car it is and
  "Nothing more to do here: press Next"; entering a code is tucked under *Make it a different car*. Before, it always
  showed the registration code box, as if more registration were needed.
- The controller screen calls the 12-character code the **registration code** (as the account site does), so it
  isn't mixed up with the tablet set-up's 6-digit **setup code**, whose card reads "Then: set it up from the dash or
  trip tablet" until the phone is registered.

## 2.7.7

- **Fix: `push-release-key.ps1` stopped at "aws.exe : NativeCommandError" on Windows PowerShell 5.1** the first time
  (the bucket check fails, as it should, before the bucket exists). PowerShell 5.1 treats anything an AWS CLI command
  writes to stderr as a stopping error, even with `2>$null`. Every AWS CLI call in `push-release-key.ps1`,
  `pull-release-key.ps1` and `publish-apks.ps1` now runs so that only its exit code decides. (In `publish-apks.ps1`
  this would have hit the sign-in check whenever you weren't signed in yet.)
- The apps themselves are unchanged from 2.7.5.

## 2.7.6

- **The release key, shared between your PCs through S3.** `push-release-key.ps1` (on the PC that has the key) puts it
  in its own bucket, `rallydash-keys-<account>`: private (public access blocked, https only), encrypted with KMS and
  versioned, so nothing can overwrite it for good. `pull-release-key.ps1` (on each other PC) fetches it into
  `%USERPROFILE%\.rallydash\` and writes `signing.properties` with that PC's path. Both sign in to AWS as
  `publish-apks.ps1` does. Neither will mix two different keys (push has `-Replace` for retiring one on purpose).
- `build-apks.ps1`, with no key on the PC, now points to `pull-release-key.ps1` first.
- The apps themselves are unchanged from 2.7.5.

## 2.7.5

- **The controller registers from the account site's set-up link.** RallyDash Cloud 1.20.0 gives each car a set-up
  link (QR code or email) for the phone that will be its controller. Its **Register this phone as <car>** button
  opens RallyDash Controller (`rallydash://register?code=...`), which registers itself as the car straight away. If
  the phone is already a car, it asks first (*Yes, make it this car*).
- **The controller's own screen has a Register box** until it's registered: type the set-up code there instead of
  going through a laptop or tablet.
- The controller's `/api/home` says whether it is registered (`registered`).
- Needs nothing new on the tablets; Dash, Trip and Camera still come from the controller's Apps page.

## 2.7.4

- **`build-apks.ps1` (and so `publish-apks.ps1`) finds the Android SDK itself.** A fresh version folder has no
  `local.properties` (Android Studio writes it when it opens the project), so the build failed with "SDK location not
  found". The script now uses `ANDROID_HOME` / `ANDROID_SDK_ROOT`, or Android Studio's usual place
  (`%LOCALAPPDATA%\Android\Sdk`), and writes `local.properties` with it.
- No change to what the apps do.

## 2.7.3

- **`publish-apks.ps1`**: builds the four apps (with the release key) and puts them up on RallyDash in one go, as
  uploading each on the account site's Admin › Apps would. It asks you to type the version to confirm (`-Yes` skips
  that), uses your own AWS sign-in (profile `rallytracker`), and can do some apps only (`-Apps dash,trip`) or skip
  the build (`-NoBuild`). Needs rallydash-cloud 1.19.0.
- No change to what the apps do.

## 2.7.2

- **The stage timer never stops by itself.** Before, it could stop at the stage length (the trip's own distance, which
  never quite matches the organisers'), giving a misleading time. Now the stage ends only when the navigator presses
  **FINISH** at the flying finish board. The setting *Stop the timer by itself at the stage length* is gone.
- **A finish prompt instead.** Near the end (the last 300 m, or 2% of a long stage) the trip meter shows *Finish
  ahead: 0.25 km to the stage length. Ready to press FINISH at the board*, beeps once and makes FINISH pulse. At the
  stage length it turns red, beeps twice and says *Stage length reached: press FINISH at the flying finish board*,
  with how far past once that's over 10 m. The timer keeps running until FINISH.
- Stage finishes sent to the Rally Tracker are now always "Finish pressed".

## 2.7.1

- **One release key for every APK you upload.** Android only installs an update over an app signed with the same key,
  and the controllers pass the uploaded apps on to every car. `make-release-key.ps1` makes the RallyDash release key
  once (`%USERPROFILE%\.rallydash\rallydash-release.jks`, with `signing.properties`); `signing.gradle` signs every
  release build with it. Without it, builds are signed with this PC's debug key as before (for your own testing).
- **`build-apks.ps1`** builds all four apps and puts them, named for uploading (`RallyDash-Controller-2.7.1.apk`…),
  in `apks-<version>\` with `UPLOAD.txt` (which is which, sizes, SHA-256). It refuses to build for uploading
  without the release key (`-AllowDebugKey` to build anyway).
- No change to what the apps do.

## 2.7.0

- **The car's apps come from the controller.** The controller fetches the RallyDash apps its car has from RallyDash
  (the controller itself always; Dash, Trip and Camera with their services) whenever a new version is put up
  (it looks every 30 minutes while online), and keeps them. Its **Apps** page, `https://<controller>:8080/apps`,
  hands them to the car's tablets and camera phone on the car's Wi-Fi: no website or signing in needed.
  - **RallyDash Dash and Trip update themselves** from the controller: they offer a newer version when they start,
    or their menu › **Apps and updates…**. Android asks to confirm (and, the first time, to allow RallyDash to
    install apps).
  - A tablet without the app yet, or the camera phone, opens the Apps page in its browser (pairing with the admin
    PIN), taps *Download* and installs the file.
  - **The controller's own update** shows on its screen (*Update for this phone* › *Install it*).
  - Only the apps the car has are handed out. *Check for new versions* looks straight away.
- **The controller tells its account where it is**: its address on the car's Wi-Fi, ports, key and version, when they
  change and every 15 minutes while online. The account site shows them under the car in My cars.
- The controller's screen shows the Apps page's address.
- Needs rallydash-cloud 1.14.0.

## 2.6.0

- **Set up the controller from the dash or trip tablet.** No laptop needed, and the controller is only looked at
  once, for its setup code.
  - On a new controller, the tablet takes the setup code and the admin PIN (as a laptop did), then asks
    **Set up this controller?**: the whole setup (registration code, engine data, GPS, dashboard, options) runs
    on the tablet. *Not now* leaves it in the menu.
  - The tablet's menu has **Set up the controller…** (run it again, or restore a car's saved setup) and
    **Dashboard design**, as well as the controller's Settings. The trip meter's button is *Controller settings,
    setup, address…*.
  - The settings and setup pages have **Back to the dashboard** (or trip meter) on a tablet, and the setup's last
    step opens the tablet's own page.
  - The controller's screen says to set it up from the dash or trip tablet (a laptop still works).
- **Fixed: questions on the tablets.** The RallyDash Dash and Trip apps didn't show the pages' questions, so they
  were answered "no" without being asked: the PIN prompt in the setup, *Replace this car's stage list?*, *End the
  run?* and *Register it as the new car?* on the settings page, and the design page's PIN. They're shown now. The
  setup's *car's file* opens Android's file picker.
- **The controller's hotspot as the car's Wi-Fi.** The tablets and the camera find the controller on its own
  hotspot: its beacon goes out on every local network (not only mobile data's), the tablets also look at the
  Wi-Fi's gateway (the controller, on its hotspot), and the address shown is the hotspot's, never mobile data's.
  The tablets check that whatever answers is a RallyDash controller. README › *The controller's hotspot instead
  of a router*.

## 2.5.0

- **Services from the RallyDash account.** The controller reads what its car has paid for (dashboard, trip meter,
  camera, tracking, data logging) with its name, every 5 minutes, and keeps a copy for when it has no signal.
  - **Dash and trip tablets** and the **camera** are refused while their service is off: the tablets show a page
    saying so (checking again every minute); the camera says so and doesn't record.
  - **Tracking** sends nothing, and **data logging** keeps the logs on the phone, while theirs is off.
  - **A missed payment**: everything keeps working for 7 days (the status page warns), then the service goes off,
    but **never while the car is moving**: only once it has been stopped for a minute, or when the controller
    starts. Paid again, it comes back on at once.
  - The controller's status page has a **Services** panel. A car set up before accounts (from a Secrets.h file)
    isn't managed by an account and has everything on; a car registered with a code is managed from then on.
  - Needs rallydash-cloud 1.8.0.
- **Two stock dashboards**, built in and read only, in the layout library (Design › Saved on this device):
  **Stock Speeduino** (coolant, inlet air, air-fuel, battery, manifold, throttle, advance, injector duty, and 12
  of the ECU's status lights) and **Stock OBD2** (coolant, inlet air, battery, engine load, throttle, air flow,
  short-term fuel trim, fuel level), with warning and alarm levels. *Load*, then *Put on the car*.

## 2.4.2

- **No "AWS" in what people see**: the online service is called RallyDash. Settings › *AWS tracker* is now
  *Online tracking* (its *AWS IoT host* is *Server address*); the dash's and status page's *AWS* light is *Online*;
  setup says *Connecting to RallyDash…*; the shared layout and event libraries say *(online)*; messages and the
  log say RallyDash. Setting names, files and the protocol are unchanged.

## 2.4.1

- **The car's name follows the account site.** The controller looks at the name given in My cars a little after it
  starts, straight after registering, and every 5 minutes, so renaming the car there renames it on the controller
  (its heading, the laptop pages and the tablets). Needs rallydash-cloud 1.3.0. A car set up from a Secrets.h file,
  or never named on the site, keeps its own name, which can still be typed in Settings; a name from the site can't
  be typed over there.
- Settings › This device: the old hint about Secrets.h and new-vehicle.ps1 under Vehicle name is replaced.

## 2.4.0

**The project is split in two.** This is the Android apps. The AWS side (the account site, registration and the
setup scripts, previously the `aws` folder) is now its own project, **rallydash-cloud**, with its own versions,
starting at 1.0.0. README › *Where this meets rallydash-cloud* lists what the two share.

**Works with the account site, account.rally-tracker.co.uk** (rallydash-cloud 1.0.0), where customers sign up,
are approved, and make their cars' registration codes.

- **Controllers register at the site**: the default registration address is now
  `https://account.rally-tracker.co.uk/api/car/register`.
- The setup page and settings say where codes come from (*My cars › Register a car*).

## 2.3.0

**Register a car with a code.** No more Secrets.h files to copy around.

- A **registration code** is made for a car (like `ABCD-EFGH-JKMN`: single use, 7 days).
  Typed into the controller's setup on the laptop, it makes that controller the car.
- **The private key never leaves the controller.** The controller makes its own key and sends AWS only a
  certificate request; AWS IoT signs it. (A car file carried the key from the PC.)
- **Replacement phones**: a code made for an existing car moves the car to the new controller, and switches off the
  old phone's certificate.
- In AWS: `aws\setup-registration.ps1` makes the codes table, the `rallydash-registration` function and its one public
  route. `aws\REGISTRATION.md` is what the web app needs: a *Register a car* page, and passing
  `/api/car/register` on. `aws\make-code.ps1` makes a code by hand until then.
- Car files from `aws\new-vehicle.ps1` still work (setup step 1 › *Or: the car's file*).

## 2.2.0

**Four apps: Controller, Dash, Trip and Camera.** No more choosing what a device is.

- **RallyDash Controller**: the phone that talks to the car. It's the old RallyDash app (same identity, so the
  controller phone upgrades in place and keeps its settings, certificates and logs). Its screen is its status page
  only; the dashboard and trip meter icons are gone from it.
- **RallyDash Dash**: the driver's tablet. Opens straight to the dashboard.
- **RallyDash Trip**: the co-driver's tablet. Opens straight to the trip meter, and takes the remote buttons.
- **RallyDash Camera**: as before.
- On Dash and Trip, **the menu** has the controller's settings, End the run, the controller's address and
  *Forgotten the admin PIN…*. Dash: hold the dashboard. Trip: *SET* › *This tablet*. Either: hold the black cover
  while the controller can't be found.
- **The tablets show their page on a new controller.** Only a laptop's browser is taken into the setup.
- Plugging in or connecting a Bluetooth remote no longer restarts the page.
- In Android Studio, the run configuration list has **controller**, **dash**, **trip** and **camera**.

**Upgrading.** The controller phone: install RallyDash Controller over the old RallyDash. Each tablet: install
RallyDash Dash or Trip and pair it with the admin PIN, then uninstall the old RallyDash, which says *This tablet
was a RallyDash display* when opened.

## 2.1.0

**Set up from a laptop, with an admin PIN, over https.**

- **The controller's screen is a status page.** It shows the address to open, the controller's key, the status
  lights, pairing requests (Allow / Refuse) and *End the run*. Everything else is done from a laptop, tablet or
  phone on the car's Wi-Fi.
- **First start: set up from the laptop.** The controller shows its address and a 6-digit setup code (also in its
  notification). Typed in on the laptop, the code pairs it; the laptop then sets the admin PIN, shows the
  recovery code and goes into the setup. Nothing is pressed on the controller.
- **Admin PIN**, required, 6 to 12 digits. Stored only as a salted hash (PBKDF2). Wrong PINs (or setup codes)
  lock it for a minute after 5, doubling up to an hour.
- **A browser opens the setup, or settings once done**; the dash tablet still opens the dashboard. The dashboard
  in a browser is at `/dashboard`.
- **Pair with the PIN.** A name and the admin PIN pair a laptop or tablet straight away. Asking with a code still
  works, and is how the camera pairs.
- **Forgotten PIN**, without touching the controller:
  - the **recovery code** shown once when the PIN is set (and after each change) sets a new PIN from the pairing page;
  - a **paired trip or dash tablet** (RallyDash app only, not a browser) has *Forgotten the admin PIN…* in its menu.
  - Each change sends an `evt` of type `admin_pin` to the Rally Tracker.
- **https everywhere.** Each controller (and camera phone) makes its own certificate and key. Plain http from
  another device is redirected to https. The apps pin the key the first time and refuse a different one later;
  browsers warn once. The certificate renews itself every two years with the same key.
- **Browser access is on to start with**, since setup is done from a browser. It still needs the PIN, or allowing.
- The camera says clearly when the controller's key has changed, and **Pair with the controller again** fixes it.

**Upgrading.** If no admin PIN was set, the controller shows a setup code when it next starts. A PIN you had already
set is kept (stored as a hash from then on), but it has no recovery code: to get one, change the PIN from the trip
tablet's menu (*Forgotten the admin PIN…*). Displays and the camera move to https by themselves; the displays may
ask to pair again.

## 2.0.0

**Two apps, and pairing.** No new car features: everything works as in 1.13.0, now as two apps from one project, and
nothing on the car's Wi-Fi gets in without being paired.

- **Two apps.**
  - **RallyDash**: the controller, and displays (the dash and trip tablets).
  - **RallyDash Camera**: the camera phone. Its own icon, its own updates, and the streaming and USB-camera libraries only in this app.
  - Both are built from one Android Studio project, with the shared code in `shared/`. Pick **app** or **camera** in the run configuration list.
  - The Camera role is gone from RallyDash. A phone that had it is asked what it is again.
- **Pairing** for everything that connects to the controller, like pairing Bluetooth:
  - the device shows a 6-digit code, and you allow it after checking the same code shows on the controller (its notification has Allow and Refuse) or on a paired tablet (Settings › Pairing, which needs the admin PIN);
  - each device is remembered by name and type (dash, trip, camera, browser), with when it was last seen, and Remove cuts it off at once;
  - unpaired devices get the pairing page, and no data, buttons or settings;
  - the controller's own screen never needs pairing;
  - keys are kept only as hashes.
- **Browser access**, off to start with: a switch on the Pairing card. When it's off, only the RallyDash apps can pair. When it's on, a browser can pair too (and must still be allowed). The camera's page has its own switch, with browsers allowed on the camera phone's screen.
- **The camera pairs itself.** Its control page shows its code until the controller allows it. If the controller removes it, it asks again.
- **Remote buttons in a browser.** The trip meter in a browser takes keys from a remote paired with that device (keypads, pedals, different buttons). Identical buttons still need the RallyDash app.
- **Ready for licensing later.** Every paired device has a type, counted per controller. There's no licensing yet.

**Upgrading.** Each display (and the camera) asks to pair the first time it connects after the update. Allow each once.

## 1.13.0

**New: the camera phone.** A third role for a second Android phone in the car, replacing the Pi's camstream.

- **Streaming.** A USB (UVC) webcam, or the phone's own camera, goes to the Rally Tracker's MediaMTX over RTSP, SRT or RTMP (picked from the address). Same server, same viewing.
  - H.264, no sound.
  - The bitrate adapts to the signal.
  - Keyframe every 1 s by default.
- **Reconnects by itself.** After the signal drops it tries again after 2, 4, 8 and 16 s, then every 30 s. It reopens the USB webcam when it's unplugged and plugged back in, and starts when the phone starts.
- **When it runs:** always, with the stage (from Arm to the finish, plus a set time after), or only when Start is pressed.
- **Recording** to the phone at the same time, in a new file every few minutes. The oldest files are deleted to keep space free, and recordings can be downloaded from the control page.
- **Overlay** of the car's data, drawn into the picture:
  - speed;
  - rev bar with the shift light, and the gear;
  - stage name and stage time;
  - distance to the finish (or the intermediate);
  - g-meter;
  - car number or crew, and the time of day.
  Choose the items, the position (bottom or top) and the size. It shows "NO DATA FROM THE CAR" rather than frozen numbers when the controller can't be reached.
- **Mobile signal shared fairly.** While the controller has messages waiting to send, the camera drops to its lowest bitrate, so tracking and crew messages go first.
- **Control page** on the car Wi-Fi at http://<camera phone>:8100, also shown on the camera phone's own screen. It has the picture (about one still a second), Start and Stop, the status, and all the settings.

**On the controller:**
- a CAM light on the dashboard;
- a Camera card on the status page, with a link to the camera's control page;
- the fields video, video_kbps and video_rec in the car's AWS messages, so the web app can show "Watch live" only while a car is streaming.

**Build:** new dependencies RootEncoder 2.8.2 (from JitPack) and UVCAndroid 1.0.13 (Maven Central). Android Studio downloads them on the first Gradle sync.

## 1.12.3

- Clear the stage: hold "Hold to clear" in the Stages list (tap the stage name), or "Hold: clear stage" in Set. The stage timer goes to 0:00.0, no stage is chosen (no length, bogey or last result), and the stage list itself is kept.
- Choosing no stage now also clears the stage length.
- Hold buttons no longer show "Hold the button for a moment" after a hold that worked.

## 1.12.2

- Crew messages go without a GPS fix. They are sent at once, or queued until there is signal, whether or not there is a fix. The same goes for crew_ok and session_end.
- Without a current fix (none in the last 5 s), the message has no top-level lat, long, speed or pts, rather than 0,0 or an old position passed off as current. time_stamp and gps_ms come from the phone's clock.
- gps_ms is never repeated: a message whose gps_ms matches one already sent or still queued gets 1 ms added, so it can't overwrite another item in DynamoDB.
- The crew_msg evt entry carries the last known position as lat, long and fix_age_s (seconds since that fix).

## 1.12.1

- Identical remote buttons are told apart: each Bluetooth button is learnt as itself, not only by the key it sends. Three of the same camera-shutter button can be Zero, Start / stop and Freeze. Each shows with a short tag on the Remote buttons screen (for example "VOLUME_UP · AB Shutter3 #3f1").
- New action: Stage timer start / stop (one button). It starts the timer (straight away, even if armed), and stops it when it is running.
- Buttons learnt in 1.12.0 keep working from any remote until they are learnt again.

## 1.12.0

- Remote buttons for the trip meter, like a Terratrip hand or foot zero. Works with any Bluetooth remote that acts as a keyboard: rally handlebar remotes (DMD Remote 3, Thork), page-turner foot pedals, camera buttons, keyboards, or an ESP32 set up as a BLE keyboard.
- Trip meter, Set, Remote buttons: tap Press or Hold beside an action, then press the button on the remote. Hold means 0.7 s or more, so one button can do two jobs (for example press = Zero, hold = Undo).
- Actions: Zero, Undo, +10 m, −10 m, Freeze, Arm/disarm, Start now, Finish, Day/night, We're OK, and the messages "at the stage start" and "stage clear".
- The mapping is kept on the controller (remote.json) and in the car's backup. The remote can be paired with the controller or any display, and it works on whichever RallyDash screen is showing on that device. Keys that are not set, and the on-screen keyboard, work as normal.
- The trip meter shows a short message for each remote press.

## 1.11.0 (2026-12-16)

- Messages to rally control from the trip meter (Msg): at the stage start, stage clear, stopped OK, mechanical
  (crew OK), retired (crew OK), blocking the stage, need help (not medical), SOS medical (hold to send), or a
  short typed message. Tap, then tap again to send; sent at once with the car's position and stage, or queued
  until there's signal; the dialog shows whether it has gone. In AWS: an evt of type crew_msg (code, text, stage,
  lat, long).
- "Stopped OK", "mechanical", "retired" and "stage clear" also answer a possible off and hold off new ones for
  5 minutes. An SOS never does.

## 1.10.0 (2026-12-16)

- Event library in AWS (events/<name>.json): save a stage list under the event's name once, load it on each
  car's trip meter (Stages → Event library). Run aws\setup-layout-library.ps1 again to allow it.
- The stage list is part of the car's setup backup and comes back with a restore.
- The AWS message carries the trip meter's stage (stage, stage_state, stage_s, stage_len_m, stage_bogey_s) and
  stage_start / stage_finish events (time, bogey, whether the finish was automatic), for the web app's live
  stage view and results.
- Hold Zero for 2 s to reset (or set) the total without going into Set. A tap still zeros the intermediate.

## 1.9.0 (2026-12-16)

Trip meter:
- A stage list filled in before the event (Stages: name, length, bogey time; type them or paste "SS1 Chipping,
  7.42, 8:45" lines). Tap the stage name to choose one; after each finish the next is chosen by itself.
- Arm at the start line and just go: the timer starts as the car moves off, from the last standstill, or from
  the whole minute if the move-off is within 2 s before to 10 s after it (rally starts are on the minute).
- The flying finish: the timer stops itself where the stage distance reaches the stage length, at the moment it
  was passed (can be turned off; Finish always works).
- Bogey: the stage's bogey time, live "vs bogey pace" (green when quicker), and at the finish whether the bogey
  counts. Stage names and bogeys in the log and its CSV.
- New layout: everything fits a 7-inch landscape screen (the stage beside the intermediate; total, speed,
  average and the next time control along the bottom), and the intermediate's digits size themselves to the
  space so they're never cut off.

## 1.8.1 (2026-12-16)

Motion event fixes, from events seen with the phone in a pocket while walking:
- No motion events at walking pace: brake, corner and spin need 10 mph or more (GPS) when they start, a jump
  15 mph, an impact 10 mph within the 5 s before it; no g events without a recent GPS fix.
- A jump is now the whole phone weightless (all axes near zero) for 0.12 to 2 s, whatever way it sits; longer is
  ignored, and a gap in the samples drops anything half-seen. Fixes a 1,476-second "jump".
- The phone handled (turning faster than 60 °/s at walking pace) or moved in its holder (more than 25° off level
  for 2 s while stopped) pauses motion events, the g summary and the live g gauges until it has settled for 3 s.
  The Motion card says so.

## 1.8.0 (2026-12-16)

- First-run setup (/setup) on a new controller phone: the car's file from aws\new-vehicle.ps1, engine data
  (Speeduino Bluetooth or USB, OBD-II adapter, none) tested live, GPS with a live fix, the dash, options and an
  admin PIN. Hold the dashboard → "Set up this car again, or restore it" runs it again. Phones set up before
  1.8.0 don't see it.
- The car's setup is backed up to AWS (backups/<thing>/latest.json and one file a day) a little after each
  change: settings, the dash, saved layouts. A replacement phone that imports the car's file is offered "Restore
  it" and carries on where the old one left off. Not backed up: the AWS identity, the admin PIN, the motion
  calibration. A phone that isn't set up never writes a backup. Needs aws\setup-layout-library.ps1 run (again).
- aws\new-vehicle.ps1 now puts the log bucket, credentials endpoint and role alias in the car's file, so a new
  phone gets log upload and backups from the one import.
- The stock dash follows the car's engine data: Speeduino (as before), OBD-II (coolant, inlet air, battery,
  engine load, manifold, throttle, ignition, air flow) or none (GPS and motion).
- The designer and the settings page offer only the values and lights this car has ("Show values other cars
  have" for layouts to share). Shared layouts are filed by kind of car (layouts/speeduino/, layouts/obd/, ...),
  the library lists the ones that fit first, and warns before downloading one made for another kind of car.

## 1.7.0 (2026-12-16)

- Status lights: a row of lamps under the gauges from the Speeduino's status bits, chosen in the dashboard
  designer (up to 12): sync (full / half / none), running, cranking, ASE, WUE, accel and decel enrichment, DFCO,
  second fuel table, idle control, fan, rev limiter, launch, boost cut, engine protection (and why), ECU error,
  the launch mod's clutch and armed, nitrous, staging, VVT error, and programmable outputs 1-8. Each light can
  have its own name (e.g. LAMBDA PWR for an output). Part of saved and shared layouts, and of the dash sent to AWS.
- The Speeduino decode adds status1 (byte 1), all eight engine bits (byte 2), status3 (82), engine protection
  (83), status4 (106) and the programmable outputs (110). Needs the full 123-byte reply for bytes 82 onwards.
- The top row's digits shrink to fit when there are 12 gauges and status lights.

## 1.6.0 (2026-12-16)

- Dashboard designer for a laptop: http://<controller>:8080/design (or Settings → Dashboard → Design the
  dashboard). A full-size live preview with the car's data, at 7-inch, tablet or phone sizes, Day or Night;
  click a gauge to edit it, drag or ▲▼ to reorder, 4, 8 or 12 gauges, limits, the top row's settings.
  Put on the car, Undo changes and Back to stock.
- Layouts saved by name on the controller (Save as, Load, Delete).
- A shared layout library in AWS (layouts/ in the log bucket): Share a saved layout, Download one onto any car,
  Remove. Needs aws\setup-layout-library.ps1 run once.

## 1.5.0 (2026-12-16)

- Choose the dashboard's gauges on the settings page (Dashboard → Gauges): Stock (the eight as shipped) or
  Custom with 4, 8 or 12, each picked from everything the car provides: engine (Speeduino and OBD-II), motion
  (accel/brake, cornering, vertical g, yaw) and GPS (speed, heading, altitude, satellites). Each gauge can have its
  own warn and alarm limits. "Back to stock now" returns to the shipped layout in one click.
- All the car's screens rebuild within a second when a dashboard setting is saved (no reload needed).
- GPS and motion gauges show even when there is no engine data.
- The gauge list is in web/fields.js, shared by the dashboard and the settings page, so the Rally Tracker web app
  can use the same file.
- The dashboard layout goes to AWS in the message's dash field (at the start, when it changes, and once a
  minute), so the Rally Tracker web app can mirror each car's dash.
- Fix (1.4.2): the WE'RE OK button no longer covers the dashboard all the time.

## 1.4.2 (2026-12-16)

Fewer false possible_off alerts, at the Rally Tracker web app's request:
- "stop" now needs 50 mph or more to a standstill within 3 s (evt_stop_mph, evt_stop_s), beyond normal braking;
  possible_off needs 60 s without moving (evt_off_s, was 30).
- possible_off carries engine (running / stopped / unknown) and peak_g (the largest g in the 5 s before the trigger).
- New events: resumed (the car moved 50 m or went above 10 mph after a possible_off) and crew_ok (the crew pressed
  WE'RE OK, a large button on the dashboard and trip meter for 60 s after a possible_off), both with ref_ms.
- New event session_end (reason crew, app_closed or parked) when the crew ends the run (hold menu → End the run,
  or End run on the Logging card), the app is closed normally, or the run ends by itself once parked. No
  possible_off for 60 s after it. crew_ok and session_end are sent at once.
- Every event in a simulated message carries test = "1" as well.

## 1.4.1 (2026-12-16)

- Logging follows the car, not just the engine: a run starts when the engine runs or the car moves (GPS above
  5 mph) and ends once the engine has stopped and the car has been parked for 5 minutes. A drive with no engine
  link is now logged.
- New GPS log per run, gps-<run>.csv: every fix, with the fix's own time (gps_ms) and whether it was used.
  Uploaded to S3 with the others (gps-NNNN.csv.gz).
- Every row of the engine, GPS and motion logs has t_ms (UTC milliseconds), the same kind of number as gps_ms
  in AWS. Note: the engine and motion logs have this new second column.
- Motion calibrates itself: levels whenever the car is stopped, and learns forward from the GPS on straights.
  A phone moved in its holder is levelled again at the next stop. Calibrate by hand still works.
- The g peaks sent to AWS come from smoothed readings (about 0.1 s), so vibration no longer reads as 2–3 g.
- Motion events in each AWS message (evt): brake, corner, jump, impact, spin, stop, and possible_off (an impact,
  spin or sudden stop followed by no movement for 30 s). Thresholds in the Motion card's settings.
- AWS gets at most one message a second (Messages a second); faster GPS fixes go in the message's pts, for smooth
  live tracking and replays.
- Poor GPS fixes (too few satellites, HDOP too high, impossible jumps) are no longer used or sent.
- Simulated GPS or engine data is marked "test":"1" in AWS.
- The logs page lists runs, with engine, GPS and motion files for each.

## 1.4.0 (2026-12-15)

- New: engine data from a car's OBD-II port through a Bluetooth ELM327 adapter, for cars without the Speeduino.
  Settings → Engine link → "OBD-II adapter (ELM327)". Classic adapters (Vgate iCar Pro Bluetooth 3.0/4.0
  classic, most cheap "OBDII"/"V-LINK" ones) are paired in Android's Bluetooth settings first; Bluetooth LE ones
  (Vgate iCar Pro BLE, Veepeak BLE, iOS-compatible ones) are found with "scan for them" on the settings page.
- Reads what the car offers (asks it), usually: rpm, speed, coolant, inlet air, throttle, manifold pressure,
  engine load, timing advance, fuel trims, MAF, oil temperature, fuel level, battery (or the adapter's voltage).
  Fast values (rpm, speed, throttle, MAP) every cycle, the rest in turn. Values the car never answers are dropped.
- The dashboard shows the same tiles; "Duty" becomes "Engine load". AFR shows only on cars with a wideband
  lambda PID.
- The AWS message carries the OBD values as readable fields (rpm, kmh, clt_c, iat_c, tps_pct, map_kpa,
  load_pct, batt_v, afr, advance_deg, maf_gs, oil_c). The engine CSV log gets extra OBD columns.
- New link "OBD-II simulator" for testing without a car.
- Note: the Autel MaxiAP AP200 is tied to Autel's own app and does not act as an ELM327, so it is unlikely to work.

## 1.3.1 (2026-12-15)

- Fixed: the log upload was refused (403) by the AWS IoT credentials endpoint. That endpoint lists other
  certificate authorities when it asks for the device certificate, and Java then sent no certificate at all. The
  device certificate is now always sent (to MQTT too).
- aws\new-vehicle.ps1: fixed a PowerShell parsing error, and AWS CLI warnings no longer stop it.

## 1.3.0 (2026-12-15)

- **Simulated drive**, a new GPS choice for testing indoors: a pretend car doing 3.4 km laps of a twisty loop,
  up to about 130 km/h, slowing for the bends, with a 20 s stop at each start. 1–10 fixes a second. It feeds the
  trip meter, the AWS tracker and the logs exactly as a real GPS would.
- **One identity per car.** aws\new-vehicle.ps1 sets up a car in AWS: its own thing (veh-<GUID>) and certificate,
  a policy so it can only publish as itself, a rule that stores its positions under its own vehicle ID, and the
  RallyVehicles table naming each car. It writes a Secrets file for the car.
- Importing a Secrets file now also takes the client ID, the publish topic and the vehicle name from it, so a car
  set up with new-vehicle.ps1 needs nothing typed in.
- The vehicle name shows at the top of the status page and in the This device card.

## 1.2.3 (2026-12-15)

- On the controller, the RallyDash icon now opens the status and settings page, since the controller is usually
  hidden away. Setting a device up as the controller asks which it should open; a phone doing both jobs can open
  the dashboard instead. Change it later from the dashboard's hold menu.
- The status page shows a Controller or Display badge next to the title.
- The hold menu and the role questions are lists in the dashboard's colours, and the item under your finger is
  highlighted amber, so it is clear which one you are about to pick. The menu's title says the version and role.

## 1.2.2 (2026-12-15)

- The settings page is rebuilt around the status cards. Each card (Engine link, GPS, Motion sensors, Logging,
  AWS tracker, Log upload, Dashboard, Trip meter, This device) has its own Settings button and Save, so nothing
  needs scrolling to the bottom of the page.
- On/Off switches on the AWS tracker, Log upload and Motion cards take effect straight away.
- From another device, the admin PIN is asked for in a pop-up only when it is needed, then remembered until the
  page is closed. The "PIN for this change" box is gone.
- Less-used options are under Advanced in each card.

## 1.2.1 (2026-12-15)

- Hold anywhere on the dashboard for about 2 seconds for a menu: Settings, Trip meter, and changing this device's role. The dashboard itself still has nothing to tap by accident.

## 1.2.0 (2026-12-14)

- **Controller and display roles.** On first start each device is set as one or the other.
  - **The controller** (one per car) does everything: ECU, GPS, logging, AWS, and serves the screens.
  - **A display** shows the controller's dashboard or trip meter over the car's Wi-Fi. It finds the controller by
    itself (the controller announces itself every 2 s), or uses an address you type in. Whenever the controller
    doesn't answer, a full-screen cover hides the page, so the screen never shows frozen numbers.
  - "This device" on the settings page changes the role. On a display, holding the cover does the same.
- **Motion sensors.** The device's accelerometer and gyro are logged 100 times a second in motion-<run>.csv,
  beside each engine log.
  - Calibration teaches it how the device is mounted: stand still for 3 s, then brake firmly in a straight line.
  - Calibrated, it gives long_g, lat_g and vert_g, and yaw, pitch and roll rates, in the car's own directions.
  - A new tracker field, "g", adds the peak g and yaw since the last message (g_lon, g_lat, g_vmax, g_vmin, yaw).
- **Log upload to S3.** Every minute, the logs' new lines go up as gzip parts. The device certificate is swapped
  for short-lived keys through the AWS IoT credentials provider, so no keys are stored. Progress is kept across
  restarts and nothing is lost without a connection. aws/setup-log-upload.ps1 sets up the AWS side.
- The logs page lists each run's motion log beside its engine log.

## 1.1.0 (2026-12-14)

- External GPS receivers. A new setting, GPS, chooses between the tablet's own GPS, a USB receiver (on an OTG cable or hub) and a Bluetooth receiver.
  - It reads the receiver's sentences directly, as pitrack does: the speed, satellites, HDOP and height above sea level.
    Any fix rate works; 5–10 a second makes the trip meter and the AWS replay smoother.
  - A USB receiver's baud rate is found automatically (9600, 4800, 38400, 115200, 57600) or can be set.
  - With the ECU adapter and a GPS both on USB, each finds its own: the GPS talks unasked and the ECU adapter doesn't. Or choose each in Settings.
  - A Bluetooth receiver is found by its name (GPS, GNSS, GLO, Bad Elf, Qstarz…) or chosen in Settings.
  - The tablet's own GPS is switched off while an external one is chosen.
- The status page's GPS card shows which receiver is in use and its fixes a second.

## 1.0.0 (2026-12-14)

First version: pidash, pitrip and pitrack in one Android app.
- The dashboard and trip meter pages are pidash's and pitrip's own.
- The engine link uses the HC-05 over Bluetooth or a USB serial adapter.
- Logging is in pidash's CSV format.
- The tracker sends pitrack's message with the same offline queue.
- The tablet's GPS replaces the USB receiver.
- A settings and status page imports the certificates from Secrets.h.
