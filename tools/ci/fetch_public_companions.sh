#!/usr/bin/env bash
# Fetch ONLY exact public fixture releases needed by the phone's joint QA.
# A scoped Actions token may access the public API; never send it to a release
# download host or print it. Every path is fenced by pinned metadata and bytes.
set -euo pipefail
out=${1:?fixture output directory}
build_tools=${2:?Android build-tools directory}
mkdir -p "$out"
signer='10e9ff9c5eab7e2a12b56eb0a92a012848c3e1953c7ae1a9941cdde2809e3eda'
cached_metadata() {
  jq -e --argjson id "$id" --arg name "$name" --argjson size "$size" --arg digest "sha256:$sha" --arg url "$url" '
    .id == $id and .name == $name and .size == $size and .digest == $digest and .browser_download_url == $url' "$1" >/dev/null
}
exact_bytes() {
  [[ -f "$1" ]] && [[ $(stat -c%s "$1") == "$size" ]] &&
    [[ $(sha256sum "$1" | awk '{print $1}') == "$sha" ]]
}
public_curl() {
  curl --proto '=https' -fsSL --retry 2 --retry-all-errors --connect-timeout 15 --max-time 90 "$@"
}
fetch() {
  local id=$1 name=$2 size=$3 sha=$4 tag=$5 package=$6 code=$7 version=$8 min_sdk=$9
  local api="repos/Shomer-TCL/releases/releases/assets/$id"
  local url="https://github.com/Shomer-TCL/releases/releases/download/$tag/$name"
  local metadata="$out/$name.json" apk="$out/$name" partial="$out/$name.partial"
  echo "Checking pinned public fixture $name (asset $id)"
  if ! [[ -f "$metadata" ]] || ! cached_metadata "$metadata"; then
    if [[ -n ${GH_TOKEN:-} ]] &&
        timeout 45s gh api -H 'Accept: application/vnd.github+json' "$api" > "$partial"; then
      echo "Authenticated public metadata received for $name"
    else
      echo "Trying anonymous public metadata for $name"
      public_curl "https://api.github.com/$api" -o "$partial"
    fi
    # Authenticated or anonymous metadata must match all pins, never a guessed replacement.
    cached_metadata "$partial"
    mv -f "$partial" "$metadata"
  fi
  cached_metadata "$metadata"
  if ! exact_bytes "$apk"; then
    # The asset API is preferred to avoid the runner's anonymous REST rate limit.
    # Some public installation tokens still return JSON rather than APK bytes;
    # that cannot pass exact_bytes, so use only the pinned public download URL.
    if [[ -n ${GH_TOKEN:-} ]] &&
        timeout 90s gh api -H 'Accept: application/octet-stream' "$api" > "$partial" &&
        exact_bytes "$partial"; then
      echo "Authenticated asset bytes verified for $name"
    else
      echo "Trying exact public download URL for $name"
      public_curl "$url" -o "$partial"
      exact_bytes "$partial"
    fi
    mv -f "$partial" "$apk"
  fi
  exact_bytes "$apk"
  echo "$sha  $apk" | sha256sum -c -
  local cert badging
  cert=$("$build_tools/apksigner" verify --print-certs "$apk" | awk '/certificate SHA-256 digest:/ {print $NF}' | sort -u)
  test "$cert" = "$signer"
  badging=$("$build_tools/aapt2" dump badging "$apk")
  grep -F "package: name='$package' versionCode='$code' versionName='$version'" <<<"$badging"
  grep -E "^(minSdkVersion|sdkVersion):'$min_sdk'$" <<<"$badging"
}
fetch 961116846 shomer-contacts-0.1.8.apk 4621197 \
  c7b7c8dcfa3a25fba4e64e2ec6308a83a4b4ba21e0c84e4e35eee9b19cccfa61 \
  com.shomer.contacts-0.1.8 com.shomer.contacts 9 0.1.8 26
fetch 959136466 shomer-messages-0.2.2.apk 8280638 \
  f70e0196fff24d71534108e075ebdf015a175c2d02e923269a529489e897d86d \
  com.shomer.messages-0.2.2 com.shomer.messages 11 0.2.2 23
