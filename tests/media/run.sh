#!/bin/bash
set -eu
cd "$(dirname "$0")/../.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
src=src/app/com/eyecare/app
# Replace only framework bindings. Run the production guard, worker and persistence code.
sed -e '/^import android\./d' -e 's/android\.os\.SystemClock/SystemClock/g' -e 's/android\.media\.MediaMetadata/MediaMetadata/g' "$src/MediaGuard.java" > "$tmp/MediaGuard.java"
javac -encoding UTF-8 -d "$tmp" "$tmp/MediaGuard.java" "$src/MediaGuardCore.java" "$src/UserInput.java" "$src/TelegramTime.java" "$src/TelegramReveal.java" tests/media/*.java
java -ea -cp "$tmp" com.eyecare.app.GuardFlowTest
for test in GuardCoreTest TelegramTimeTest TelegramRevealTest; do
    java -ea -cp "$tmp" "com.eyecare.app.$test"
done
