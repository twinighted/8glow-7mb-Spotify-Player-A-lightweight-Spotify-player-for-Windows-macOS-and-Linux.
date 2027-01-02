#!/usr/bin/env bash
# Verify the release APK: signature, identity, target SDK, ABI, SDK removal and guard rails.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
: "${ANDROID_HOME:=${ANDROID_SDK_ROOT:-/tmp/android-sdk}}"
BT="$(ls -d "$ANDROID_HOME"/build-tools/* 2>/dev/null | sort -V | tail -1)"
APK="${1:-$ROOT/android-out/rustify-mobile-0.2.9.12.1-ab-arm64-v8a.apk}"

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
require_absent() {
  case "$1" in
    *"$2"*) echo "$3" >&2; exit 1 ;;
    *) ;;
  esac
}
require_in "$BADGING" "package: name='io.github.twinighted.rustifymobile' versionCode='20913' versionName='0.2.9.12.1 AB'" "Unexpected package name or version in APK"
require_in "$BADGING" "application-label:'Spotify'" "Application label is not Spotify"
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
require_in "$LISTING" "assets/dexopt/baseline.prof" "Missing baseline profile in APK"
TMP_PROF="$(mktemp)"
unzip -p "$APK" assets/dexopt/baseline.prof > "$TMP_PROF"
PROF_SIZE="$(wc -c < "$TMP_PROF")"
if [ "$PROF_SIZE" -lt 80 ] || ! head -c 3 "$TMP_PROF" | grep -qa '^pro'; then
    rm -f "$TMP_PROF"
    echo "FAIL: baseline profile is empty or invalid" >&2
    exit 1
fi
rm -f "$TMP_PROF"
for gone in libdiscord_partner_sdk.so libwebrtc.jar discord_partner_sdk.jar; do
  require_absent "$LISTING" "$gone" "Removed Discord SDK file is still in the APK: $gone"
done

# Rich Presence no longer bundles the Discord Social SDK's audio/calling extras.
for banned in RECORD_AUDIO FOREGROUND_SERVICE_MICROPHONE BLUETOOTH BLUETOOTH_CONNECT BLUETOOTH_SCAN; do
  if printf '%s\n' "$BADGING" | grep -E "uses-permission: name='android.permission.$banned'" >/dev/null; then
    echo "Unexpected permission in APK: $banned" >&2
    exit 1
  fi
done

echo "== Manifest: no :discord process, OAuth redirect present =="
MANIFEST_TREE="$("$BT/aapt2" dump xmltree --file AndroidManifest.xml "$APK")"
require_absent "$MANIFEST_TREE" "DiscordPresenceService" "DiscordPresenceService is still in AndroidManifest.xml"
require_absent "$MANIFEST_TREE" "DiscordHostActivity" "DiscordHostActivity is still in AndroidManifest.xml"
require_absent "$MANIFEST_TREE" ":discord" ":discord process is still declared in AndroidManifest.xml"
require_in "$MANIFEST_TREE" "rustifymobile" "Missing rustifymobile OAuth redirect scheme in AndroidManifest.xml"
require_in "$MANIFEST_TREE" "authorize" "Missing authorize host in AndroidManifest.xml"
require_in "$MANIFEST_TREE" "/callback" "Missing /callback path in AndroidManifest.xml"
require_in "$MANIFEST_TREE" "DiscordOAuthCallbackActivity" "Missing DiscordOAuthCallbackActivity in AndroidManifest.xml"
require_in "$MANIFEST_TREE" "android.intent.category.BROWSABLE" "Missing BROWSABLE category for OAuth redirect"
require_in "$MANIFEST_TREE" "android.intent.category.DEFAULT" "Missing DEFAULT category for OAuth redirect"
if printf '%s\n' "$BADGING" | grep -E "uses-permission: name='android.permission.(RECORD_AUDIO|FOREGROUND_SERVICE_MICROPHONE|MODIFY_AUDIO_SETTINGS|BLUETOOTH|BLUETOOTH_CONNECT|BLUETOOTH_SCAN)'" >/dev/null; then
  echo "Unexpected SDK-only permission kept" >&2
  exit 1
fi

echo "== DEX: gateway and OAuth present, SDK absent =="
TMP_DEX="$(mktemp -d)"
trap 'rm -rf "$TMP_DEX"' EXIT
unzip -q "$APK" 'classes*.dex' -d "$TMP_DEX"
DEXDUMP="$("$BT/dexdump" -d "$TMP_DEX"/classes*.dex 2>/dev/null || true)"
for class in \
  'Lio/github/twinighted/rustifymobile/core/DiscordGatewayClient;' \
  'Lio/github/twinighted/rustifymobile/core/DiscordGatewayPresence;' \
  'Lio/github/twinighted/rustifymobile/core/DiscordConnection;' \
  'Lio/github/twinighted/rustifymobile/core/DiscordGatewayDiagnostics;'
do
  if ! printf '%s\n' "$DEXDUMP" | grep -a "Class descriptor  : .$class" >/dev/null; then
    echo "Required class missing from APK dex: $class" >&2
    exit 1
  fi
done
for gone in \
  'DiscordPresenceService' \
  'DiscordHostActivity' \
  'DiscordRichPresence' \
  'DiscordSocialSdkInit' \
  'com.discord.socialsdk' \
  'org.webrtc' \
  'Lcom/discord/' \
  'discord_partner_sdk' \
  'libdiscord_partner_sdk' \
  'nativeDiscordAvailable' \
  'nativeDiscordStart'
do
  if printf '%s\n' "$DEXDUMP" | grep -a "$gone" >/dev/null; then
    echo "Removed Discord SDK class or symbol is still in APK dex: $gone" >&2
    exit 1
  fi
done
for need in \
  'gateway.discord.gg' \
  'https://discord.com/oauth2/authorize' \
  'https://discord.com/api/oauth2/token' \
  'rustifymobile://authorize/callback' \
  'openid sdk.social_layer_presence' \
  'Bearer ' \
  'code_challenge_method' \
  'external-assets'
do
  if ! printf '%s\n' "$DEXDUMP" | grep -a -F "$need" >/dev/null; then
    echo "Required Discord gateway/OAuth string missing from APK dex: $need" >&2
    exit 1
  fi
done
if printf '%s\n' "$DEXDUMP" | grep -aE 'discord\.com[^[:space:]]*oauth2/device' >/dev/null; then
  echo "Old Discord device-flow strings are still in APK dex" >&2
  exit 1
fi

echo "== AB experiment guard rails =="
if grep -rn "LiquidGlassLens" "$ROOT/android/app/src/main/kotlin" >/dev/null; then
  echo "AB build still references the bending LiquidGlassLens" >&2
  exit 1
fi
if grep -rn "drawFog" "$ROOT/android/app/src/main/kotlin" >/dev/null; then
  echo "AB build still has the rectangular fog drawer" >&2
  exit 1
fi
if [ -e "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/ui/LiquidGlass.kt" ]; then
  echo "LiquidGlass.kt still exists in the AB build" >&2
  exit 1
fi
if ! grep -q "DockFog" "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/ui/GlassTabBar.kt"; then
  echo "AB dock is missing the fog inside the pill" >&2
  exit 1
fi
if ! grep -q "HIT_MERGE_MS = 100L" "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/ui/BpmPulse.kt"; then
  echo "AB pulse is missing the 100 ms hit merge rule" >&2
  exit 1
fi
if ! grep -q "A new beat index is always accepted" "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/ui/BpmPulse.kt"; then
  echo "AB pulse may drop beat-grid hits on high-refresh screens" >&2
  exit 1
fi
if ! grep -q "tabStripBlur" "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/ui/GlassTabBar.kt"; then
  echo "AB dock does not honor the optional strip blur setting" >&2
  exit 1
fi

echo "== Source guard rails =="
for gone_file in \
  "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/core/DiscordRichPresence.kt" \
  "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/core/DiscordPresenceProtocol.kt" \
  "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/core/DiscordPresenceService.kt" \
  "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/core/DiscordHostActivity.kt" \
  "$ROOT/rust/src/discord.rs" \
  "$ROOT/android/app/libs/discord_partner_sdk.jar" \
  "$ROOT/android/app/libs/libwebrtc.jar" \
  "$ROOT/android/app/src/main/jniLibs/arm64-v8a/libdiscord_partner_sdk.so"
do
  if [ -e "$gone_file" ]; then
    echo "Removed Discord SDK file still exists: $gone_file" >&2
    exit 1
  fi
done
SOURCE_PATHS=("$ROOT/android/app/src/main/kotlin" "$ROOT/android/app/src/main/res" "$ROOT/android/app/src/main/AndroidManifest.xml" "$ROOT/rust/src" "$ROOT/android/app/build.gradle.kts" "$ROOT/android/app/proguard-rules.pro")
[ -d "$ROOT/android/app/src/main/assets" ] && SOURCE_PATHS+=("$ROOT/android/app/src/main/assets")
if grep -rnE 'DiscordRichPresence|DiscordPresenceProtocol|DiscordPresenceService|DiscordHostActivity|discord_partner_sdk|libdiscord_partner_sdk|DiscordSocialSdkInit|com\.discord\.socialsdk|nativeDiscord|discord\.com[^[:space:]"]*oauth2/device' \
  "${SOURCE_PATHS[@]}" >/dev/null; then
  echo "Old Discord SDK or device-flow reference still exists in active source:" >&2
  grep -rnE 'DiscordRichPresence|DiscordPresenceProtocol|DiscordPresenceService|DiscordHostActivity|discord_partner_sdk|libdiscord_partner_sdk|DiscordSocialSdkInit|com\.discord\.socialsdk|nativeDiscord|discord\.com[^[:space:]"]*oauth2/device' \
    "${SOURCE_PATHS[@]}" >&2 || true
  exit 1
fi
CALLBACK_ACTIVITY="$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/DiscordOAuthCallbackActivity.kt"
if [ ! -f "$CALLBACK_ACTIVITY" ]; then
  echo "DiscordOAuthCallbackActivity.kt is missing" >&2
  exit 1
fi
if ! grep -q 'DiscordConnection.handleRedirect' "$CALLBACK_ACTIVITY"; then
  echo "DiscordOAuthCallbackActivity does not handle the Discord OAuth redirect" >&2
  exit 1
fi
if ! grep -q 'rustifymobile' "$CALLBACK_ACTIVITY"; then
  echo "DiscordOAuthCallbackActivity does not name the redirect URI scheme" >&2
  exit 1
fi
if ! grep -q 'Last Discord sign-in attempt' "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/core/DiscordGatewayDiagnostics.kt"; then
  echo "Diagnostics is missing the last Discord sign-in attempt line" >&2
  exit 1
fi

if grep -rnE "SetupGuide|setup_guide|setupGuide|UpdateChecker|update_checker|checkForUpdate|chromecast|CastButton|MediaRoute" \
  "${SOURCE_PATHS[@]}" >/dev/null; then
  echo "Removed starter guide, update checker or cast reference still exists in active source:" >&2
  grep -rnE "SetupGuide|setup_guide|setupGuide|UpdateChecker|update_checker|checkForUpdate|chromecast|CastButton|MediaRoute" \
    "${SOURCE_PATHS[@]}" >&2 || true
  exit 1
fi
if ! grep -q 'status_display_type' "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/core/DiscordGatewayClient.kt"; then
  echo "Discord gateway is missing status_display_type for the Listening card" >&2
  exit 1
fi
if ! grep -q 'activity.put("type", 2)' "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/core/DiscordGatewayClient.kt"; then
  echo "Discord activity type is not Listening (2)" >&2
  exit 1
fi

echo "== Clean edition guard =="
for gone_file in \
  "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/core/SpyLogger.kt" \
  "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/core/SpyLogProvider.kt"
do
  if [ -e "$gone_file" ]; then
    echo "Logging code from the Spyware edition exists in this clean build: $gone_file" >&2
    exit 1
  fi
done
if grep -rnE 'Spyware|SpyLogger|SpyLogProvider' "${SOURCE_PATHS[@]}" >/dev/null; then
  echo "Spyware logging references exist in active source:" >&2
  grep -rnE 'Spyware|SpyLogger|SpyLogProvider' "${SOURCE_PATHS[@]}" >&2 || true
  exit 1
fi
if printf '%s\n' "$DEXDUMP" | grep -aE 'Spyware|SpyLogger|SpyLogProvider' >/dev/null; then
  echo "Spyware logging strings or symbols are still in the APK dex" >&2
  exit 1
fi

echo "== 16 KB page alignment =="
"$BT/zipalign" -c -P 16 4 "$APK"

echo "== General guard rails =="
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
