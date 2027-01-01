# Kiosk mode for the Dash and Trip tablets

## The usual way: adding a tablet (2.16.0)

Nothing technical, and no admin PIN:

1. On the **controller's screen**, the *Add a tablet* card shows two QR codes (and *Add a tablet* to press,
   if the controller started more than 15 minutes ago).
2. **Join the car's Wi-Fi**: point the tablet's camera at the first code. It appears once the car's Wi-Fi name and
   password are in Settings › Pairing › *Tablet options*; otherwise join it in the tablet's Wi-Fi settings.
3. **Get the app**: scan the second code, which opens the controller's Apps page, and install RallyDash Dash or
   Trip. Android asks once to allow installs from the browser, then *Install*.
4. **Open the app.** It finds the controller, **joins by itself**, and becomes the car's screen. Android asks two
   things, once: make it the **home app** (choose RallyDash, *Always*), and **pin** the screen (*Pin* / *Got it*).

That's **simple kiosk mode**: the tablet starts into the app, Home always comes back to it, the screen stays on,
and updates from the controller are offered (one tap; the screen is unpinned for Android's installer and pinned
again afterwards). After the tablet restarts it comes back as the home screen, but not pinned: Android asks
before every pin, so the app doesn't do it by itself. Menu › *Kiosk mode…* › *Pin the screen again* if wanted.
To leave it: unpin (hold Back and Overview together), then menu › *Kiosk mode…* › *Turn kiosk mode off*.

**Wi-Fi in kiosk mode** (2.17.0): menu › *Wi-Fi…* shows the tablet's Wi-Fi and whether the controller answers,
and *Choose a network* opens Android's Wi-Fi panel; the screen is unpinned for it and pinned again afterwards.

**Joining by itself** works for 15 minutes after the controller starts, and for 15 minutes after *Add a tablet*
(on its screen, or Settings › Pairing). At other times a tablet pairs with the admin PIN as before. Only the
RallyDash Dash and Trip apps can join this way (not browsers or the camera), and a tablet that joined by itself
can't reset the admin PIN. Settings › Pairing › *Tablet options* turns joining by itself, and tablets
becoming kiosks, off.

On a **new controller** (no admin PIN yet), the first tablet joins by itself too, then asks you to choose the
admin PIN.

## The locked-down kind (device owner)

*Since 2.15.0.* For a tablet nobody should be able to get out of, kiosk mode can go further:

- it **starts the Dash (or Trip) app when it's switched on**, as its home screen;
- the app **can't be left by accident**: no status bar, Home or recent-apps buttons (the power button and its
  menu still work, so it can be switched off);
- **no lock screen**, and the screen **stays on while it's charging**;
- **Android's own updates wait** (it won't restart itself during an event);
- the app **updates itself from the controller without asking** (never while a stage timer is running), and comes
  straight back afterwards.

Pairing with the controller is the same as ever, and stays through updates.

## Setting a tablet up (once)

This kind needs the app to be the tablet's **device owner**. Android only allows that on a tablet with **no accounts**
on it, so it's best done on a freshly reset one.

1. **Reset the tablet** to factory settings. During Android's set-up, **don't add a Google account** (or any
   other). Join any Wi-Fi network, or skip it.
2. **Turn on USB debugging**: *Settings › About tablet*, tap *Build number* 7 times, then *Settings › System ›
   Developer options › USB debugging*.
3. **Install the app.** Either from the controller's *Apps* page (scan its QR code), or from a computer:
   `adb install rallydash-dash-2.15.0.apk`.
4. **Make it the device owner.** With the tablet connected to the computer (allow the computer when the tablet
   asks), run **one** of these:

   ```
   adb shell dpm set-device-owner uk.co.rallytracker.dash.dashboard/uk.co.rallytracker.dash.display.KioskAdmin
   adb shell dpm set-device-owner uk.co.rallytracker.dash.trip/uk.co.rallytracker.dash.display.KioskAdmin
   ```

   (the first for the Dash app, the second for Trip). It should answer *Success: Device owner set*. If it says
   there are accounts on the tablet, go back to step 1. The app shows the right command too: hold the screen ›
   *Kiosk mode…*.
5. **Join the controller's Wi-Fi**, if the tablet isn't on it: hold the screen › *Kiosk mode… › Join a Wi-Fi
   network…*, and type its name and password.
6. **Pair** with the controller as usual (the admin PIN, once).
7. **Turn kiosk mode on**: hold the screen › *Kiosk mode… › Turn kiosk mode on…*, and choose a **kiosk PIN**
   (4 to 8 digits). The tablet locks to the app straight away.

USB debugging can be turned off again afterwards.

## Using it

Hold the screen (the cover, or the dashboard) for the menu, as always. *Kiosk mode…* asks for the kiosk PIN, then:

- **Android's settings (until you come back)**: unlocks the tablet and opens Android's settings, for Wi-Fi,
  Bluetooth, brightness or anything else. Press Home to come back: the app locks again.
- **Join a Wi-Fi network…**: without leaving the app.
- **Turn kiosk mode off**: an ordinary tablet with the app on it, until it's turned on again (no adb needed).
- **Stop being the device owner**: kiosk mode off and gone; it needs step 4 again to come back.

Things to know:

- **Keep the kiosk PIN safe.** Forgetting it means a factory reset to get the tablet back.
- **One app per tablet.** Only one app can be the device owner, so a tablet that runs both Dash and Trip can have
  kiosk mode for one of them.
- **Installing other apps** (the camera app, say) from the controller's *Apps* page: turn kiosk mode off first, or
  use *Android's settings*: Android's installer may need a settings page that kiosk mode keeps out of reach.
- **Bluetooth and USB:** the tablet's Bluetooth and USB charging work as normal. On Trip, pair a remote with *SET › Remote
  buttons › Pair a Bluetooth remote…* (2.28.0). Pair anything else from *Android's settings* above.
