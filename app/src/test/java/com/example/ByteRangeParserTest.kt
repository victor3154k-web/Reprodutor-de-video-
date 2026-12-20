package com.example

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream

class ByteRangeParserTest {

    @Test
    fun `parses closed range within bounds`() {
        val range = MainActivity.parseByteRange("bytes=0-1023", 4096L)
        assertEquals(MainActivity.Companion.ByteRange(0L, 1023L), range)
    }

    @Test
    fun `clamps closed range end to last byte`() {
        val range = MainActivity.parseByteRange("bytes=100-9999", 500L)
        assertEquals(MainActivity.Companion.ByteRange(100L, 499L), range)
    }

    @Test
    fun `parses open ended range`() {
        val range = MainActivity.parseByteRange("bytes=500-", 1000L)
        assertEquals(MainActivity.Companion.ByteRange(500L, 999L), range)
    }

    @Test
    fun `parses suffix range`() {
        val range = MainActivity.parseByteRange("bytes=-250", 1000L)
        assertEquals(MainActivity.Companion.ByteRange(750L, 999L), range)
    }

    @Test
    fun `clamps suffix range larger than file`() {
        val range = MainActivity.parseByteRange("bytes=-5000", 1000L)
        assertEquals(MainActivity.Companion.ByteRange(0L, 999L), range)
    }

    @Test
    fun `rejects invalid or out of bounds ranges`() {
        assertNull(MainActivity.parseByteRange("bytes=1000-", 1000L))
        assertNull(MainActivity.parseByteRange("bytes=500-200", 1000L))
        assertNull(MainActivity.parseByteRange("bytes=-0", 1000L))
        assertNull(MainActivity.parseByteRange("bytes=-", 1000L))
        assertNull(MainActivity.parseByteRange("items=0-10", 1000L))
        assertNull(MainActivity.parseByteRange("bytes=0-1, 2-3", 1000L))
        assertNull(MainActivity.parseByteRange("bytes=0-10", 0L))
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
