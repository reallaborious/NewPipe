# NewPipe Plus 3 on Android 9

This unofficial build uses TeamNewPipe's v0.29.3 release source (8e15d04e), the regular NewPipe application, and package
`org.schabi.newpipe.plus3`. A GitHub-hosted debug key is ephemeral.
Keep your existing installations. Plus 3 installs alongside NewPipe and the earlier Plus builds. This build cannot update a differently signed APK
or read its private database. You can use an existing NewPipe export with a fresh
installation. Importing a backup can overwrite the receiving app's data. Shared
media files stay where they are. No linking or playlist conversion is required.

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
