#!/usr/bin/env bash
# Host checks: 100 ms main-thread step test and playing CPU/RSS harness.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
JDK="${JAVA_HOME:-/tmp/tools/jdk}"
JAVAC="$JDK/bin/javac"; JAVA="$JDK/bin/java"
if [ ! -x "$JAVAC" ]; then JAVAC=javac; JAVA=java; fi
"$JAVAC" -d "$OUT" "$ROOT/scripts/host/MainThreadHostTest.java" "$ROOT/scripts/host/PlayingHostBench.java" "$ROOT/scripts/host/AbHostBench.java"
echo "== Main-thread 100 ms test =="
"$JAVA" -cp "$OUT" MainThreadHostTest
for mode in old capped foreground background minimized; do
  echo "== Playing host harness ($mode) =="
  "$JAVA" -cp "$OUT" PlayingHostBench "$mode" 20
done
echo "== AB pulse rules and host benchmark (host-only model) =="
"$JAVA" -cp "$OUT" AbHostBench all 20
