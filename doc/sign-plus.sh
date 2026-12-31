#!/usr/bin/env bash
# Run with Android SDK Build Tools on PATH. apksigner prompts for the password.
set -euo pipefail
umask 077
if (( $# != 5 )); then
    echo "Usage: bash $0 UNSIGNED_APK KEYSTORE CERTIFICATE_SHA256 VERSION_CODE OUTPUT_APK" >&2
    exit 2
fi
unsigned=$1
keystore=$2
certificate=$(tr '[:upper:]' '[:lower:]' <<<"$3" | tr -d ':')
version_code=$4
output=$5
[[ "$certificate" =~ ^[0-9a-f]{64}$ && "$version_code" =~ ^[0-9]+$ ]]
(( version_code >= 1020 ))
test -f "$unsigned"
test -f "$keystore"
test ! -e "$output" && test ! -L "$output"
test ! -e "$output.sha256" && test ! -L "$output.sha256"

work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
badging=$(aapt dump badging "$unsigned")
grep -Fq "package: name='org.schabi.newpipe.plus3.stable' versionCode='$version_code' " <<<"$badging"
grep -Fxq "application-label:'NewPipe Plus'" <<<"$badging"
zipalign -P 16 -f 4 "$unsigned" "$work/aligned.apk"
apksigner sign --ks "$keystore" --ks-key-alias newpipe-plus --out "$work/signed.apk" "$work/aligned.apk"
verification=$(apksigner verify --verbose --print-certs "$work/signed.apk")
grep -Fxq "Number of signers: 1" <<<"$verification"
actual=$(sed -n 's/^.*Signer.* certificate SHA-256 digest: //p' <<<"$verification" | sort -u)
if [[ "$actual" != "$certificate" ]]; then
    printf 'Signing certificate mismatch. Expected %s, found %s.\n' "$certificate" "$actual" >&2
    exit 1
fi
# Hard-link within the destination directory to avoid overwriting an existing release file.
temp_output=$(mktemp "$(dirname -- "$output")/.newpipe-plus.XXXXXXXX")
trap 'rm -rf -- "$work"; rm -f -- "$temp_output"' EXIT
cp -- "$work/signed.apk" "$temp_output"
ln -T -- "$temp_output" "$output"
(
    cd -- "$(dirname -- "$output")"
    set -o noclobber
    sha256sum -- "$(basename -- "$output")" > "$(basename -- "$output").sha256"
)
printf 'Verified APK signer SHA-256 %s\n' "$certificate"
