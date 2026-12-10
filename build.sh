#!/usr/bin/env bash
# No-Gradle build: aapt2 -> javac -> d8 -> zipalign -> apksigner.
# Output: build/SoundBoard.apk
# Optional env: KEYSTORE_B64, KEYSTORE_PASS, KEY_ALIAS, KEY_PASS
# Pure framework, no library jars. Manifest carries the version.
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
[ -d "$SDK" ] || { echo "Set ANDROID_HOME to your Android SDK folder"; exit 1; }
BT="$(ls -d "$SDK"/build-tools/*/ | sort -V | tail -1)"; BT="${BT%/}"
PL="$(ls -d "$SDK"/platforms/android-[0-9]*/ | sort -V | tail -1)"; PL="${PL%/}"
JAR="$PL/android.jar"
echo "build-tools: $BT"; echo "platform:    $PL"

OUT=build
rm -rf "$OUT" gen; mkdir -p "$OUT/classes" "$OUT/dex" gen

"$BT/aapt2" compile --dir res -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$JAR" --manifest AndroidManifest.xml \
  --min-sdk-version 29 --target-sdk-version 34 \
  --java gen "$OUT/res.zip"

javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -classpath "$JAR" \
  -d "$OUT/classes" $(find src gen -name '*.java')

"$BT/d8" --release --min-api 29 --lib "$JAR" --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')

(cd "$OUT/dex" && zip -q ../base.apk classes.dex)
"$BT/zipalign" -f -p 4 "$OUT/base.apk" "$OUT/aligned.apk"

KS="$OUT/soundboard.keystore"
PASS="${KEYSTORE_PASS:-android}"
ALIAS="${KEY_ALIAS:-androiddebugkey}"
KPASS="${KEY_PASS:-$PASS}"
if [ -n "${KEYSTORE_B64:-}" ]; then
  echo "$KEYSTORE_B64" | base64 -d > "$KS"
else
  keytool -genkeypair -keystore "$KS" -storepass "$PASS" -keypass "$KPASS" -alias "$ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Bain Amigo, OU=Dev, O=SoundBoard, L=Bainbridge, ST=WA, C=US" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$PASS" --key-pass "pass:$KPASS" \
  --ks-key-alias "$ALIAS" --out "$OUT/SoundBoard.apk" "$OUT/aligned.apk"
rm -f "$KS"
echo "Built $OUT/SoundBoard.apk"
