#!/usr/bin/env bash
# One-shot local build: Rust core -> release APK -> verify.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ -z "${ANDROID_HOME:-}" ]; then ANDROID_HOME="${ANDROID_SDK_ROOT:-}"; fi
if [ -z "${ANDROID_HOME:-}" ] && [ -d /tmp/android-sdk ]; then ANDROID_HOME=/tmp/android-sdk; fi
if [ -z "${JAVA_HOME:-}" ] && [ -d /tmp/tools/jdk ]; then JAVA_HOME=/tmp/tools/jdk; fi
if [ -z "${GRADLE_USER_HOME:-}" ] && [ -d /tmp/gradle-home ]; then GRADLE_USER_HOME=/tmp/gradle-home; fi
export ANDROID_HOME
if [ -n "${JAVA_HOME:-}" ]; then export JAVA_HOME; export PATH="$JAVA_HOME/bin:$PATH"; fi
if [ -n "${GRADLE_USER_HOME:-}" ]; then export GRADLE_USER_HOME; fi

"$ROOT/scripts/build-rust.sh"

cd "$ROOT/android"
if [ -x ./gradlew ]; then
  ./gradlew --console=plain :app:assembleRelease
else
  gradle --console=plain :app:assembleRelease
fi

mkdir -p "$ROOT/android-out"
cp "$ROOT/android/app/build/outputs/apk/release/app-release.apk" "$ROOT/android-out/rustify-mobile-0.2.9.4-spyware-arm64-v8a.apk"
"$ROOT/scripts/verify-apk.sh" "$ROOT/android-out/rustify-mobile-0.2.9.4-spyware-arm64-v8a.apk"
