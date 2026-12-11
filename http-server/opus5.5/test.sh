#!/usr/bin/env bash
# Compiles everything and runs all *Test classes with the built-in mini test runner.
set -euo pipefail
cd "$(dirname "$0")"
./build.sh
rm -rf out/test
javac --release 21 -Xlint:all -cp out/main -d out/test $(find src/test/java -name '*.java')
classes=$(cd src/test/java && find . -path ./testing -prune -o -name '*Test.java' -print | sed 's|^\./||; s|\.java$||; s|/|.|g' | sort)
java -cp out/main:out/test testing.TestRunner $classes
