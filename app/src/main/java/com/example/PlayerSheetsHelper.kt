package com.example

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
        doubleSecurityActive: Boolean,
        doubleSecuritySubtitle: String,
        onEngineChanged: (PlaybackPrefsStore.EnginePreference) -> Unit,
        onRequestStorage: () -> Unit,
        onRequestOverlay: () -> Unit,
        onRequestNotifications: () -> Unit,
        onOpenHistory: () -> Unit,
        onOpenDoubleSecurity: () -> Unit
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
        sheet.addOption(
            title = activity.getString(R.string.history_title),
            subtitle = activity.getString(R.string.history_shortcut_desc),
            iconRes = R.drawable.ic_history,
            onClick = onOpenHistory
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

        sheet.addSectionHeader(activity.getString(R.string.security_section_header))
        sheet.addOption(
            title = activity.getString(R.string.double_security_title),
            subtitle = doubleSecuritySubtitle,
            iconRes = R.drawable.ic_shield_lock,
            selected = doubleSecurityActive,
            valueText = if (doubleSecurityActive) activity.getString(R.string.security_badge_on) else null,
            onClick = onOpenDoubleSecurity
        )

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

    fun showFolderQueuePrompt(
        activity: Context,
        folderVideoCount: Int,
        onOnlyThis: () -> Unit,
        onPlayAsQueue: () -> Unit
    ) {
        OneUiBottomSheet(
            context = activity,
            title = activity.getString(R.string.queue_folder_prompt_title),
            subtitle = activity.getString(R.string.queue_folder_prompt_desc, folderVideoCount)
        )
            .addOption(
                title = activity.getString(R.string.queue_folder_as_queue, folderVideoCount),
                iconRes = R.drawable.ic_queue,
                selected = true,
                onClick = onPlayAsQueue
            )
            .addOption(
                title = activity.getString(R.string.queue_folder_only_this),
                iconRes = R.drawable.ic_play_film,
                onClick = onOnlyThis
            )
            .show()
    }

    fun showQueueSheet(
        activity: Activity,
        getQueue: () -> List<PlaybackQueueManager.QueueItem>,
        getCurrentIndex: () -> Int,
        onSelectIndex: (Int) -> Unit,
        onMoveItem: (from: Int, to: Int) -> Boolean,
        onRemoveItem: (index: Int) -> Boolean
    ) {
        val sheet = OneUiBottomSheet(
            context = activity,
            title = activity.getString(R.string.sheet_queue_title),
            darkSurface = true
        )

        fun render() {
            sheet.clearContent()
            val queue = getQueue()
            val currentIndex = getCurrentIndex()
            val subtitle = if (queue.isNotEmpty()) {
                val shownIdx = (currentIndex + 1).coerceIn(1, queue.size)
                activity.getString(R.string.queue_subtitle_format, shownIdx, queue.size)
            } else {
                null
            }
            sheet.updateSubtitle(subtitle)

            if (queue.isEmpty()) {
                sheet.addInfoRow(
                    activity.getString(R.string.sheet_queue_title),
                    activity.getString(R.string.queue_empty)
                )
                return
            }

            queue.forEachIndexed { idx, item ->
                sheet.addQueueRow(
                    title = "${idx + 1}. ${PlaybackDiagnostics.sanitizeFileName(item.displayName)}",
                    subtitle = item.sourceFolder?.takeIf { it.isNotBlank() } ?: item.mimeType,
                    selected = idx == currentIndex,
                    canMoveUp = idx > 0,
                    canMoveDown = idx < queue.lastIndex,
                    onSelect = { onSelectIndex(idx) },
                    onMoveUp = {
                        if (onMoveItem(idx, idx - 1)) render()
                    },
                    onMoveDown = {
                        if (onMoveItem(idx, idx + 1)) render()
                    },
                    onRemove = {
                        if (onRemoveItem(idx)) render()
                    }
                )
            }
        }

        render()
        sheet.show()
    }

    @OptIn(UnstableApi::class)
    fun showSubtitlesSheet(
        activity: Activity,
        player: ExoPlayer?,
        externalSubtitles: List<ExternalSubtitleHelper.SubtitleEntry>,
        activeExternalSubtitle: ExternalSubtitleHelper.SubtitleEntry?,
        onAddExternalClick: () -> Unit,
        onSelectExternalSubtitle: (ExternalSubtitleHelper.SubtitleEntry) -> Unit,
        onDisableExternalSubtitle: () -> Unit
    ) {
        val sheet = OneUiBottomSheet(
            context = activity,
            title = activity.getString(R.string.sheet_subtitles_title),
            darkSurface = true
        )

        sheet.addOption(
            title = activity.getString(R.string.subtitles_add_external),
            subtitle = activity.getString(R.string.subtitles_add_external_desc),
            iconRes = R.drawable.ic_add,
            onClick = onAddExternalClick
        )

        if (activeExternalSubtitle != null) {
            sheet.addOption(
                title = activity.getString(R.string.subtitles_disable_external),
                subtitle = activity.getString(R.string.subtitles_disable_external_desc),
                iconRes = R.drawable.ic_close,
                onClick = onDisableExternalSubtitle
            )
        }

        val groups = player?.currentTracks?.groups?.filter { it.type == C.TRACK_TYPE_TEXT }.orEmpty()
        if (player != null && groups.isNotEmpty()) {
            sheet.addSectionHeader(activity.getString(R.string.subtitles_section_embedded))
            val textDisabled = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
            sheet.addOption(
                title = activity.getString(R.string.track_off),
                selected = textDisabled || groups.none { it.isSelected },
                onClick = {
                    player.trackSelectionParameters = player.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                        .build()
                }
            )

            var counter = 1
            groups.forEach { group ->
                for (i in 0 until group.length) {
                    val format = group.getTrackFormat(i)
                    val label = buildList {
                        format.label?.takeIf { it.isNotBlank() }?.let { add(it) }
                        format.language?.takeIf { it.isNotBlank() }?.let { add(it.uppercase(Locale.ROOT)) }
                        if (isEmpty()) add("${activity.getString(R.string.track_default)} $counter")
                    }.joinToString(" · ")
                    val selected = !textDisabled && group.isTrackSelected(i)
                    sheet.addOption(
                        title = label,
                        subtitle = format.sampleMimeType,
                        selected = selected,
                        onClick = {
                            player.trackSelectionParameters = player.trackSelectionParameters
                                .buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                                .build()
                        }
                    )
                    counter++
                }
            }
        } else {
            sheet.addInfoRow(
                activity.getString(R.string.sheet_subtitles_title),
                activity.getString(R.string.track_none_found)
            )
        }

        if (externalSubtitles.isNotEmpty()) {
            sheet.addSectionHeader(activity.getString(R.string.subtitles_section_external))
            externalSubtitles.forEach { sub ->
                val badge = activity.getString(
                    if (sub.isAutoDetected) R.string.subtitles_auto_badge else R.string.subtitles_external_badge
                )
                val subtitleDesc = buildList {
                    add(badge)
                    sub.language?.takeIf { it.isNotBlank() }?.let { add(it.uppercase(Locale.ROOT)) }
                    if (sub.isSsaOrAss) add(activity.getString(R.string.subtitles_partial_badge))
                }.joinToString(" · ")
                sheet.addOption(
                    title = sub.displayName,
                    subtitle = subtitleDesc,
                    iconRes = R.drawable.ic_subtitles,
                    selected = activeExternalSubtitle?.uri == sub.uri,
                    onClick = { onSelectExternalSubtitle(sub) }
                )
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
        val detectedMime = detected?.mimeType ?: mimeType
        val formatInfo = if (detected != null) {
            "${detected.formatLabel} (${detected.mimeType})"
        } else {
            mimeType ?: "—"
        }
        val safeName = PlaybackDiagnostics.sanitizeFileName(displayName)
        val fallbackHistory = PlaybackDiagnostics.getFallbackHistory()
        val lastError = PlaybackDiagnostics.getLastError()
        val activeDecoder = PlaybackDiagnostics.getActiveDecoderMode()

        val sheet = OneUiBottomSheet(
            activity,
            activity.getString(R.string.sheet_playback_info_title),
            darkSurface = true
        )
            .addInfoRow(activity.getString(R.string.info_name), safeName)
            .addInfoRow(activity.getString(R.string.info_format), formatInfo)
            .addInfoRow(activity.getString(R.string.info_resolution), resolution)
            .addInfoRow(activity.getString(R.string.info_duration), duration)
            .addInfoRow(
                activity.getString(R.string.info_size),
                VideoLibraryRepository.formatBytes(sizeBytes).ifBlank { "—" }
            )
            .addInfoRow(activity.getString(R.string.info_engine), engineLabel)
            .addInfoRow(activity.getString(R.string.diag_decoder_mode_label), activeDecoder)

        sheet.addSectionHeader(activity.getString(R.string.diag_section_fallbacks))
        if (fallbackHistory.isEmpty()) {
            sheet.addInfoRow(
                activity.getString(R.string.diag_section_fallbacks),
                activity.getString(R.string.diag_no_fallbacks)
            )
        } else {
            val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
            val lines = fallbackHistory.take(6).joinToString("\n") { ev ->
                "[${timeFmt.format(Date(ev.timestampMs))}] ${ev.fromMode} → ${ev.toMode} (${ev.reasonCode})"
            }
            sheet.addInfoRow(activity.getString(R.string.diag_section_fallbacks), lines)
        }

        if (lastError != null) {
            sheet.addSectionHeader(activity.getString(R.string.diag_section_last_error))
            sheet.addInfoRow(lastError.errorCodeName, lastError.userExplanation)
        }

        sheet.addOption(
            title = activity.getString(R.string.diag_copy_details),
            subtitle = activity.getString(R.string.diag_copy_details_desc),
            iconRes = R.drawable.ic_copy,
            onClick = {
                val report = PlaybackDiagnostics.buildShareableReport(
                    appVersion = BuildConfig.VERSION_NAME,
                    enginePreferenceLabel = engineLabel,
                    detectedMime = detectedMime,
                    resolution = resolution
                )
                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("MediaDoc Diagnostico", report))
                Toast.makeText(activity, R.string.diag_copied_toast, Toast.LENGTH_SHORT).show()
            }
        )
        sheet.show()
    }

    fun showVideoOptionsSheet(
        activity: Activity,
        displayName: String,
        isFavorite: Boolean,
        hasSavedProgress: Boolean,
        onPlay: () -> Unit,
        onOpenInPip: () -> Unit,
        onToggleFavorite: () -> Unit,
        onRestart: (() -> Unit)? = null,
        onOpenInChrome: () -> Unit
    ) {
        val sheet = OneUiBottomSheet(
            context = activity,
            title = PlaybackDiagnostics.sanitizeFileName(displayName),
            darkSurface = false
        )
            .addOption(
                title = activity.getString(R.string.video_options_play),
                iconRes = R.drawable.ic_play_film,
                onClick = onPlay
            )
            .addOption(
                title = activity.getString(R.string.video_options_pip),
                iconRes = R.drawable.ic_pip,
                onClick = onOpenInPip
            )
            .addOption(
                title = activity.getString(
                    if (isFavorite) R.string.video_options_unfavorite else R.string.video_options_favorite
                ),
                iconRes = if (isFavorite) R.drawable.ic_star_filled else R.drawable.ic_star_outline,
                onClick = onToggleFavorite
            )
        if (hasSavedProgress && onRestart != null) {
            sheet.addOption(
                title = activity.getString(R.string.video_options_restart),
                iconRes = R.drawable.ic_restart,
                onClick = onRestart
            )
        }
        sheet.addOption(
            title = activity.getString(R.string.action_open_in_chrome),
            subtitle = activity.getString(R.string.action_open_in_chrome_desc),
            iconRes = R.drawable.ic_chrome,
            onClick = onOpenInChrome
        )
        sheet.show()
    }

    fun showPlayerMoreSheet(
        activity: Activity,
        prefs: PlaybackPrefsStore,
        canOpenInChrome: Boolean,
        onQueue: () -> Unit,
        onSpeed: () -> Unit,
        onAspect: () -> Unit,
        onRotation: () -> Unit,
        onSubtitles: () -> Unit,
        onAudio: () -> Unit,
        onLoop: () -> Unit,
        onPip: () -> Unit,
        onEngine: () -> Unit,
        onOpenInChrome: () -> Unit,
        onInfo: () -> Unit
    ) {
        val engineLabel = engineShortLabel(activity, prefs.enginePreference)
        val sheet = OneUiBottomSheet(activity, activity.getString(R.string.sheet_more_title), darkSurface = true)
            .addOption(
                title = activity.getString(R.string.sheet_queue_title),
                iconRes = R.drawable.ic_queue,
                onClick = onQueue
            )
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
        if (canOpenInChrome) {
            sheet.addOption(
                title = activity.getString(R.string.action_open_in_chrome),
                subtitle = activity.getString(R.string.action_open_in_chrome_desc),
                iconRes = R.drawable.ic_chrome,
                onClick = onOpenInChrome
            )
        }
        sheet.addOption(
            title = activity.getString(R.string.sheet_playback_info_title),
            iconRes = R.drawable.ic_info,
            onClick = onInfo
        )
        sheet.show()
    }

    fun engineShortLabel(activity: Activity, pref: PlaybackPrefsStore.EnginePreference): String {
        return activity.getString(
            when (pref) {
                PlaybackPrefsStore.EnginePreference.AUTO -> R.string.engine_auto_short
                PlaybackPrefsStore.EnginePreference.HARDWARE -> R.string.engine_hw_short
                PlaybackPrefsStore.EnginePreference.FFMPEG -> R.string.engine_ffmpeg_short
                PlaybackPrefsStore.EnginePreference.SOFTWARE -> R.string.engine_software_short
            }
        )
    }
}
