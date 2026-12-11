# XR Wireless ADB

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

A lightweight (~29 KB), zero-dependency Android utility and one-time USB provisioning script to keep Wireless ADB (`tcpip:5555`) and USB debugging settings active on **Pico Space Pro** (`B3110` / `swan`, Android 16 / API 36) and compatible Android XR headsets—without root.

## How It Works

Normally on Android / Pico OS, deep sleep, USB disconnects, Wi-Fi drops, or Android's 7-day ADB key expiry can interrupt wireless ADB sessions. **XR Wireless ADB** avoids this using standard Android APIs:

1. **One-Time USB Provisioning (`./provision.sh`)**
   - Builds (if needed) and installs the ~29 KB APK (`com.xr.wirelessadb`).
   - Grants `android.permission.WRITE_SECURE_SETTINGS` and `POST_NOTIFICATIONS` via ADB shell.
   - Whitelists the app from Doze / background restrictions (`dumpsys deviceidle whitelist` and `appops`).
   - Sets `development_settings_enabled=1`, `adb_enabled=1`, `adb_allowed_connection_time=0` (disables 7-day ADB authorization revocation), and `wifi_sleep_policy=2` (keeps Wi-Fi awake during sleep).
   - Enables TCP/IP ADB on port `5555` (`adb tcpip 5555`) and starts the guard service.
2. **Lightweight Background Event Listeners**
   - **`KeepAliveService`**: Foreground guard service listening for Wi-Fi reconnections / IP changes (`ConnectivityManager.NetworkCallback`), screen wake (`ACTION_SCREEN_ON`, `ACTION_USER_PRESENT`), and USB unplug (`ACTION_POWER_DISCONNECTED`).
   - **`BootReceiver`**: Direct Boot aware receiver for `LOCKED_BOOT_COMPLETED`, `BOOT_COMPLETED`, and `MY_PACKAGE_REPLACED`.
   - **`RecoveryJobService`**: Persisted `JobScheduler` fallback (periodic + unmetered network trigger) in case the foreground service is ever evicted.
3. **Minimal Dashboard UI (`MainActivity`)**
   - Displays live `adb connect <wifi-ip>:5555` command, `WRITE_SECURE_SETTINGS` grant status, loopback TCP/5555 probe status, guard toggles, manual **Recover Now**, and a timestamped event log.

## Requirements

- **Host PC**: Linux/macOS with `adb`, Java 17+ (`javac`, `keytool`), Python 3, and Android SDK (`build-tools` + `platforms/android-34+`, set via `ANDROID_SDK_ROOT` or `~/Android/Sdk`).
- **Headset**: Android 10+ (API 29+) XR headset with Developer Options & USB Debugging enabled (tested on Pico Space Pro `B3110`, Android 16 / API 36).

## Quick Start

```bash
git clone https://github.com/shilai-li/xr-wireless-adb.git
cd xr-wireless-adb

# Build the ~29 KB signed APK (dist/xr-wireless-adb.apk)
./build.sh

# Connect your headset via USB and provision it once
./provision.sh                 # auto-detects USB Pico device
# or specify a device serial explicitly:
./provision.sh <device-serial>
```

Once provisioned, disconnect the USB cable and connect wirelessly using the IP shown by `provision.sh` or inside the **XR Wireless ADB** app:

```bash
adb connect <headset-wifi-ip>:5555
```

You can override the TCP port if desired:

```bash
ADB_TCP_PORT=5555 ./provision.sh <device-serial>
```

## Project Structure

```text
xr-wireless-adb/
├── app/
│   ├── AndroidManifest.xml
│   ├── res/
│   └── src/com/xr/wirelessadb/
│       ├── AdbRecoveryManager.java  # WRITE_SECURE_SETTINGS enforcement & status probes
│       ├── BootReceiver.java        # Boot & package update receiver
│       ├── KeepAliveService.java    # Foreground guard (Wi-Fi, wake, USB disconnect)
│       ├── RecoveryJobService.java  # Persisted JobScheduler backup
│       └── MainActivity.java        # Status & control dashboard
├── build.sh                         # Pure Android SDK build (aapt2 + javac + d8 + apksigner)
├── provision.sh                     # One-time USB install, pm grant, whitelist, tcpip 5555
├── LICENSE                          # MIT License
└── README.md
```

## Android 16 / Pico Space Pro OS Notes

On non-rooted `user` builds (`ro.debuggable=0`, SELinux enforcing) such as Pico Space Pro Android 16:

- **Sleep / Wake / USB Unplug / Wi-Fi Reconnect**: Fully maintained without USB—`service.adb.tcp.port=5555` persists in memory while `XR Wireless ADB` enforces `adb_enabled=1`, `wifi_sleep_policy=2`, and `adb_allowed_connection_time=0`.
- **Full Headset Reboot**: Android clears the volatile `service.adb.tcp.port` property on reboot, and SELinux blocks both apps and `adb shell` from writing `service.adb.tcp.port` directly. Additionally, Pico OS omits `com.android.systemui/.wifi.WifiDebuggingActivity`, which causes AOSP's untrusted-network Wireless Debugging confirmation dialog to abort when toggling `adb_wifi_enabled`. After a **full reboot**, reconnect USB once and run `adb tcpip 5555` (or `./provision.sh`).
- **Security**: Opening TCP port `5555` allows ADB connections from devices on the same local network (still gated by Android's RSA key authorization, `ro.adb.secure=1`). Avoid using it on untrusted public Wi-Fi networks.

## License

This project is licensed under the [MIT License](LICENSE).
