<div align="center">

<img src="kineto-logo.svg" alt="Kineto Logo" width="110" height="110" />

# Kineto

**Zero-install Phone-to-PC live media streaming, streamlined Phone-to-Phone sharing, and two-way clipboard sync over USB, Wi-Fi, or NFC.**

[![Platform](https://img.shields.io/badge/Android-11%2B%20(API%2030%2B)-0A1128?style=flat-square&logo=android&logoColor=38BDF8)](https://developer.android.com)
[![Language](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-172854?style=flat-square&logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Streaming](https://img.shields.io/badge/HTTP%2F1.1-206%20Range%20Streaming-2563EB?style=flat-square)](https://developer.mozilla.org/en-US/docs/Web/HTTP/Range_requests)
[![License](https://img.shields.io/badge/License-Apache%202.0-111C3D?style=flat-square)](LICENSE)

[Download Latest APK](https://github.com/atharvakhade2007-cyber/kineto/releases/latest) · [Phone-to-PC Highlights](#phone-to-pc-highlights) · [Phone-to-Phone Sharing](#phone-to-phone-sharing) · [Screenshots](#screenshots) · [Quick Start](#quick-start)

</div>

---

## Overview

**Kineto** turns your Android smartphone into a self-contained local HTTP/1.1 media and file server accessible from any PC web browser or nearby phone—with **no desktop app installation, no internet connection, and no cloud uploads**.

Instead of waiting for multi-gigabyte videos or folders to finish copying before you can open them, Kineto streams media directly from your phone's storage using **HTTP 206 Partial Content byte-range requests**, allowing instant timeline scrubbing in your PC browser even while your phone's screen is locked.

---

## Phone-to-PC Highlights

* **Zero-Wait Live Media Streaming (HTTP 206):** Play `.mp4`, `.webm`, `.mov`, `.m4v`, `.mp3`, `.m4a`, `.wav`, `.ogg`, and `.aac` files directly inside your PC browser without saving them to your PC's hard drive or waiting for full downloads.
* **Instant Timeline Seeking:** Full `Accept-Ranges: bytes` and `Range` header support lets you scrub smoothly to any timestamp in large 1080p/4K videos in milliseconds.
* **Zero PC Client or Driver Setup:** Works out of the box on Windows, macOS, and Linux in any modern browser (`Chrome`, `Edge`, `Firefox`, `Safari`)—nothing to install on the computer.
* **Wired USB Tethering & Local Wi-Fi Modes:**
  * **USB Tethering (Fastest):** Connect over a standard USB cable for maximum wired throughput, zero router congestion, and simultaneous phone charging.
  * **Wi-Fi / Mobile Hotspot:** Connect wirelessly over your local router or personal hotspot when a cable isn't handy.
* **Uninterrupted Screen-Off Playback:** Runs inside an Android Foreground Service backed by `PowerManager.PARTIAL_WAKE_LOCK` and `WifiManager.WifiLock` so video streams and transfers never stall when the phone display turns off.
* **Two-Way Clipboard & Text Handoff:** Exchange links, OTPs, and text snippets seamlessly between your phone and PC right from the **PC browser** tab and web dashboard—paste on PC to copy directly to your phone's system clipboard, or send text from your phone to auto-update your PC browser in real time.
* **100% Private & Offline:** All traffic stays strictly on your USB link or local network—zero telemetry, zero accounts, and zero external servers.

---

## Phone-to-Phone Sharing

* **Clean Action-First Interface:** Queue files first, toggle device visibility with a single switch, and connect via compact **QR Code**, **NFC Tap**, or **Hotspot** shortcuts.
* **NFC Tap-to-Pair & Unified QR Sheet:** Touch two phones back-to-back via NFC or open the unified QR sheet (`My QR` / `Scan QR`) to pair instantly without typing IP addresses.
* **No App Required on the Receiving Phone:** The receiving phone can either use the Kineto Android app or simply open the local link in its mobile browser to stream videos, copy shared text, or download files.
* **Direct Local Hotspot / Wi-Fi Transfers:** Send full-resolution photos, videos, APKs, and documents at full local network speed with zero compression and no mobile data usage.
* **Session PIN Protection:** Every sharing session is protected by a local PIN so only the intended device can access your queued files.

---

## Screenshots

<div align="center">

| Android App — PC Browser & Clipboard | Android App — Streamlined Phone Tab |
| :---: | :---: |
| <img src="docs/screenshots/app-home.png" alt="Kineto PC Browser Tab & Two-Way Clipboard" width="260" /> | <img src="docs/screenshots/app-queue.png" alt="Kineto Phone-to-Phone Sharing Tab" width="260" /> |
| *Local server controls, shared files & two-way clipboard* | *Clean file queue, visibility toggle & QR/NFC/Hotspot pills* |

<br/>

| PC Browser — Dashboard & Two-Way Clipboard |
| :---: |
| <img src="docs/screenshots/pc-dashboard.png" alt="Kineto PC Web Dashboard" width="560" /> |
| *Zero-install web UI with file list, inline stream/download controls & live two-way clipboard* |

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
Download the latest signed APK from [**Releases**](https://github.com/atharvakhade2007-cyber/kineto/releases/latest) and install it on any device running **Android 11 (API 30) or higher**.

### 2. Phone-to-PC Setup

#### Option A: USB Cable (Recommended for Large Videos)
1. Plug your Android phone into your PC using a USB cable.
2. Enable **USB Tethering** in Android Settings (*Settings → Network & internet → Hotspot & tethering → USB tethering*).
3. Open **Kineto** on the **PC browser** tab, select the files or media you want to share, and tap **Start Server**.
4. Open the local URL displayed in the app (e.g., `http://192.168.42.129:8080`) in your PC browser and enter the **Session PIN**.

#### Option B: Wi-Fi / Mobile Hotspot (Wireless)
1. Connect both your Android phone and PC to the same Wi-Fi network (or connect your PC to your phone's mobile hotspot).
2. Open **Kineto**, queue your files, and tap **Start Server**.
3. Open the displayed LAN URL in your PC browser and authenticate with the **Session PIN**.

### 3. Phone-to-Phone Setup
1. Switch to the **Phone** tab in Kineto and choose the files or folder you want to send.
2. Toggle visibility **On**, or tap **QR Code**, **NFC Tap**, or **Hotspot** to pair directly with the other phone.
3. Confirm with the **Session PIN** to transfer files at full local network speed.

---

## Architecture & How It Works

```text
┌───────────────────────────┐                         ┌─────────────────────────────┐
│      Android Device       │                         │     PC / Mobile Browser     │
│                           │   HTTP/1.1 (LAN / USB)  │      (assets/index.html)    │
│  ┌─────────────────────┐  │ ◄─────────────────────► │                             │
│  │ Foreground Service  │  │   GET /api/files        │  • File Queue & Downloads   │
│  │ + Partial WakeLock  │  │   GET/POST /api/clipboard│  • Two-Way Clipboard Sync   │
│  │ + High-Perf WifiLock│  │   GET /api/stream       │  • HTML5 <video> / <audio>  │
│  └──────────┬──────────┘  │   (206 Partial Content) │    Inline Range Player      │
│             │             │                         └─────────────────────────────┘
│  ┌──────────▼──────────┐  │
│  │   ContentResolver   │  │
│  │  InputStream.skip() │  │
│  │  64 KB Chunk Loop   │  │
│  └─────────────────────┘  │
└───────────────────────────┘
```

1. **Inline Range Negotiation:** `GET /api/stream` responds with `Accept-Ranges: bytes` and `Content-Disposition: inline`, enabling native `<video>` and `<audio>` playback directly in the browser.
2. **On-Demand Byte Seeking:** When the user scrubs the video timeline, the browser sends `Range: bytes=start-end`. Kineto resolves exact byte bounds via `OpenableColumns.SIZE`, advances the `ContentResolver` `InputStream` to `start`, and streams only the requested chunk with `HTTP 206 Partial Content` over a **64 KB buffer**.
3. **Bidirectional Clipboard Sync:** `ClipboardHandoff` tracks versioned state across both endpoints—`GET /api/clipboard` pushes phone clipboard updates to the polling PC browser every 2 seconds, while `POST /api/clipboard` writes incoming PC text directly to Android's `ClipboardManager` and updates the **PC browser** tab UI.
4. **Clean Socket & Power Management:** Closing the browser player clears `player.src` and aborts active range connections immediately, while stopping the Android service releases `PARTIAL_WAKE_LOCK` and `WifiLock` cleanly.

---

## Tech Stack

* **Language:** Kotlin
* **UI Framework:** Jetpack Compose (Material 3 + Adaptive Monochrome Launcher Icon)
* **Backend & Streaming:** Embedded local HTTP/1.1 server with PIN authentication, `ContentResolver` streaming, and `Range` (`206 Partial Content`) support
* **Discovery & Pairing:** Android NFC (`Ndef` / HCE), QR code handoff, and local LAN discovery
* **Web Client:** Self-contained vanilla HTML5, CSS3, and JavaScript (`assets/index.html`)
* **Minimum SDK:** Android 11 (API 30)

---

## Building From Source

```bash
# Clone the repository
git clone [https://github.com/atharvakhade2007-cyber/kineto.git](https://github.com/atharvakhade2007-cyber/kineto.git)
cd kineto

# Build debug APK
./gradlew :app:assembleDebug

# Build release APK
./gradlew :app:assembleRelease
```

---

## Permissions & Privacy

Kineto collects **zero analytics, telemetry, or external network data**. Every byte stays strictly on your local USB or Wi-Fi connection.

| Permission | Purpose |
| :--- | :--- |
| `INTERNET` & `ACCESS_NETWORK_STATE` | Binds the local HTTP server to your USB tethering or Wi-Fi network interface. |
| `FOREGROUND_SERVICE` & `FOREGROUND_SERVICE_DATA_SYNC` | Keeps active transfers and media streams running reliably in the background. |
| `WAKE_LOCK` | Holds a `PARTIAL_WAKE_LOCK` and `WifiLock` so streaming continues uninterrupted with the screen off. |
| `POST_NOTIFICATIONS` | Shows the persistent active-server notification with a one-tap **Stop** control. |
| `NFC` | Supports instant NFC tap-to-pair handoff between Android devices. |

---

## License

Distributed under the **Apache License 2.0**. See [`LICENSE`](LICENSE) for full details.
