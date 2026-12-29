#!/usr/bin/env bash
# Only run on a disposable API 28 emulator. Tests change radio state and seed playlists.
set -euo pipefail
package=org.schabi.newpipe.debug.localmedia
adb shell getprop ro.build.version.sdk | grep -Fx 28
adb shell pm list packages | grep -Fx "package:$package"
adb shell cmd connectivity airplane-mode disable
adb shell svc data enable
adb shell svc wifi enable
failed=0
for test in PlaylistMediaTest#airplaneDuringPlayback PlaylistMediaTest#airplaneBeforeTap PlaylistMediaTest#downloadsRowPlaysAudioInternally PlaylistMediaTest#audioMissionAndCollision PlaylistMediaTest#playAudioOnlyOnOnlineItem LocalVideoTest; do
    adb logcat -c
    adb shell am instrument -w -e class "org.schabi.newpipe.download.$test" "$package.test/androidx.test.runner.AndroidJUnitRunner" | tee last-test.txt
    cat last-test.txt >> instrumentation.txt
    if ! grep -Eq 'OK \([12] tests?\)' last-test.txt; then
        adb logcat -d -s AndroidRuntime:E DownloadPlayback:D Player:D VideoDetailFragment:D MediaSourceManager:D ExoPlayerImplInternal:E TestRunner:E VideoPlayerUi:D InfoCache:D ErrorUtil:E AndroidRuntime:E | tail -150
        failed=1
    fi
done
exit "$failed"
