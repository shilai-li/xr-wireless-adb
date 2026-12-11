#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APK_PATH="$ROOT_DIR/dist/xr-wireless-adb.apk"
PKG="com.xr.wirelessadb"
PORT="${ADB_TCP_PORT:-5555}"

SERIAL="${1:-}"
if [[ -z "$SERIAL" ]]; then
  # Prefer a USB-connected Pico / swan device, otherwise fall back to first USB device.
  SERIAL="$(adb devices -l | awk '$2=="device" && $0 ~ /usb:/ && ($0 ~ /swan/ || $0 ~ /B3110/ || $0 ~ /pico/i) {print $1; exit}')"
  if [[ -z "$SERIAL" ]]; then
    SERIAL="$(adb devices -l | awk '$2=="device" && $0 ~ /usb:/ {print $1; exit}')"
  fi
fi

if [[ -z "$SERIAL" ]]; then
  echo "ERROR: No USB-connected ADB device found. Connect your Pico headset via USB or pass the serial:" >&2
  echo "  ./provision.sh <device-serial>" >&2
  exit 1
fi

if [[ ! -f "$APK_PATH" ]]; then
  echo "==> APK not built yet; running ./build.sh..."
  "$ROOT_DIR/build.sh"
fi

echo "==> Target device: $SERIAL"
MODEL="$(adb -s "$SERIAL" shell getprop ro.product.model | tr -d '\r')"
ANDROID_VER="$(adb -s "$SERIAL" shell getprop ro.build.version.release | tr -d '\r')"
SDK_VER="$(adb -s "$SERIAL" shell getprop ro.build.version.sdk | tr -d '\r')"
echo "    Model: $MODEL | Android $ANDROID_VER (API $SDK_VER)"

echo "==> Installing $APK_PATH..."
adb -s "$SERIAL" install -r -g "$APK_PATH"

echo "==> Granting WRITE_SECURE_SETTINGS and notification permissions..."
adb -s "$SERIAL" shell pm grant "$PKG" android.permission.WRITE_SECURE_SETTINGS
adb -s "$SERIAL" shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null || true

echo "==> Whitelisting $PKG from Doze & background restrictions..."
adb -s "$SERIAL" shell dumpsys deviceidle whitelist "+$PKG" >/dev/null 2>&1 || true
adb -s "$SERIAL" shell cmd appops set "$PKG" RUN_IN_BACKGROUND allow 2>/dev/null || true
adb -s "$SERIAL" shell cmd appops set "$PKG" RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true

echo "==> Applying persistent ADB & Wi-Fi settings..."
adb -s "$SERIAL" shell settings put global development_settings_enabled 1
adb -s "$SERIAL" shell settings put global adb_enabled 1
adb -s "$SERIAL" shell settings put global adb_allowed_connection_time 0
adb -s "$SERIAL" shell settings put global wifi_sleep_policy 2

CURRENT_TCP_PORT="$(adb -s "$SERIAL" shell getprop service.adb.tcp.port | tr -d '\r')"
if [[ "$CURRENT_TCP_PORT" != "$PORT" ]]; then
  echo "==> Enabling TCP/IP ADB on port $PORT (adb tcpip $PORT)..."
  adb -s "$SERIAL" tcpip "$PORT"
  sleep 2
  adb -s "$SERIAL" wait-for-device
else
  echo "==> TCP/IP ADB already listening on port $PORT."
fi

echo "==> Starting XR Wireless ADB guard service & UI..."
adb -s "$SERIAL" shell am start -n "$PKG/.MainActivity" >/dev/null
sleep 1

WIFI_IP="$(adb -s "$SERIAL" shell "ip -4 addr show wlan0 2>/dev/null | awk '/inet / {split(\$2,a,\"/\"); print a[1]; exit}'" | tr -d '\r')"
GRANTED="$(adb -s "$SERIAL" shell "dumpsys package $PKG | grep -E 'android.permission.WRITE_SECURE_SETTINGS: granted=true' | head -n 1" | tr -d '\r')"
SERVICE_PORT="$(adb -s "$SERIAL" shell getprop service.adb.tcp.port | tr -d '\r')"

echo ""
echo "=========================================================="
echo " Provisioning complete for $MODEL ($SERIAL)"
echo "=========================================================="
echo " Package:                $PKG"
echo " WRITE_SECURE_SETTINGS:  $([[ -n "$GRANTED" ]] && echo "GRANTED" || echo "CHECK FAILED")"
echo " service.adb.tcp.port:   ${SERVICE_PORT:-unset}"
if [[ -n "$WIFI_IP" ]]; then
  echo " Connect wirelessly:     adb connect ${WIFI_IP}:${PORT}"
else
  echo " Wi-Fi IP:               (not connected to Wi-Fi yet)"
fi
echo "=========================================================="
