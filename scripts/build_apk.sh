#!/usr/bin/env bash
# Builds the APK without Gradle using the Android SDK build tools directly.
# Requirements: JDK 11+, Android SDK with platforms;android-34 and
# build-tools;34.0.0. Set ANDROID_SDK to the SDK path if it is not
# $ANDROID_HOME or /opt/android-sdk.
set -euo pipefail

SDK="${ANDROID_SDK:-${ANDROID_HOME:-/opt/android-sdk}}"
BT="$SDK/build-tools/34.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
PROJ="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$PROJ/app/build"
MAIN="$PROJ/app/src/main"

mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

"$BT/aapt2" compile --dir "$MAIN/res" -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$PLATFORM" \
    --manifest "$MAIN/AndroidManifest.xml" \
    --min-sdk-version 24 --target-sdk-version 34 \
    --version-code 1 --version-name 1.0 \
    --java "$OUT/gen" "$OUT/res.zip"

javac -source 11 -target 11 -classpath "$PLATFORM" \
    -d "$OUT/classes" \
    $(find "$MAIN/java" "$OUT/gen" -name '*.java')

"$BT/d8" --release --lib "$PLATFORM" --min-api 24 \
    --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')

zip -q -j "$OUT/unsigned.apk" "$OUT/dex/classes.dex"
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

KS="$OUT/terminal.keystore"
if [ ! -f "$KS" ]; then
    keytool -genkeypair -keystore "$KS" -storepass terminal -keypass terminal \
        -alias terminal -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Terminal, OU=Terminal, O=Terminal, L=Internet, C=US"
fi

"$BT/apksigner" sign --ks "$KS" --ks-pass pass:terminal \
    --out "$PROJ/Terminal-1.0.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify "$PROJ/Terminal-1.0.apk"
echo "Built $PROJ/Terminal-1.0.apk"
