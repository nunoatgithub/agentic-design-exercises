#!/usr/bin/env bash
# Builds and starts the example application. Usage: ./run.sh [port]
set -euo pipefail
cd "$(dirname "$0")"
./build.sh
exec java -cp out/main example.ExampleApp "$@"
