package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class VideoSignatureDetectorTest {

    @Test
    fun detectsMp4FromFtypBytes() {
        val header = byteArrayOf(
            0x00, 0x00, 0x00, 0x20,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            0x00, 0x00, 0x02, 0x00,
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte()
        )
        val detected = VideoSignatureDetector.detect(header)
        assertNotNull(detected)
        assertEquals("MP4", detected?.formatLabel)
        assertEquals("video/mp4", detected?.mimeType)
    }

    @Test
    fun rejectsHeicAndM4aIsoBmffContainers() {
        val heic = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'h'.code.toByte(), 'e'.code.toByte(), 'i'.code.toByte(), 'c'.code.toByte(),
            0x00, 0x00, 0x00, 0x00,
            'm'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), '1'.code.toByte()
        )
        val m4a = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'M'.code.toByte(), '4'.code.toByte(), 'A'.code.toByte(), ' '.code.toByte(),
            0x00, 0x00, 0x00, 0x00,
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte()
        )
        assertNull(VideoSignatureDetector.detect(heic))
        assertNull(VideoSignatureDetector.detect(m4a))
    }

    @Test
    fun detectsWebmAndMkvViaEbml() {
        val webm = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x01, 0x00) +
            "webm".toByteArray(Charsets.US_ASCII)
        val mkv = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x01, 0x00) +
            "matroska".toByteArray(Charsets.US_ASCII)

        assertEquals("video/webm", VideoSignatureDetector.detect(webm)?.mimeType)
        assertEquals("WebM", VideoSignatureDetector.detect(webm)?.formatLabel)
        assertEquals("video/x-matroska", VideoSignatureDetector.detect(mkv)?.mimeType)
        assertEquals("MKV", VideoSignatureDetector.detect(mkv)?.formatLabel)
    }

    @Test
    fun detectsAviFlvWmvAndMpegPs() {
        val avi = "RIFF\u0000\u0000\u0000\u0000AVI list".toByteArray(Charsets.ISO_8859_1)
        val flv = byteArrayOf('F'.code.toByte(), 'L'.code.toByte(), 'V'.code.toByte(), 0x01, 0x05)
        val wmv = byteArrayOf(
            0x30, 0x26, 0xB2.toByte(), 0x75,
            0x8E.toByte(), 0x66, 0xCF.toByte(), 0x11,
            0xA6.toByte(), 0xD9.toByte(), 0x00, 0xAA.toByte(),
            0x00, 0x62, 0xCE.toByte(), 0x6C, 0x00
        )
        val mpegPs = byteArrayOf(0x00, 0x00, 0x01, 0xBA.toByte(), 0x44, 0x00)

        assertEquals("AVI", VideoSignatureDetector.detect(avi)?.formatLabel)
        assertEquals("FLV", VideoSignatureDetector.detect(flv)?.formatLabel)
        assertEquals("WMV", VideoSignatureDetector.detect(wmv)?.formatLabel)
        assertEquals("MPEG-PS", VideoSignatureDetector.detect(mpegPs)?.formatLabel)
    }

    @Test
    fun detectsMpegTs188BytePacketsFromStream() {
        val ts = ByteArray(400)
        ts[0] = 0x47
        ts[188] = 0x47
        ts[376] = 0x47

        val detected = VideoSignatureDetector.detect(ByteArrayInputStream(ts))
        assertNotNull(detected)
        assertEquals("MPEG-TS", detected?.formatLabel)
        assertEquals("video/mp2t", detected?.mimeType)
    }

    @Test
    fun rejectsPngAndRandomText() {
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A)
        val text = "hello world this is not a video".toByteArray(Charsets.UTF_8)

        assertNull(VideoSignatureDetector.detect(png))
        assertNull(VideoSignatureDetector.detect(text))
    }

    @Test
    fun flagsDisguisedExtensions() {
        assertTrue(VideoSignatureDetector.isDisguisedExtension("clip_secret.bin"))
        assertTrue(VideoSignatureDetector.isDisguisedExtension("clipe.shhshs"))
        assertTrue(VideoSignatureDetector.isDisguisedExtension("arquivo.nshsh"))
        assertTrue(VideoSignatureDetector.isDisguisedExtension("arquivo_sem_extensao"))
        assertFalse(VideoSignatureDetector.isDisguisedExtension("movie.mp4"))
        assertFalse(VideoSignatureDetector.isDisguisedExtension("series.MKV"))
    }

    @Test
    fun detectsRenamedAndExtensionlessVideoFilesViaMagicBytes() {
        val mp4Header = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte(),
            0x00, 0x00, 0x00, 0x00,
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte()
        )
        val disguisedNames = listOf("clipe.shhshs", "arquivo.nshsh", "video_sem_ext")
        for (name in disguisedNames) {
            assertTrue(VideoSignatureDetector.isDisguisedExtension(name))
            val detected = VideoSignatureDetector.detect(ByteArrayInputStream(mp4Header))
            assertNotNull(detected)
            assertEquals("MP4", detected?.formatLabel)
            assertEquals("video/mp4", detected?.mimeType)
        }
    }

    @Test
    fun detectsQuickTimeLeadingWrapperAtoms() {
        val wideThenMdat = byteArrayOf(
            0x00, 0x00, 0x00, 0x08,
            'w'.code.toByte(), 'i'.code.toByte(), 'd'.code.toByte(), 'e'.code.toByte(),
            0x00, 0x00, 0x01, 0x00,
            'm'.code.toByte(), 'd'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte()
        )
        val detectedWide = VideoSignatureDetector.detect(wideThenMdat)
        assertNotNull(detectedWide)
        assertEquals("MOV", detectedWide?.formatLabel)
        assertEquals("video/quicktime", detectedWide?.mimeType)

        val moovAtomHeader = byteArrayOf(
            0x00, 0x00, 0x02, 0x00,
            'm'.code.toByte(), 'o'.code.toByte(), 'o'.code.toByte(), 'v'.code.toByte(),
            0x00, 0x00, 0x00, 0x6C,
            'm'.code.toByte(), 'v'.code.toByte(), 'h'.code.toByte(), 'd'.code.toByte(),
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
        )
        val detectedMoov = VideoSignatureDetector.detect(moovAtomHeader)
        assertNotNull(detectedMoov)
        assertEquals("MOV", detectedMoov?.formatLabel)
        assertEquals("video/quicktime", detectedMoov?.mimeType)
    }

    @Test
    fun detectsHevcMp4WithVideoBrandAndRejectsHevcImageOnly() {
        val hevcMp4 = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'h'.code.toByte(), 'e'.code.toByte(), 'v'.code.toByte(), 'c'.code.toByte(),
            0x00, 0x00, 0x00, 0x00,
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte()
        )
        val detected = VideoSignatureDetector.detect(hevcMp4)
        assertNotNull(detected)
        assertEquals("MP4", detected?.formatLabel)

        val hevcImageOnly = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'h'.code.toByte(), 'e'.code.toByte(), 'v'.code.toByte(), 'c'.code.toByte(),
            0x00, 0x00, 0x00, 0x00,
            'm'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), '1'.code.toByte(),
            'h'.code.toByte(), 'e'.code.toByte(), 'i'.code.toByte(), 'c'.code.toByte()
        )
        assertNull(VideoSignatureDetector.detect(hevcImageOnly))
    }

    @Test
    fun detectsLargeFaststartMoovAtomOver64Kb() {
        // moov box size = 0x00030000 (196608 bytes > 64 KB)
        val largeMoov = byteArrayOf(
            0x00, 0x03, 0x00, 0x00,
            'm'.code.toByte(), 'o'.code.toByte(), 'o'.code.toByte(), 'v'.code.toByte(),
            0x00, 0x00, 0x00, 0x6C,
            'm'.code.toByte(), 'v'.code.toByte(), 'h'.code.toByte(), 'd'.code.toByte(),
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
        )
        val detected = VideoSignatureDetector.detect(largeMoov)
        assertNotNull(detected)
        assertEquals("MOV", detected?.formatLabel)
        assertEquals("video/quicktime", detected?.mimeType)
    }

    @Test
    fun detectsMpegTsWithLeadingPaddingBytes() {
        val ts = ByteArray(420)
        ts[12] = 0x47
        ts[12 + 188] = 0x47
        ts[12 + 376] = 0x47

        val detected = VideoSignatureDetector.detect(ByteArrayInputStream(ts))
        assertNotNull(detected)
        assertEquals("MPEG-TS", detected?.formatLabel)
        assertEquals("video/mp2t", detected?.mimeType)
    }
}
