# 🎙️ CallCapture v1.0.0 — Minimalist Privacy-First Call Recorder

Welcome to **CallCapture v1.0.0**! A lightweight, privacy-first standalone Android call recorder (`com.nhs.callcapture`) powered by an isolated privileged `app_process` audio daemon (`com.nhs.callcapture.shell`).

---

### ✨ Core Features

- **📞 Two-Way Cellular & VoWiFi Recording**: Captures cellular calls via `AudioSource.VOICE_CALL` with automatic handover to `AudioPolicy` mixer (`MODE_IN_COMMUNICATION` / `MODE_COMMUNICATION_REDIRECT`) and `TelecomManager.isInManagedCall()` detection.
- **💬 Two-Way VoIP Recording (16 Apps)**: Supports **WhatsApp**, **WhatsApp Business**, **Telegram** (Standard, Direct, Beta), **Telegram X**, **Signal**, **Viber**, **Google Meet**, **imo** (Standard, HD, Lite), **Messenger**, **Google Voice**, **Zoom**, and **WeChat** via `AudioPolicy` (`USAGE_VOICE_COMMUNICATION` loopback) + non-privacy-sensitive `MIC` with `isClientSilenced()` protection.
- **🔑 Triple Privilege Bootstrap**: Supports **Root (`su`)**, **ADB Wi-Fi** (`127.0.0.1` self-pairing via mDNS + notification `RemoteInput`), and **Shizuku** (`IShizukuService`), with `BootReceiver` + `WorkManager` keep-alive.
- **🎧 Multiple Formats & Clean Organization**: Encodes 48 kHz stereo PCM to **M4A (AAC-LC)**, **OGG (Opus)**, **AAC (ADTS)**, or **WAV** with automatic pure-silence filtering and per-app folder organization (`Recordings/CallCapture/<AppFolder>/` or custom SAF folder).
- **▶️ Built-in Screen-Off Player & Actions**: Search, app filter chips, inline playback (`PlaybackService`), and 3-dot menu (**Rename**, **Locate**, **Share** via `FileProvider`, **Delete**).
- **🏷️ Caller ID Enrichment**: Optional `VoipNotificationListener` (call-notification-only extraction) and `CallLogLookup` for cellular caller names/directions.
- **🔄 GitHub Update Checker**: Automatic 24-hour background check and manual **Check for Updates** in **About**.

---

### 📦 Installation

1. Download **`CallCapture-v1.0.0.apk`** from the Assets below.
2. Install on Android 12+ (`minSdk 31`, tested on Android 17 / `RMX3371`).
3. Open **CallCapture** → **Setup** and grant **Root** (KernelSU/Magisk), **Shizuku**, or pair **ADB Wi-Fi** (Wireless Debugging).
4. Tap **Active · ROOT** (or status pill) in **Settings** to run the audio & daemon self-test.

---

### 🔒 Privacy & Security

- **Zero invasive app permissions**: The Android app manifest declares **no** `RECORD_AUDIO`, `READ_PHONE_STATE`, `WRITE_EXTERNAL_STORAGE`, `READ_EXTERNAL_STORAGE`, or `MANAGE_EXTERNAL_STORAGE` permissions.
- **Mutual HMAC Loopback IPC**: `127.0.0.1` socket with fresh client/daemon nonces, peer UID verification (`/proc/net/tcp` + `ConnectivityManager`), and per-launch `launchToken` service waking.
- **100% local & offline**: No analytics, no telemetry, and no cloud uploads (network is used only for optional GitHub release update checks).

---

### 💬 Feedback & Community

Found an issue or want to request a feature?
- **Issues**: [GitHub Issues](https://github.com/Nsohan/CallCapture/issues)
- **Repository**: [Nsohan/CallCapture](https://github.com/Nsohan/CallCapture)
