#!/bin/bash
# Builds MonoForce.apk without Gradle: javac -> dx -> aapt -> zipalign -> apksigner
set -euo pipefail
cd "$(dirname "$0")"
BT=/usr/lib/android-sdk/build-tools/debian
JAR=/usr/lib/android-sdk/platforms/android-23/android.jar
JAVAC=/usr/lib/jvm/java-17-openjdk-amd64/bin/javac
export JAVA_TOOL_OPTIONS=
rm -rf build && mkdir -p build/stubs build/classes
J="-source 8 -target 8 -bootclasspath $JAR -encoding UTF-8"
$JAVAC $J -nowarn -d build/stubs $(find stubs -name '*.java') 2>&1 | grep -vE 'warning|^Note' || true
$JAVAC $J -Xlint:all,-options -Werror -cp build/stubs -d build/classes $(find src -name '*.java')
$BT/dx --dex --min-sdk-version=26 --output=build/classes.dex build/classes
$BT/aapt package -f -M AndroidManifest.xml -S res -A assets -I $JAR -F build/unsigned.apk
(cd build && $BT/aapt add unsigned.apk classes.dex >/dev/null)
$BT/zipalign -f -p 4 build/unsigned.apk build/aligned.apk
[ -f keys/monoforce.jks ] || keytool -genkeypair -keystore keys/monoforce.jks -alias monoforce \
  -keyalg RSA -keysize 2048 -validity 10000 -storepass monoforce -keypass monoforce -dname "CN=MonoForce" >/dev/null 2>&1
$BT/apksigner sign --ks keys/monoforce.jks --ks-pass pass:monoforce --key-pass pass:monoforce \
  --out build/MonoForce.apk build/aligned.apk
$BT/apksigner verify build/MonoForce.apk && echo "signed OK"
$BT/aapt dump badging build/MonoForce.apk | grep -E "^package|application-label|^sdk|^target"
