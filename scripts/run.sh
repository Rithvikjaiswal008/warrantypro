#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
JAVA="/Applications/oracleJdk-27.jdk/Contents/Home/bin/java"
if [ ! -x "$JAVA" ]; then JAVA="java"; fi
if [ ! -d build ]; then ./scripts/build.sh; fi
exec "$JAVA" -cp build warrantypro.Main "${1:-serve}"
