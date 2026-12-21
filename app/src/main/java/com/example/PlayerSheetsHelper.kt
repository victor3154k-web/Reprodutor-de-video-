package com.example

import android.app.Activity
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout

/**
 * Conjunto de bottom sheets modernos estilo One UI 6/7 para configurações do app,
 * seleção de motor (ocultando motores técnicos da tela inicial), controles de legenda,
 * áudio, velocidade, proporção, rotação, loop, PiP e informações detalhadas do vídeo.
 */
internal object PlayerSheetsHelper {

    fun showSourceChooser(
        activity: Activity,
        isMultiPip: Boolean,
        onGallery: () -> Unit,
        onEmbedded: () -> Unit,
        onExternal: () -> Unit
    ) {
        val title = activity.getString(
            if (isMultiPip) R.string.source_title_multi_pip else R.string.source_title_single
        )
        val subtitle = activity.getString(
            if (isMultiPip) R.string.source_subtitle_multi_pip else R.string.source_subtitle_single
        )
        OneUiBottomSheet(activity, title, subtitle)
            .addOption(
                title = activity.getString(R.string.source_gallery_title),
                subtitle = activity.getString(
                    if (isMultiPip) R.string.source_gallery_desc_multi else R.string.source_gallery_desc_single
                ),
                iconRes = R.drawable.ic_video_library,
                onClick = onGallery
            )
            .addOption(
                title = activity.getString(R.string.source_embedded_title),
                subtitle = activity.getString(R.string.source_embedded_desc),
                iconRes = R.drawable.ic_folder,
                onClick = onEmbedded
            )
            .addOption(
                title = activity.getString(R.string.source_external_title),
                subtitle = activity.getString(
                    if (isMultiPip) R.string.source_external_desc_multi else R.string.source_external_desc_single
                ),
                iconRes = R.drawable.ic_folder_open,
                onClick = onExternal
            )
            .show()
    }

    fun showSortSheet(
        activity: Activity,
        current: PlaybackPrefsStore.SortOrder,
        onSelected: (PlaybackPrefsStore.SortOrder) -> Unit
    ) {
        val sheet = OneUiBottomSheet(activity, activity.getString(R.string.sort_title))
        listOf(
            PlaybackPrefsStore.SortOrder.DATE_DESC to R.string.sort_date_desc,
            PlaybackPrefsStore.SortOrder.DATE_ASC to R.string.sort_date_asc,
            PlaybackPrefsStore.SortOrder.NAME_ASC to R.string.sort_name_asc,
            PlaybackPrefsStore.SortOrder.NAME_DESC to R.string.sort_name_desc,
            PlaybackPrefsStore.SortOrder.DURATION_DESC to R.string.sort_duration_desc,
            PlaybackPrefsStore.SortOrder.SIZE_DESC to R.string.sort_size_desc
        ).forEach { (order, labelRes) ->
            sheet.addOption(
                title = activity.getString(labelRes),
                selected = order == current,
                onClick = { onSelected(order) }
            )
        }
        sheet.show()
    }

    fun showEngineSheet(
        activity: Activity,
        prefs: PlaybackPrefsStore,
        darkSurface: Boolean,
        onSelectEngine: (PlaybackPrefsStore.EnginePreference) -> Unit
    ) {
        val current = prefs.enginePreference
        val showAdvanced = prefs.showAdvancedEngines
        val sheet = OneUiBottomSheet(
            activity,
            activity.getString(R.string.sheet_engine_title),
            darkSurface = darkSurface
        )

        sheet.addOption(
            title = activity.getString(R.string.engine_auto_title),
            subtitle = activity.getString(R.string.engine_auto_desc),
            iconRes = R.drawable.ic_auto_engine,
            selected = current == PlaybackPrefsStore.EnginePreference.AUTO,
            onClick = { onSelectEngine(PlaybackPrefsStore.EnginePreference.AUTO) }
        )

        if (showAdvanced) {
            sheet.addSectionHeader(activity.getString(R.string.settings_section_advanced))
            sheet.addOption(
                title = activity.getString(R.string.engine_hw_title),
                subtitle = activity.getString(R.string.engine_hw_desc),
                iconRes = R.drawable.ic_hardware,
                selected = current == PlaybackPrefsStore.EnginePreference.HARDWARE,
                onClick = { onSelectEngine(PlaybackPrefsStore.EnginePreference.HARDWARE) }
            )
            sheet.addOption(
                title = activity.getString(R.string.engine_ffmpeg_title),
                subtitle = activity.getString(R.string.engine_ffmpeg_desc),
                iconRes = R.drawable.ic_ffmpeg,
                selected = current == PlaybackPrefsStore.EnginePreference.FFMPEG,
                onClick = { onSelectEngine(PlaybackPrefsStore.EnginePreference.FFMPEG) }
            )
            sheet.addOption(
                title = activity.getString(R.string.engine_chrome_title),
                subtitle = activity.getString(R.string.engine_chrome_desc),
                iconRes = R.drawable.ic_chrome,
                selected = current == PlaybackPrefsStore.EnginePreference.CHROME,
                onClick = { onSelectEngine(PlaybackPrefsStore.EnginePreference.CHROME) }
            )
            sheet.addOption(
                title = activity.getString(R.string.engine_software_title),
                subtitle = activity.getString(R.string.engine_software_desc),
                iconRes = R.drawable.ic_auto_engine,
                selected = current == PlaybackPrefsStore.EnginePreference.SOFTWARE,
                onClick = { onSelectEngine(PlaybackPrefsStore.EnginePreference.SOFTWARE) }
            )
        }
        sheet.show()
    }

    fun showSettingsSheet(
        activity: Activity,
        prefs: PlaybackPrefsStore,
        hasStorageAccess: Boolean,
        hasOverlayAccess: Boolean,
        hasNotifAccess: Boolean,
        pipCount: Int,
        onEngineChanged: (PlaybackPrefsStore.EnginePreference) -> Unit,
        onRequestStorage: () -> Unit,
        onRequestOverlay: () -> Unit,
        onRequestNotifications: () -> Unit
    ) {
        val engineLabel = engineShortLabel(activity, prefs.enginePreference)
        val sheet = OneUiBottomSheet(activity, activity.getString(R.string.settings_title))
        sheet.addSectionHeader(activity.getString(R.string.settings_section_playback))
        sheet.addOption(
            title = activity.getString(R.string.settings_engine_label),
            subtitle = activity.getString(R.string.engine_auto_desc),
            iconRes = R.drawable.ic_auto_engine,
            valueText = engineLabel,
            onClick = { showEngineSheet(activity, prefs, darkSurface = false, onSelectEngine = onEngineChanged) }
        )
        sheet.addToggleOption(
            title = activity.getString(R.string.settings_resume_label),
            subtitle = activity.getString(R.string.settings_resume_desc),
            iconRes = R.drawable.ic_history,
            initialChecked = prefs.resumeEnabled,
            onToggle = { prefs.resumeEnabled = it }
        )
        sheet.addToggleOption(
            title = activity.getString(R.string.settings_loop_default_label),
            subtitle = activity.getString(R.string.settings_loop_default_desc),
            iconRes = R.drawable.ic_loop,
            initialChecked = prefs.loopDefault,
            onToggle = { prefs.loopDefault = it }
        )

        sheet.addSectionHeader(activity.getString(R.string.settings_section_permissions))
        sheet.addOption(
            title = activity.getString(R.string.settings_storage_label),
            subtitle = activity.getString(
                if (hasStorageAccess) R.string.settings_storage_granted else R.string.settings_storage_needed
            ),
            iconRes = R.drawable.ic_folder,
            selected = hasStorageAccess,
            onClick = onRequestStorage
        )
        sheet.addOption(
            title = activity.getString(R.string.settings_overlay_label),
            subtitle = activity.getString(
                if (hasOverlayAccess) R.string.settings_overlay_granted else R.string.settings_overlay_needed
            ),
            iconRes = R.drawable.ic_pip,
            selected = hasOverlayAccess,
            onClick = onRequestOverlay
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            sheet.addOption(
                title = activity.getString(R.string.settings_notif_label),
                subtitle = activity.getString(
                    if (hasNotifAccess) R.string.settings_notif_granted else R.string.settings_notif_needed
                ),
                iconRes = R.drawable.ic_bell,
                selected = hasNotifAccess,
                onClick = onRequestNotifications
            )
        }

        sheet.addSectionHeader(activity.getString(R.string.settings_section_advanced))
        sheet.addToggleOption(
            title = activity.getString(R.string.settings_advanced_engines_label),
            subtitle = activity.getString(R.string.settings_advanced_engines_desc),
            iconRes = R.drawable.ic_hardware,
            initialChecked = prefs.showAdvancedEngines,
            onToggle = { prefs.showAdvancedEngines = it }
        )
        sheet.addOption(
            title = activity.getString(R.string.settings_diag_label),
            subtitle = activity.getString(R.string.settings_diag_desc),
            iconRes = R.drawable.ic_info,
            onClick = {
                showDiagnosticsSheet(
                    activity = activity,
                    engineLabel = engineLabel,
                    showAdvanced = prefs.showAdvancedEngines,
                    pipCount = pipCount,
                    hasStorageAccess = hasStorageAccess,
                    hasOverlayAccess = hasOverlayAccess
                )
            }
        )

        sheet.addSectionHeader(activity.getString(R.string.settings_section_about))
        sheet.addInfoRow(
            activity.getString(R.string.app_name),
            activity.getString(R.string.app_version_format, BuildConfig.VERSION_NAME)
        )
        sheet.show()
    }

    private fun showDiagnosticsSheet(
        activity: Activity,
        engineLabel: String,
        showAdvanced: Boolean,
        pipCount: Int,
        hasStorageAccess: Boolean,
        hasOverlayAccess: Boolean
    ) {
        val text = activity.getString(
            R.string.diag_summary_format,
            BuildConfig.VERSION_NAME,
            engineLabel,
            activity.getString(if (showAdvanced) R.string.status_yes else R.string.status_no),
            pipCount,
            activity.getString(if (hasStorageAccess) R.string.status_granted else R.string.status_pending),
            activity.getString(if (hasOverlayAccess) R.string.status_granted else R.string.status_pending),
            Build.VERSION.SDK_INT
        )
        OneUiBottomSheet(activity, activity.getString(R.string.diag_title))
            .addInfoRow(activity.getString(R.string.settings_diag_label), text)
            .show()
    }

    fun showSpeedSheet(
        activity: Activity,
        currentSpeed: Float,
        onSelected: (Float) -> Unit
    ) {
        val sheet = OneUiBottomSheet(
            activity,
            activity.getString(R.string.sheet_speed_title),
            darkSurface = true
        )
        listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f).forEach { speed ->
            val label = if (speed == 1.0f) "1.0x (${activity.getString(R.string.track_default)})" else "${speed}x"
            sheet.addOption(
                title = label,
                selected = kotlin.math.abs(currentSpeed - speed) < 0.01f,
                onClick = { onSelected(speed) }
            )
        }
        sheet.show()
    }

    @OptIn(UnstableApi::class)
    fun showAspectSheet(
        activity: Activity,
        currentMode: Int,
        onSelected: (Int, String) -> Unit
    ) {
        val sheet = OneUiBottomSheet(
            activity,
            activity.getString(R.string.sheet_aspect_title),
            darkSurface = true
        )
        listOf(
            AspectRatioFrameLayout.RESIZE_MODE_FIT to R.string.aspect_fit,
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM to R.string.aspect_fill,
            AspectRatioFrameLayout.RESIZE_MODE_FILL to R.string.aspect_stretch
        ).forEach { (mode, resId) ->
            val label = activity.getString(resId)
            sheet.addOption(
                title = label,
                selected = currentMode == mode,
                onClick = { onSelected(mode, label) }
            )
        }
        sheet.show()
    }

    fun showRotationSheet(
        activity: Activity,
        currentOrientation: Int,
        onSelected: (Int) -> Unit
    ) {
        val sheet = OneUiBottomSheet(
            activity,
            activity.getString(R.string.sheet_rotation_title),
            darkSurface = true
        )
        listOf(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED to R.string.rotation_auto,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE to R.string.rotation_landscape,
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT to R.string.rotation_portrait
        ).forEach { (orientation, resId) ->
            sheet.addOption(
                title = activity.getString(resId),
                selected = currentOrientation == orientation,
                onClick = { onSelected(orientation) }
            )
        }
        sheet.show()
    }

    fun showLoopSheet(
        activity: Activity,
        isLooping: Boolean,
        hasAbActive: Boolean,
        onDisableAll: () -> Unit,
        onLoopOne: () -> Unit,
        onCycleAb: () -> Unit
    ) {
        OneUiBottomSheet(activity, activity.getString(R.string.sheet_loop_title), darkSurface = true)
            .addOption(
                title = activity.getString(R.string.loop_mode_off),
                selected = !isLooping && !hasAbActive,
                onClick = onDisableAll
            )
            .addOption(
                title = activity.getString(R.string.loop_mode_one),
                selected = isLooping,
                onClick = onLoopOne
            )
            .addOption(
                title = activity.getString(R.string.loop_mode_ab),
                selected = hasAbActive,
                onClick = onCycleAb
            )
            .show()
    }

    fun showPipModeSheet(
        activity: Activity,
        openPipCount: Int,
        onFloatCurrent: () -> Unit,
        onAddMulti: () -> Unit,
        onCloseAll: () -> Unit
    ) {
        val sheet = OneUiBottomSheet(
            activity,
            activity.getString(R.string.sheet_pip_title),
            darkSurface = true
        )
            .addOption(
                title = activity.getString(R.string.pip_mode_current),
                iconRes = R.drawable.ic_pip,
                onClick = onFloatCurrent
            )
            .addOption(
                title = activity.getString(R.string.pip_mode_add),
                iconRes = R.drawable.ic_add,
                onClick = onAddMulti
            )
        if (openPipCount > 0) {
            sheet.addOption(
                title = activity.getString(R.string.pip_mode_close_all, openPipCount),
                iconRes = R.drawable.ic_close,
                onClick = onCloseAll
            )
        }
        sheet.show()
    }

    @OptIn(UnstableApi::class)
    fun showTrackSelectionSheet(
        activity: Activity,
        player: ExoPlayer?,
        trackType: Int
    ) {
        val titleRes = if (trackType == C.TRACK_TYPE_TEXT) R.string.sheet_subtitles_title else R.string.sheet_audio_title
        val sheet = OneUiBottomSheet(activity, activity.getString(titleRes), darkSurface = true)
        if (player == null) {
            sheet.addInfoRow(activity.getString(titleRes), activity.getString(R.string.track_none_found))
            sheet.show()
            return
        }

        val groups = player.currentTracks.groups.filter { it.type == trackType }
        if (groups.isEmpty()) {
            sheet.addInfoRow(activity.getString(titleRes), activity.getString(R.string.track_none_found))
            sheet.show()
            return
        }

        sheet.addOption(
            title = activity.getString(R.string.track_off),
            selected = groups.none { it.isSelected },
            onClick = {
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(trackType, true)
                    .build()
            }
        )

        var counter = 1
        groups.forEach { group ->
            for (i in 0 until group.length) {
                val format = group.getTrackFormat(i)
                val label = buildList {
                    format.label?.takeIf { it.isNotBlank() }?.let { add(it) }
                    format.language?.takeIf { it.isNotBlank() }?.let { add(it.uppercase()) }
                    if (isEmpty()) add("${activity.getString(R.string.track_default)} $counter")
                }.joinToString(" · ")
                val selected = group.isTrackSelected(i)
                sheet.addOption(
                    title = label,
                    subtitle = format.sampleMimeType,
                    selected = selected,
                    onClick = {
                        player.trackSelectionParameters = player.trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(trackType, false)
                            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                            .build()
                    }
                )
                counter++
            }
        }
        sheet.show()
    }

    fun showVideoInfoSheet(
        activity: Activity,
        uri: Uri,
        displayName: String,
        mimeType: String?,
        player: ExoPlayer?,
        engineLabel: String
    ) {
        val sizeBytes = runCatching {
            activity.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && c.moveToFirst() && !c.isNull(idx)) c.getLong(idx) else -1L
            } ?: -1L
        }.getOrDefault(-1L)

        val videoSize = player?.videoSize
        val resolution = if (videoSize != null && videoSize.width > 0 && videoSize.height > 0) {
            "${videoSize.width} × ${videoSize.height}"
        } else {
            "—"
        }
        val duration = VideoLibraryRepository.formatDuration(player?.duration ?: 0L)
        val detected = VideoSignatureDetector.detect(activity.contentResolver, uri)
        val formatInfo = if (detected != null) {
            "${detected.formatLabel} (${detected.signatureDetail})"
        } else {
            mimeType ?: "—"
        }

        OneUiBottomSheet(activity, activity.getString(R.string.sheet_info_title), darkSurface = true)
            .addInfoRow(activity.getString(R.string.info_name), displayName)
            .addInfoRow(activity.getString(R.string.info_format), formatInfo)
            .addInfoRow(activity.getString(R.string.info_resolution), resolution)
            .addInfoRow(activity.getString(R.string.info_duration), duration)
            .addInfoRow(
                activity.getString(R.string.info_size),
                VideoLibraryRepository.formatBytes(sizeBytes).ifBlank { "—" }
            )
            .addInfoRow(activity.getString(R.string.info_engine), engineLabel)
            .addInfoRow(activity.getString(R.string.info_path), uri.toString())
            .show()
    }

    fun showPlayerMoreSheet(
        activity: Activity,
        prefs: PlaybackPrefsStore,
        onSpeed: () -> Unit,
        onAspect: () -> Unit,
        onRotation: () -> Unit,
        onSubtitles: () -> Unit,
        onAudio: () -> Unit,
        onLoop: () -> Unit,
        onPip: () -> Unit,
        onEngine: () -> Unit,
        onInfo: () -> Unit
    ) {
        val engineLabel = engineShortLabel(activity, prefs.enginePreference)
        OneUiBottomSheet(activity, activity.getString(R.string.sheet_more_title), darkSurface = true)
            .addOption(
                title = activity.getString(R.string.sheet_engine_title),
                valueText = engineLabel,
                iconRes = R.drawable.ic_auto_engine,
                onClick = onEngine
            )
            .addOption(
                title = activity.getString(R.string.sheet_speed_title),
                iconRes = R.drawable.ic_speed,
                onClick = onSpeed
            )
            .addOption(
                title = activity.getString(R.string.sheet_aspect_title),
                iconRes = R.drawable.ic_aspect_ratio,
                onClick = onAspect
            )
            .addOption(
                title = activity.getString(R.string.sheet_rotation_title),
                iconRes = R.drawable.ic_screen_rotation,
                onClick = onRotation
            )
            .addOption(
                title = activity.getString(R.string.sheet_subtitles_title),
                iconRes = R.drawable.ic_subtitles,
                onClick = onSubtitles
            )
            .addOption(
                title = activity.getString(R.string.sheet_audio_title),
                iconRes = R.drawable.ic_audiotrack,
                onClick = onAudio
            )
            .addOption(
                title = activity.getString(R.string.sheet_loop_title),
                iconRes = R.drawable.ic_loop,
                onClick = onLoop
            )
            .addOption(
                title = activity.getString(R.string.sheet_pip_title),
                iconRes = R.drawable.ic_pip,
                onClick = onPip
            )
            .addOption(
                title = activity.getString(R.string.sheet_info_title),
                iconRes = R.drawable.ic_info,
                onClick = onInfo
            )
            .show()
    }

    fun engineShortLabel(activity: Activity, pref: PlaybackPrefsStore.EnginePreference): String {
        return activity.getString(
            when (pref) {
                PlaybackPrefsStore.EnginePreference.AUTO -> R.string.engine_auto_short
                PlaybackPrefsStore.EnginePreference.HARDWARE -> R.string.engine_hw_short
                PlaybackPrefsStore.EnginePreference.FFMPEG -> R.string.engine_ffmpeg_short
                PlaybackPrefsStore.EnginePreference.CHROME -> R.string.engine_chrome_short
                PlaybackPrefsStore.EnginePreference.SOFTWARE -> R.string.engine_software_short
            }
        )
    }
}
