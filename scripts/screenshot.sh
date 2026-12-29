#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
CHROME="/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"
URL="${1:-http://127.0.0.1:8080}"
mkdir -p screenshots
"$CHROME" --headless=new --disable-gpu --no-sandbox --hide-scrollbars --virtual-time-budget=3000 \
  --window-size=1440,900 --screenshot=screenshots/landing-1440x900.png "$URL/"
"$CHROME" --headless=new --disable-gpu --no-sandbox --hide-scrollbars --virtual-time-budget=3000 \
  --window-size=768,1024 --screenshot=screenshots/landing-768x1024.png "$URL/"
"$CHROME" --headless=new --disable-gpu --no-sandbox --hide-scrollbars --virtual-time-budget=3000 \
  --window-size=390,844 --screenshot=screenshots/landing-390x844.png "$URL/"
"$CHROME" --headless=new --disable-gpu --no-sandbox --hide-scrollbars --virtual-time-budget=3000 \
  --window-size=360,780 --screenshot=screenshots/landing-360x780.png "$URL/"
"$CHROME" --headless=new --disable-gpu --no-sandbox --hide-scrollbars --virtual-time-budget=3000 \
  --window-size=1440,900 --screenshot=screenshots/login-1440x900.png "$URL/login"
"$CHROME" --headless=new --disable-gpu --no-sandbox --hide-scrollbars --virtual-time-budget=3000 \
  --window-size=390,844 --screenshot=screenshots/help-390x844.png "$URL/help"
ls -lh screenshots/
