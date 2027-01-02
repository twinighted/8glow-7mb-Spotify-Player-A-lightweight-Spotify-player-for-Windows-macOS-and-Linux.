#!/usr/bin/env bash
# Host checks: 100 ms main-thread step test and playing CPU/RSS harness.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
JDK="${JAVA_HOME:-/tmp/tools/jdk}"
JAVAC="$JDK/bin/javac"; JAVA="$JDK/bin/java"
if [ ! -x "$JAVAC" ]; then JAVAC=javac; JAVA=java; fi
"$JAVAC" -d "$OUT" "$ROOT/scripts/host/MainThreadHostTest.java" "$ROOT/scripts/host/PlayingHostBench.java"
echo "== Main-thread 100 ms test =="
"$JAVA" -cp "$OUT" MainThreadHostTest
echo "== Playing host harness (before 0.2.9.10 rates) =="
"$JAVA" -cp "$OUT" PlayingHostBench before 60
echo "== Playing host harness (after 0.2.9.11 rates) =="
"$JAVA" -cp "$OUT" PlayingHostBench after 60
