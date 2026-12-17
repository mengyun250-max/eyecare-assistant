#!/bin/bash
set -eu
cd "$(dirname "$0")/../.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
# Host bindings for WindowLedger static initialization.
echo 'package android.os; public class SystemClock { public static long uptimeMillis(){return 100000;} }' > "$tmp/SystemClock.java"
echo 'package android.os; public class Looper { public static Looper getMainLooper(){return null;} }' > "$tmp/Looper.java"
echo 'package android.os; public class Handler { public Handler(Looper l){} }' > "$tmp/Handler.java"
javac -source 8 -target 8 -nowarn -encoding UTF-8 -cp 'tools/android.jar:libs/*' -d "$tmp" $(find src/app build/gen -name '*.java') tests/foreground/*.java
javac -d "$tmp" "$tmp"/*.java
java -ea -Duser.timezone=Asia/Shanghai -cp "$tmp:tools/android.jar:libs/*" com.eyecare.app.ForegroundTest
java -ea -cp "$tmp:tools/android.jar:libs/*" com.eyecare.app.TelegramWindowTest
