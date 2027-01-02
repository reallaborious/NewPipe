#!/usr/bin/env bash
# Only run on a disposable API 28 emulator. Tests change radio state and seed playlists.
set -euo pipefail
package=${1:-org.schabi.newpipe.plus3.stable}
adb shell getprop ro.build.version.sdk | grep -Fx 28
adb shell pm list packages | grep -Fx "package:$package"
adb shell cmd connectivity airplane-mode disable
adb shell svc data enable
adb shell svc wifi enable
adb logcat -c
adb shell am start -W -n "$package/org.schabi.newpipe.MainActivity"
sleep 4
if ! adb shell pidof "$package"; then
    adb logcat -d -s AndroidRuntime:E
    exit 1
fi
echo "Standalone API 28 startup passed" | tee instrumentation.txt
# Acknowledge upstream's first-run notice like a user would. Do not let
# programmatic view clicks pass while a dialog covers the activity.
adb shell uiautomator dump /sdcard/start.xml
adb exec-out cat /sdcard/start.xml > start.xml
python3 - <<'PYTHON'
import re
import subprocess
import xml.etree.ElementTree as ET

root = ET.parse("start.xml")
if root.find(".//node[@text='Keep Android Open']") is not None:
    button = root.find(".//node[@text='OK']")
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", button.attrib["bounds"]))
    subprocess.run(["adb", "shell", "input", "tap", str((x1+x2)//2), str((y1+y2)//2)], check=True)
PYTHON
sleep 2
adb shell am force-stop "$package"
adb reverse tcp:18443 tcp:18443
python3 doc/fixture_server.py app/src/androidTestPlus/assets/fixture.crt "$RUNNER_TEMP/fixture.key" >requests.txt 2>&1 &
server=$!
trap 'kill "$server" || true' EXIT
failed=0
for test in FullAppTest#originalNavigation FullAppTest#search FullAppTest#localAudioWithoutNetworkRequests FullAppTest#onlineAudio FullAppTest#onlineVideo FullAppTest#originalBackground \
    FullAppTest#deletedDownloadOnline FullAppTest#unreadableDownloadOnline \
    DownloadListsTest#completedDownload PlaylistMediaTest#downloadsRowPlaysAudioInternally PlaylistMediaTest#audioMissionAndCollision PlaylistMediaTest#playAudioOnlyOnOnlineItem LocalVideoTest \
    PlaylistMediaTest#airplaneDuringPlayback PlaylistMediaTest#airplaneBeforeTap FullAppTest#deletedDownloadOffline FullAppTest#neverDownloadedOffline FullAppTest#safAudioOffline FullAppTest#ungrantedSafOffline \
    DownloadListsTest#audioAllOffline DownloadListsTest#videoAllOffline DownloadListsTest#audioRowOffline DownloadListsTest#videoRowOffline; do
    if [[ "$test" == *Offline ]]; then
        adb shell cmd connectivity airplane-mode enable
        adb shell svc wifi disable
        adb shell svc data disable
    fi
    adb logcat -c
    echo "$test" | tee -a instrumentation.txt
    start=$(wc -l <requests.txt)
    adb shell am instrument -w -e class "org.schabi.newpipe.download.$test" "$package.test/androidx.test.runner.AndroidJUnitRunner" | tee last-test.txt
    tail -n "+$((start+1))" requests.txt | grep '^GET ' | tee latest-requests.txt || true
    cat last-test.txt latest-requests.txt >> instrumentation.txt
    if ! grep -Eq 'OK \([12] tests?\)' last-test.txt; then
        adb logcat -d -s AndroidRuntime:E DownloadLists:I DownloadInitializer:D DownloadManagerService:D DownloadPlayback:D Player:D VideoDetailFragment:D MediaSourceManager:D ExoPlayerImplInternal:E TestRunner:E SAFAudioTest:E ErrorUtil:E NewPipe:E | tail -100
        failed=1
    fi
    case "$test" in
        *localAudioWithoutNetworkRequests|*unreadableDownloadOnline|*Offline)
            if [[ -s latest-requests.txt ]]; then failed=1; else echo "No metadata or media requests" | tee -a instrumentation.txt; fi ;;
        *completedDownload)
            grep -Fxq 'GET /audio.m4a' latest-requests.txt || failed=1 ;;
        *onlineAudio)
            grep -Fxq 'GET /api/v1/videos/audio-case' latest-requests.txt || failed=1
            grep -Fxq 'GET /audio.m4a' latest-requests.txt || failed=1
            if grep -Fq 'GET /video.mp4' latest-requests.txt; then failed=1; fi ;;
        *onlineVideo|*deletedDownloadOnline)
            grep -Eq '^GET /api/v1/videos/(video|deleted)-case$' latest-requests.txt || failed=1
            grep -Fxq 'GET /video.mp4' latest-requests.txt || failed=1 ;;
    esac
done
mkdir -p evidence
for shot in audio-list video-list drawer settings audio-only local-audio deleted-case unreadable-case offline-case absent-case saf-audio ungranted-case; do
    adb pull "/sdcard/Android/data/$package/files/$shot.png" evidence/ || failed=1
done
if [[ "$failed" == 1 ]]; then
    adb pull "/sdcard/Android/data/$package/files/saf-failure.png" evidence/ || true
fi
exit "$failed"
