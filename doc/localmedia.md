# NewPipe Plus 3 on Android 9

## Release history and signing

The first phone-confirmed fork release is **0.29.3-plus.1**. This is a historical label for
[Plus 3 at bb227edaab0f](https://github.com/reallaborious/NewPipe/releases/tag/fullpipe-bb227edaab0f).
The original APK reports version 0.29.3, code 1017. Its SHA-256 is
`d081b78747f92a1656465f02db881679d01fdfe6edb3c9084fde809104a8ed5f`.
It was confirmed on a Samsung XCover 4 running Android 9.

The dev integration is **0.29.3-plus.2-rc.1**, code 1018. It includes newer changes
from dev and needs physical-device confirmation before promotion. Plus uses the
upstream version followed by `-plus.N` and an optional `-rc.M` for candidates.
Increment the fork revision for each release on the same upstream base. Increase
the Plus code in ProjectConfig.kt for every distributed update, including candidates,
even when the upstream version changes. Reserve a new code for the final release.

The package is `org.schabi.newpipe.plus3`. Android 9 requires the original signing
key for an in-place update. The original runner used a temporary key, and no retained
copy is known. Keep the phone-tested installation and its data. A higher version
code alone cannot update it. Export a backup before testing on a separate device.
Restoring a backup replaces the receiving installation’s data and requires selecting
the SD card folders again.

The Android 9 workflow signs disposable test builds with `-DtestPlus` and publishes
test evidence only. For distribution, run `./gradlew :app:assemblePlus` without
that flag, zipalign the unsigned APK and sign it using apksigner and an owner-controlled
keystore outside the checkout. Maintain an encrypted offline backup. Verify the
signer fingerprint and the increasing version code before each update. The original
certificate SHA-256 is `a7b79c6f05f49d1130510f4d57e3ccc18031e4f50f7993f6b36a3e43a236e7f4`.
If the original key remains unavailable, use a separate test device for a new
signing lineage. Never commit the keystore or credentials.

## Playback checks

1. Grant Storage access on Android 9. For other folders, select the existing
   video and audio directories under Settings → Download. With no folder chosen
   on Android 9, NewPipe checks Movies/NewPipe and Music/NewPipe in shared storage.
   For document folders grant access with the Android folder picker.
2. Tap an existing row in a saved playlist with airplane mode on. Look for **Downloaded audio** or **Downloaded video** in the details. The queue
   should start there, retain earlier rows and automatically advance. A local
   audio file plays without video. Repeat with connectivity enabled and then
   enable airplane mode, seek forward and wait for the next downloaded row.
3. Tap a finished audio or video in Downloads. Playback stays in NewPipe.
   For a video with separate online audio, tap **Play audio only** above the original Background button, or long-press a video and choose it from the menu. This uses the background player. It requests an audio stream only.
4. With a connection, move a recorded download out of the download directories
   temporarily. Tap its saved web playlist row. Normal online playback should be
   available, just like a never-downloaded item. This may use mobile data.
   In airplane mode with Wi-Fi off, both rows should show the offline message.
   Restore the file and retry. If the file or folder is inaccessible, check
   Storage access and SD card mounting. No automatic streaming occurs on that error.

## Matching

NewPipe first uses a local file or content URI, or the newest readable completed
download for the exact URL or same 11-character YouTube ID across watch, short,
embed, live and youtu.be links. It checks both audio and video. A renamed download
works if its path is recorded. If needed it checks the immediate children of the
video and audio folders for the video ID, title followed by a space
and the ID in square brackets, or the exact title sanitized by NewPipe's download
filename settings. Extensions in order are mp4, webm, mkv, 3gp, m4a, opus, ogg,
mp3, weba, aac, flac, wav and m4b. No partial title matching. Files owned by
another recorded URL are excluded. A title shared by different saved streams
is ambiguous without an ID or download record. A bare title alone cannot prove
identity against streams unknown to this installation.

A stale download record does not block streaming after confirmed deletion.
Only web entries can stream. An inaccessible file, folder, or unavailable provider
blocks streaming until it can be checked. Direct device URIs always stay local.
With no active network, a missing copy produces an offline message before extraction. A URL without a known
title requires an ID filename or a download record. Browsing a remote playlist
may itself require a connection. Background artwork and unrelated online screens
can still use network access.

## Regression suite

GitHub Actions builds a non-debuggable Plus variant using the normal release application,
with code shrinking off so instrumentation can test the exact signed APK. It checks style
and runs JVM tests. For the emulator see .github/workflows/localvideo.yml. Use a disposable
API 28 emulator only. The suite grants test permissions, changes radio state and creates
playlists. It opens original navigation destinations, plays AAC and H.264 media, and checks
file URIs, track output and playlist order. Online tests use the real PeerTube extractor
and a controlled HTTPS endpoint running on the CI runner. Its test certificate is trusted
by instrumentation only. The server records the media requested after tapping each control.
A separate cached test uses an unusable video URL. These checks cannot establish live
YouTube availability or Samsung-specific storage access.
