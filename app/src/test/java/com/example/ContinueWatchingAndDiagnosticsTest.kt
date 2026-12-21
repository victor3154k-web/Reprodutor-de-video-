package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ContinueWatchingAndDiagnosticsTest {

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
}
