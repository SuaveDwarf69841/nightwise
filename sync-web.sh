#!/bin/sh
# Copies the web UI into the app. The app has no internet permission, so the web-font link is removed (system fonts are used).
set -e
cd "$(dirname "$0")"
sed -e '/fonts.googleapis.com/d' -e '/fonts.gstatic.com/d' web/index.html > app/src/main/assets/index.html
echo "Synced web/index.html -> app/src/main/assets/index.html"
