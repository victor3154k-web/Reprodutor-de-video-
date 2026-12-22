package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SoftwareFrameDecoderTest {

    @Test
    fun computesAspectPreservingDownscaledDimensionsFor2kAnd4k() {
        val (w4k, h4k) = SoftwareFrameDecoder.computeTargetDimensions(3840, 2160, 360, 202)
        assertTrue(w4k <= 360 && h4k <= 202)
        assertEquals(359, w4k)
        assertEquals(202, h4k)

        val (w2k, h2k) = SoftwareFrameDecoder.computeTargetDimensions(2560, 1440, 360, 202)
        assertTrue(w2k <= 360 && h2k <= 202)
        assertEquals(359, w2k)
        assertEquals(202, h2k)

        // Vídeo pequeno não deve sofrer upscale
        val (wSmall, hSmall) = SoftwareFrameDecoder.computeTargetDimensions(160, 90, 360, 202)
        assertEquals(160, wSmall)
        assertEquals(90, hSmall)
    }

    @Test
    fun buildsDistinctSeekTimestampsForShortAndLongVideos() {
        val shortTimes = SoftwareFrameDecoder.buildSeekTimestampsUs(1_000_000L)
        assertEquals(listOf(0L), shortTimes)

        val longTimes = SoftwareFrameDecoder.buildSeekTimestampsUs(60_000_000L)
        assertEquals(listOf(1_000_000L, 0L, 15_000_000L), longTimes)
    }

    @Test
    fun convertsYuv420PlanesDirectlyToDownscaledBitmapRespectingStride() {
        // Quadro sintético 8x4 com rowStride maior que largura (padding de hardware)
        val srcW = 8
        val srcH = 4
        val yStride = 12
        val uvStride = 6
        val yBytes = ByteArray(yStride * srcH) { 16 } // Y neutro escuro
        // Metade direita com brilho alto (branco ~235)
        for (row in 0 until srcH) {
            for (col in 4 until srcW) {
                yBytes[row * yStride + col] = 235.toByte()
            }
        }
        val uBytes = ByteArray(uvStride * (srcH / 2)) { 128.toByte() }
        val vBytes = ByteArray(uvStride * (srcH / 2)) { 128.toByte() }

        val bmp = SoftwareFrameDecoder.convertYuv420PlanesToScaledBitmap(
            srcWidth = srcW,
            srcHeight = srcH,
            cropLeft = 0,
            cropTop = 0,
            targetMaxWidth = 4,
            targetMaxHeight = 2,
            yBuffer = ByteBuffer.wrap(yBytes),
            yRowStride = yStride,
            yPixelStride = 1,
            uBuffer = ByteBuffer.wrap(uBytes),
            uRowStride = uvStride,
            uPixelStride = 1,
            vBuffer = ByteBuffer.wrap(vBytes),
            vRowStride = uvStride,
            vPixelStride = 1
        )

        assertEquals(4, bmp.width)
        assertEquals(2, bmp.height)

        val leftPixel = bmp.getPixel(0, 0)
        val rightPixel = bmp.getPixel(3, 0)
        val leftR = (leftPixel shr 16) and 0xFF
        val rightR = (rightPixel shr 16) and 0xFF
        assertTrue("Lado esquerdo deveria ser escuro (got $leftR)", leftR < 40)
        assertTrue("Lado direito deveria ser claro (got $rightR)", rightR > 210)
    }
}
