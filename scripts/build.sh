#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
JAVAC="/Applications/oracleJdk-27.jdk/Contents/Home/bin/javac"
if [ ! -x "$JAVAC" ]; then JAVAC="javac"; fi
rm -rf build && mkdir -p build
"$JAVAC" -Xlint:deprecation -d build src/warrantypro/*.java test/warrantypro/*.java
echo "Build succeeded -> ./build"
