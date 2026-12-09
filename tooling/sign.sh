#!/usr/bin/env bash
# zipalign + apksigner. v1 and v2 are both produced: Android 14+ rejects a
# v1-only package for minSdk >= 24, and this app is minSdk 26.
set -euo pipefail

mkdir -p dist

if [ -n "${ANDROID_HOME:-}" ] && [ -d "$ANDROID_HOME/build-tools" ]; then
  BT="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)"
elif [ -n "${ANDROID_SDK_ROOT:-}" ] && [ -d "$ANDROID_SDK_ROOT/build-tools" ]; then
  BT="$(ls -d "$ANDROID_SDK_ROOT"/build-tools/* | sort -V | tail -1)"
else
  echo "no Android build-tools found" >&2
  exit 1
fi

KS="${KEYSTORE:-keystore.jks}"
KS_PASS="${KEYSTORE_PASSWORD:-agybuild}"
KEY_ALIAS="${KEY_ALIAS:-agy}"
KEY_PASS="${KEY_PASSWORD:-agybuild}"

if [ ! -f "$KS" ]; then
  echo "generating fallback keystore $KS"
  keytool -genkeypair -v     -keystore "$KS" -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 10000     -storepass "$KS_PASS" -keypass "$KEY_PASS"     -dname "CN=Antigravity GO, OU=agy, O=agy, L=NA, ST=NA, C=NA" >/dev/null 2>&1
fi

IN="dist/unsigned.apk"
ALIGNED="dist/aligned.apk"
OUT="dist/AntigravityGO-arm64-v8a.apk"

"$BT/zipalign" -p -f 4 "$IN" "$ALIGNED"
rm -f "$OUT"
"$BT/apksigner" sign   --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KEY_PASS"   --v1-signing-enabled true --v2-signing-enabled true   --out "$OUT" "$ALIGNED"

"$BT/apksigner" verify --verbose --print-certs "$OUT" | head -20
ls -la dist/
echo "SIGN_OK"
