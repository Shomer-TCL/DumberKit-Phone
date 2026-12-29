#!/usr/bin/env bash
# A fresh emulator-only signer shared by Phone release-test and Messages fixture.
# This step happens before Gradle; no production key or cached private key.
set -euo pipefail
temp=${1:?runner temp directory}
build_tools=${2:?Android build-tools directory}
features_only=${3:-false}
key="$temp/throwaway.p12"
test ! -e "$key"
keytool -genkeypair -keystore "$key" -storetype PKCS12 -storepass android \
  -alias test -keyalg RSA -keysize 2048 -validity 2 -dname 'CN=CI test'
if [[ "$features_only" == true ]]; then exit 0; fi

original="$temp/phone-public-companions/shomer-messages-0.2.2.apk"
sha='f70e0196fff24d71534108e075ebdf015a175c2d02e923269a529489e897d86d'
original_cert='10e9ff9c5eab7e2a12b56eb0a92a012848c3e1953c7ae1a9941cdde2809e3eda'
echo "$sha  $original" | sha256sum -c -
"$build_tools/zipalign" -p -f 4 "$original" "$temp/messages-aligned.apk"
"$build_tools/apksigner" sign --ks "$key" --ks-pass pass:android --v4-signing-enabled false \
  --out "$temp/messages-key-test.apk" "$temp/messages-aligned.apk"
cert=$("$build_tools/apksigner" verify --print-certs "$temp/messages-key-test.apk" |
  awk '/certificate SHA-256 digest:/ {print $NF}' | sort -u)
[[ "$cert" =~ ^[0-9a-f]{64}$ ]]
test "$cert" != "$original_cert"
badging=$("$build_tools/aapt2" dump badging "$temp/messages-key-test.apk")
grep -F "package: name='com.shomer.messages' versionCode='11' versionName='0.2.2'" <<<"$badging"
grep -E "^(minSdkVersion|sdkVersion):'23'$" <<<"$badging"
printf '%s\n' 'asset=959136466' "sha256=$sha" 'size=8280638' \
  "original_cert=$original_cert" "test_cert=$cert" > "$temp/messages-key-origin.txt"
rm -f "$temp/messages-aligned.apk"
# The original cache is untouched; nothing within it is ever test-signed.
echo "$sha  $original" | sha256sum -c -
echo "Emulator-only Messages signature fixture prechecked before building Phone."
