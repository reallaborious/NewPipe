# NewPipe localmedia on Android 9

This unofficial debug build has its own icon, NewPipe localmedia, and package
`org.schabi.newpipe.debug.localmedia`. A GitHub-hosted debug key is ephemeral.
Keep your existing installation. This build cannot update a differently signed APK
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
   For a video with separate online audio, tap **Play audio only** in the detail
   controls. This uses the background player. It requests an audio stream only.
4. Move a recorded download away temporarily. Expect a missing-file message.
   Restore it and retry. Check Storage access and SD card mounting if it persists.

## Matching

NewPipe first uses a local file or content URI, or the newest readable completed
download for the exact URL or same 11-character YouTube ID across watch, short,
embed, live and youtu.be links. It checks both audio and video. A renamed download
works if its path is recorded. If needed it checks the immediate children of the
video folder then the audio folder for the video ID, title followed by a space
and the ID in square brackets, or the exact title sanitized by NewPipe's download
filename settings. Extensions in order are mp4, webm, mkv, 3gp, m4a, opus, ogg,
mp3, weba, aac, flac, wav and m4b. No partial title matching. Files owned by
another recorded URL are excluded. A title shared by different saved streams
is ambiguous without an ID or download record. A bare title alone cannot prove
identity against streams unknown to this installation.

Known missing or unreadable downloads fail locally. Ordinary web entries with
no matching file or download record use online playback. A URL without a known
title requires an ID filename or a download record. Browsing a remote playlist
may itself require a connection. Background artwork and unrelated online screens
can still use network access.

## Regression suite

GitHub Actions builds the debug APK, instrumentation APK and unit tests together.
Only run `bash doc/test-localmedia.sh` with those APKs installed on a disposable
API 28 emulator with storage granted. It changes radio state and creates test data.
The online selection test uses cached extractor metadata and fixture audio bytes,
with an unusable video URL. It does not exercise a live streaming service.
