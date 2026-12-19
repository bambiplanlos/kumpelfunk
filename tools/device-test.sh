#!/usr/bin/env bash
# Installiert die gebaute Test-App und führt Gerätetests aus.
# Aufruf: tools/device-test.sh <Seriennummer> [Testklasse ohne de.kumpelfunk.app.]
set -uo pipefail
cd "$(dirname "$0")/.."
export MSYS_NO_PATHCONV=1
adb="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"
serial=$1; filter=${2:+-e class de.kumpelfunk.app.$2}
"$adb" -s "$serial" install -r -t app/build/outputs/apk/debug/app-debug.apk 2>&1 | tail -1
"$adb" -s "$serial" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk 2>&1 | tail -1
out=$("$adb" -s "$serial" shell am instrument -w $filter de.kumpelfunk.app.test/androidx.test.runner.AndroidJUnitRunner 2>&1)
echo "$out" | grep -vE '^\s+at (java|android|androidx|org.junit|kotlin|com.android|dalvik|libcore)' | head -60
echo "$out" | grep -q '^OK ('
