// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.download

import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.preference.PreferenceManager
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.NewPipeDatabase
import org.schabi.newpipe.R
import org.schabi.newpipe.database.stream.model.StreamEntity
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.local.playlist.LocalPlaylistManager
import org.schabi.newpipe.settings.export.BackupFileLocator
import org.schabi.newpipe.settings.export.ImportExportManager
import org.schabi.newpipe.streams.io.StoredFileHelper
import us.shandian.giga.get.sqlite.FinishedMissionStore

class PlusMigrationTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val relativeFolder = "Download/NewPipe-Migration"
    private val folder = File(Environment.getExternalStorageDirectory(), relativeFolder)
    private val tree = DocumentsContract.buildTreeDocumentUri(
        "com.android.externalstorage.documents",
        "primary:$relativeFolder"
    )
    private val backupFile = File(folder.parentFile, "NewPipe-Migration-Test.zip")
    private val audioFile = File(folder, "Old audio.m4a")
    private val videoFolder = File(folder.parentFile, "NewPipe-Migration-Video")
    private val videoFile = File(videoFolder, "Old video.mp4")
    private val playlistName = "Playlist from Plus 3"
    private val marker = "plus_migration_test_marker"
    private val audioKey = context.getString(R.string.download_path_audio_key)
    private val videoKey = context.getString(R.string.download_path_video_key)
    private val manager = ImportExportManager(BackupFileLocator(context))
    private val hasFolderGrant: Boolean
        get() = context.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }

    @Test
    fun exportFromLegacyPackage() {
        assertEquals("org.schabi.newpipe.plus3", context.packageName)
        check(folder.isDirectory || folder.mkdirs())
        check(videoFolder.isDirectory || videoFolder.mkdirs())
        mapOf(audioFile to "tone.m4a", videoFile to "offline.mp4").forEach { (file, asset) ->
            runner.context.assets.open(asset).use { input -> file.outputStream().use { input.copyTo(it) } }
        }
        assertTrue(
            preferences.edit()
                .putString(marker, playlistName)
                .putBoolean(context.getString(R.string.storage_use_saf), true)
                .putBoolean(context.getString(R.string.downloads_storage_ask), false)
                .putString(audioKey, tree.toString())
                .putString(videoKey, Uri.fromFile(videoFolder).toString())
                .commit()
        )
        val playlists = LocalPlaylistManager(NewPipeDatabase.getInstance(context))
        val streams = listOf(audioFile, videoFile).mapIndexed { index, file ->
            StreamEntity(
                serviceId = ServiceList.PeerTube.serviceId,
                url = "https://127.0.0.1/videos/watch/migration-$index",
                title = file.nameWithoutExtension,
                streamType = StreamType.VIDEO_STREAM,
                duration = 12,
                uploader = "Migration fixture"
            )
        }
        playlists.createPlaylist(playlistName, streams).blockingGet() ?: error("Playlist creation failed")
        NewPipeDatabase.checkpoint(context)
        check(backupFile.isFile || backupFile.createNewFile())
        manager.exportDatabase(preferences, StoredFileHelper(context, null, Uri.fromFile(backupFile), null))
    }

    @Test
    fun importIntoStablePackage() {
        assertEquals("org.schabi.newpipe.plus3.stable", context.packageName)
        assertFalse(hasFolderGrant)
        NewPipeDatabase.close()
        val zip = StoredFileHelper(context, null, Uri.fromFile(backupFile), null)
        manager.ensureDbDirectoryExists()
        assertTrue(manager.extractDb(zip))
        manager.loadJsonPrefs(zip, preferences)
        verifyImportedState()
        assertFalse(hasFolderGrant)
    }

    @Test
    fun grantFolderAndPlayMigratedFilesOffline() {
        verifyImportedState()
        FullAppTest().grantDownloadAudioFolder(tree)
        assertTrue(hasFolderGrant)
        val lists = DownloadListsTest()
        lists.playMigratedFileOffline(true, audioFile.name)
        lists.playMigratedFileOffline(false, videoFile.name)
        FinishedMissionStore(context).use { store ->
            store.writableDatabase.execSQL(
                "INSERT INTO finished_missions(path,url,bytes_downloaded,timestamp,kind) VALUES (?,?,?,?,?)",
                arrayOf<Any>(Uri.fromFile(videoFile).toString(), "https://127.0.0.1/videos/watch/migration-1", videoFile.length(), 97L, "v")
            )
        }
    }

    @Test
    fun preservesDataAfterUpgradeOffline() {
        verifyImportedState()
        assertTrue("Upgrade lost the SD card folder grant", hasFolderGrant)
        FinishedMissionStore(context).use { store ->
            store.completedMedia().use { cursor ->
                var found = false
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == Uri.fromFile(videoFile).toString()) found = true
                }
                assertTrue("Upgrade lost the finished download record", found)
            }
        }
        val lists = DownloadListsTest()
        lists.playMigratedFileOffline(true, audioFile.name)
        lists.playMigratedFileOffline(false, videoFile.name)
    }

    private fun verifyImportedState() {
        assertEquals(playlistName, preferences.getString(marker, null))
        assertEquals(tree.toString(), preferences.getString(audioKey, null))
        assertEquals(Uri.fromFile(videoFolder).toString(), preferences.getString(videoKey, null))
        assertTrue(audioFile.length() > 0L)
        assertTrue(videoFile.length() > 0L)
        val playlists = LocalPlaylistManager(NewPipeDatabase.getInstance(context))
        val id = playlists.getPlaylists().blockingFirst().single { it.orderingName == playlistName }.uid
        val rows = playlists.getPlaylistStreams(id).blockingFirst()
        assertEquals(listOf(audioFile.nameWithoutExtension, videoFile.nameWithoutExtension), rows.map { it.streamEntity.title })
    }
}
