#!/usr/bin/env bash
# Run only on a disposable API 28 emulator, with fixture APKs built by CI.
set -euo pipefail
fixture_dir=$1
legacy=org.schabi.newpipe.plus3
stable=org.schabi.newpipe.plus3.stable
adb shell getprop ro.build.version.sdk | grep -Fx 28
for package in "$legacy" "$stable"; do
    if adb shell pm path "$package" | grep -q '^package:'; then
        printf 'Use a clean test emulator. Package %s already exists.\n' "$package" >&2
        exit 1
    fi
done

build_tools=$(find "$ANDROID_HOME/build-tools" -name aapt -type f | sort -V | tail -1)
build_tools=$(dirname "$build_tools")
base_badging=$("$build_tools/aapt" dump badging "$fixture_dir/base.apk")
upgrade_badging=$("$build_tools/aapt" dump badging "$fixture_dir/upgrade.apk")
grep -Fq "package: name='$stable'" <<<"$base_badging"
grep -Fxq "application-label:'NewPipe Plus'" <<<"$base_badging"
grep -Fq "package: name='$stable'" <<<"$upgrade_badging"
grep -Fxq "application-label:'NewPipe Plus'" <<<"$upgrade_badging"
base_code=$(sed -n "s/^package:.* versionCode='\([0-9]*\)'.*/\1/p" <<<"$base_badging")
upgrade_code=$(sed -n "s/^package:.* versionCode='\([0-9]*\)'.*/\1/p" <<<"$upgrade_badging")
((base_code >= 1020 && upgrade_code == base_code + 1))
fingerprint() {
    "$build_tools/apksigner" verify --print-certs "$1" | sed -n 's/^.*Signer.* certificate SHA-256 digest: //p' | sort -u
}
base_signer=$(fingerprint "$fixture_dir/base.apk")
test -n "$base_signer"
test "$base_signer" = "$(fingerprint "$fixture_dir/upgrade.apk")"
printf 'API 28. %s. NewPipe Plus. Test upgrade %s → %s with signer %s.\n' \
    "$stable" "$base_code" "$upgrade_code" "$base_signer" | tee migration-tests.txt

install_apk() {
    timeout 90 adb install --no-streaming -r "$@" || timeout 90 adb install -r "$@"
}
grant_storage() {
    # Use explicit grants so a resumed installer session cannot omit the runtime permissions.
    adb shell pm grant "$1" android.permission.READ_EXTERNAL_STORAGE
    adb shell pm grant "$1" android.permission.WRITE_EXTERNAL_STORAGE
}
instrument() {
    local package=$1 test=$2 output
    printf '%s %s\n' "$package" "$test" | tee -a migration-tests.txt
    output=$(adb shell am instrument -w \
        -e class "org.schabi.newpipe.download.PlusMigrationTest#$test" \
        "$package.test/androidx.test.runner.AndroidJUnitRunner")
    printf '%s\n' "$output" | tee -a migration-tests.txt
    grep -Fq 'OK (1 test)' <<<"$output"
}

adb shell mkdir -p /sdcard/Download
install_apk -g "$fixture_dir/legacy.apk"
grant_storage "$legacy"
install_apk -t "$fixture_dir/legacy-test.apk"
instrument "$legacy" exportFromLegacyPackage
install_apk -g "$fixture_dir/base.apk"
grant_storage "$stable"
install_apk -t "$fixture_dir/base-test.apk"
# Collect the migration evidence even if a playback regression has already failed.
regression_status=0
bash doc/test-localmedia.sh "$stable" || regression_status=$?
instrument "$stable" importIntoStablePackage
adb shell pm path "$legacy" | grep '^package:'
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
instrument "$stable" grantFolderAndPlayMigratedFilesOffline

# No permission flags on upgrade. The installer must retain the existing grants and data.
install_apk "$fixture_dir/upgrade.apk"
adb shell dumpsys package "$stable" | grep -F "versionCode=$upgrade_code "
instrument "$stable" preservesDataAfterUpgradeOffline
exit "$regression_status"
