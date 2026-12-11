#!/bin/sh
set -eu

build_dir=out/main
rm -rf "$build_dir"
mkdir -p "$build_dir"
javac --release 21 -d "$build_dir" $(find src/main/java -name '*.java')
exec java -cp "$build_dir" example.ExampleApplication "${1:-8080}"

