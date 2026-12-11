#!/bin/sh
set -eu

build_dir=out/test
rm -rf "$build_dir"
mkdir -p "$build_dir"
javac --release 21 -d "$build_dir" \
  $(find src/main/java src/test/java -name '*.java')
java -ea -cp "$build_dir" simplehttp.SimpleHttpServerTest

