# Setting up the camera phone (RallyDash Camera 2.2.0)

The camera phone is a second Android phone in the car with a USB webcam plugged in. It streams to the Rally Tracker server (MediaMTX, the same as the Pi's camstream did), records to itself, and draws the car's data on the picture. It gets the data from the controller over the car's Wi-Fi.

## Once

1. Install **RallyDash Camera** on the phone: in Android Studio choose **camera** in the run configuration list
   (next to the Run button), then Run. Allow Camera and notifications when it asks.
2. Join the phone to the car's Wi-Fi, the 4G router, the same as the controller.
3. **Pair it with the controller.** The control page's Pairing card shows a 6-digit code. Allow it in the
   controller's RallyDash notification or status page (it shows the same code), or on a paired laptop or tablet:
   Settings › Pairing. The camera talks to the controller over https and remembers its key: if the controller is
   ever reset or replaced, the control page says its key has changed. Press **Pair with the controller again**.
4. Plug in the webcam with a USB-C OTG adapter (ideally one that also lets the phone charge). Android asks whether to open RallyDash for it. Tick **Always** and press OK, so it's allowed from then on, even after a restart.
5. The control page opens on the phone's screen. Under **Stream**, set the server address, for example:
   `rtsp://pistream:<password>@rally-tracker.co.uk:8554/cam`
   Then press **Save**. It should show **Streaming** within a few seconds. Check https://rally-tracker.co.uk/cam/cam, or the web app's "Watch live".
6. Under **Overlay**, set the car number or crew, and choose the items.

From then on it starts by itself when the phone starts.

## From a laptop or tablet in the car

Browser access to the camera's page is off to start with. To use it, tick **Browser access** on the camera's own
screen (Pairing card), open https://<camera phone's address>:8100 on the laptop (it warns once about its own certificate: continue) or tablet, press Pair, and Allow it on
the camera phone's screen. The address is shown in the camera phone's notification, and on the controller's status
page (the Camera card).

## Adapting to the signal (optional)

RTSP works as it is. For the best adaptation on a weak signal, use SRT. On the server, add `srt: yes` and `srtAddress: :8890` to mediamtx.yml, restart MediaMTX, and open UDP 8890 in the Lightsail firewall. Then on the camera phone use:
`srt://rally-tracker.co.uk:8890?streamid=publish:cam:pistream:<password>`

## Good to know

- **Overlay data** comes from the controller. If the camera can't reach it, the overlay shows "NO DATA FROM THE CAR". If it isn't found by itself, type the controller's address under **Controller**.
- **Recordings** are in Android/data/uk.co.rallytracker.dash/files/Movies on the phone. You can also download them from the control page.
- **Heat:** watch the "Phone" line on the control page. If it shows HOT, lower the picture size or bitrate, or keep the phone out of the sun.
- **Upgrading from 1.13.0**, where the camera was a role in RallyDash: install RallyDash Camera, then uninstall
  RallyDash from the camera phone (or it will ask what it is). Copy the server address across again.
- **The phone's own camera** works too (choose it under Camera). On Android 14 and later, after a restart it may only get the USB webcam until RallyDash is opened once.
