# NewPipe Plus 3 on Android 9

## Release history and signing

The first phone-confirmed fork release is **0.29.3-plus.1**. This is a historical label for
[Plus 3 at bb227edaab0f](https://github.com/reallaborious/NewPipe/releases/tag/fullpipe-bb227edaab0f).
The original APK reports version 0.29.3, code 1017. Its SHA-256 is
`d081b78747f92a1656465f02db881679d01fdfe6edb3c9084fde809104a8ed5f`.
It was confirmed on a Samsung XCover 4 running Android 9.

**NewPipe Plus 0.29.3-plus.2-rc.3** uses package
`org.schabi.newpipe.plus3.stable` and Android version code **1020**. Keep the
app label, package ID and signing certificate for subsequent updates. Increase
`NEWPIPE_PLUS_VERSION_CODE` in ProjectConfig.kt above every distributed build,
including candidates. The version name follows upstream with `-plus.N` and an
optional `-rc.M`.

Plus 3 (`org.schabi.newpipe.plus3`) and NewPipe Plus install side by side. The
original CI signing key is unavailable. Its certificate SHA-256 is
`a7b79c6f05f49d1130510f4d57e3ccc18031e4f50f7993f6b36a3e43a236e7f4`.

### Move from Plus 3 once

1. Keep Plus 3 installed. In Plus 3, open **Settings → Backup and restore**
   and export the database to a ZIP in a shared folder. Keep a copy of this ZIP.
   Separately copy media under `Android/data/org.schabi.newpipe.plus3/` to shared
   storage if you used that app-specific folder. Keep the original files.
2. Install the permanently signed **NewPipe Plus** APK. Open **Settings →
   Backup and restore** and import the ZIP. Accept importing settings if you
   want them carried over. This replaces the receiving app’s database and
   settings. Check subscriptions, playlists and history in NewPipe Plus.
3. Under **Settings → Download**, select the existing audio and video folders
   again. Android stores folder permissions per app. A backed-up folder path
   does not restore its permission. Grant Storage access when prompted on
   Android 9. Use the system folder picker for the SD card.
4. In **Downloads → Downloaded audio** and **Downloaded videos**, verify that
   the existing files appear and play in airplane mode. The database ZIP does
   not contain media, pending missions or the old app’s completed download
   catalog. The new lists scan the selected folders and recover playable files.
   Renamed files can appear in these lists even when a saved web playlist
   cannot match them without the old catalog. Keep Plus 3 and its catalog for
   reference. Deleting a shared file affects both installations.

### Set up automated signing once

On a trusted Linux computer, install a JDK, GitHub CLI and jq. Check out and
review the `downloaded-playlists` branch. Sign in as the fork's GitHub admin.
Use an existing private directory for the PKCS#12 keystore and an existing
directory on your encrypted backup drive for the second copy.

```bash
gh auth login --hostname github.com --web
bash doc/setup-plus-signing.sh /private/newpipe-plus.p12 /encrypted-backup/newpipe-plus.p12
```

The script prompts for a password. Save it in your password manager. It creates
the `newpipe-plus-release` environment with your account as its required
reviewer and restricts it to the `downloaded-playlists` branch. It verifies the
backup before setting the encrypted keystore and its password as environment
secrets. The certificate fingerprint is an environment variable. The script
can be rerun using the same keystore and backup if provisioning is interrupted.
Keep both copies and the password under your control. Never paste them into chat
or upload them as files or build artifacts.

If GitHub has paused workflows for the fork, the maintainer must re-enable
Actions for this public fork before dispatching the workflow. Check **Settings
→ Actions → General** and the Actions tab for GitHub's re-enable control.
Repository-wide settings require authenticated admin access.

### Publish an update

1. Increment the Plus version code above every published NewPipe Plus update.
2. Start **NewPipe Plus Android 9** on the reviewed branch with **Sign and
   publish** selected. From GitHub CLI:

   ```bash
   gh workflow run localvideo.yml --repo reallaborious/NewPipe \
       --ref downloaded-playlists -f publish=true
   ```

3. After Android 9 validation succeeds, review the source commit in the
   `newpipe-plus-release` deployment approval and approve it. The signing
   job uses the environment secrets on a separate standard hosted runner.
   The build and PR jobs have no signing secrets.
4. Download `NewPipe-Plus.apk` from the release linked in the run summary.
   The job checks the app name, package, version code and pinned certificate.
   For later releases it also checks the certificate against the previous
   APK and rejects reused or older version codes. The release includes a
   SHA-256 checksum and the run verifies the uploaded APK byte for byte.

To run validation alone, dispatch with `publish=false`. To release from `dev`
after this work is merged there, update the environment's allowed branch to
`dev` and dispatch on that branch using the same keystore. The owner can
recover from an interrupted release by inspecting the tag and uploaded assets
before deciding whether to repair that release or publish a higher version.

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

## Downloaded playlists

Open **Downloads → Downloaded audio** or **Downloads → Downloaded videos**.
Play All starts at the top, or tap a file to start there with the whole list
in order. Audio uses NewPipe’s background player and notification controls.
Video uses the main player. Both queues use device URIs only. They do not
write file paths to watch history, request online replacements, or edit saved
playlists. A running queue keeps its original order when a new download finishes.

The lists are read-only views over completed downloads, newest catalog timestamp
first, plus playable files directly inside the configured video and audio folders
in filename order per folder. Shared file identities appear once. Files in these
folders may come from other apps. Dedicated folders prevent unrelated media
from appearing. Pending NewPipe missions are excluded. Track detection puts files
with a video track into videos even if they also contain audio. Unrecognized
containers, inaccessible files and empty files are skipped. Android cannot
determine the completion state of another app’s partially written media.
The lists refresh on opening, on return and when the download service reports
completion. Use refresh after external moves or deletions. Missing or inaccessible
files are never deleted from the catalog by the playlist.
