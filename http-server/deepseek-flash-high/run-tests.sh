#!/usr/bin/env bash
# Compiles everything and runs the test suite. No external dependencies.
set -euo pipefail
root="$(cd "$(dirname "$0")" && pwd)"
cd "$root"

rm -rf build
mkdir -p build/main build/test

find src/main/java -name '*.java' -print0 | xargs -0 javac --release 21 -Xlint:all -d build/main
find src/test/java -name '*.java' -print0 | xargs -0 javac --release 21 -Xlint:all -cp build/main -d build/test

java -cp build/main:build/test httpserver.HttpServerTest
