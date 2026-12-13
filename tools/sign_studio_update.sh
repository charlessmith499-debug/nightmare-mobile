#!/usr/bin/env bash
# Sign privately using the existing installed application's key.
# Required environment: STUDIO_KEYSTORE, STUDIO_KEY_ALIAS,
# STUDIO_STORE_PASSWORD, STUDIO_KEY_PASSWORD, STUDIO_EXPECTED_CERT_SHA256.
# No credentials are written to this repository or printed.
set -euo pipefail
: "${STUDIO_KEYSTORE:?Existing private keystore is required}"
: "${STUDIO_KEY_ALIAS:?Existing key alias is required}"
: "${STUDIO_STORE_PASSWORD:?Keystore password must be supplied securely}"
: "${STUDIO_KEY_PASSWORD:?Key password must be supplied securely}"
: "${STUDIO_EXPECTED_CERT_SHA256:?Installed app certificate fingerprint is required}"
: "${ANDROID_HOME:?Android SDK is required}"
tool="$ANDROID_HOME/build-tools/35.0.0/apksigner"
test -x "$tool"
test -f "$STUDIO_KEYSTORE"
expected="$(printf '%s' "$STUDIO_EXPECTED_CERT_SHA256" | tr -d ':[:space:]' | tr '[:upper:]' '[:lower:]')"
[[ "$expected" =~ ^[0-9a-f]{64}$ ]]
export STUDIO_STORE_PASSWORD STUDIO_KEY_PASSWORD
actual="$(keytool -exportcert -keystore "$STUDIO_KEYSTORE" -alias "$STUDIO_KEY_ALIAS" \
  -storepass:env STUDIO_STORE_PASSWORD | sha256sum | cut -d' ' -f1)"
test "$actual" = "$expected" || { echo "Existing signing key does not match the installed certificate" >&2; exit 1; }
if [[ "${1:-}" = --check ]]; then
  echo "Existing signing certificate matches installed application."
  exit 0
fi
[[ $# = 2 ]]
input="$1"
output="$2"
test -s "$input"
test ! -e "$output"
part="$output.signing"
trap 'rm -f "$part"' EXIT
"$tool" sign --ks "$STUDIO_KEYSTORE" --ks-key-alias "$STUDIO_KEY_ALIAS" \
  --ks-pass env:STUDIO_STORE_PASSWORD --key-pass env:STUDIO_KEY_PASSWORD \
  --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true \
  --out "$part" "$input"
verify="$("$tool" verify --verbose --print-certs "$part")"
actual="$(printf '%s\n' "$verify" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p')"
test "$actual" = "$expected"
printf '%s\n' "$verify"
mv "$part" "$output"
echo "Signed with the verified existing certificate; no publication performed."
