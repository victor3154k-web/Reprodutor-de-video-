package com.example

import android.content.Context
import android.net.Uri
import androidx.media3.common.MimeTypes
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExternalSubtitleHelperTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun resolvesSupportedSubtitleMimeTypesAndRejectsOthers() {
        assertEquals(MimeTypes.APPLICATION_SUBRIP, ExternalSubtitleHelper.subtitleMimeType("video.srt"))
        assertEquals(MimeTypes.TEXT_VTT, ExternalSubtitleHelper.subtitleMimeType("clip.VTT"))
        assertEquals(MimeTypes.TEXT_SSA, ExternalSubtitleHelper.subtitleMimeType("anime.ass"))
        assertEquals(MimeTypes.TEXT_SSA, ExternalSubtitleHelper.subtitleMimeType("legacy.ssa"))
        assertNull(ExternalSubtitleHelper.subtitleMimeType("notes.txt"))
        assertFalse(ExternalSubtitleHelper.isSupportedSubtitleName("movie.mp4"))
        assertTrue(ExternalSubtitleHelper.isSupportedSubtitleName("movie.pt-BR.srt"))
    }

    @Test
    fun extractsLanguageHintsFromSubtitleFileName() {
        assertEquals("pt-BR", ExternalSubtitleHelper.extractLanguageHint("filme", "filme.pt-BR.srt"))
        assertEquals("en", ExternalSubtitleHelper.extractLanguageHint("documentario", "documentario.en.vtt"))
        assertNull(ExternalSubtitleHelper.extractLanguageHint("video", "video.srt"))
    }

    @Test
    fun findsOnlyMatchingSubtitlesInSameFolderNonRecursively() {
        val dir = tempFolder.newFolder("movies")
        val videoFile = File(dir, "viagem.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        File(dir, "viagem.srt").writeText("1\n00:00:01,000 --> 00:00:02,000\nOi")
        File(dir, "viagem.pt-BR.vtt").writeText("WEBVTT")
        File(dir, "viagem_en.ass").writeText("[Script Info]")
        File(dir, "outro_video.srt").writeText("1\n00:00:01,000 --> 00:00:02,000\nNo")
        File(dir, "viagem.txt").writeText("not a subtitle")
        val nested = File(dir, "sub").apply { mkdirs() }
        File(nested, "viagem.srt").writeText("nested should be ignored")

        val matches = ExternalSubtitleHelper.findMatchingSubtitleFiles(videoFile)
        assertEquals(3, matches.size)
        assertEquals(
            listOf("viagem.pt-BR.vtt", "viagem.srt", "viagem_en.ass"),
            matches.map { it.displayName }
        )
        assertTrue(matches.all { it.isAutoDetected })
        assertTrue(matches.first { it.displayName.endsWith(".ass") }.isSsaOrAss)
    }

    @Test
    fun evaluatesEngineCompatibilityMatrixCorrectly() {
        assertEquals(
            ExternalSubtitleHelper.SubtitleCompatibility.SUPPORTED,
            ExternalSubtitleHelper.checkEngineCompatibility(MimeTypes.APPLICATION_SUBRIP, PlaybackPrefsStore.EnginePreference.AUTO)
        )
        assertEquals(
            ExternalSubtitleHelper.SubtitleCompatibility.SUPPORTED,
            ExternalSubtitleHelper.checkEngineCompatibility(MimeTypes.TEXT_VTT, PlaybackPrefsStore.EnginePreference.HARDWARE)
        )
        assertEquals(
            ExternalSubtitleHelper.SubtitleCompatibility.PARTIAL,
            ExternalSubtitleHelper.checkEngineCompatibility(MimeTypes.TEXT_SSA, PlaybackPrefsStore.EnginePreference.FFMPEG)
        )
        assertFalse(PlaybackPrefsStore.EnginePreference.entries.any { it.name == "CHROME" })
        assertEquals(
            ExternalSubtitleHelper.SubtitleCompatibility.SUPPORTED,
            ExternalSubtitleHelper.checkEngineCompatibility(MimeTypes.APPLICATION_SUBRIP, PlaybackPrefsStore.EnginePreference.SOFTWARE)
        )
        assertEquals(
            ExternalSubtitleHelper.SubtitleCompatibility.UNSUPPORTED_FORMAT,
            ExternalSubtitleHelper.checkEngineCompatibility("text/plain", PlaybackPrefsStore.EnginePreference.AUTO)
        )
    }

    @Test
    fun preservesContentUriWithoutConvertingToFilePathAndPersistsSafely() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val contentUri = Uri.parse("content://com.example.docs/document/filme.pt-BR.srt")
        val entry = ExternalSubtitleHelper.buildEntryFromUri(context.contentResolver, contentUri, "filme.mp4")

        assertEquals(contentUri, entry?.uri)
        assertEquals("content", entry?.uri?.scheme)
        assertEquals(MimeTypes.APPLICATION_SUBRIP, entry?.mimeType)
        assertEquals("pt-BR", entry?.language)

        // file:// não deve chamar takePersistableUriPermission
        val fileUri = Uri.parse("file:///tmp/filme.srt")
        assertFalse(ExternalSubtitleHelper.tryPersistReadPermission(context.contentResolver, fileUri))
    }
}
