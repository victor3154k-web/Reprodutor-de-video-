package com.example

import android.content.Context
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import java.util.Locale

/**
 * Helper centralizado para evitar falhas do tipo `NO_EXCEEDS_CAPABILITIES` ao reproduzir
 * vídeos 2K/60fps (ex.: avc1.4D4033 2560x1440@60) ou múltiplos vídeos simultâneos no Multi-PiP.
 *
 * Estratégia em camadas:
 * - [DecoderMode.HARDWARE_FIRST]: hardware nativo primeiro, com fallback automático para software.
 * - [DecoderMode.FFMPEG_PREFERRED]: prioriza extensão FFmpeg + fallback de decodificador.
 * - [DecoderMode.SOFTWARE_FALLBACK]: força decodificadores por software (`c2.android.*` /
 *   `OMX.google.*`) primeiro e relaxa restrições de `operating-rate`/`priority` no `MediaFormat`,
 *   permitindo múltiplos vídeos 2K simultâneos mesmo quando o hardware excede sua capacidade.
 * - [DecoderMode.SOFTWARE_ONLY_RELAXED]: exclui codecs de hardware que falharam e mantém apenas
 *   software + FFmpeg com buffers enxutos.
 */
@OptIn(UnstableApi::class)
internal object AdaptivePlaybackSupport {

    private const val TAG = "AdaptivePlayback"

    enum class DecoderMode {
        HARDWARE_FIRST,
        FFMPEG_PREFERRED,
        SOFTWARE_FALLBACK,
        SOFTWARE_ONLY_RELAXED
    }

    /**
     * Indica se o erro ocorreu por limite de capacidade/codec de hardware (como
     * `NO_EXCEEDS_CAPABILITIES`, falha ao inicializar ou erro de decodificação) e pode ser
     * contornado automaticamente com fallback por software.
     */
    fun isRecoverableDecoderError(error: PlaybackException): Boolean {
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> true
            else -> {
                val combined = buildString {
                    append(error.message ?: "")
                    append(' ')
                    append(error.cause?.message ?: "")
                }
                combined.contains("NO_EXCEEDS_CAPABILITIES", ignoreCase = true) ||
                    combined.contains("EXCEEDS_CAPABILITIES", ignoreCase = true) ||
                    combined.contains("MediaCodecVideoRenderer", ignoreCase = true) ||
                    combined.contains("DecoderInitializationException", ignoreCase = true)
            }
        }
    }

    /**
     * Retorna o próximo modo mais compatível quando o atual falha na decodificação.
     */
    fun nextFallbackMode(current: DecoderMode): DecoderMode? {
        return when (current) {
            DecoderMode.HARDWARE_FIRST -> DecoderMode.SOFTWARE_FALLBACK
            DecoderMode.FFMPEG_PREFERRED -> DecoderMode.SOFTWARE_FALLBACK
            DecoderMode.SOFTWARE_FALLBACK -> DecoderMode.SOFTWARE_ONLY_RELAXED
            DecoderMode.SOFTWARE_ONLY_RELAXED -> null
        }
    }

    fun initialMode(preferFfmpeg: Boolean): DecoderMode {
        return if (preferFfmpeg) DecoderMode.FFMPEG_PREFERRED else DecoderMode.HARDWARE_FIRST
    }

    /**
     * Constrói um [ExoPlayer] configurado com:
     * - `DefaultTrackSelector` permitindo tentar faixas acima dos limites nominais do hardware.
     * - `DefaultRenderersFactory` com `setEnableDecoderFallback(true)` sempre ativo.
     * - `MediaCodecSelector` priorizando software quando necessário (sem limite de instâncias de HW).
     * - `MediaCodecAdapter.Factory` relaxando `operating-rate`/`priority` no modo de compatibilidade.
     */
    fun buildExoPlayer(
        context: Context,
        mode: DecoderMode,
        isPipWindow: Boolean
    ): ExoPlayer {
        val relaxedMode = mode == DecoderMode.SOFTWARE_FALLBACK || mode == DecoderMode.SOFTWARE_ONLY_RELAXED

        val relaxedFactory: MediaCodecAdapter.Factory? =
            if (relaxedMode) RelaxedMediaCodecAdapterFactory(context) else null

        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun getCodecAdapterFactory(): MediaCodecAdapter.Factory {
                return relaxedFactory ?: super.getCodecAdapterFactory()
            }
        }.apply {
            setEnableDecoderFallback(true)
            when (mode) {
                DecoderMode.HARDWARE_FIRST -> {
                    setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
                    setMediaCodecSelector(buildCodecSelector(softwareFirst = false, softwareOnly = false))
                }
                DecoderMode.FFMPEG_PREFERRED -> {
                    setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
                    setMediaCodecSelector(buildCodecSelector(softwareFirst = false, softwareOnly = false))
                }
                DecoderMode.SOFTWARE_FALLBACK -> {
                    setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
                    setMediaCodecSelector(buildCodecSelector(softwareFirst = true, softwareOnly = false))
                }
                DecoderMode.SOFTWARE_ONLY_RELAXED -> {
                    setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
                    setMediaCodecSelector(buildCodecSelector(softwareFirst = true, softwareOnly = true))
                }
            }
        }

        val trackSelector = DefaultTrackSelector(context).apply {
            parameters = buildUponParameters()
                .setExceedVideoConstraintsIfNecessary(true)
                .setExceedRendererCapabilitiesIfNecessary(true)
                .build()
        }

        val loadControlBuilder = DefaultLoadControl.Builder()
        if (isPipWindow) {
            // Buffers enxutos por janela permitem abrir vários vídeos 2K simultâneos sem estourar a RAM
            loadControlBuilder.setBufferDurationsMs(
                /* minBufferMs = */ 8_000,
                /* maxBufferMs = */ 20_000,
                /* bufferForPlaybackMs = */ 1_000,
                /* bufferForPlaybackAfterRebufferMs = */ 2_000
            )
        }

        return ExoPlayer.Builder(context, renderersFactory)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControlBuilder.build())
            .build()
    }

    private fun buildCodecSelector(softwareFirst: Boolean, softwareOnly: Boolean): MediaCodecSelector {
        return MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            val defaultList = MediaCodecUtil.getDecoderInfos(
                mimeType,
                requiresSecureDecoder,
                requiresTunnelingDecoder
            )
            if (!mimeType.startsWith("video/", ignoreCase = true)) {
                return@MediaCodecSelector defaultList
            }

            val softwareCodecs = defaultList.filter { isSoftwareCodec(it) }
            val hardwareCodecs = defaultList.filterNot { isSoftwareCodec(it) }

            when {
                softwareOnly && softwareCodecs.isNotEmpty() -> softwareCodecs
                softwareFirst -> softwareCodecs + hardwareCodecs
                else -> hardwareCodecs + softwareCodecs
            }
        }
    }

    private fun isSoftwareCodec(info: MediaCodecInfo): Boolean {
        val name = info.name.lowercase(Locale.ROOT)
        return info.softwareOnly ||
            !info.hardwareAccelerated ||
            name.startsWith("omx.google.") ||
            name.startsWith("c2.android.") ||
            name.contains(".sw.")
    }

    /**
     * Wrapper leve de [MediaCodecAdapter.Factory] usado apenas no fallback por software:
     * remove dicas rígidas de `operating-rate`/`priority` que causam rejeição
     * `NO_EXCEEDS_CAPABILITIES` em vídeos 2K/60fps e habilita descarte seguro de frames
     * no Android 11+ para manter áudio e vídeo fluidos.
     */
    private class RelaxedMediaCodecAdapterFactory(
        context: Context
    ) : MediaCodecAdapter.Factory {

        private val delegate = DefaultMediaCodecAdapterFactory(context)

        override fun createAdapter(configuration: MediaCodecAdapter.Configuration): MediaCodecAdapter {
            val mime = configuration.format.sampleMimeType ?: ""
            if (!mime.startsWith("video/", ignoreCase = true)) {
                return delegate.createAdapter(configuration)
            }

            val adjustedFormat = configuration.mediaFormat
            stripStrictKeys(adjustedFormat)
            val updatedConfig = MediaCodecAdapter.Configuration.createForVideoDecoding(
                configuration.codecInfo,
                adjustedFormat,
                configuration.format,
                configuration.surface,
                configuration.crypto
            )
            return delegate.createAdapter(updatedConfig)
        }

        private fun stripStrictKeys(format: MediaFormat) {
            runCatching {
                if (format.containsKey(MediaFormat.KEY_OPERATING_RATE)) {
                    format.setInteger(MediaFormat.KEY_OPERATING_RATE, 30)
                }
            }
            runCatching {
                if (format.containsKey(MediaFormat.KEY_PRIORITY)) {
                    // Prioridade mais baixa evita disputa agressiva de hardware entre múltiplas janelas PiP
                    format.setInteger(MediaFormat.KEY_PRIORITY, 1)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    format.setInteger(MediaFormat.KEY_ALLOW_FRAME_DROP, 1)
                }
            }
            Log.d(TAG, "Formato de vídeo relaxado para fallback de software em Multi-PiP")
        }
    }
}
