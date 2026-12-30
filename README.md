<div align="center">

<img src="kineto-logo.svg" alt="Kineto Logo" width="110" height="110" />

# Kineto

**Zero-install Phone-to-PC live media streaming, streamlined Phone-to-Phone sharing, and two-way clipboard sync over USB, Wi-Fi, or NFC.**

[![Platform](https://img.shields.io/badge/Android-7.0%2B%20(API%2024%2B)-0A1128?style=flat-square&logo=android&logoColor=38BDF8)](https://developer.android.com)
[![Language](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-172854?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Streaming](https://img.shields.io/badge/HTTP%2F1.1-206%20Range%20Streaming-2563EB?style=flat-square)](https://developer.mozilla.org/en-US/docs/Web/HTTP/Range_requests)
[![License](https://img.shields.io/badge/License-Apache%202.0-111C3D?style=flat-square)](LICENSE)

[Download Latest APK](https://github.com/atharvakhade2007-cyber/Kineto/releases/latest) · [What's New](#whats-new) · [Phone-to-PC Highlights](#phone-to-pc-highlights) · [Phone-to-Phone Sharing](#phone-to-phone-sharing) · [Screenshots](#screenshots) · [Quick Start](#quick-start)

</div>

---

## Overview

**Kineto** turns your Android smartphone into a self-contained local HTTP/1.1 media and file server accessible from any PC web browser or nearby phone—with **no desktop app installation, no internet connection, and no cloud uploads**.

Instead of waiting for multi-gigabyte videos or folders to finish copying before you can open them, Kineto streams media directly from your phone's storage using **HTTP 206 Partial Content byte-range requests**, allowing instant timeline scrubbing in your PC browser even while your phone's screen is locked.

---

## What's New

- **HTTP by default, HTTPS when you want it:** Kineto starts in HTTP mode, so the PC
  page opens straight away on your home Wi-Fi or USB cable. A one-time warning on the
  phone and a one-line warning above the PIN field on the PC page say that the link is
  not encrypted. Plain HTTP is now allowed only to private local-network addresses.
  HTTPS stays one switch away in Settings, with a plain-language trust guide for
  Windows, macOS and Linux.
- **Black and white theme with a copper accent:** Both the Android app and the PC page
  share one palette. Choose System, Light or Dark in Settings. System follows your
  phone or browser. The screen stays pure black in dark mode for OLED displays.
- **Copy-free preview:** Previews stream straight from the source. PC-to-phone previews
  fetch only the byte slices they need, and closing Preview never stops a download.
- **Cleaner code and PC page:** The large Kotlin files are split by job (transfer
  state, I/O, notifications, queue parts). The PC page loads its CSS from `app.css`
  and its scripts from ordered feature files: `app-core.js`, `app-gate.js`,
  `app-files.js`, `app-player.js`, `app-clipboard.js`, `app-scratchpad.js`,
  `app-transfers.js` and `app-ui.js`.
- **Release checks:** GitHub Actions runs the debug build and unit tests on pull
  requests and pushes to main. See [`docs/RELEASE.md`](docs/RELEASE.md) for the
  release checklist, signing reminder and upgrade test.

---

## Phone-to-PC Highlights

- **Zero-Wait Live Media Streaming (HTTP 206):** Play `.mp4`, `.webm`, `.mov`, `.m4v`, `.mp3`, `.m4a`, `.wav`, `.ogg`, and `.aac` files directly inside your PC browser without saving them to your PC's hard drive or waiting for full downloads.
- **Instant Timeline Seeking:** Full `Accept-Ranges: bytes` and `Range` header support lets you scrub smoothly to any timestamp in large 1080p/4K videos in milliseconds.
- **Zero PC Client or Driver Setup:** Works out of the box on Windows, macOS, and Linux in any modern browser (`Chrome`, `Edge`, `Firefox`, `Safari`)—nothing to install on the computer.
- **Wired USB Tethering & Local Wi-Fi Modes:**
  - **USB Tethering (Fastest):** Connect over a standard USB cable (`UsbLink` + `NetworkMonitor`) for maximum wired throughput, zero router congestion, and simultaneous phone charging.
  - **Wi-Fi / Mobile Hotspot:** Connect wirelessly over your local router or personal hotspot when a cable isn't handy.
- **Uninterrupted Screen-Off Playback:** Runs inside an Android Foreground Service (`KinetoServerService`) backed by `PowerManager.PARTIAL_WAKE_LOCK` and `WifiManager.WifiLock` so video streams and transfers never stall when the phone display turns off.
- **Two-Way Clipboard & Text Handoff:** Exchange links, OTPs, and text snippets seamlessly between your phone and PC right from the **PC browser** tab and web dashboard (`ClipboardHandoff`). Clipboard sync is off by default; turn it on in Settings, then tick **Sync clipboard for this session** on the PC page. Paste on PC to copy directly to your phone's system clipboard, or send text from your phone to auto-update your PC browser in real time.
- **100% Private & Offline:** All traffic stays strictly on your USB link or local network—zero telemetry, zero accounts, and zero external servers. Kineto starts in HTTP mode for quick local use; turn on **Use HTTPS** in Settings for an encrypted link with a phone certificate.

---

## Phone-to-Phone Sharing

- **Clean Action-First Interface:** Queue files first (including straight from any app via Android `ACTION_SEND`), toggle device visibility with a single switch, and connect via compact **QR Code**, **NFC Tap**, or **Hotspot** shortcuts.
- **Branded NFC Tap-to-Share:** Touch two phones back-to-back to open the **Tap to share** dialog featuring the centered Kineto logo mark (`ic_stat_kineto`) and app name alongside the peer name, **Send**, **Receive**, and **Cancel** controls on both devices.
- **Auto-Enable Receiving & Sender Identity:** Automatically turns receiving on for incoming NFC transfers if the toggle was off, and displays the sender's device name clearly on arrival.
- **Unified QR Sheet & Direct LAN Transfers:** Pair without typing IP addresses using `My QR` / `Scan QR` (`QrPair`), with reliable peer discovery and delivery via `LanDiscovery`, `LanSender`, and `LanInbox`.
- **No App Required on the Receiving Phone:** The receiving phone can use the Kineto Android app or open the local link in its mobile browser to stream videos, copy shared text, or download files.
- **Queue, Cleanup & Quick Controls:** Live progress bars, transfer history (`HistoryStore`), per-row delete, `Clear finished` / `Clear all` controls, **Portal Warp** transfer animations (toggleable in Settings), one-tap `UniversalRefresh`, receiver notifications, a Quick Settings visibility tile (`VisibilityTileService`), and a home screen widget.
- **Session PIN Protection:** Every sharing session is protected by local auth/PIN (`ServerAuth`) so only the intended device can access your queued files.

---

## Screenshots

<div align="center">

| Android App — PC Browser & Clipboard | Android App — Streamlined Phone Tab |
| :---: | :---: |
| <img src="docs/screenshots/App-home.jpg" alt="Kineto PC Browser Tab & Two-Way Clipboard" width="230" /> | <img src="docs/screenshots/App-nearby.jpg" alt="Kineto Nearby Phone Discovery Tab" width="230" /> |
| *Local server controls, shared files & two-way clipboard* | *Clean file queue, visibility toggle & QR/NFC/Hotspot pills* | *Nearby device discovery, visibility & direct handoff* |

<br/>

| PC Browser — Dashboard & Two-Way Clipboard |
| :---: |
| <img src="docs/screenshots/pc-home.png" alt="Kineto PC Web Dashboard" width="560" /> |
| *Zero-install web UI with file list, inline stream/download controls & live two-way clipboard* |


<br/>

| Android App — Branded NFC Tap to Share |
| :---: |
| <img src="docs/screenshots/nfc-tap-sheet.jpg" alt="Kineto Branded NFC Tap to Share Sheet" width="260" /> |
| *Idle Tap to share dialog with Kineto mark, Send, Receive & Cancel* |


</div>

---

## Why Kineto?

| Feature | Kineto | Quick Share / LocalSend | Snapdrop / PairDrop | Cloud Drives |
| :--- | :---: | :---: | :---: | :---: |
| **Zero PC app installation** | **Yes** (any browser) | No (desktop app required) | Yes | Yes |
| **100% offline (no signaling server)** | **Yes** | Yes | No (requires internet discovery) | No |
| **Wired USB Tethering support** | **Yes** | Partial (primarily Wi-Fi/BT) | No | No |
| **HTTP 206 live video/audio seeking** | **Yes** (zero PC disk usage) | No (must download first) | No | Slow / re-encoded |
| **Two-way Phone ↔ PC clipboard** | **Yes** | Partial | Text only | No |
| **NFC Tap / QR Phone-to-Phone** | **Yes** | Yes | QR only | No |
| **Screen-off background streaming** | **Yes** | N/A | Often drops in background | N/A |

---

## Quick Start

### 1. Install on Android
Download the latest signed `app-release.apk` from [**Releases**](https://github.com/atharvakhade2007-cyber/Kineto/releases/latest) and install it on any device running **Android 7.0 (API 24) or higher**.

> **Upgrade note:** Android blocks in-place upgrades between differently signed builds. If you currently have a debug-signed build installed, uninstall it first before installing `app-release.apk`.

### 2. Phone-to-PC Setup

#### Option A: USB Cable (Recommended for Large Videos)
1. Plug your Android phone into your PC using a USB cable.
2. Enable **USB Tethering** in Android Settings (*Settings → Network & internet → Hotspot & tethering → USB tethering*).
3. Open **Kineto** on the **PC browser** tab, select the files or media you want to share, and tap **Start Server**.
4. Open the local URL displayed in the app (e.g., `http://192.168.42.129:8080`) in your PC browser and enter the **Session PIN**. Kineto uses HTTP by default. For an encrypted link, turn on **Use HTTPS** in Settings and follow the trust guide on the PC page.

#### Option B: Wi-Fi / Mobile Hotspot (Wireless)
1. Connect both your Android phone and PC to the same Wi-Fi network (or connect your PC to your phone's mobile hotspot).
2. Open **Kineto**, queue your files, and tap **Start Server**.
3. Open the displayed LAN URL in your PC browser and authenticate with the **Session PIN**.

### 3. Phone-to-Phone Setup
1. Switch to the **Phone** tab in Kineto and choose the files or folder you want to send.
2. Toggle visibility **On**, or tap **QR Code**, **NFC Tap**, or **Hotspot** to pair directly with the other phone.
3. On an NFC tap, choose **Send** or **Receive** right inside the **Tap to share** dialog and confirm with the **Session PIN** to transfer at full local network speed.

### 4. Clipboard Setup

Clipboard sync is off by default.

1. On the phone, open **Settings → CLIPBOARD & SCRATCHPAD** and turn on **Clipboard sync with PC**.
2. Open the PC page and unlock it with your session PIN.
3. On the PIN screen, tick **Sync clipboard for this session**.
4. Copy text on the phone or on the PC. The other side shows it in the clipboard card.

Turn the switch off to stop syncing.

---

## Architecture & How It Works

```text
┌───────────────────────────┐                            ┌─────────────────────────────┐
│      Android Device       │                            │     PC / Mobile Browser     │
│                           │   HTTP/1.1 (LAN / USB)     │     (assets/index.html)     │
│  ┌──────────────────────┐ │ ◄────────────────────────► │                             │
│  │ Foreground Service   │ │   GET /api/files           │  • File Queue & Downloads   │
│  │ + Partial WakeLock   │ │   GET/POST /api/clipboard  │  • Two-Way Clipboard Sync   │
│  │ + High-Perf WifiLock │ │   GET /api/stream          │  • HTML5 <video> / <audio>  │
│  └──────────┬───────────┘ │   (206 Partial Content)    │    Inline Range Player      │
│             │             │                            └─────────────────────────────┘
│  ┌──────────▼───────────┐ │
│  │   ContentResolver    │ │
│  │  InputStream.skip()  │ │
│  │   64 KB Chunk Loop   │ │
│  └──────────────────────┘ │
└───────────────────────────┘
```

1. **Inline Range Negotiation:** `GET /api/stream` responds with `Accept-Ranges: bytes` and `Content-Disposition: inline`, enabling native `<video>` and `<audio>` playback directly in the browser.
2. **On-Demand Byte Seeking:** When the user scrubs the video timeline, the browser sends `Range: bytes=start-end`. Kineto resolves exact byte bounds via `OpenableColumns.SIZE`, advances the `ContentResolver` `InputStream` to `start`, and streams only the requested chunk with `HTTP 206 Partial Content` over a **64 KB buffer**.
3. **Bidirectional Clipboard Sync:** `ClipboardHandoff` tracks versioned state across both endpoints—`GET /api/clipboard` pushes phone clipboard updates to the polling PC browser every 2 seconds, while `POST /api/clipboard` writes incoming PC text directly to Android's `ClipboardManager` and updates the **PC browser** tab UI.
4. **Clean Socket & Power Management:** Closing the browser player clears `player.src` and aborts active range connections immediately, while stopping the Android service releases `PARTIAL_WAKE_LOCK` and `WifiLock` cleanly.

---

## Project Structure

```text
Kineto/
├── kineto-logo.svg                 # XML vector logo rendered on GitHub
├── LICENSE                         # Apache 2.0 license
├── docs/
│   └── screenshots/                # README screenshots
└── app/src/main/
    ├── assets/
    │   ├── index.html              # Local PC browser upload/download UI
    │   ├── app.css                 # Shared black-and-white theme with Copper accent
    │   └── app-*.js                # Ordered scripts: core, gate, files, player,
    │                               # clipboard, scratchpad, transfers, UI
    ├── java/com/example/kineto/
    │   ├── clipboard/              # Two-way clipboard handoff
    │   ├── discovery/              # Quick Settings tile & visibility
    │   ├── nearby/                 # Transfer manager, service & store
    │   ├── network/                # LAN discovery, sender, inbox, USB link
    │   ├── nfc/                    # NFC handshake, HCE service, TapShareActivity
    │   ├── prefs/                  # AppPreferences
    │   ├── privacy/                # Privacy helpers
    │   ├── repository/             # Queue, history & playback stores
    │   ├── service/                # Ktor server, auth, TLS, notifications, refresh
    │   ├── transfer/               # Transfer session, HUD & Portal Warp overlay
    │   ├── ui/                     # Compose screens & reusable components
    │   └── widget/                 # Home screen widget
    └── res/
        └── drawable/
            └── ic_stat_kineto.xml  # Android vector drawable mark
```

---

## Tech Stack

- **Language:** Kotlin
- **UI Framework:** Jetpack Compose (Material 3 + Adaptive Monochrome Launcher Icon)
- **Backend & Streaming:** Embedded local Ktor HTTP/1.1 server with PIN authentication, `ContentResolver` streaming, and `Range` (`206 Partial Content`) support
- **Discovery & Pairing:** Android NFC (`Ndef` / HCE via `NfcTapHostApduService` & `TapBeaconReader`), QR code handoff (`QrPair`), Bluetooth/Wi-Fi nearby discovery, and local LAN discovery
- **Web Client:** Vanilla HTML5, CSS3 and JavaScript (`assets/index.html`, `app.css` and ordered `app-*.js` feature scripts)
- **Build & Shrinking:** Gradle (Kotlin DSL), R8 minification and resource shrinking
- **Minimum SDK:** Android 7.0 (API 24)

---

## Building From Source

### Debug Build
```bash
# Clone the repository
git clone [https://github.com/atharvakhade2007-cyber/Kineto.git](https://github.com/atharvakhade2007-cyber/Kineto.git)
cd Kineto

# Build debug APK (Linux/macOS)
./gradlew :app:assembleDebug

# Build debug APK (Windows PowerShell)
.\gradlew.bat :app:assembleDebug --console=plain
```

### Signed Release Build
Keep your `.jks` keystore and `keystore.properties` **outside Git** (both are ignored via `.gitignore`). Create `keystore.properties` in the project root:

```properties
storeFile=C:/path/to/kineto-release.jks
keyAlias=kineto
storePassword=YOUR_STORE_PASSWORD
keyPassword=YOUR_KEY_PASSWORD
```

> **Windows PowerShell tip:** Write `keystore.properties` as **UTF-8 without BOM**. PowerShell 5.1's `Set-Content -Encoding UTF8` prepends a BOM that causes Java `Properties.load()` to miss the `storeFile` key.
>
> ```powershell
> $content = "storeFile=C:/path/to/kineto-release.jks`nkeyAlias=kineto`nstorePassword=YOUR_PASSWORD`nkeyPassword=YOUR_PASSWORD`n"
> [System.IO.File]::WriteAllText(
>     "$PWD\keystore.properties",
>     $content,
>     [System.Text.UTF8Encoding]::new($false)
> )
> ```

Build the release APK (optionally overriding the version name with `-PkinetoVersionName`):

```powershell
.\gradlew.bat :app:assembleRelease --console=plain
# Optional version override:
# .\gradlew.bat :app:assembleRelease -PkinetoVersionName=1.3.0 --console=plain
```

Output: `app/build/outputs/apk/release/app-release.apk`

See [`docs/RELEASE.md`](docs/RELEASE.md) for the full release checklist: the version bump, the `vX.Y.Z` tag, the signed build, the install-over-previous-version test, the release-notes format and the signing key reminder.

---

## Permissions & Privacy

Kineto collects **zero analytics, telemetry, or external network data**. Every byte stays strictly on your local USB, Wi-Fi, or nearby peer connection.

| Permission | Purpose |
| :--- | :--- |
| `INTERNET` & `ACCESS_NETWORK_STATE` | Binds the local HTTP server to your USB tethering or Wi-Fi network interface. |
| `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE` & `CHANGE_WIFI_MULTICAST_STATE` | Local Wi-Fi interface detection, hotspot/link handling, and LAN multicast peer discovery. |
| `NEARBY_WIFI_DEVICES` | Discovering and connecting to nearby Android peers over Wi-Fi on Android 13+. |
| `BLUETOOTH` & `BLUETOOTH_ADMIN` *(API ≤ 30)* | Legacy nearby peer discovery and pairing on Android 11 and older. |
| `BLUETOOTH_ADVERTISE` & `BLUETOOTH_CONNECT` *(API 31+)* | Advertising and connecting to nearby Kineto devices on Android 12+. |
| `ACCESS_COARSE_LOCATION` *(API ≤ 32)* | Required by older Android versions for nearby Wi-Fi and Bluetooth peer discovery. |
| `FOREGROUND_SERVICE` & `FOREGROUND_SERVICE_DATA_SYNC` | Keeps active transfers and media streams running reliably in the background. |
| `WAKE_LOCK` | Holds a `PARTIAL_WAKE_LOCK` and `WifiLock` so streaming continues uninterrupted with the screen off. |
| `POST_NOTIFICATIONS` | Shows the persistent active-server notification with a one-tap **Stop** control and transfer alerts. |
| `NFC` | Supports instant NFC tap-to-pair handoff between Android devices. |
| `CAMERA` | Scans peer QR codes via the in-app QR pairing sheet (`QrPair`). |
| `SYSTEM_ALERT_WINDOW` | Displays the floating transfer HUD / **Portal Warp** overlay during active handoffs. |

---

## Troubleshooting

- **Devices not discovering each other:** Confirm both devices are on the same Wi-Fi network, Hotspot, or USB tethering link, and grant requested nearby/location permissions.
- **Background transfers paused:** Disable battery optimisation for Kineto in Android Settings if incoming transfers stall while the screen is off.
- **App won't install over old version:** Uninstall the existing build first if it was signed with a different key (e.g., debug vs release).

---

## License

Distributed under the **Apache License 2.0**. See [`LICENSE`](LICENSE) for full details.
