#!/bin/sh
# Local trial signing only. No ADB, distribution service or production credentials.
set -eu
umask 077
cd "$(dirname "$0")/.."
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
tools="$ANDROID_HOME/build-tools/36.0.0"
if [ "$#" -eq 0 ]; then
    input=launcher/build/outputs/apk/personal/launcher-personal-unsigned.apk
    out=build/phone/andromancer-personal.apk
elif [ "$#" -eq 1 ] && [ "$1" = "--a2ui-personal" ]; then
    input=launcher/build/outputs/apk/personal/launcher-personal-unsigned.apk
    out=build/phone/andromancer-personal-0.18.apk
elif [ "$#" -eq 1 ] && [ "$1" = "--widgets" ]; then
    input=launcher/build/outputs/apk/personal/launcher-personal-unsigned.apk
    out=build/phone/andromancer-personal-0.58.apk
elif [ "$#" -eq 1 ] && [ "$1" = "--hub" ]; then
    input=launcher/build/outputs/apk/hub/launcher-hub-unsigned.apk
    out=build/phone/andromancer-hub-0.58.apk
elif [ "$#" -eq 1 ] && [ "$1" = "--a2ui" ]; then
    input=launcher/build/outputs/apk/a2uiTrial/launcher-a2uiTrial-unsigned.apk
    out=build/phone/andromancer-a2ui.apk
else
    echo 'Usage: sh scripts/sign-personal.sh [--a2ui | --a2ui-personal | --widgets | --hub]' >&2
    exit 1
fi
[ -s "$input" ] || { echo "Build $input with -PphoneInference=true first." >&2; exit 1; }
for tool in timeout openssl "$JAVA_HOME/bin/keytool" "$tools/apksigner" python3; do
    command -v "$tool" > /dev/null || { echo "Missing $tool" >&2; exit 1; }
done
# ANDROMANCER_SIGNING_DIR points at an existing key (test.p12 and pass), for example one
# restored from CI secrets. A key is generated only in the default local directory.
keys="${ANDROMANCER_SIGNING_DIR:-.local/personal-signing}"
mkdir -p .local build/phone
if [ -n "${ANDROMANCER_SIGNING_DIR:-}" ] && [ ! -d "$keys" ]; then
    echo "ANDROMANCER_SIGNING_DIR does not exist: $keys" >&2
    exit 1
fi
if [ ! -e "$keys" ]; then
    staging=$(mktemp -d .local/personal-key.XXXXXXXX)
    timeout 10 openssl rand -hex 32 > "$staging/pass" < /dev/null
    timeout 30 "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$staging/test.p12" \
        -storetype PKCS12 -storepass:file "$staging/pass" -alias personal -keyalg RSA \
        -keysize 3072 -validity 3650 -dname "CN=Andromancer Personal Trial" < /dev/null
    mv "$staging" "$keys"
fi
[ -s "$keys/pass" ] && [ -s "$keys/test.p12" ] || { echo 'Incomplete local signing files.' >&2; exit 1; }
# apkanalyzer resources xml treats a path without .apk as a single XML file.
candidate=$(timeout 10 python3 -B -c 'import tempfile
print(tempfile.mkstemp(dir="build/phone", prefix=".personal.", suffix=".apk")[1])' < /dev/null)
timeout 30 "$tools/apksigner" sign --ks "$keys/test.p12" --ks-pass "file:$keys/pass" \
    --v4-signing-enabled false --out "$candidate" "$input" < /dev/null
timeout 30 python3 -B scripts/verify_personal.py "$candidate" "$@" < /dev/null
mv "$candidate" "$out"
timeout 10 shasum -a 256 "$out" < /dev/null
