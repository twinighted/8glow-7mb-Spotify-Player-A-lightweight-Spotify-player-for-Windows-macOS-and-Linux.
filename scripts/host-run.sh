#!/usr/bin/env bash
# Host checks: 100 ms main-thread step test and playing CPU/RSS harness.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
JDK="${JAVA_HOME:-/tmp/tools/jdk}"
JAVAC="$JDK/bin/javac"; JAVA="$JDK/bin/java"
if [ ! -x "$JAVAC" ]; then JAVAC=javac; JAVA=java; fi
# Compile the real Kotlin PulseMath.kt for the host pulse test, then the Java harnesses.
KC="$(find "${GRADLE_USER_HOME:-/tmp/gradle}" /tmp/gradle-* /root/.gradle -name 'kotlin-compiler-embeddable-*.jar' 2>/dev/null | sort | tail -1 || true)"
if [ -z "$KC" ]; then echo "Missing kotlin-compiler-embeddable jar for host pulse test" >&2; exit 1; fi
GLIB="$(dirname "$KC")"
KS="$(find "$GLIB" -maxdepth 1 -name 'kotlin-stdlib-*.jar' 2>/dev/null | sort | tail -1 || true)"
"$JAVA" -cp "$GLIB/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -classpath "$KS" -d "$OUT" "$ROOT/android/app/src/main/kotlin/io/github/twinighted/rustifymobile/ui/PulseMath.kt"
"$JAVAC" -cp "$OUT" -d "$OUT" "$ROOT/scripts/host/PulseHostTest.java" "$ROOT/scripts/host/MainThreadHostTest.java" "$ROOT/scripts/host/PlayingHostBench.java"
echo "== Pulse engine host test =="
"$JAVA" -cp "$OUT:$KS" PulseHostTest
echo "== Main-thread 100 ms test =="
"$JAVA" -cp "$OUT:$KS" MainThreadHostTest
for mode in old capped foreground release background minimized; do
  echo "== Playing host harness ($mode) =="
  "$JAVA" -cp "$OUT:$KS" PlayingHostBench "$mode" 20
done
