#!/bin/bash
# usage: ./pack.sh        -> dist/nova.apk for the phone (arm64)
#        ./pack.sh test   -> dist/nova-test.apk for the emulator: x86_64, debuggable, the microphone is a file. Never install this one on the phone.
set -eo pipefail
cd "$(dirname "$0")"; export MSYS2_ARG_CONV_EXCL="file:"
KIND=${1:-phone}; NAME=nova; ABI=arm64-v8a; DEBUG=""
if [ "$KIND" = test ]; then NAME=nova-test; ABI=x86_64; DEBUG=--debug-mode; fi
SDK="${ANDROID_HOME:-$LOCALAPPDATA/Android/Sdk}"; BT="$SDK/build-tools/34.0.0"; JAR="$SDK/platforms/android-34/android.jar"
V=1.32.0; AAR=libs/onnxruntime-android-$V.aar; SHA=8e8dbb412ed4939675a157702f0c1e3621b436a645af7f7244536ac20bfad628
mkdir -p libs dist
[ -f "$AAR" ] || curl -fL -o "$AAR" "https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/$V/onnxruntime-android-$V.aar"
echo "$SHA *$AAR" | sha256sum -c --quiet || { echo "wrong checksum: $AAR"; exit 1; }
WAKE=${WAKE:-assets/wake.bin}
for f in melspectrogram.onnx embedding_model.onnx; do [ -f "assets/$f" ] || { echo "missing assets/$f"; exit 1; }; done; [ -f "$WAKE" ] || { echo "missing $WAKE"; exit 1; }

B=build/$KIND; rm -rf "$B"; mkdir -p "$B/cls" "$B/gen" "$B/assets" "$B/lib/$ABI"
cp "$WAKE" "$B/assets/wake.bin"; cp assets/melspectrogram.onnx assets/embedding_model.onnx "$B/assets/"
unzip -qo "$AAR" classes.jar "jni/$ABI/*" -d "$B/aar"; cp "$B/aar/jni/$ABI/"*.so "$B/lib/$ABI/"
"$BT/aapt2" compile --dir app/res -o "$B/res.zip"
"$BT/aapt2" link -o "$B/base.apk" -I "$JAR" --manifest app/AndroidManifest.xml $DEBUG -A "$B/assets" --java "$B/gen" "$B/res.zip"
SRC="$(find app/java "$B/gen" -name '*.java') ../face/app/java/be/nova/face/Face.java ../face/app/java/be/nova/face/FaceView.java"   # her face comes from the face app
if [ "$KIND" = test ]; then SRC="$(echo "$SRC" | grep -v /Mic.java) test/android/be/nova/phone/Mic.java"; fi
javac -encoding UTF-8 -nowarn -source 11 -target 11 -cp "$JAR;$B/aar/classes.jar" -d "$B/cls" $SRC 2>&1 | { grep -v "^Note\|^warning\|^[0-9]* warning" || true; }
"$BT/d8.bat" --release --min-api 33 --lib "$JAR" --output "$B" $(find "$B/cls" -name '*.class') "$B/aar/classes.jar"
(cd "$B" && jar uf base.apk classes.dex lib)
"$BT/zipalign.exe" -f -p 4 "$B/base.apk" "$B/aligned.apk"
# the key stays on this PC: an update only installs over the app when it is signed with the same key
KS=debug.keystore; PW=keystore_password.txt
if [ ! -f "$KS" ]; then
  [ -f "$PW" ] || head -c 24 /dev/urandom | base64 | tr -d '/+=\r\n' > "$PW"
  keytool -genkeypair -keystore "$KS" -storepass:file "$PW" -alias k -dname "CN=nova" -keyalg RSA -keysize 3072 -validity 10000 2>/dev/null
fi
"$BT/apksigner.bat" sign --ks "$KS" --ks-pass "file:$PW" --out "dist/$NAME.apk" "$B/aligned.apk"
rm -rf "$B" "dist/$NAME.apk.idsig"; ls -l "dist/$NAME.apk"
