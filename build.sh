#!/bin/bash
# Сборка без Gradle: aapt2 + javac + d8 + apksigner
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$SDK/build-tools/${BUILD_TOOLS:-37.0.0}"
JAR="$SDK/platforms/${PLATFORM:-android-37.0}/android.jar"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}"
export PATH="$JAVA_HOME/bin:$PATH"
rm -rf build && mkdir -p build/res build/gen build/classes build/dex
"$BT/aapt2" compile --dir res -o build/res
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml -o build/unsigned.apk \
  --java build/gen build/res/*.flat
javac --release 17 -nowarn -cp "$JAR" -d build/classes $(find src build/gen -name '*.java')
"$BT/d8" --min-api 34 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')
cp build/unsigned.apk build/app-unaligned.apk
(cd build/dex && zip -q -j ../app-unaligned.apk classes.dex)
"$BT/zipalign" -f 4 build/app-unaligned.apk build/app-aligned.apk
"$BT/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-pass pass:android \
  --key-pass pass:android --ks-key-alias androiddebugkey --out dBTune.apk build/app-aligned.apk
echo "Готово: $(pwd)/dBTune.apk"
