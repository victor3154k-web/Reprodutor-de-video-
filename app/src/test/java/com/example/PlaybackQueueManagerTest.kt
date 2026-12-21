package com.example

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlaybackQueueManagerTest {

    @Test
    fun replacesQueueAndNavigatesCorrectly() {
        val manager = PlaybackQueueManager()
        val items = listOf(
            PlaybackQueueManager.QueueItem(Uri.parse("file:///a.mp4"), "a.mp4", "video/mp4", "Movies"),
            PlaybackQueueManager.QueueItem(Uri.parse("file:///b.mkv"), "b.mkv", "video/x-matroska", "Movies"),
            PlaybackQueueManager.QueueItem(Uri.parse("file:///c.webm"), "c.webm", "video/webm", "Movies")
        )

        val current = manager.replace(items, startIndex = 1)
        assertEquals("b.mkv", current?.displayName)
        assertTrue(manager.hasQueue())
        assertTrue(manager.hasPrevious())
        assertTrue(manager.hasNext())

        assertEquals("c.webm", manager.moveRelative(1, wrapAround = false)?.displayName)
        assertFalse(manager.hasNext())
        assertNull(manager.moveRelative(1, wrapAround = false))
        assertEquals("a.mp4", manager.moveRelative(1, wrapAround = true)?.displayName)
        assertEquals("c.webm", manager.moveRelative(-1, wrapAround = true)?.displayName)
    }

    @Test
    fun convertsQueueToMedia3ItemsWithExternalSubtitles() {
        val manager = PlaybackQueueManager()
        val videoUri = Uri.parse("file:///movie.mp4")
        val subUri = Uri.parse("content://docs/movie.srt")
        manager.replace(
            listOf(
                PlaybackQueueManager.QueueItem(videoUri, "movie.mp4", "video/mp4"),
                PlaybackQueueManager.QueueItem(Uri.parse("file:///second.mp4"), "second.mp4", "video/mp4")
            ),
            startIndex = 0
        )

        val subConfig = MediaItem.SubtitleConfiguration.Builder(subUri)
            .setMimeType(MimeTypes.APPLICATION_SUBRIP)
            .setLabel("movie.srt")
            .build()

        val mediaItems = manager.toMediaItems(mapOf(videoUri.toString() to listOf(subConfig)))
        assertEquals(2, mediaItems.size)
        assertEquals(1, mediaItems[0].localConfiguration?.subtitleConfigurations?.size)
        assertNotNull(mediaItems[1].localConfiguration)
        assertEquals(0, mediaItems[1].localConfiguration?.subtitleConfigurations?.size)
    }

    @Test
    fun syncAndSelectIgnoreInvalidIndexes() {
        val manager = PlaybackQueueManager()
        manager.setSingle(PlaybackQueueManager.QueueItem(Uri.parse("file:///only.mp4"), "only.mp4", "video/mp4"))
        assertFalse(manager.hasQueue())
        assertNull(manager.selectIndex(5))
        manager.syncCurrentIndex(99)
        assertEquals(0, manager.currentIndex)
    }
}
