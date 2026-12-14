<p align="center">
  <img src="kineto-logo.svg" width="104" height="104" alt="Kineto logo">
</p>

<h1 align="center">Kineto</h1>

<p align="center"><strong>v1.0.0</strong></p>

<p align="center">Move files between your phone and your PC over your own network.<br>
No account. No cloud. No cable app.</p>

---

Kineto turns your phone into a small file server. The PC opens a normal web page, so it
needs no software. The app also sends files phone to phone over Wi-Fi, or with one NFC tap.

## Features

- **Phone to PC over Wi-Fi or USB.** The phone serves a web page on the local network.
  Open the link and the 4-digit PIN from the app.
- **Scan to pair.** The active card shows a QR code. The code holds the address and the
  PIN, so the PC opens the page already signed in.
- **Live media playback.** Video and audio play in the PC browser with seeking, because
  the server answers HTTP byte-range requests (`206 Partial Content`). Nothing is saved
  on the PC unless you press **Download**.
- **Clipboard handoff.** Copy text on the phone, then paste it on the PC page.
- **Phone to phone.** Send over Wi-Fi, or tap the phones together with NFC.
- **Screen-off keep-alive.** A foreground service holds a wake lock and a Wi-Fi lock, so
  a long video keeps playing. Both locks release when the server stops.
- **Keyboard and touch friendly PC page.** `Esc` closes the player, buttons are 40 px or
  taller, and the layout fits a phone, a tablet and a desktop.

## Quick start

### Wi-Fi

1. Open Kineto on the phone.
2. Tap **Start Server**.
3. Put the PC on the same Wi-Fi network.
4. Type the address in the PC browser, or scan the QR code.
5. Open, play or download a file.

### USB tethering

1. Connect the USB cable.
2. On the phone, turn on **USB tethering** in the settings screen that Kineto opens.
3. Tap **Start Server**.
4. Open the link on the PC. The URL uses the tether address.

Files that the PC sends are saved to `Downloads/Kineto` on the phone. You can choose
another folder in Settings.

## How the PC page works

- `GET /api/files?pin=` returns the queue as JSON and supports `If-None-Match` / `304`.
- `GET /api/stream?id=&pin=` plays one file. It sends `Accept-Ranges`, answers `206` for a
  byte range and `416` for a bad range, and uses `Content-Disposition: inline`.
- `GET /api/download/{id}?pin=` saves one file to the PC.
- `POST /api/upload?pin=&name=` saves one uploaded file on the phone.
- Every call needs the session PIN. Wrong PINs are throttled per client address.
- `?pin=` in the URL signs the page in one step and is removed from the address bar after
  the first load.

## Permissions

| Permission | Why Kineto asks |
| --- | --- |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Serve the page and find the local address |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC` | Keep the server alive in the background |
| `POST_NOTIFICATIONS` (Android 13+) | Show the "server running" notification; the app asks on the first Start tap |
| `WAKE_LOCK` | Keep the CPU and Wi-Fi awake while the screen is off |
| `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE` | Phone-to-phone transfers over the local network |
| `NFC` | Optional tap-to-send; the app installs and works without it |
| `BLUETOOTH_*`, `NEARBY_WIFI_DEVICES` | Nearby Connections fallback for phone-to-phone |
| `ACCESS_COARSE_LOCATION`, `ACCESS_FINE_LOCATION` | Only on Android 12 and older, for Bluetooth discovery |
| `SYSTEM_ALERT_WINDOW` | Optional: draw the transfer animation above other apps |

## Build

You need JDK 17 and the Android SDK.

```sh
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`
- Release APK: `app/build/outputs/apk/release/app-release-unsigned.apk`

The release build uses R8 with resource shrinking. `app/proguard-rules.pro` keeps the
classes that Ktor, ZXing and org.json resolve at runtime. Sign the release APK with your
own keystore, and keep that keystore and `keystore.properties` out of git.

## Stack

- Kotlin, Jetpack Compose, Material 3
- Ktor server (CIO engine) on the phone
- ZXing for the QR code
- Google Nearby Connections for the phone-to-phone fallback
- A single `index.html` page with no framework and no build step

## Privacy

All traffic stays on your local network. Kineto has no analytics, no account and no
server of its own. The session PIN protects the page from other devices on the network.

## License

Apache License 2.0. See [LICENSE](LICENSE).
