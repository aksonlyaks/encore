#!/usr/bin/env bash
# Signs the unsigned R8 release APK with the Encore release key, with a proof-of-rotation from the
# original key (riff.keystore). Android 9+ installs it as an update over old builds; Android 8.x keeps
# using the original key's v1/v2 signature, so the old key must be kept as well.
#   ./gradlew assembleRelease && scripts/sign-release.sh
set -euo pipefail
cd "$(dirname "$0")/.."
prop() { grep "^$1=" keystore.properties | cut -d= -f2-; }
SDK=${ANDROID_HOME:-$(grep '^sdk.dir=' local.properties | cut -d= -f2-)}
BT=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)
VER=$(grep -m1 'versionName' app/build.gradle.kts | sed -E 's/.*"(.*)".*/\1/')
IN=app/build/outputs/apk/release/app-release-unsigned.apk
OUT=app/build/outputs/apk/release/Encore-v$VER.apk
"$BT/apksigner" sign --out "$OUT" \
  --ks "$(prop oldStoreFile)" --ks-key-alias "$(prop oldKeyAlias)" --ks-pass "pass:$(prop oldStorePassword)" --key-pass "pass:$(prop oldKeyPassword)" \
  --next-signer --ks "$(prop storeFile)" --ks-key-alias "$(prop keyAlias)" --ks-pass "pass:$(prop storePassword)" --key-pass "pass:$(prop keyPassword)" \
  --lineage encore-signing.lineage --rotation-min-sdk-version 28 \
  "$IN"
"$BT/apksigner" verify --verbose --print-certs "$OUT" | grep -E "Verified using|Signer|SHA-256" || true
echo "Signed: $OUT"
