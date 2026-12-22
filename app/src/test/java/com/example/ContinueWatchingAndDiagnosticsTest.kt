package com.example

import android.content.Context
import android.net.Uri
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ContinueWatchingAndDiagnosticsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PlaybackDiagnostics.resetForTest()
    }

    @Test
    fun filtersContinueWatchingByProgressBounds() {
        val insignificant = PlaybackPrefsStore.HistoryEntry("file:///1.mp4", "1.mp4", "video/mp4", 60_000L, 100L, 1_500L, 1L)
        val valid = PlaybackPrefsStore.HistoryEntry("file:///2.mp4", "2.mp4", "video/mp4", 100_000L, 100L, 35_000L, 2L)
        val almostDone = PlaybackPrefsStore.HistoryEntry("file:///3.mp4", "3.mp4", "video/mp4", 100_000L, 100L, 96_000L, 3L)
        val finished = PlaybackPrefsStore.HistoryEntry("file:///4.mp4", "4.mp4", "video/mp4", 60_000L, 100L, 58_000L, 4L)

        assertFalse(PlaybackPrefsStore.isEligibleForContinueWatching(insignificant))
        assertTrue(PlaybackPrefsStore.isEligibleForContinueWatching(valid))
        assertFalse(PlaybackPrefsStore.isEligibleForContinueWatching(almostDone))
        assertFalse(PlaybackPrefsStore.isEligibleForContinueWatching(finished))
        assertEquals(35, PlaybackPrefsStore.computeProgressPercent(35_000L, 100_000L))
        assertEquals(0, PlaybackPrefsStore.computeProgressPercent(10_000L, 0L))
    }

    @Test
    fun resetsPositionAndCapsHistorySize() {
        val store = PlaybackPrefsStore(context)
        store.clearHistory()

        for (i in 1..45) {
            store.upsertHistory(
                PlaybackPrefsStore.HistoryEntry(
                    uriString = "file:///video_$i.mp4",
                    displayName = "video_$i.mp4",
                    mimeType = "video/mp4",
                    durationMs = 120_000L,
                    sizeBytes = 1024L,
                    lastPositionMs = 30_000L,
                    lastPlayedAt = i.toLong()
                )
            )
        }

        val all = store.getHistory()
        assertEquals(PlaybackPrefsStore.MAX_HISTORY_ITEMS, all.size)

        val targetUri = "file:///video_45.mp4"
        assertEquals(30_000L, store.getSavedPosition(targetUri))
        store.resetPosition(targetUri)
        assertEquals(0L, store.getSavedPosition(targetUri))
    }

    @Test
    fun diagnosticsSanitizesFileNamesAndOmitsPrivatePaths() {
        assertEquals("clip.mp4", PlaybackDiagnostics.sanitizeFileName("/storage/emulated/0/Download/clip.mp4"))
        assertEquals("doc.mkv", PlaybackDiagnostics.sanitizeFileName("content://provider/docs/doc.mkv?token=secret"))

        PlaybackDiagnostics.onSessionStarted(
            fileName = "/storage/emulated/0/Private/my_video.mp4",
            mimeType = "video/mp4",
            decoderMode = "HARDWARE_FIRST"
        )
        PlaybackDiagnostics.onResolutionChanged(2560, 1440)
        PlaybackDiagnostics.recordFallback("HARDWARE_FIRST", "SOFTWARE_FALLBACK", "ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES")
        PlaybackDiagnostics.recordError(
            errorCodeName = "ERROR_CODE_DECODING_FAILED",
            userExplanation = "Limite de hardware atingido.",
            mimeType = "video/mp4",
            resolution = "2560x1440",
            decoderMode = "SOFTWARE_FALLBACK"
        )

        val report = PlaybackDiagnostics.buildShareableReport(
            appVersion = "1.0.alpha.8",
            enginePreferenceLabel = "Automático",
            detectedMime = "video/mp4",
            resolution = "2560 × 1440",
            sdkInt = 36
        )

        assertTrue(report.contains("HARDWARE_FIRST -> SOFTWARE_FALLBACK"))
        assertTrue(report.contains("ERROR_CODE_DECODING_FAILED"))
        assertFalse(report.contains("/storage/emulated/0/Private"))
        assertFalse(report.contains("token=secret"))
    }

    @Test
    fun mainPlaybackNotificationIdDoesNotCollideWithMultiPipService() {
        assertTrue(MainPlaybackService.NOTIFICATION_ID != 4102)
        assertEquals("clip.mp4", PlaybackDiagnostics.sanitizeFileName("/storage/emulated/0/Secret/clip.mp4"))
    }

    @Test
    fun legacyChromeEnginePreferenceFallsBackToAuto() {
        assertFalse(PlaybackPrefsStore.EnginePreference.entries.any { it.name == "CHROME" })
        context.getSharedPreferences("mediadoc_app_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("engine_preference", "CHROME")
            .commit()

        val store = PlaybackPrefsStore(context)
        assertEquals(PlaybackPrefsStore.EnginePreference.AUTO, store.enginePreference)
    }

    @Test
    fun deduplicatesVideosByUriAndNormalizedPathKeepingRicherMetadata() {
        assertEquals("/storage/emulated/0/Download/clipe.shhshs", VideoLibraryRepository.normalizePath("/storage/emulated/0//Download/clipe.shhshs/"))
        assertNull(VideoLibraryRepository.normalizePath("   "))

        val binaryItem = VideoLibraryRepository.VideoItem(
            uri = Uri.parse("file:///storage/emulated/0/Download/clipe.shhshs"),
            displayName = "clipe.shhshs",
            mimeType = "video/mp4",
            durationMs = 0L,
            sizeBytes = 2048L,
            dateAddedSec = 100L,
            width = 0,
            height = 0,
            folderPath = "/storage/emulated/0/Download",
            folderName = "Download",
            isDisguisedBinary = true,
            detectedFormatLabel = "MP4"
        )
        val duplicateWithMeta = binaryItem.copy(
            uri = Uri.parse("content://media/external/video/media/42"),
            durationMs = 45_000L,
            width = 1920,
            height = 1080
        )
        val exactUriDup = duplicateWithMeta.copy(durationMs = 0L, width = 0, height = 0)
        val distinctItem = binaryItem.copy(
            uri = Uri.parse("file:///storage/emulated/0/Movies/outro.mkv"),
            displayName = "outro.mkv",
            folderPath = "/storage/emulated/0/Movies",
            folderName = "Movies"
        )

        val result = VideoLibraryRepository.deduplicateVideos(
            listOf(binaryItem, duplicateWithMeta, exactUriDup, distinctItem)
        )
        assertEquals(2, result.size)
        val first = result.first { it.displayName == "clipe.shhshs" }
        assertEquals(45_000L, first.durationMs)
        assertEquals(1920, first.width)
        assertEquals(1080, first.height)
    }

    @Test
    fun cachesThumbnailFailureWithoutThrowingWhenFileIsMissing() = runBlocking {
        val repo = VideoLibraryRepository(context)
        val missingUri = Uri.parse("file:///nonexistent_dir_mediadoc/missing_clip.shhshs")

        assertFalse(repo.hasCachedThumbnailFailure(missingUri))
        val thumb = repo.loadThumbnail(missingUri)
        assertNull(thumb)
        assertTrue(repo.hasCachedThumbnailFailure(missingUri))
    }

    @Test
    fun separatesHistoryScreenFromFavoritesTabAndKeepsThreeBottomNavTabs() {
        val themed = ContextThemeWrapper(context, R.style.Theme_MyApplication)
        val root = LayoutInflater.from(themed).inflate(R.layout.activity_main, null)

        val favoritesContainer = root.findViewById<ViewGroup>(R.id.tabFavoritesContainer)
        val historyContainer = root.findViewById<ViewGroup>(R.id.historyScreenContainer)

        assertNotNull(favoritesContainer)
        assertNotNull(historyContainer)
        assertNotNull(root.findViewById<View>(R.id.btnHistory))

        // Favoritos contém apenas favoritos (sem histórico nem continuar assistindo)
        assertNotNull(favoritesContainer.findViewById<View>(R.id.sectionFavoritesList))
        assertNull(favoritesContainer.findViewById<View>(R.id.sectionContinueWatching))
        assertNull(favoritesContainer.findViewById<View>(R.id.sectionRecentHistory))

        // Histórico é painel dedicado com continuar assistindo, recentes, estado vazio e limpar
        assertNotNull(historyContainer.findViewById<View>(R.id.sectionContinueWatching))
        assertNotNull(historyContainer.findViewById<View>(R.id.sectionRecentHistory))
        assertNotNull(historyContainer.findViewById<View>(R.id.historyEmptyState))
        assertNotNull(historyContainer.findViewById<View>(R.id.btnClearHistory))

        // Navegação inferior mantém apenas 3 abas principais
        val navVideos = root.findViewById<View>(R.id.navTabVideos)
        val navFolders = root.findViewById<View>(R.id.navTabFolders)
        val navFavorites = root.findViewById<View>(R.id.navTabFavorites)
        assertNotNull(navVideos)
        assertNotNull(navFolders)
        assertNotNull(navFavorites)
        val bottomNavRow = navVideos.parent as ViewGroup
        assertEquals(3, bottomNavRow.childCount)
        assertNotNull(root.findViewById<View>(R.id.btnAllFilesHintBanner))
    }

    @Test
    fun scansSubfoldersCustomFoldersAndRootForRenamedAndExtensionlessVideos() {
        val storageRoot = tempFolder.newFolder("emulated_0")
        val mp4Bytes = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte(),
            0x00, 0x00, 0x00, 0x00,
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte()
        )
        val mkvBytes = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x01, 0x00) +
            "matroska".toByteArray(Charsets.US_ASCII) + ByteArray(16)

        val subDownload = File(storageRoot, "Download/Telegram").apply { mkdirs() }
        val renamedShh = File(subDownload, "clipe.shhshs").apply { writeBytes(mp4Bytes) }
        val alreadyIndexed = File(subDownload, "indexado.shhshs").apply { writeBytes(mp4Bytes) }
        File(subDownload, "notas.txt").writeText("isso definitivamente nao e um video")

        val customDir = File(storageRoot, "PastaPrivada/Sub").apply { mkdirs() }
        val renamedNsh = File(customDir, "arquivo.nshsh").apply { writeBytes(mkvBytes) }

        val rootNoExt = File(storageRoot, "video_sem_extensao").apply { writeBytes(mp4Bytes) }

        // Diretórios que devem ser ignorados
        File(storageRoot, ".thumbnails").apply { mkdirs() }.let {
            File(it, "thumb_fake.bin").writeBytes(mp4Bytes)
        }
        File(storageRoot, "Android/data/com.other").apply { mkdirs() }.let {
            File(it, "private.bin").writeBytes(mp4Bytes)
        }

        val existingPaths = setOfNotNull(VideoLibraryRepository.normalizePath(alreadyIndexed.absolutePath))
        val found = VideoLibraryRepository.scanRootsForBinaryVideos(
            roots = listOf(File(storageRoot, "Download"), storageRoot),
            existingPaths = existingPaths
        )

        val foundNames = found.map { it.displayName }.toSet()
        assertEquals(setOf("clipe.shhshs", "arquivo.nshsh", "video_sem_extensao"), foundNames)
        assertTrue(found.all { it.isDisguisedBinary })
        assertEquals("MP4", found.first { it.displayName == "clipe.shhshs" }.detectedFormatLabel)
        assertEquals("MKV", found.first { it.displayName == "arquivo.nshsh" }.detectedFormatLabel)
        assertTrue(renamedShh.exists() && renamedNsh.exists() && rootNoExt.exists())
    }
}
