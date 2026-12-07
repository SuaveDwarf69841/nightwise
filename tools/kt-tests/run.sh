#!/bin/sh
# Compiles Logic.kt with the Kotlin compiler bundled in Gradle and runs tools/kt-tests/LogicTest.kt.
set -e
ROOT=$(cd "$(dirname "$0")/../.." && pwd); OUT=${TMPDIR:-/tmp}/nw-kt-tests; rm -rf "$OUT"; mkdir -p "$OUT"
LIB=$(dirname "$(dirname "$(readlink -f "$(command -v gradle)")")")/lib
CP=$(ls "$LIB"/*.jar | tr '\n' ':'); STD=$(ls "$LIB"/kotlin-stdlib-[0-9]*.jar | head -1)
java -cp "$CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-reflect -no-stdlib -classpath "$STD" -d "$OUT" \
  "$ROOT/app/src/main/java/com/nightwise/app/Logic.kt" "$ROOT/tools/kt-tests/LogicTest.kt" 2>&1 | grep -v "^Picked up" || true
java -cp "$OUT:$STD" LogicTestKt 2>&1 | grep -v "^Picked up"
