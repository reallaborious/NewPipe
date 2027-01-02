// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.download

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.Settings
import android.system.Os
import android.view.View
import android.widget.TextView
import androidx.appcompat.view.menu.MenuBuilder
import androidx.drawerlayout.widget.DrawerLayout
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.navigation.NavigationView
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.DownloaderImpl
import org.schabi.newpipe.MainActivity
import org.schabi.newpipe.NewPipeDatabase
import org.schabi.newpipe.R
import org.schabi.newpipe.database.stream.model.StreamEntity
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.local.playlist.LocalPlaylistManager
import org.schabi.newpipe.player.helper.PlayerHolder
import org.schabi.newpipe.settings.SettingsActivity
import org.schabi.newpipe.settings.tabs.Tab
import org.schabi.newpipe.settings.tabs.TabsManager
import org.schabi.newpipe.util.NavigationHelper
import us.shandian.giga.get.sqlite.FinishedMissionStore

/** Use Android's input dispatcher, so covered or off-screen targets cannot pass. */
internal fun tapVisible(description: String, target: () -> View?) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val deadline = SystemClock.elapsedRealtime() + 15000
    var previous = Rect()
    while (SystemClock.elapsedRealtime() < deadline) {
        val bounds = Rect()
        instrumentation.runOnMainSync {
            // Android's input command takes absolute screen coordinates. Dialog
            // windows have their own offset, unlike the full-screen activity.
            target()?.takeIf { it.isShown && it.hasWindowFocus() }?.let { view ->
                if (view.getLocalVisibleRect(bounds)) {
                    val location = IntArray(2)
                    view.getLocationOnScreen(location)
                    bounds.offset(location[0], location[1])
                }
            }
        }
        if (bounds.height() > 8 && bounds.width() > 8 && bounds == previous) {
            val command = "input tap ${bounds.centerX()} ${bounds.centerY()}"
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use { it.readBytes() }
            println("Tapped visible $description at $bounds")
            return
        }
        previous = bounds
        SystemClock.sleep(200)
    }
    throw AssertionError("Not visible: $description")
}

internal fun tapPlaylistRow(activity: Activity, title: String) {
    tapVisible("playlist row $title") {
        val views = ArrayList<View>()
        activity.window.decorView.findViewsWithText(views, title, View.FIND_VIEWS_WITH_TEXT)
        views.filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.toString() == title }
    }
}

class FullAppTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val holder = PlayerHolder.getInstance()

    private fun await(message: String, test: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20000
        while (SystemClock.elapsedRealtime() < deadline) {
            var done = false
            instrumentation.runOnMainSync { done = test() }
            if (done) return
            SystemClock.sleep(100)
        }
        throw AssertionError(message)
    }

    private fun capture(name: String) {
        instrumentation.waitForIdleSync()
        SystemClock.sleep(350)
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: error("Could not capture UI")
        File(context.getExternalFilesDir(null), "$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    @Test
    fun originalNavigation() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            lateinit var nav: NavigationView
            scenario.onActivity {
                activity = it
                nav = it.findViewById(R.id.drawer_layout)
                (nav.parent as DrawerLayout).openDrawer(nav, false)
            }
            val menu = nav.menu
            fun select(id: Int) {
                scenario.onActivity {
                    (nav.parent as DrawerLayout).openDrawer(nav, false)
                    val label = context.getString(id)
                    val item = (0 until menu.size()).map { menu.getItem(it) }.first { it.title == label }
                    // Settings and the first kiosk both use ID 0. Dispatch the actual
                    // row, including its group, just as NavigationView does on tap.
                    val views = ArrayList<View>()
                    nav.findViewsWithText(views, label, View.FIND_VIEWS_WITH_TEXT)
                    var row = views.firstOrNull { it.isShown }
                    while (row != null && !row.isClickable) row = row.parent as? View
                    assertTrue(label, row?.performClick() ?: (menu as MenuBuilder).performItemAction(item, 0))
                }
            }
            await("Unobstructed app drawer") { nav.hasWindowFocus() && nav.isShown }
            capture("drawer")
            select(R.string.tab_subscriptions)
            await("Subscriptions") { activity.supportFragmentManager.findFragmentById(R.id.fragment_holder)?.javaClass?.simpleName == "SubscriptionFragment" }
            select(R.string.tab_bookmarks)
            await("Bookmarks") { activity.supportFragmentManager.findFragmentById(R.id.fragment_holder)?.javaClass?.simpleName == "BookmarkFragment" }
            val monitor = instrumentation.addMonitor(SettingsActivity::class.java.name, null, false)
            try {
                select(R.string.settings)
                val settings = instrumentation.waitForMonitorWithTimeout(monitor, 10000) ?: error("Settings")
                capture("settings")
                instrumentation.runOnMainSync { settings.finish() }
            } finally {
                instrumentation.removeMonitor(monitor)
            }
        }
    }

    @Test
    fun search() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            await("Search icon") { activity.findViewById<View>(R.id.action_search)?.performClick() == true }
            await("Search field") { activity.findViewById<View>(R.id.toolbar_search_edit_text)?.isShown == true }
        }
    }

    @Test
    fun localAudioWithoutNetworkRequests() = network("local-case", 0)

    @Test
    fun deletedDownloadOnline() = network("deleted-case", R.id.detail_thumbnail_root_layout)

    @Test
    fun unreadableDownloadOnline() = network("unreadable-case", 0)

    @Test
    fun deletedDownloadOffline() = network("offline-case", 0)

    @Test
    fun neverDownloadedOffline() = network("absent-case", 0)

    @Test
    fun onlineAudio() = network("audio-case", R.id.detail_play_audio_only)

    @Test
    fun onlineVideo() = network("video-case", R.id.detail_thumbnail_root_layout)

    @Test
    fun originalBackground() = network("background-case", R.id.detail_controls_background)

    @Test
    fun safAudioOffline() {
        val title = "SAF offline audio"
        val playlistName = "Folder access regression"
        val relativePath = "Download/NewPipe-SAF"
        val folder = File(Environment.getExternalStorageDirectory(), relativePath)
        check(folder.isDirectory || folder.mkdirs())
        val file = File(folder, "Renamed fixture.opus")
        instrumentation.context.assets.open("tone.opus").use { input -> file.outputStream().use { input.copyTo(it) } }
        val authority = "com.android.externalstorage.documents"
        val tree = DocumentsContract.buildTreeDocumentUri(authority, "primary:$relativePath")
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, "primary:$relativePath/${file.name}")
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val key = context.getString(R.string.download_path_audio_key)
        val previousFolder = prefs.getString(key, null)
        prefs.edit()
            .putBoolean(context.getString(R.string.storage_use_saf), true)
            .putBoolean(context.getString(R.string.downloads_storage_ask), false)
            .putString(key, tree.toString()).apply()
        val resolver = context.contentResolver
        val network = context.getSystemService(ConnectivityManager::class.java)!!
        await("Airplane mode with no active network") {
            Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1 &&
                network.activeNetwork == null
        }
        try {
            ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
                lateinit var activity: SettingsActivity
                scenario.onActivity { activity = it }
                fun tapLabel(label: Int) {
                    val text = activity.getString(label)
                    tapVisible(text) {
                        val views = ArrayList<View>()
                        activity.window.decorView.findViewsWithText(views, text, View.FIND_VIEWS_WITH_TEXT)
                        views.filterIsInstance<TextView>().firstOrNull { it.text.toString() == text }
                    }
                }
                tapLabel(R.string.settings_category_downloads_title)
                tapLabel(R.string.download_path_audio_title)
                val automation = instrumentation.uiAutomation
                val deadline = SystemClock.elapsedRealtime() + 15000
                var selectionTapped = false
                while (SystemClock.elapsedRealtime() < deadline) {
                    if (resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }) break
                    val root = automation.rootInActiveWindow
                    if (root?.packageName?.toString()?.endsWith(".documentsui") == true) {
                        val label = if (selectionTapped) "ALLOW" else "SELECT"
                        val button = root.findAccessibilityNodeInfosByText(label).firstOrNull {
                            it.isVisibleToUser && it.isEnabled && it.text?.toString()?.equals(label, true) == true
                        }
                        if (button != null) {
                            val bounds = Rect().also { button.getBoundsInScreen(it) }
                            val command = "input tap ${bounds.centerX()} ${bounds.centerY()}"
                            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { it.readBytes() }
                            selectionTapped = true
                        }
                    }
                    SystemClock.sleep(350)
                }
                assertTrue(
                    "Android picker did not grant the selected folder: ${resolver.persistedUriPermissions}",
                    resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }
                )
            }

            val url = "https://127.0.0.1/videos/watch/saf-audio"
            withMissions { missions ->
                missions.writableDatabase.execSQL(
                    "INSERT INTO finished_missions(path,url,bytes_downloaded,timestamp,kind) VALUES (?,?,?,?,?)",
                    arrayOf<Any>(uri.toString(), url, file.length(), 78L, "a")
                )
            }
            val playlists = LocalPlaylistManager(NewPipeDatabase.getInstance(context))
            val row = StreamEntity(
                serviceId = ServiceList.PeerTube.serviceId,
                url = url,
                title = title,
                streamType = StreamType.VIDEO_STREAM,
                duration = 12,
                uploader = "Test channel"
            )
            playlists.createPlaylist(playlistName, listOf(row)).blockingGet()
            val uid = playlists.getPlaylists().blockingFirst().single { it.orderingName == playlistName }.uid
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity {
                    activity = it
                    NavigationHelper.openLocalPlaylistFragment(it.supportFragmentManager, uid, playlistName)
                }
                tapPlaylistRow(activity, title)
                try {
                    await("Built-in audio player must decode the downloaded SAF Opus file") {
                        val player = holder.player.orElse(null) ?: return@await false
                        val engine = player.exoPlayer ?: return@await false
                        player.audioPlayerSelected() && engine.isPlaying &&
                            engine.currentMediaItem?.localConfiguration?.uri == uri &&
                            engine.videoFormat == null && (engine.audioDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
                    }
                } catch (failure: AssertionError) {
                    scenario.onActivity {
                        val player = holder.player.orElse(null)
                        val engine = player?.exoPlayer
                        val error = activity.findViewById<TextView>(R.id.error_message_view)?.text
                        android.util.Log.e(
                            "SAFAudioTest",
                            "type=${holder.type}, state=${engine?.playbackState}, " +
                                "uri=${engine?.currentMediaItem?.localConfiguration?.uri}, audio=${engine?.audioFormat}, " +
                                "video=${engine?.videoFormat}, error=$error",
                            engine?.playerError
                        )
                    }
                    capture("saf-failure")
                    throw failure
                }
                capture("saf-audio")
                scenario.onActivity { holder.stopService() }
            }
        } finally {
            withMissions { missions ->
                missions.writableDatabase.delete("finished_missions", "timestamp = 78", null)
            }
            prefs.edit().putString(key, previousFolder).apply()
            file.delete()
            folder.delete()
        }
    }

    @Test
    fun ungrantedSafOffline() = network("ungranted-case", 0)

    private fun withMissions(action: (FinishedMissionStore) -> Unit) {
        // SQLiteOpenHelper does not implement AutoCloseable on API 28.
        val store = FinishedMissionStore(context)
        try {
            action(store)
        } finally {
            store.close()
        }
    }

    private fun network(id: String, control: Int) {
        // Only this instrumentation process trusts the ephemeral fixture certificate.
        val cert = instrumentation.context.assets.open("fixture.crt").use {
            CertificateFactory.getInstance("X.509").generateCertificate(it)
        }
        val store = KeyStore.getInstance(KeyStore.getDefaultType())
        store.load(null, null)
        store.setCertificateEntry("fixture", cert)
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        trust.init(store)
        val manager = trust.trustManagers.filterIsInstance<X509TrustManager>().single()
        val ssl = SSLContext.getInstance("TLS")
        ssl.init(null, trust.trustManagers, null)
        val previous = HttpsURLConnection.getDefaultSSLSocketFactory()
        val downloader = NewPipe.getDownloader()
        val url = "https://127.0.0.1/videos/watch/$id"
        val title = if (id == "local-case") "Existing recording" else "Test recording"
        val local = if (id == "local-case") {
            val dir = File(Environment.getExternalStorageDirectory(), "Music/NewPipe")
            dir.mkdirs()
            PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putString(context.getString(R.string.download_path_audio_key), Uri.fromFile(dir).toString()).apply()
            File(dir, "$title.m4a").also { file ->
                check(file.createNewFile())
                instrumentation.context.assets.open("tone.m4a").use { input -> file.outputStream().use { input.copyTo(it) } }
            }
        } else {
            null
        }
        val ungranted = id == "ungranted-case"
        val offline = ungranted || id == "offline-case" || id == "absent-case"
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val audioKey = context.getString(R.string.download_path_audio_key)
        val previousFolder = prefs.getString(audioKey, null)
        val ungrantedFolder = if (ungranted) {
            val relative = "Download/NewPipe-Unapproved"
            val folder = File(Environment.getExternalStorageDirectory(), relative)
            check(folder.isDirectory || folder.mkdirs())
            val file = File(folder, "$title.opus")
            instrumentation.context.assets.open("tone.opus").use { input -> file.outputStream().use { input.copyTo(it) } }
            val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:$relative")
            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, "primary:$relative/${file.name}")
            check(runCatching { context.contentResolver.openInputStream(uri)?.close() }.exceptionOrNull() is SecurityException)
            prefs.edit().putString(audioKey, tree.toString()).apply()
            folder
        } else {
            null
        }
        val connectivity = context.getSystemService(ConnectivityManager::class.java)!!
        await("Unexpected network state for $id") {
            val airplane = Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
            airplane == offline && (connectivity.activeNetwork == null) == offline
        }
        val recorded = if (id in setOf("deleted-case", "unreadable-case", "offline-case")) {
            val file = File(context.cacheDir, "$id.mp4")
            check(file.createNewFile())
            instrumentation.context.assets.open("offline.mp4").use { input -> file.outputStream().use { input.copyTo(it) } }
            withMissions { missions ->
                missions.writableDatabase.execSQL(
                    "INSERT INTO finished_missions(path,url,bytes_downloaded,timestamp,kind) VALUES (?,?,?,?,?)",
                    arrayOf<Any>(Uri.fromFile(file).toString(), url, file.length(), 77L, "v")
                )
            }
            if (id == "unreadable-case") {
                Os.chmod(file.path, 0)
                check(file.isFile && !file.canRead())
            } else {
                check(file.delete() && !file.exists())
            }
            file
        } else {
            null
        }
        val managerDb = LocalPlaylistManager(NewPipeDatabase.getInstance(context))
        val row = StreamEntity(
            serviceId = ServiceList.PeerTube.serviceId,
            url = url,
            title = title,
            streamType = StreamType.VIDEO_STREAM,
            duration = 12,
            uploader = "Test channel"
        )
        managerDb.createPlaylist(id, listOf(row)).blockingGet()
        val uid = managerDb.getPlaylists().blockingFirst().single { it.orderingName == id }.uid
        val tabs = TabsManager.getManager(context)
        val original = tabs.tabs
        tabs.saveTabs(listOf(Tab.BookmarksTab()))
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putString(context.getString(R.string.autoplay_key), context.getString(R.string.autoplay_never_key))
            .putBoolean(context.getString(R.string.show_comments_key), false).apply()
        try {
            HttpsURLConnection.setDefaultSSLSocketFactory(ssl.socketFactory)
            // PeerTube links require the standard HTTPS port. Route only the test host
            // to adb reverse after the real extractor has parsed the URL.
            val builder = OkHttpClient.Builder().sslSocketFactory(ssl.socketFactory, manager)
                .addInterceptor { chain ->
                    val request = chain.request()
                    if (request.url.host == "127.0.0.1" && request.url.port == 443) {
                        val forwarded = request.url.newBuilder().port(18443).build()
                        chain.proceed(request.newBuilder().url(forwarded).build())
                    } else {
                        chain.proceed(request)
                    }
                }
            NewPipe.init(DownloaderImpl.init(builder))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity {
                    activity = it
                    NavigationHelper.openLocalPlaylistFragment(it.supportFragmentManager, uid, id)
                }
                tapPlaylistRow(activity, title)
                if (offline || id == "unreadable-case") {
                    val message = context.getString(if (ungranted || !offline) R.string.local_unreadable else R.string.local_offline)
                    await("Expected visible error: $message") {
                        val views = ArrayList<View>()
                        activity.window.decorView.findViewsWithText(views, message, View.FIND_VIEWS_WITH_TEXT)
                        views.any { it.isShown && it.getGlobalVisibleRect(Rect()) }
                    }
                    assertTrue(!holder.isPlaying)
                    capture(id)
                    return@use
                }
                if (local != null) {
                    await("A matching audio file must play directly from the online playlist row") {
                        val player = holder.player.orElse(null) ?: return@await false
                        val engine = player.exoPlayer ?: return@await false
                        player.audioPlayerSelected() && engine.isPlaying && engine.currentMediaItem?.localConfiguration?.uri == Uri.fromFile(local) &&
                            engine.videoFormat == null && (engine.audioDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
                    }
                    capture("local-audio")
                    scenario.onActivity { holder.stopService() }
                    return@use
                }
                await("Waiting for PeerTube extraction") {
                    activity.findViewById<View>(R.id.detail_play_audio_only)?.isShown == true
                }
                if (id == "audio-case") capture("audio-only")
                scenario.onActivity {
                    assertEquals("Play audio only", it.findViewById<TextView>(R.id.detail_play_audio_only).text.toString())
                    assertTrue(it.findViewById<View>(R.id.detail_controls_background).isShown)
                    assertTrue(it.findViewById<View>(R.id.detail_controls_download).isShown)
                    assertTrue(it.findViewById<View>(R.id.detail_controls_popup).isShown)
                }
                tapVisible(id) { activity.findViewById<View>(control) }
                await("Decode $id from the HTTPS fixture") {
                    val player = holder.player.orElse(null) ?: return@await false
                    val engine = player.exoPlayer ?: return@await false
                    if (!engine.isPlaying || engine.currentPosition < 250) return@await false
                    val info = player.currentStreamInfo.orElse(null) ?: return@await false
                    assertTrue(info.errors.joinToString(), info.errors.isEmpty())
                    if (control == R.id.detail_thumbnail_root_layout) {
                        player.videoPlayerSelected() && (engine.videoDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
                    } else {
                        player.audioPlayerSelected() && engine.videoFormat == null &&
                            (engine.audioDecoderCounters?.renderedOutputBufferCount ?: 0) > 0
                    }
                }
                if (id == "deleted-case") capture(id)
                scenario.onActivity { holder.stopService() }
            }
        } finally {
            if (recorded != null) {
                withMissions { missions ->
                    missions.writableDatabase.delete("finished_missions", "url = ? AND timestamp = 77", arrayOf(url))
                }
                recorded.delete()
            }
            if (ungrantedFolder != null) {
                File(ungrantedFolder, "$title.opus").delete()
                ungrantedFolder.delete()
                prefs.edit().putString(audioKey, previousFolder).apply()
            }
            local?.delete()
            NewPipe.init(downloader)
            HttpsURLConnection.setDefaultSSLSocketFactory(previous)
            tabs.saveTabs(original)
        }
    }
}
