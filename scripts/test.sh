#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
JAVA="/Applications/oracleJdk-27.jdk/Contents/Home/bin/java"
if [ ! -x "$JAVA" ]; then JAVA="java"; fi
./scripts/build.sh
"$JAVA" -cp build warrantypro.TestSuite
echo "=== Secret scan (public/ & src/ & migrations/) ==="
if grep -rnE "(sk-[A-Za-z0-9]{20,}|re_[A-Za-z0-9_]{20,}|AIza[0-9A-Za-z_-]{30,}|anthropic-api-key|api\.anthropic\.com|innerHTML\s*=|eval\()" public/ src/ migrations/; then
  echo "[FAIL] Potential secret or unsafe pattern detected!"
  exit 1
else
  echo "  [PASS] Zero hardcoded secrets, zero innerHTML, zero browser Anthropic calls"
fi
