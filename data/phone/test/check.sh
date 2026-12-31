#!/bin/bash
# The checks that need no phone. usage: test/check.sh [another wake.bin]
set -eo pipefail
cd "$(dirname "$0")/.."; V=1.32.0; JAR=libs/onnxruntime-$V.jar
[ -f "$JAR" ] || curl -fL -o "$JAR" "https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime/$V/onnxruntime-$V.jar"
echo "5f14563a52ac9dd5166c18b18ce837fd7589d4834e76e4e552c7b053d4b0538c *$JAR" | sha256sum -c --quiet
S=app/java/be/nova/phone; rm -rf build/check; mkdir -p build/check
javac -encoding UTF-8 -cp "$JAR" -d build/check $S/Endpoint.java $S/Brain.java $S/Wake.java test/Check.java
java -cp "build/check;$JAR" be.nova.phone.Check . "$@"; rm -rf build/check
