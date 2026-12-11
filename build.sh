#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_DIR="$ROOT_DIR/app"
BUILD_DIR="$ROOT_DIR/build"
DIST_DIR="$ROOT_DIR/dist"
KEYSTORE_DIR="$ROOT_DIR/.keystore"
KEYSTORE_PATH="$KEYSTORE_DIR/xr-wireless-adb.jks"
KEY_ALIAS="xr-wireless-adb"
KEY_PASS="xrwirelessadb"
OUT_APK="$DIST_DIR/xr-wireless-adb.apk"

# Locate Android SDK
SDK_DIR="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
if [[ ! -d "$SDK_DIR" ]]; then
  echo "ERROR: Android SDK not found at $SDK_DIR (set ANDROID_SDK_ROOT or ANDROID_HOME)." >&2
  exit 1
fi

BUILD_TOOLS_DIR="$(ls -d "$SDK_DIR"/build-tools/* 2>/dev/null | sort -V | tail -n 1)"
PLATFORM_DIR=""
for p in "$SDK_DIR/platforms/android-36" "$SDK_DIR/platforms/android-35" "$SDK_DIR/platforms/android-34"; do
  if [[ -f "$p/android.jar" ]]; then
    PLATFORM_DIR="$p"
    break
  fi
done
if [[ -z "$PLATFORM_DIR" ]]; then
  PLATFORM_DIR="$(ls -d "$SDK_DIR"/platforms/android-* 2>/dev/null | sort -V | tail -n 1)"
fi
ANDROID_JAR="$PLATFORM_DIR/android.jar"

if [[ -z "$BUILD_TOOLS_DIR" || ! -x "$BUILD_TOOLS_DIR/aapt2" ]]; then
  echo "ERROR: Android build-tools (aapt2/d8/zipalign/apksigner) not found in $SDK_DIR/build-tools." >&2
  exit 1
fi
if [[ ! -f "$ANDROID_JAR" ]]; then
  echo "ERROR: android.jar not found at $ANDROID_JAR." >&2
  exit 1
fi

AAPT2="$BUILD_TOOLS_DIR/aapt2"
D8="$BUILD_TOOLS_DIR/d8"
ZIPALIGN="$BUILD_TOOLS_DIR/zipalign"
APKSIGNER="$BUILD_TOOLS_DIR/apksigner"

# Prefer Java 17 or 21 for clean javac/d8 compatibility, fall back to PATH javac
JAVAC_BIN="$(command -v javac)"
KEYTOOL_BIN="$(command -v keytool)"
for candidate in \
  "$HOME/.local/share/mise/installs/java/17"*/bin \
  "$HOME/.local/share/mise/installs/java/21"*/bin \
  "/usr/lib/jvm/java-17-openjdk/bin" \
  "/usr/lib/jvm/java-21-openjdk/bin"; do
  if [[ -x "$candidate/javac" ]]; then
    JAVAC_BIN="$candidate/javac"
    [[ -x "$candidate/keytool" ]] && KEYTOOL_BIN="$candidate/keytool"
    break
  fi
done

echo "==> SDK:         $SDK_DIR"
echo "==> Build-tools: $(basename "$BUILD_TOOLS_DIR")"
echo "==> Platform:    $(basename "$PLATFORM_DIR")"
echo "==> javac:       $JAVAC_BIN"

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex" "$DIST_DIR" "$KEYSTORE_DIR"

echo "==> Compiling resources with aapt2..."
"$AAPT2" compile --dir "$APP_DIR/res" -o "$BUILD_DIR/res.zip"

echo "==> Linking resources & manifest..."
"$AAPT2" link \
  -o "$BUILD_DIR/unsigned.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$APP_DIR/AndroidManifest.xml" \
  --java "$BUILD_DIR/gen" \
  --auto-add-overlay \
  "$BUILD_DIR/res.zip"

echo "==> Compiling Java sources..."
mapfile -t JAVA_FILES < <(find "$APP_DIR/src" "$BUILD_DIR/gen" -name '*.java' | sort)
"$JAVAC_BIN" \
  -source 11 \
  -target 11 \
  -Xlint:all \
  -Xlint:-options \
  -cp "$ANDROID_JAR" \
  -d "$BUILD_DIR/classes" \
  "${JAVA_FILES[@]}"

echo "==> Dexing bytecode with d8..."
mapfile -t CLASS_FILES < <(find "$BUILD_DIR/classes" -name '*.class' | sort)
"$D8" \
  --release \
  --min-api 29 \
  --lib "$ANDROID_JAR" \
  --output "$BUILD_DIR/dex" \
  "${CLASS_FILES[@]}"

echo "==> Packaging classes.dex into APK..."
python3 - "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/dex/classes.dex" <<'PY'
import sys, zipfile
apk_path, dex_path = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk_path, 'a', compression=zipfile.ZIP_DEFLATED) as zf:
    zf.write(dex_path, 'classes.dex')
PY

echo "==> Aligning APK..."
"$ZIPALIGN" -f -p 4 "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/aligned.apk"

if [[ ! -f "$KEYSTORE_PATH" ]]; then
  echo "==> Generating local signing keystore at $KEYSTORE_PATH..."
  "$KEYTOOL_BIN" -genkeypair \
    -keystore "$KEYSTORE_PATH" \
    -storepass "$KEY_PASS" \
    -keypass "$KEY_PASS" \
    -alias "$KEY_ALIAS" \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -dname "CN=XR Wireless ADB, OU=Dev, O=Local, C=US" \
    >/dev/null 2>&1
fi

echo "==> Signing APK..."
"$APKSIGNER" sign \
  --ks "$KEYSTORE_PATH" \
  --ks-key-alias "$KEY_ALIAS" \
  --ks-pass "pass:$KEY_PASS" \
  --key-pass "pass:$KEY_PASS" \
  --out "$OUT_APK" \
  "$BUILD_DIR/aligned.apk"

"$APKSIGNER" verify "$OUT_APK"

SIZE_BYTES="$(stat -c%s "$OUT_APK")"
SIZE_KB="$(awk "BEGIN {printf \"%.1f\", $SIZE_BYTES/1024}")"
echo ""
echo "BUILD SUCCEEDED: $OUT_APK (${SIZE_KB} KB / ${SIZE_BYTES} bytes)"
