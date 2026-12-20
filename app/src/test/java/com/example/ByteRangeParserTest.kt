package com.example

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream

class ByteRangeParserTest {

    @Test
    fun `parses closed range within bounds`() {
        val range = LocalHttpVideoServer.parseByteRange("bytes=0-1023", 4096L)
        assertEquals(LocalHttpVideoServer.Companion.ByteRange(0L, 1023L), range)
    }

    @Test
    fun `clamps closed range end to last byte`() {
        val range = LocalHttpVideoServer.parseByteRange("bytes=100-9999", 500L)
        assertEquals(LocalHttpVideoServer.Companion.ByteRange(100L, 499L), range)
    }

    @Test
    fun `parses open ended range`() {
        val range = LocalHttpVideoServer.parseByteRange("bytes=500-", 1000L)
        assertEquals(LocalHttpVideoServer.Companion.ByteRange(500L, 999L), range)
    }

    @Test
    fun `caps open ended range to configured window size`() {
        val fourMb = 4L * 1024L * 1024L
        val totalSize = 50L * 1024L * 1024L
        val range = LocalHttpVideoServer.parseByteRange("bytes=1024-", totalSize, fourMb)
        assertEquals(
            LocalHttpVideoServer.Companion.ByteRange(1024L, 1024L + fourMb - 1L),
            range
        )
    }

    @Test
    fun `caps open ended range cleanly near end of file`() {
        val fourMb = 4L * 1024L * 1024L
        val totalSize = 10L * 1024L * 1024L
        val start = totalSize - 1024L
        val range = LocalHttpVideoServer.parseByteRange("bytes=$start-", totalSize, fourMb)
        assertEquals(LocalHttpVideoServer.Companion.ByteRange(start, totalSize - 1L), range)
    }

    @Test
    fun `parses suffix range`() {
        val range = LocalHttpVideoServer.parseByteRange("bytes=-250", 1000L)
        assertEquals(LocalHttpVideoServer.Companion.ByteRange(750L, 999L), range)
    }

    @Test
    fun `clamps suffix range larger than file`() {
        val range = LocalHttpVideoServer.parseByteRange("bytes=-5000", 1000L)
        assertEquals(LocalHttpVideoServer.Companion.ByteRange(0L, 999L), range)
    }

    @Test
    fun `rejects invalid or out of bounds ranges`() {
        assertNull(LocalHttpVideoServer.parseByteRange("bytes=1000-", 1000L))
        assertNull(LocalHttpVideoServer.parseByteRange("bytes=500-200", 1000L))
        assertNull(LocalHttpVideoServer.parseByteRange("bytes=-0", 1000L))
        assertNull(LocalHttpVideoServer.parseByteRange("bytes=-", 1000L))
        assertNull(LocalHttpVideoServer.parseByteRange("items=0-10", 1000L))
        assertNull(LocalHttpVideoServer.parseByteRange("bytes=0-1, 2-3", 1000L))
        assertNull(LocalHttpVideoServer.parseByteRange("bytes=0-10", 0L))
    }

    @Test
    fun `bounded stream reads exact requested slice`() {
        val source = "0123456789ABCDEF".toByteArray()
        val delegate = ByteArrayInputStream(source)
        delegate.skip(4)

        val bounded = BoundedRangeInputStream(delegate, maxBytes = 6L)
        val result = bounded.use { it.readBytes() }

        assertArrayEquals("456789".toByteArray(), result)
    }
}
