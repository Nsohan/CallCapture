# CallCapture

A minimalist, privacy-first standalone Android call recorder (`com.nhs.callcapture`) using an isolated privileged `app_process` audio daemon (`com.nhs.callcapture.shell`).

## Key Highlights

- **Zero invasive app permissions:** The Android app manifest declares **no** `RECORD_AUDIO`, `READ_PHONE_STATE`, `WRITE_EXTERNAL_STORAGE`, `READ_EXTERNAL_STORAGE`, or `MANAGE_EXTERNAL_STORAGE` permissions.
- **Two-way cellular & VoWiFi recording:** Uses `AudioSource.VOICE_CALL` with automatic handover to the `AudioPolicy` mixer (`MODE_IN_COMMUNICATION` / `MODE_COMMUNICATION_REDIRECT`) and `TelecomManager.isInManagedCall()` verification.
- **Two-way VoIP recording:** Uses `AudioPolicy` (`USAGE_VOICE_COMMUNICATION` loopback) + non-privacy-sensitive `MIC` with `isClientSilenced()` mic-drop protection and `MODE_RINGTONE` preservation.
- **16 supported calling apps:**
  - Cellular Phone Calls (including VoWiFi)
  - WhatsApp (`com.whatsapp`), WhatsApp Business (`com.whatsapp.w4b`)
  - Telegram (`org.telegram.messenger`, `org.telegram.messenger.web`, `org.telegram.messenger.beta`), Telegram X (`org.thunderdog.challegram`)
  - Signal (`org.thoughtcrime.securesms`)
  - Viber (`com.viber.voip`)
  - Google Meet (`com.google.android.apps.tachyon`)
  - imo (`com.imo.android.imoim`, `com.imo.android.imoimhd`, `com.imo.android.imoimlite`)
  - Facebook Messenger (`com.facebook.orca`)
  - Google Voice (`com.google.android.apps.googlevoice`)
  - Zoom (`us.zoom.videomeetings`)
  - WeChat (`com.tencent.mm`)
- **Triple privilege bootstrap:** Supports **Root (`su`)**, **ADB Wi-Fi** (self-pairing over `127.0.0.1` via mDNS + notification `RemoteInput`), and **Shizuku** (`IShizukuService`).
- **Mutual HMAC loopback IPC:** `127.0.0.1` TCP socket with fresh client/server nonces, peer UID verification (`/proc/net/tcp` + `ConnectivityManager.getConnectionOwnerUid`), and on-demand `am start-foreground-service` waking.
- **Flexible formats & storage:** Encodes 48 kHz stereo PCM to **M4A** (AAC-LC), **OGG** (Opus), **AAC** (ADTS), or **WAV**, with pure-silence filtering (`--drop-silent`) and per-app folder organization (`Recordings/CallCapture/<AppFolder>/` or custom SAF folder).
- **Minimalist Material 3 UI:** Recording browser with app filter chips, search, inline screen-off playback (`PlaybackService`), guided setup, and 1-tap audio/daemon diagnostics.

## Architecture

- **`:shellserver` (`shellserver/src/com/nhs/callcapture/shell/`)**: Compiled into `app/src/main/assets/callcapture-daemon.jar` via `shellserver/build.ps1`. Runs via `app_process` as `root` (`uid=0`) or `shell` (`uid=2000`), watches call state (`CallWatch` with statically pinned `TelephonyCallback` + `AudioManager.OnModeChangedListener`), captures audio (`PhoneCapture` / `VoipCapture`), encodes (`AudioEncoder`), and serves staged files over `LoopbackServer`.
- **`:app` (`app/src/main/java/com/nhs/callcapture/`)**:
  - `bootstrap/`: `BootstrapManager`, `RootShell`, `AdbShell`, `AdbPairingService`, `MdnsDiscovery`, `ShellGrant`, `ShizukuShell`
  - `calls/`: `VoipApps`, `VoipCallNotes`, `VoipNotificationListener`, `CallLogLookup`, `FileNaming`
  - `capture/`: `DaemonClient`, `CallMonitorService`, `RecordingSaver`, `RecorderKeepAlive`, `BootReceiver`
  - `playback/`: `PlaybackService`, `AudioPlayerController`
  - `ui/`: `MainActivity`, `HomeScreen`, `SetupScreen`, `SettingsScreen`, `DiagnosticsSheet`, `Theme`

## Building

### Prerequisites
- JDK 21
- Android SDK (`compileSdk = 36`, `targetSdk = 36`, `minSdk = 31`, `build-tools = 35.0.0`)

### 1. Build the `:shellserver` daemon (Windows PowerShell)
```powershell
powershell -ExecutionPolicy Bypass -File .\shellserver\build.ps1
```
This compiles and dexes the daemon into `app/src/main/assets/callcapture-daemon.jar`.

### 2. Build the Android APK
```powershell
.\gradlew.bat :app:assembleDebug --no-daemon
```
Output APK: `app/build/outputs/apk/debug/app-debug.apk`
