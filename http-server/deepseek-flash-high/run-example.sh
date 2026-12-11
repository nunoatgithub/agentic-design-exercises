#!/usr/bin/env bash
# Compiles and starts the example application: ./run-example.sh [port]
set -euo pipefail
root="$(cd "$(dirname "$0")" && pwd)"
cd "$root"

mkdir -p build/main
find src/main/java -name '*.java' -print0 | xargs -0 javac --release 21 -d build/main

exec java -cp build/main example.ExampleApp "$@"
