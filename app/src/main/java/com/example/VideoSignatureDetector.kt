package com.example

import android.content.ContentResolver
import android.net.Uri
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.Locale

/**
 * Detector de vídeos baseado exclusivamente nos bytes iniciais (magic bytes / assinaturas binárias)
 * do arquivo, ignorando a extensão (.mp4, .bin, .dat, sem extensão, etc.).
 */
internal object VideoSignatureDetector {

    /** Tamanho máximo do cabeçalho lido por arquivo para identificar a assinatura binária. */
    const val HEADER_READ_SIZE = 512

    data class DetectedVideo(
        val formatLabel: String,
        val mimeType: String,
        val signatureDetail: String
    )

    // ASF / WMV GUID: 30 26 B2 75 8E 66 CF 11 A6 D9 00 AA 00 62 CE 6C
    private val ASF_GUID = byteArrayOf(
        0x30, 0x26, 0xB2.toByte(), 0x75,
        0x8E.toByte(), 0x66, 0xCF.toByte(), 0x11,
        0xA6.toByte(), 0xD9.toByte(), 0x00, 0xAA.toByte(),
        0x00, 0x62, 0xCE.toByte(), 0x6C
    )

    // MXF Partition Pack Universal Label prefix
    private val MXF_UL_PREFIX = byteArrayOf(
        0x06, 0x0E, 0x2B, 0x34, 0x02, 0x05, 0x01, 0x01,
        0x0D, 0x01, 0x02, 0x01, 0x01, 0x02
    )

    // ISO BMFF brands que representam exclusivamente imagem ou áudio puro
    private val NON_VIDEO_FTYP_BRANDS = setOf(
        "heic", "heix", "heim", "heis", "hevm", "hevs",
        "mif1", "msf1", "avif", "avis", "miaf", "j2ki", "j2is",
        "m4a ", "m4b ", "m4p ", "f4a ", "f4b "
    )

    // Brands HEVC que podem aparecer tanto em HEIC quanto em MP4 H.265;
    // só rejeitamos se não houver nenhum brand explícito de vídeo junto.
    private val AMBIGUOUS_HEVC_BRANDS = setOf("hevc", "hevx")

    // ISO BMFF brands explicitamente de vídeo
    private val VIDEO_FTYP_BRANDS = setOf(
        "isom", "iso2", "iso3", "iso4", "iso5", "iso6", "iso7", "iso8", "iso9",
        "avc1", "avc2", "avc3", "av01", "hvc1", "hev1", "vp09", "dby1",
        "mp41", "mp42", "mp71", "mp4v", "mp4s", "mmp4", "kddi", "nvr1",
        "cmfc", "cmfs", "msdh", "msix",
        "dash", "msnv", "ndsc", "ndsh", "ndsm", "ndsp", "ndss", "ndxc", "ndxh", "ndxm", "ndxp", "ndxs",
        "m4v ", "m4vh", "m4vp", "f4v ", "f4p ",
        "qt  ", "qt\u0000\u0000", "moov",
        "3gp1", "3gp2", "3gp3", "3gp4", "3gp5", "3gp6", "3gp7", "3gp8", "3gp9",
        "3g2a", "3g2b", "3g2c", "3ge6", "3ge7", "3gg6", "3gr6", "3gs6"
    )

    /**
     * Lê até [HEADER_READ_SIZE] bytes diretamente de um [File] local e analisa a assinatura binária.
     */
    fun detect(file: File): DetectedVideo? {
        if (!file.isFile || !file.canRead()) return null
        return runCatching {
            FileInputStream(file).use { stream ->
                detect(stream)
            }
        }.getOrNull()
    }

    /**
     * Lê até [HEADER_READ_SIZE] bytes da URI via [ContentResolver] e analisa a assinatura binária.
     */
    fun detect(contentResolver: ContentResolver, uri: Uri): DetectedVideo? {
        return runCatching {
            contentResolver.openInputStream(uri)?.use { stream ->
                detect(stream)
            }
        }.getOrNull()
    }

    /**
     * Lê até [HEADER_READ_SIZE] bytes do [InputStream] e analisa a assinatura binária.
     */
    fun detect(inputStream: InputStream): DetectedVideo? {
        val header = ByteArray(HEADER_READ_SIZE)
        var totalRead = 0
        while (totalRead < HEADER_READ_SIZE) {
            val count = inputStream.read(header, totalRead, HEADER_READ_SIZE - totalRead)
            if (count <= 0) break
            totalRead += count
        }
        return if (totalRead > 0) detect(header, totalRead) else null
    }

    /**
     * Analisa diretamente um array de bytes do início do arquivo.
     * Retorna `null` se não corresponder a uma assinatura binária conhecida de vídeo.
     */
    fun detect(bytes: ByteArray, length: Int = bytes.size): DetectedVideo? {
        val size = length.coerceIn(0, bytes.size)
        if (size < 4) return null

        // 1. ISO Base Media File Format (MP4, MOV, 3GP, M4V, F4V)
        detectIsoBmff(bytes, size)?.let { return it }

        // 1b. Variantes MOV/MP4 que iniciam com atom wide/free/skip/moov antes do mdat ou ftyp
        detectLeadingIsoWrapperAtom(bytes, size)?.let { return it }

        // 2. EBML (Matroska MKV / WebM)
        detectEbml(bytes, size)?.let { return it }

        // 3. RIFF AVI
        if (size >= 12 &&
            matchesAscii(bytes, size, 0, "RIFF") &&
            matchesAscii(bytes, size, 8, "AVI ")
        ) {
            return DetectedVideo(
                formatLabel = "AVI",
                mimeType = "video/x-msvideo",
                signatureDetail = "RIFF/AVI"
            )
        }

        // 4. Flash Video (FLV)
        if (size >= 4 &&
            bytes[0] == 'F'.code.toByte() &&
            bytes[1] == 'L'.code.toByte() &&
            bytes[2] == 'V'.code.toByte() &&
            bytes[3] == 0x01.toByte()
        ) {
            return DetectedVideo(
                formatLabel = "FLV",
                mimeType = "video/x-flv",
                signatureDetail = "FLV v1"
            )
        }

        // 5. ASF / WMV
        if (startsWith(bytes, size, ASF_GUID)) {
            return DetectedVideo(
                formatLabel = "WMV",
                mimeType = "video/x-ms-wmv",
                signatureDetail = "ASF/WMV GUID"
            )
        }

        // 6. MPEG Program Stream (MPG / VOB / PS)
        if (size >= 4 &&
            bytes[0] == 0x00.toByte() &&
            bytes[1] == 0x00.toByte() &&
            bytes[2] == 0x01.toByte() &&
            bytes[3] == 0xBA.toByte()
        ) {
            return DetectedVideo(
                formatLabel = "MPEG-PS",
                mimeType = "video/mpeg",
                signatureDetail = "00 00 01 BA"
            )
        }

        // 7. MPEG Transport Stream (TS 188 bytes ou M2TS 192 bytes)
        if (isMpegTs188(bytes, size)) {
            return DetectedVideo(
                formatLabel = "MPEG-TS",
                mimeType = "video/mp2t",
                signatureDetail = "Sync 0x47 (188B)"
            )
        }
        if (isMpegTs192(bytes, size)) {
            return DetectedVideo(
                formatLabel = "M2TS",
                mimeType = "video/mp2t",
                signatureDetail = "Sync 0x47 (192B)"
            )
        }

        // 8. Ogg Video (somente quando contém assinatura de vídeo Theora/Dirac/VP8)
        detectOggVideo(bytes, size)?.let { return it }

        // 9. RealMedia / RMVB
        if (matchesAscii(bytes, size, 0, ".RMF")) {
            return DetectedVideo(
                formatLabel = "RMVB",
                mimeType = "application/vnd.rn-realmedia",
                signatureDetail = ".RMF"
            )
        }

        // 10. MXF (Material Exchange Format)
        if (startsWith(bytes, size, MXF_UL_PREFIX)) {
            return DetectedVideo(
                formatLabel = "MXF",
                mimeType = "application/mxf",
                signatureDetail = "SMPTE MXF"
            )
        }

        // 11. YUV4MPEG2 (Y4M raw video)
        if (matchesAscii(bytes, size, 0, "YUV4MPEG2")) {
            return DetectedVideo(
                formatLabel = "Y4M",
                mimeType = "video/x-raw-yuv",
                signatureDetail = "YUV4MPEG2"
            )
        }

        return null
    }

    /**
     * Indica se a extensão do nome do arquivo NÃO é uma extensão clássica de vídeo
     * (útil para destacar arquivos disfarçados como .bin, .dat, .txt ou sem extensão).
     */
    fun isDisguisedExtension(displayName: String): Boolean {
        val ext = displayName.substringAfterLast('.', missingDelimiterValue = "")
            .lowercase(Locale.ROOT)
        return ext !in STANDARD_VIDEO_EXTENSIONS
    }

    private fun detectIsoBmff(bytes: ByteArray, size: Int): DetectedVideo? {
        if (size < 12) return null
        if (!matchesAscii(bytes, size, 4, "ftyp")) return null

        val boxSize = readBigEndianInt(bytes, 0)
        // Validação básica do tamanho do box ftyp para evitar falsos positivos
        if (boxSize < 16 || boxSize > 4096) return null

        val majorBrand = readAscii(bytes, 8, 4).lowercase(Locale.ROOT)
        if (majorBrand in NON_VIDEO_FTYP_BRANDS) return null

        // Verifica major brand e lista de compatible brands dentro do box ftyp
        val brands = mutableListOf(majorBrand)
        val compatEnd = minOf(size, boxSize)
        var offset = 16
        while (offset + 4 <= compatEnd) {
            brands.add(readAscii(bytes, offset, 4).lowercase(Locale.ROOT))
            offset += 4
        }

        val hasVideoBrand = brands.any { it in VIDEO_FTYP_BRANDS }
        if (!hasVideoBrand) {
            if (majorBrand in AMBIGUOUS_HEVC_BRANDS) return null
            if (brands.any { it in NON_VIDEO_FTYP_BRANDS }) return null
            return null
        }
        // Se majorBrand for ambíguo (hevc/hevx) mas vier acompanhado de brand de imagem estática sem brand MP4/MOV real
        if (majorBrand in AMBIGUOUS_HEVC_BRANDS && brands.any { it in NON_VIDEO_FTYP_BRANDS }) {
            return null
        }

        return when {
            majorBrand == "qt  " -> DetectedVideo("MOV", "video/quicktime", "ftyp/$majorBrand")
            majorBrand.startsWith("3gp") || majorBrand.startsWith("3g2") ||
                majorBrand.startsWith("3ge") || majorBrand.startsWith("3gg") ->
                DetectedVideo("3GP", "video/3gpp", "ftyp/$majorBrand")
            majorBrand == "m4v " || majorBrand == "m4vh" || majorBrand == "m4vp" ->
                DetectedVideo("M4V", "video/x-m4v", "ftyp/$majorBrand")
            majorBrand == "f4v " || majorBrand == "f4p " ->
                DetectedVideo("F4V", "video/x-f4v", "ftyp/$majorBrand")
            else -> DetectedVideo("MP4", "video/mp4", "ftyp/$majorBrand")
        }
    }

    private fun detectLeadingIsoWrapperAtom(bytes: ByteArray, size: Int): DetectedVideo? {
        if (size < 16) return null
        val firstBoxSize = readBigEndianInt(bytes, 0)
        val firstType = readAscii(bytes, 4, 4)
        if (firstType !in setOf("wide", "free", "skip", "moov")) return null
        // Primeiro valida atoms moov grandes (comuns em vídeos faststart > 64 KB)
        if (firstType == "moov" && firstBoxSize >= 8 && size >= 24) {
            val ascii = buildAsciiWindow(bytes, minOf(size, HEADER_READ_SIZE)).lowercase(Locale.ROOT)
            if (ascii.contains("mvhd") || ascii.contains("trak")) {
                return DetectedVideo("MOV", "video/quicktime", "atom:moov")
            }
        }
        if (firstBoxSize < 8 || firstBoxSize > 65_536) return null

        // Verifica o próximo atom se couber no cabeçalho lido (sem ler o arquivo inteiro)
        val nextOffset = firstBoxSize
        if (nextOffset + 8 <= size) {
            val nextType = readAscii(bytes, nextOffset + 4, 4)
            return when (nextType) {
                "ftyp" -> detectIsoBmff(bytes.copyOfRange(nextOffset, size), size - nextOffset)
                    ?: DetectedVideo("MOV", "video/quicktime", "atom:$firstType/ftyp")
                "mdat", "moov", "pnot" -> DetectedVideo("MOV", "video/quicktime", "atom:$firstType/$nextType")
                else -> null
            }
        }
        return null
    }

    private fun detectEbml(bytes: ByteArray, size: Int): DetectedVideo? {
        if (size < 4) return null
        if (bytes[0] != 0x1A.toByte() ||
            bytes[1] != 0x45.toByte() ||
            bytes[2] != 0xDF.toByte() ||
            bytes[3] != 0xA3.toByte()
        ) {
            return null
        }

        val scanLimit = minOf(size, HEADER_READ_SIZE)
        val asciiHeader = buildAsciiWindow(bytes, scanLimit).lowercase(Locale.ROOT)
        return when {
            asciiHeader.contains("webm") ->
                DetectedVideo("WebM", "video/webm", "EBML/webm")
            asciiHeader.contains("matroska") ->
                DetectedVideo("MKV", "video/x-matroska", "EBML/matroska")
            else ->
                DetectedVideo("MKV", "video/x-matroska", "EBML 1A45DFA3")
        }
    }

    private fun detectOggVideo(bytes: ByteArray, size: Int): DetectedVideo? {
        if (size < 36 || !matchesAscii(bytes, size, 0, "OggS")) return null
        val window = buildAsciiWindow(bytes, minOf(size, 256))
        return when {
            window.contains("theora") ->
                DetectedVideo("OGV", "video/ogg", "Ogg/Theora")
            window.contains("OVP80") ->
                DetectedVideo("OGV", "video/ogg", "Ogg/VP8")
            window.contains("BBCD") ->
                DetectedVideo("OGV", "video/ogg", "Ogg/Dirac")
            else -> null
        }
    }

    private fun isMpegTs188(bytes: ByteArray, size: Int): Boolean {
        val lastStart = size - 377
        if (lastStart < 0) return false
        for (start in 0..lastStart) {
            if (bytes[start] == 0x47.toByte() &&
                bytes[start + 188] == 0x47.toByte() &&
                bytes[start + 376] == 0x47.toByte()
            ) {
                return true
            }
        }
        return false
    }

    private fun isMpegTs192(bytes: ByteArray, size: Int): Boolean {
        val lastStart = size - 389
        if (lastStart < 0) return false
        for (start in 0..lastStart) {
            if (bytes[start + 4] == 0x47.toByte() &&
                bytes[start + 196] == 0x47.toByte() &&
                bytes[start + 388] == 0x47.toByte()
            ) {
                return true
            }
        }
        return false
    }

    private fun startsWith(bytes: ByteArray, size: Int, prefix: ByteArray): Boolean {
        if (size < prefix.size) return false
        for (i in prefix.indices) {
            if (bytes[i] != prefix[i]) return false
        }
        return true
    }

    private fun matchesAscii(bytes: ByteArray, size: Int, offset: Int, text: String): Boolean {
        if (offset < 0 || offset + text.length > size) return false
        for (i in text.indices) {
            if (bytes[offset + i] != text[i].code.toByte()) return false
        }
        return true
    }

    private fun readAscii(bytes: ByteArray, offset: Int, length: Int): String {
        val chars = CharArray(length)
        for (i in 0 until length) {
            chars[i] = (bytes[offset + i].toInt() and 0xFF).toChar()
        }
        return String(chars)
    }

    private fun buildAsciiWindow(bytes: ByteArray, length: Int): String {
        val chars = CharArray(length)
        for (i in 0 until length) {
            val v = bytes[i].toInt() and 0xFF
            chars[i] = if (v in 32..126) v.toChar() else ' '
        }
        return String(chars)
    }

    private fun readBigEndianInt(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }

    private val STANDARD_VIDEO_EXTENSIONS = setOf(
        "mp4", "m4v", "mkv", "webm", "avi", "mov", "flv", "f4v",
        "wmv", "asf", "ts", "mts", "m2ts", "mpg", "mpeg", "vob",
        "3gp", "3g2", "ogv", "rm", "rmvb", "mxf", "y4m"
    )
}
