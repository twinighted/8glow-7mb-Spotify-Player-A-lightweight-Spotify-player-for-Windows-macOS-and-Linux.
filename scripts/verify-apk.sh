#!/usr/bin/env bash
# Verify the release APK: signature, identity, target SDK, ABI, and repo guard rails.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
: "${ANDROID_HOME:=${ANDROID_SDK_ROOT:-/tmp/android-sdk}}"
BT="$(ls -d "$ANDROID_HOME"/build-tools/* 2>/dev/null | sort -V | tail -1)"
APK="${1:-$ROOT/android-out/rustify-mobile-0.2.7.7-arm64-v8a.apk}"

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
require_in "$BADGING" "package: name='io.github.twinighted.rustifymobile' versionCode='20707' versionName='0.2.7.7'" "Unexpected package name or version in APK"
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

# The Discord Social SDK JNI_OnLoad looks up these WebRTC helper classes. They must be
# in the APK dex (bundled from the official AAR's libwebrtc.jar).
if ! unzip -p "$APK" 'classes*.dex' | grep -a 'Lcom/discord/org/webrtc/ContextUtils;' >/dev/null; then
  echo "Missing com.discord.org.webrtc.ContextUtils from libwebrtc.jar in APK dex" >&2
  exit 1
fi
if ! unzip -p "$APK" 'classes*.dex' | grep -a 'Lcom/discord/DiscordDecoderStreamManager;' >/dev/null; then
  echo "Missing com.discord.DiscordDecoderStreamManager from libwebrtc.jar in APK dex" >&2
  exit 1
fi

# Rich Presence only: the Social SDK's unused audio/calling extras must stay removed.
for banned in RECORD_AUDIO FOREGROUND_SERVICE_MICROPHONE BLUETOOTH BLUETOOTH_CONNECT BLUETOOTH_SCAN; do
  if printf '%s\n' "$BADGING" | grep -E "uses-permission: name='android.permission.$banned'" >/dev/null; then
    echo "Unexpected permission kept from the Discord SDK manifest: $banned" >&2
    exit 1
  fi
done

echo "== Isolated Discord process =="
MANIFEST_TREE="$("$BT/aapt2" dump xmltree --file AndroidManifest.xml "$APK")"
# Extract the whole service element so name, exported and process must belong to the same node.
SERVICE_BLOCK="$(printf '%s\n' "$MANIFEST_TREE" | awk '
  function flush() {
    if (block ~ /DiscordPresenceService/) print block
    block = ""
  }
  /^[[:space:]]*E: service \(/ { flush(); block = $0; next }
  /^[[:space:]]*E: / { flush(); next }
  { if (block != "") block = block "\n" $0 }
  END { flush() }
')"
require_in "$SERVICE_BLOCK" 'io.github.twinighted.rustifymobile.core.DiscordPresenceService' "DiscordPresenceService is missing from AndroidManifest.xml"
require_in "$SERVICE_BLOCK" 'android:exported(0x01010010)=false' "DiscordPresenceService must not be exported"
require_in "$SERVICE_BLOCK" 'android:process(0x01010011)=":discord"' "DiscordPresenceService is not declared with android:process=\":discord\""
ACTIVITY_BLOCK="$(printf '%s\n' "$MANIFEST_TREE" | awk '
  function flush() {
    if (block ~ /DiscordHostActivity/) print block
    block = ""
  }
  /^[[:space:]]*E: activity \(/ { flush(); block = $0; next }
  /^[[:space:]]*E: / { flush(); next }
  { if (block != "") block = block "\n" $0 }
  END { flush() }
')"
require_in "$ACTIVITY_BLOCK" 'io.github.twinighted.rustifymobile.core.DiscordHostActivity' "DiscordHostActivity is missing from AndroidManifest.xml"
require_in "$ACTIVITY_BLOCK" 'android:exported(0x01010010)=false' "DiscordHostActivity must not be exported"
require_in "$ACTIVITY_BLOCK" 'android:process(0x01010011)=":discord"' "DiscordHostActivity is not declared with android:process=\":discord\""
TMP_DEX="$(mktemp -d)"
trap 'rm -rf "$TMP_DEX"' EXIT
unzip -q "$APK" 'classes*.dex' -d "$TMP_DEX"
DEXDUMP="$("$BT/dexdump" -d "$TMP_DEX"/classes*.dex 2>/dev/null || true)"
if ! printf '%s\n' "$DEXDUMP" | grep -a 'Class descriptor  : .Lio/github/twinighted/rustifymobile/core/DiscordPresenceService;' >/dev/null; then
  echo "DiscordPresenceService class missing from APK dex" >&2
  exit 1
fi
SERVICE_DUMP="$(printf '%s\n' "$DEXDUMP" | awk '
  /Class descriptor  : .Lio\/github\/twinighted\/rustifymobile\/core\/DiscordPresenceService;/ { in_class=1; print; next }
  /^Class #[0-9]/ { in_class=0 }
  in_class { print }
')"
CLIENT_DUMP="$(printf '%s\n' "$DEXDUMP" | awk '
  /Class descriptor  : .Lio\/github\/twinighted\/rustifymobile\/core\/DiscordRichPresence;/ { in_class=1; print; next }
  /^Class #[0-9]/ { in_class=0 }
  in_class { print }
')"
HOST_DUMP="$(printf '%s\n' "$DEXDUMP" | awk '
  /Class descriptor  : .Lio\/github\/twinighted\/rustifymobile\/core\/DiscordHostActivity;/ { in_class=1; print; next }
  /^Class #[0-9]/ { in_class=0 }
  in_class { print }
')"
if [ -z "$CLIENT_DUMP" ]; then
  echo "DiscordRichPresence main client missing from APK dex" >&2
  exit 1
fi
if [ -z "$HOST_DUMP" ]; then
  echo "DiscordHostActivity missing from APK dex" >&2
  exit 1
fi
if ! printf '%s\n' "$SERVICE_DUMP" | grep -a 'Lio/github/twinighted/rustifymobile/core/DiscordHostActivity;' >/dev/null; then
  echo "DiscordPresenceService dex does not start the host Activity" >&2
  exit 1
fi
if printf '%s\n' "$SERVICE_DUMP" | grep -aE 'DiscordSocialSdkInit|discord_partner_sdk|Ljava/lang/System;\.loadLibrary' >/dev/null; then
  echo "DiscordPresenceService dex must not load or touch the SDK before the host Activity" >&2
  exit 1
fi
if ! printf '%s\n' "$HOST_DUMP" | grep -a 'Lcom/discord/socialsdk/DiscordSocialSdkInit;.setEngineActivity' >/dev/null || printf '%s\n' "$HOST_DUMP" | grep -aE 'Ljava/lang/System;\.loadLibrary|discord_partner_sdk' >/dev/null; then
  echo "DiscordHostActivity dex must call setEngineActivity and must not add a second SDK load" >&2
  exit 1
fi
if printf '%s\n' "$CLIENT_DUMP" | grep -aE 'discord_partner_sdk|DiscordSocialSdkInit|Ljava/lang/System;\.loadLibrary|Lio/github/twinighted/rustifymobile/core/DiscordPresenceService;|Lio/github/twinighted/rustifymobile/core/DiscordHostActivity;' >/dev/null; then
  echo "Main-process DiscordRichPresence dex references the SDK, native load, service or host Activity" >&2
  exit 1
fi

echo "== Main-process gateway path =="
if ! printf '%s\n' "$DEXDUMP" | grep -a 'Class descriptor  : .Lio/github/twinighted/rustifymobile/core/DiscordGatewayClient;' >/dev/null; then
  echo "DiscordGatewayClient class missing from APK dex" >&2
  exit 1
fi
if ! printf '%s\n' "$DEXDUMP" | grep -a 'Class descriptor  : .Lio/github/twinighted/rustifymobile/core/DiscordGatewayPresence;' >/dev/null; then
  echo "DiscordGatewayPresence class missing from APK dex" >&2
  exit 1
fi
if ! printf '%s\n' "$DEXDUMP" | grep -a 'gateway.discord.gg' >/dev/null; then
  echo "Discord gateway host is missing from APK dex" >&2
  exit 1
fi
if grep -nE 'com\.discord\.socialsdk|DiscordSocialSdkInit|discord_partner_sdk|Ljava/lang/System;\.loadLibrary|DiscordPresenceService|DiscordHostActivity|DiscordRichPresence' "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/core/DiscordGatewayClient.kt" "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/core/DiscordGatewayPresence.kt" "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/core/DiscordGatewayDiagnostics.kt" >/dev/null; then
  echo "Gateway source references the old Discord SDK path" >&2
  exit 1
fi
# The legacy SDK client must remain in the build but nothing may call it on the new path.
OLD_CLIENT_REFS="$(grep -rl 'DiscordRichPresence' "$ROOT/android/app/src/main/kotlin" | grep -v '/core/DiscordRichPresence.kt$' | grep -v '/core/DiscordPresenceProtocol.kt$' || true)"
if [ -n "$OLD_CLIENT_REFS" ]; then
  echo "Legacy DiscordRichPresence is still called outside the kept old files:" >&2
  printf '%s\n' "$OLD_CLIENT_REFS" >&2
  exit 1
fi
if grep -nE 'DiscordPresenceProtocol|DiscordPresenceService|DiscordHostActivity|DiscordRichPresence' "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/MainActivity.kt" "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/core/PlayerController.kt" "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/ui/ScreensSettings.kt" >/dev/null; then
  echo "App code still calls the legacy Discord SDK path" >&2
  exit 1
fi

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
# The Discord SDK native library must never load on the app startup path.
if grep -nE 'DiscordRichPresence|discord_partner_sdk|libwebrtc' "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/RustifyApp.kt" >/dev/null; then
  echo "RustifyApp startup path references the Discord SDK; it must stay lazy." >&2
  exit 1
fi
# The SDK library loads only once, from DiscordSocialSdkInit's static initializer; app sources
# must not add a second System.loadLibrary("discord_partner_sdk") call.
SDK_LOADERS="$(grep -rl 'System.loadLibrary("discord_partner_sdk")' "$ROOT/android/app/src/main/kotlin" || true)"
if [ -n "$SDK_LOADERS" ]; then
  echo "Unexpected direct Discord SDK loadLibrary locations:" >&2
  printf '%s\n' "$SDK_LOADERS" >&2
  exit 1
fi
# SDK classes may be referenced only by the transparent host Activity in :discord.
SDK_REFS="$(grep -rlE 'com\.discord\.socialsdk|DiscordSocialSdkInit' "$ROOT/android/app/src/main/kotlin" || true)"
EXPECTED_SDK_REF="$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/core/DiscordHostActivity.kt"
if [ "$SDK_REFS" != "$EXPECTED_SDK_REF" ]; then
  echo "Unexpected Discord SDK class references:" >&2
  printf '%s\n' "$SDK_REFS" >&2
  exit 1
fi
if ! grep -q 'DiscordSocialSdkInit.setEngineActivity' "$EXPECTED_SDK_REF"; then
  echo "DiscordHostActivity must call DiscordSocialSdkInit.setEngineActivity on the main thread." >&2
  exit 1
fi
# Core.discord* native calls may be made only by the isolated service.
CORE_REFS="$(grep -rlE 'Core\.discord(Available|Start|SetToken|Update|Clear|Pump|Shutdown)' "$ROOT/android/app/src/main/kotlin" || true)"
EXPECTED_CORE_REF="$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/core/DiscordPresenceService.kt"
if [ "$CORE_REFS" != "$EXPECTED_CORE_REF" ]; then
  echo "Discord Core.discord call found outside DiscordPresenceService.kt:" >&2
  printf '%s\n' "$CORE_REFS" >&2
  exit 1
fi
# The main-process client must never reference the service class (keeps the main process free of SDK types).
if grep -nE 'DiscordPresenceService' "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/core/DiscordRichPresence.kt" >/dev/null; then
  echo "DiscordRichPresence must reach the service only through the protocol and class name, not the service class." >&2
  exit 1
fi
# Rich Presence must stay alive when the main Activity leaves the foreground.
if grep -nE 'DiscordRichPresence\.(setForeground|shutdown)' "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/MainActivity.kt" >/dev/null; then
  echo "MainActivity must not clear, deactivate or unbind Discord Rich Presence on pause/stop/destroy." >&2
  exit 1
fi
if grep -nE 'foreground|KEY_VISIBLE|KEY_HOST_KEEP' "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/core/DiscordPresenceService.kt" >/dev/null; then
  echo "DiscordPresenceService must not gate or clear presence on the main Activity foreground state." >&2
  exit 1
fi
if grep -nE 'if \(!keepAlive\) finish\(\)|keepAlive' "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/core/DiscordHostActivity.kt" >/dev/null; then
  echo "DiscordHostActivity must stay alive until service teardown, not finish in onCreate." >&2
  exit 1
fi
if ! grep -q 'android:finishOnTaskLaunch="false"' "$ROOT/android/app/src/main/AndroidManifest.xml"; then
  echo "DiscordHostActivity must set finishOnTaskLaunch=false so switching apps does not finish it." >&2
  exit 1
fi

echo "APK verified: $APK"
