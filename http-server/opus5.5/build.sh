#!/usr/bin/env bash
# Compiles the server and example app into out/main.
set -euo pipefail
cd "$(dirname "$0")"
rm -rf out/main
javac --release 21 -Xlint:all -d out/main $(find src/main/java -name '*.java')
