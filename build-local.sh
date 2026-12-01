#!/usr/bin/env bash
# Builds with the portable JDK and SDK in %USERPROFILE%\android-dev (Git Bash on Windows), then installs on the TV.
#   ./build-local.sh           build only
#   ./build-local.sh install   build and install on the TV (TV=192.168.1.50:5555 by default)
# Override any path with environment variables: DEV_DIR, JAVA_HOME, ANDROID_HOME, ADB.
set -euo pipefail
cd "$(dirname "$0")"
WIN_HOME="${USERPROFILE:-$HOME}"
WIN_HOME="${WIN_HOME//\\//}"                       # C:\Users\nome -> C:/Users/nome
DEV_DIR="${DEV_DIR:-$WIN_HOME/android-dev}"
export JAVA_HOME="${JAVA_HOME:-$DEV_DIR/jdk-17.0.20.1+1}"
export ANDROID_HOME="${ANDROID_HOME:-$DEV_DIR/sdk}"
export PATH="$JAVA_HOME/bin:$PATH"
./build.sh
if [ "${1:-}" = "install" ]; then
  ADB="${ADB:-$WIN_HOME/Downloads/platform-tools/adb.exe}"
  TV="${TV:-192.168.1.50:5555}"
  "$ADB" connect "${TV%:*}" >/dev/null
  "$ADB" -s "$TV" install -r FreeMyTV.apk
fi
