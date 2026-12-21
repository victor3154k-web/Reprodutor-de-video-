package com.example

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.test.core.app.ApplicationProvider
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
    fun convertsQueueToMedia3ItemsWithExternalSubtitlesAndSanitizedTitle() {
        val manager = PlaybackQueueManager()
        val videoUri = Uri.parse("file:///movie.mp4")
        val subUri = Uri.parse("content://docs/movie.srt")
        manager.replace(
            listOf(
                PlaybackQueueManager.QueueItem(videoUri, "/storage/emulated/0/Movies/movie.mp4", "video/mp4"),
                PlaybackQueueManager.QueueItem(Uri.parse("file:///second.mp4"), "content://doc/second.mp4?token=abc", "video/mp4")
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
        assertEquals("movie.mp4", mediaItems[0].mediaMetadata.title?.toString())
        assertFalse(mediaItems[0].mediaMetadata.title?.toString().orEmpty().contains("/storage/"))
        assertEquals("second.mp4", mediaItems[1].mediaMetadata.title?.toString())
        assertFalse(mediaItems[1].mediaMetadata.title?.toString().orEmpty().contains("token=abc"))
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

    @Test
    fun removeAtAdjustsCurrentIndexCorrectly() {
        val manager = PlaybackQueueManager()
        manager.replace(
            listOf(
                PlaybackQueueManager.QueueItem(Uri.parse("file:///0.mp4"), "0.mp4", "video/mp4"),
                PlaybackQueueManager.QueueItem(Uri.parse("file:///1.mp4"), "1.mp4", "video/mp4"),
                PlaybackQueueManager.QueueItem(Uri.parse("file:///2.mp4"), "2.mp4", "video/mp4"),
                PlaybackQueueManager.QueueItem(Uri.parse("file:///3.mp4"), "3.mp4", "video/mp4")
            ),
            startIndex = 2
        )

        // Remove before current: index shifts down, active video remains 2.mp4
        assertEquals("0.mp4", manager.removeAt(0)?.displayName)
        assertEquals(1, manager.currentIndex)
        assertEquals("2.mp4", manager.currentItem()?.displayName)

        // Remove after current: active index unchanged
        assertEquals("3.mp4", manager.removeAt(2)?.displayName)
        assertEquals(1, manager.currentIndex)
        assertEquals("2.mp4", manager.currentItem()?.displayName)

        // Remove current at end: index clamps to valid last element
        assertEquals("2.mp4", manager.removeAt(1)?.displayName)
        assertEquals(0, manager.currentIndex)
        assertEquals("1.mp4", manager.currentItem()?.displayName)

        // Remove last remaining item: empty state
        assertEquals("1.mp4", manager.removeAt(0)?.displayName)
        assertEquals(-1, manager.currentIndex)
        assertNull(manager.currentItem())
    }

    @Test
    fun moveItemPreservesCurrentVideoReference() {
        val manager = PlaybackQueueManager()
        manager.replace(
            listOf(
                PlaybackQueueManager.QueueItem(Uri.parse("file:///a.mp4"), "a.mp4", "video/mp4"),
                PlaybackQueueManager.QueueItem(Uri.parse("file:///b.mp4"), "b.mp4", "video/mp4"),
                PlaybackQueueManager.QueueItem(Uri.parse("file:///c.mp4"), "c.mp4", "video/mp4"),
                PlaybackQueueManager.QueueItem(Uri.parse("file:///d.mp4"), "d.mp4", "video/mp4")
            ),
            startIndex = 1 // b.mp4
        )

        // Move active item down
        assertTrue(manager.moveItem(1, 3))
        assertEquals(3, manager.currentIndex)
        assertEquals("b.mp4", manager.currentItem()?.displayName)

        // Move another item above active item
        assertTrue(manager.moveItem(0, 2))
        assertEquals(3, manager.currentIndex)
        assertEquals("b.mp4", manager.currentItem()?.displayName)

        // Move active item up
        assertTrue(manager.moveItem(3, 1))
        assertEquals(1, manager.currentIndex)
        assertEquals("b.mp4", manager.currentItem()?.displayName)

        // Move item from after active to before active -> active shifts down
        assertTrue(manager.moveItem(3, 0))
        assertEquals(2, manager.currentIndex)
        assertEquals("b.mp4", manager.currentItem()?.displayName)

        // Invalid moves return false
        assertFalse(manager.moveItem(-1, 0))
        assertFalse(manager.moveItem(1, 1))
        assertFalse(manager.moveItem(0, 99))
    }

    @Test
    fun filterAccessibleSkipsInaccessibleItemsAndKeepsCurrent() {
        val manager = PlaybackQueueManager()
        manager.replace(
            listOf(
                PlaybackQueueManager.QueueItem(Uri.parse("content://ok/1"), "1.mp4", "video/mp4"),
                PlaybackQueueManager.QueueItem(Uri.parse("content://bad/2"), "2.mp4", "video/mp4"),
                PlaybackQueueManager.QueueItem(Uri.parse("content://ok/3"), "3.mp4", "video/mp4")
            ),
            startIndex = 2
        )

        val (accessible, skipped) = manager.filterAccessible { it.uri.host == "ok" }
        assertEquals(2, accessible.size)
        assertEquals(1, skipped.size)
        assertEquals("2.mp4", skipped.first().displayName)
        assertEquals(1, manager.currentIndex)
        assertEquals("3.mp4", manager.currentItem()?.displayName)
    }

    @Test
    fun prefsStorePersistsAndRestoresQueueAndIndex() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val store = PlaybackPrefsStore(context)
        store.clearSavedQueue()

        val items = listOf(
            PlaybackQueueManager.QueueItem(Uri.parse("content://provider/v1"), "ep1.mp4", "video/mp4", "Series"),
            PlaybackQueueManager.QueueItem(Uri.parse("content://provider/v2"), "ep2.mkv", "video/x-matroska", "Series"),
            PlaybackQueueManager.QueueItem(Uri.parse("file:///v3.mp4"), "ep3.mp4", "video/mp4", "Downloads")
        )
        store.saveQueue(items, currentIndex = 2)

        val (restored, restoredIdx) = store.loadQueue()
        assertEquals(3, restored.size)
        assertEquals(2, restoredIdx)
        assertEquals("ep3.mp4", restored[restoredIdx].displayName)
        assertEquals("Series", restored[0].sourceFolder)

        store.clearSavedQueue()
        val (empty, emptyIdx) = store.loadQueue()
        assertTrue(empty.isEmpty())
        assertEquals(-1, emptyIdx)
    }
}
