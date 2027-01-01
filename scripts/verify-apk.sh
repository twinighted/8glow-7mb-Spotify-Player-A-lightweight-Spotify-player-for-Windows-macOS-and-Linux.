#!/usr/bin/env bash
# Verify the release APK: signature, identity, target SDK, ABI, and repo guard rails.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
: "${ANDROID_HOME:=${ANDROID_SDK_ROOT:-/tmp/android-sdk}}"
BT="$(ls -d "$ANDROID_HOME"/build-tools/* 2>/dev/null | sort -V | tail -1)"
APK="${1:-$ROOT/android-out/rustify-mobile-0.2.7-arm64-v8a.apk}"

# apksigner and aapt2 need java on PATH.
if ! command -v java >/dev/null 2>&1; then
  for candidate in "${JAVA_HOME:-}" /tmp/tools/jdk "$ROOT/.jdk"; do
    if [ -n "$candidate" ] && [ -x "$candidate/bin/java" ]; then
      export JAVA_HOME="$candidate"
      export PATH="$candidate/bin:$PATH"
      break
    fi
  done
fi

if [ ! -f "$APK" ]; then
  echo "APK not found: $APK" >&2
  exit 1
fi

echo "== Signature =="
"$BT/apksigner" verify --verbose --print-certs "$APK" | grep -E "Verifies|Verified using|Signer #1 certificate DN|Signer #1 certificate SHA-256" || true
"$BT/apksigner" verify "$APK"

echo "== Identity =="
BADGING="$("$BT/aapt2" dump badging "$APK")"
printf '%s\n' "$BADGING" | sed -n -E '/^package:|^minSdkVersion:|^targetSdkVersion:|^application-label:|^application-icon-/p' | sed -n '1,12p'

# Case-pattern matching avoids grep -q after a pipe, which can abort under pipefail with SIGPIPE.
require_in() {
  case "$1" in
    *"$2"*) ;;
    *) echo "$3" >&2; exit 1 ;;
  esac
}
require_in "$BADGING" "package: name='io.github.twinighted.rustifymobile' versionCode='20700' versionName='0.2.7'" "Unexpected package name or version in APK"
require_in "$BADGING" "targetSdkVersion:'36'" "targetSdkVersion is not 36"
require_in "$BADGING" "minSdkVersion:'33'" "minSdkVersion is not 33"
require_in "$BADGING" "native-code: 'arm64-v8a'" "arm64-v8a native code missing"
if printf '%s\n' "$BADGING" | grep -E "native-code:.*(armeabi|x86)" >/dev/null; then
  echo "Unexpected ABI in APK" >&2
  exit 1
fi

echo "== Native library =="
LISTING="$(unzip -l "$APK")"
printf '%s\n' "$LISTING" | grep -E "lib/"
require_in "$LISTING" "lib/arm64-v8a/librustify_core.so" "Missing arm64-v8a librustify_core.so in APK"
require_in "$LISTING" "lib/arm64-v8a/libdiscord_partner_sdk.so" "Missing arm64-v8a libdiscord_partner_sdk.so in APK"

# Rich Presence only: the Social SDK's unused audio/calling extras must stay removed.
for banned in RECORD_AUDIO FOREGROUND_SERVICE_MICROPHONE BLUETOOTH BLUETOOTH_CONNECT BLUETOOTH_SCAN; do
  if printf '%s\n' "$BADGING" | grep -E "uses-permission: name='android.permission.$banned'" >/dev/null; then
    echo "Unexpected permission kept from the Discord SDK manifest: $banned" >&2
    exit 1
  fi
done

echo "== 16 KB page alignment =="
"$BT/zipalign" -c -P 16 4 "$APK"

echo "== Guard rails =="
JAVA_SOURCES="$(find "$ROOT/android/app/src" -name "*.java")"
if [ -n "$JAVA_SOURCES" ]; then
  echo "Java sources are not allowed; the Android shell must be Kotlin only." >&2
  exit 1
fi
if grep -rnE "android\.webkit|WebView|GLSurfaceView" "$ROOT/android/app/src/main/kotlin" >/dev/null; then
  echo "WebView or GLSurfaceView found in the Kotlin shell." >&2
  exit 1
fi
# Hardware key handling stays forbidden (touch only). The platform MediaSession is allowed:
# it drives the system media panel, lock screen and HyperOS island, and listens to no hardware keys.
if grep -rnE "onKeyDown|onKeyUp|dispatchKeyEvent|KEYCODE_" "$ROOT/android/app/src/main/kotlin" >/dev/null; then
  echo "Keyboard or media key handling found; touch only." >&2
  exit 1
fi

echo "APK verified: $APK"
