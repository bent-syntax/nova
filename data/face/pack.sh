#!/bin/bash
# usage: ./pack.sh -> dist/face.apk. JDK 17 and the Android SDK (build-tools 34.0.0, android-34); no Gradle, no libraries.
# Signed with the key of the phone app (..\phone\debug.keystore): one key to keep, and an update only installs over the app with that same key.
set -eo pipefail
cd "$(dirname "$0")"; export MSYS2_ARG_CONV_EXCL="file:"
SDK="${ANDROID_HOME:-$LOCALAPPDATA/Android/Sdk}"; BT="$SDK/build-tools/34.0.0"; JAR="$SDK/platforms/android-34/android.jar"; K=../phone
[ -f "$K/debug.keystore" ] || { echo "missing $K/debug.keystore: run ../phone/pack.sh once"; exit 1; }
B=build/apk; rm -rf "$B"; mkdir -p "$B/cls" "$B/gen" dist
"$BT/aapt2" compile --dir app/res -o "$B/res.zip"
"$BT/aapt2" link -o "$B/base.apk" -I "$JAR" --manifest app/AndroidManifest.xml --java "$B/gen" "$B/res.zip"
javac -encoding UTF-8 -nowarn -source 11 -target 11 -cp "$JAR" -d "$B/cls" $(find app/java "$B/gen" -name '*.java') 2>&1 | { grep -v "^Note\|^warning\|^[0-9]* warning" || true; }
"$BT/d8.bat" --release --min-api 33 --lib "$JAR" --output "$B" $(find "$B/cls" -name '*.class')
(cd "$B" && jar uf base.apk classes.dex)
"$BT/zipalign.exe" -f -p 4 "$B/base.apk" "$B/aligned.apk"
"$BT/apksigner.bat" sign --ks "$K/debug.keystore" --ks-pass "file:$K/keystore_password.txt" --out dist/face.apk "$B/aligned.apk"
rm -rf "$B" dist/face.apk.idsig; ls -l dist/face.apk
