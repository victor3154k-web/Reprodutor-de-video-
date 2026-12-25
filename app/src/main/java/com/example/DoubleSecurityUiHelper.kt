package com.example

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.CancellationSignal
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.example.DoubleSecurityStore.LockMethod
import java.util.concurrent.Executors

/**
 * Interface completa do recurso **Segurança dobrada** (estilo One UI 6/7):
 * - Painel de configuração com botão mestre e ativação individual de:
 *   1. Números e letras (senha alfanumérica)
 *   2. Biometria (digital/facial do sistema)
 *   3. Padrão (grade 3×3)
 * - Exige confirmação da credencial atual antes de alterar ou desativar o bloqueio existente.
 * - Controlador da tela de bloqueio exibida **somente na abertura do app**.
 */
internal object DoubleSecurityUiHelper {

    private val cryptoExecutor = Executors.newSingleThreadExecutor()
    private val uiHandler = Handler(Looper.getMainLooper())

    fun showSetupSheet(
        activity: Activity,
        store: DoubleSecurityStore,
        onStateChanged: () -> Unit
    ) {
        fun renderSheet() {
            val activeCount = store.activeSteps().size
            val statusSubtitle = when {
                store.shouldLockOnLaunch() -> activity.getString(R.string.security_status_active_format, activeCount)
                activeCount > 0 -> activity.getString(R.string.security_status_ready_off)
                else -> activity.getString(R.string.security_sheet_subtitle)
            }

            val sheet = OneUiBottomSheet(
                activity,
                activity.getString(R.string.double_security_title),
                statusSubtitle
            )

            sheet.addToggleOption(
                title = activity.getString(R.string.security_master_toggle_title),
                subtitle = activity.getString(R.string.security_launch_only_note),
                iconRes = R.drawable.ic_shield_lock,
                initialChecked = store.shouldLockOnLaunch(),
                onToggle = { wantEnable ->
                    sheet.dismiss()
                    if (wantEnable) {
                        if (store.activeSteps().isEmpty()) {
                            Toast.makeText(activity, R.string.security_pick_method_first, Toast.LENGTH_LONG).show()
                            renderSheet()
                        } else {
                            store.isEnabled = true
                            Toast.makeText(activity, R.string.security_enabled_toast, Toast.LENGTH_SHORT).show()
                            onStateChanged()
                            renderSheet()
                        }
                    } else {
                        verifyCurrentIfProtected(activity, store) {
                            store.isEnabled = false
                            Toast.makeText(activity, R.string.security_disabled_toast, Toast.LENGTH_SHORT).show()
                            onStateChanged()
                            renderSheet()
                        }
                    }
                }
            )

            sheet.addSectionHeader(activity.getString(R.string.security_methods_header))

            // 1. Números e letras
            sheet.addOption(
                title = activity.getString(R.string.security_method_password_title),
                subtitle = activity.getString(
                    if (store.isPasswordEnabled()) R.string.security_method_password_active
                    else R.string.security_method_password_desc
                ),
                iconRes = R.drawable.ic_lock,
                selected = store.isPasswordEnabled(),
                valueText = if (store.isPasswordEnabled()) activity.getString(R.string.security_badge_on) else null,
                onClick = {
                    if (store.isPasswordEnabled()) {
                        showMethodManageSheet(
                            activity = activity,
                            title = activity.getString(R.string.security_method_password_title),
                            changeLabel = activity.getString(R.string.security_action_change_password),
                            onChange = {
                                verifyCurrentIfProtected(activity, store) {
                                    showPasswordSetupDialog(activity, store) {
                                        store.isEnabled = true
                                        onStateChanged()
                                        renderSheet()
                                    }
                                }
                            },
                            onDisable = {
                                verifyCurrentIfProtected(activity, store) {
                                    store.clearPassword()
                                    Toast.makeText(activity, R.string.security_method_removed_toast, Toast.LENGTH_SHORT).show()
                                    onStateChanged()
                                    renderSheet()
                                }
                            }
                        )
                    } else {
                        verifyCurrentIfProtected(activity, store) {
                            showPasswordSetupDialog(activity, store) {
                                store.isEnabled = true
                                onStateChanged()
                                renderSheet()
                            }
                        }
                    }
                }
            )

            // 2. Biometria (múltiplos rótulos + atalho para cadastrar nova biometria no aparelho)
            val bioAvailability = BiometricAuthHelper.checkAvailability(activity)
            val bioProfiles = store.getBiometricProfiles()
            val bioSubtitle = when {
                store.isBiometricEnabled && bioProfiles.isNotEmpty() ->
                    activity.getString(R.string.security_bio_profiles_count_format, bioProfiles.size)
                store.isBiometricEnabled -> activity.getString(R.string.security_method_bio_active)
                bioAvailability == BiometricAuthHelper.Availability.AVAILABLE ->
                    activity.getString(R.string.security_method_bio_desc)
                bioAvailability == BiometricAuthHelper.Availability.NOT_ENROLLED ->
                    activity.getString(R.string.security_bio_not_enrolled)
                else -> activity.getString(R.string.security_bio_no_hardware)
            }
            sheet.addOption(
                title = activity.getString(R.string.security_method_bio_title),
                subtitle = bioSubtitle,
                iconRes = R.drawable.ic_fingerprint,
                selected = store.isBiometricEnabled,
                valueText = if (store.isBiometricEnabled) activity.getString(R.string.security_badge_on) else null,
                onClick = {
                    showBiometricManagerSheet(
                        activity = activity,
                        store = store,
                        onChanged = {
                            onStateChanged()
                            renderSheet()
                        },
                        onBack = { renderSheet() }
                    )
                }
            )

            // 3. Padrão
            sheet.addOption(
                title = activity.getString(R.string.security_method_pattern_title),
                subtitle = activity.getString(
                    if (store.isPatternEnabled()) R.string.security_method_pattern_active
                    else R.string.security_method_pattern_desc
                ),
                iconRes = R.drawable.ic_pattern,
                selected = store.isPatternEnabled(),
                valueText = if (store.isPatternEnabled()) activity.getString(R.string.security_badge_on) else null,
                onClick = {
                    if (store.isPatternEnabled()) {
                        showMethodManageSheet(
                            activity = activity,
                            title = activity.getString(R.string.security_method_pattern_title),
                            changeLabel = activity.getString(R.string.security_action_change_pattern),
                            onChange = {
                                verifyCurrentIfProtected(activity, store) {
                                    showPatternSetupDialog(activity, store) {
                                        store.isEnabled = true
                                        onStateChanged()
                                        renderSheet()
                                    }
                                }
                            },
                            onDisable = {
                                verifyCurrentIfProtected(activity, store) {
                                    store.clearPattern()
                                    Toast.makeText(activity, R.string.security_method_removed_toast, Toast.LENGTH_SHORT).show()
                                    onStateChanged()
                                    renderSheet()
                                }
                            }
                        )
                    } else {
                        verifyCurrentIfProtected(activity, store) {
                            showPatternSetupDialog(activity, store) {
                                store.isEnabled = true
                                onStateChanged()
                                renderSheet()
                            }
                        }
                    }
                }
            )

            sheet.addInfoRow(
                activity.getString(R.string.security_info_label),
                activity.getString(R.string.security_info_body)
            )
            sheet.show()
        }

        renderSheet()
    }

    private fun showMethodManageSheet(
        activity: Activity,
        title: CharSequence,
        changeLabel: CharSequence,
        onChange: () -> Unit,
        onDisable: () -> Unit
    ) {
        val sheet = OneUiBottomSheet(activity, title)
            .addOption(
                title = changeLabel,
                iconRes = R.drawable.ic_lock,
                onClick = onChange
            )
            .addOption(
                title = activity.getString(R.string.security_action_disable_method),
                iconRes = R.drawable.ic_close,
                onClick = onDisable
            )
        sheet.show()
    }

    /**
     * Painel para gerenciar múltiplas biometrias vinculadas e abrir diretamente a tela
     * nativa do Android para cadastrar digitais/rostos ainda não registrados no dispositivo.
     */
    private fun showBiometricManagerSheet(
        activity: Activity,
        store: DoubleSecurityStore,
        onChanged: () -> Unit,
        onBack: () -> Unit
    ) {
        val bioAvailability = BiometricAuthHelper.checkAvailability(activity)
        val profiles = store.getBiometricProfiles()
        val sheet = OneUiBottomSheet(
            activity,
            activity.getString(R.string.security_method_bio_title),
            activity.getString(R.string.security_bio_manager_subtitle)
        )

        if (store.isBiometricEnabled || profiles.isNotEmpty()) {
            sheet.addSectionHeader(activity.getString(R.string.security_bio_section_saved))
            if (profiles.isEmpty()) {
                sheet.addOption(
                    title = activity.getString(R.string.security_bio_default_profile),
                    subtitle = activity.getString(R.string.security_bio_profile_row_desc),
                    iconRes = R.drawable.ic_fingerprint,
                    selected = true,
                    onClick = {
                        verifyCurrentIfProtected(activity, store) {
                            store.disableBiometric()
                            Toast.makeText(activity, R.string.security_method_removed_toast, Toast.LENGTH_SHORT).show()
                            onChanged()
                        }
                    }
                )
            } else {
                profiles.forEach { profile ->
                    sheet.addOption(
                        title = profile.label,
                        subtitle = activity.getString(R.string.security_bio_profile_row_desc),
                        iconRes = R.drawable.ic_fingerprint,
                        selected = true,
                        onClick = {
                            verifyCurrentIfProtected(activity, store) {
                                store.removeBiometricProfile(profile.id)
                                Toast.makeText(activity, R.string.security_bio_profile_removed_toast, Toast.LENGTH_SHORT).show()
                                onChanged()
                            }
                        }
                    )
                }
            }
        }

        // Adicionar nova biometria vinculada (confirma no sensor oficial do Android)
        if (bioAvailability == BiometricAuthHelper.Availability.AVAILABLE) {
            sheet.addOption(
                title = activity.getString(R.string.security_bio_add_profile_title),
                subtitle = activity.getString(R.string.security_bio_add_profile_desc),
                iconRes = R.drawable.ic_add,
                onClick = {
                    verifyCurrentIfProtected(activity, store) {
                        showAddBiometricLabelDialog(
                            activity = activity,
                            store = store,
                            onAdded = { onChanged() },
                            onCancel = { showBiometricManagerSheet(activity, store, onChanged, onBack) }
                        )
                    }
                }
            )
        }

        // Atalho direto para cadastrar uma biometria ainda não registrada no dispositivo
        if (bioAvailability != BiometricAuthHelper.Availability.NO_HARDWARE) {
            sheet.addOption(
                title = activity.getString(R.string.security_bio_enroll_title),
                subtitle = activity.getString(R.string.security_bio_enroll_desc),
                iconRes = R.drawable.ic_settings,
                onClick = {
                    val opened = BiometricAuthHelper.openBiometricEnrollment(activity)
                    val toastRes = if (opened) {
                        R.string.security_bio_enroll_opened_toast
                    } else {
                        R.string.security_bio_enroll_unavailable
                    }
                    Toast.makeText(activity, toastRes, Toast.LENGTH_LONG).show()
                }
            )
        } else {
            sheet.addInfoRow(
                activity.getString(R.string.security_method_bio_title),
                activity.getString(R.string.security_bio_no_hardware)
            )
        }

        if (store.isBiometricEnabled) {
            sheet.addOption(
                title = activity.getString(R.string.security_action_disable_method),
                iconRes = R.drawable.ic_close,
                onClick = {
                    verifyCurrentIfProtected(activity, store) {
                        store.disableBiometric()
                        Toast.makeText(activity, R.string.security_method_removed_toast, Toast.LENGTH_SHORT).show()
                        onChanged()
                    }
                }
            )
        }

        sheet.addInfoRow(
            activity.getString(R.string.security_bio_system_note_title),
            activity.getString(R.string.security_bio_system_note_body)
        )
        sheet.show()
    }

    private fun showAddBiometricLabelDialog(
        activity: Activity,
        store: DoubleSecurityStore,
        onAdded: () -> Unit,
        onCancel: () -> Unit
    ) {
        val density = activity.resources.displayMetrics.density
        val dialog = buildSecureCardDialog(activity)
        val root = createDialogCard(activity, density)

        root.addView(makeTitle(activity, activity.getString(R.string.security_bio_add_dialog_title)))
        root.addView(makeSubtitle(activity, activity.getString(R.string.security_bio_add_dialog_desc), density))

        val etLabel = EditText(activity).apply {
            hint = activity.getString(R.string.security_bio_add_dialog_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isSingleLine = true
            minHeight = (48 * density).toInt()
            setBackgroundResource(R.drawable.bg_search_bar)
            setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(activity, R.color.text_tertiary))
            val hp = (14 * density).toInt()
            setPadding(hp, (10 * density).toInt(), hp, (10 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * density).toInt()
            }
        }
        val tvError = makeErrorText(activity, density)
        root.addView(etLabel)
        root.addView(tvError)

        val btnRow = makeActionRow(
            activity = activity,
            density = density,
            negativeLabel = activity.getString(R.string.cancel_button),
            positiveLabel = activity.getString(R.string.security_save_button),
            onNegative = {
                dialog.dismiss()
                onCancel()
            },
            onPositive = {
                val label = etLabel.text?.toString().orEmpty().trim()
                if (label.isEmpty()) {
                    tvError.text = activity.getString(R.string.security_bio_label_empty)
                    tvError.visibility = View.VISIBLE
                    return@makeActionRow
                }
                dialog.dismiss()
                BiometricAuthHelper.authenticate(
                    activity = activity,
                    title = activity.getString(R.string.security_bio_prompt_title),
                    subtitle = label,
                    cancelLabel = activity.getString(R.string.cancel_button),
                    onSuccess = {
                        val added = store.addBiometricProfile(label)
                        if (added == null) {
                            Toast.makeText(activity, R.string.security_bio_limit_reached, Toast.LENGTH_LONG).show()
                        } else {
                            store.isEnabled = true
                            Toast.makeText(activity, R.string.security_bio_profile_added_toast, Toast.LENGTH_SHORT).show()
                        }
                        onAdded()
                    },
                    onError = { msg ->
                        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                        onCancel()
                    },
                    onCancel = onCancel
                )
            }
        )
        root.addView(btnRow)
        dialog.setContentView(root)
        dialog.show()
    }

    private fun verifyCurrentIfProtected(
        activity: Activity,
        store: DoubleSecurityStore,
        onVerified: () -> Unit
    ) {
        val methods = store.activeSteps()
        if (!store.isEnabled || methods.isEmpty()) {
            onVerified()
            return
        }
        val lockout = store.remainingLockoutMs()
        if (lockout > 0L) {
            val sec = ((lockout + 999L) / 1000L).toInt()
            Toast.makeText(
                activity,
                activity.getString(R.string.security_lockout_format, sec),
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (methods.size == 1) {
            verifySingleMethod(activity, store, methods.first(), onVerified)
            return
        }
        val sheet = OneUiBottomSheet(
            activity,
            activity.getString(R.string.security_verify_title),
            activity.getString(R.string.security_choose_method_sheet_subtitle)
        )
        methods.forEach { method ->
            val (titleRes, iconRes) = when (method) {
                LockMethod.BIOMETRIC -> R.string.security_method_bio_title to R.drawable.ic_fingerprint
                LockMethod.PATTERN -> R.string.security_method_pattern_title to R.drawable.ic_pattern
                LockMethod.PASSWORD -> R.string.security_method_password_title to R.drawable.ic_lock
            }
            sheet.addOption(
                title = activity.getString(titleRes),
                iconRes = iconRes,
                onClick = { verifySingleMethod(activity, store, method, onVerified) }
            )
        }
        sheet.show()
    }

    private fun verifySingleMethod(
        activity: Activity,
        store: DoubleSecurityStore,
        method: LockMethod,
        onVerified: () -> Unit
    ) {
        val lockout = store.remainingLockoutMs()
        if (lockout > 0L) {
            val sec = ((lockout + 999L) / 1000L).toInt()
            Toast.makeText(
                activity,
                activity.getString(R.string.security_lockout_format, sec),
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val handleVerified: () -> Unit = {
            store.resetFailedAttempts()
            onVerified()
        }
        when (method) {
            LockMethod.BIOMETRIC -> {
                BiometricAuthHelper.authenticate(
                    activity = activity,
                    title = activity.getString(R.string.security_verify_title),
                    subtitle = activity.getString(R.string.security_method_bio_title),
                    cancelLabel = activity.getString(R.string.cancel_button),
                    onSuccess = handleVerified,
                    onError = { msg -> Toast.makeText(activity, msg, Toast.LENGTH_LONG).show() },
                    onCancel = {}
                )
            }
            LockMethod.PATTERN -> {
                showPatternVerifyDialog(
                    activity = activity,
                    store = store,
                    subtitle = activity.getString(R.string.security_method_pattern_title),
                    onVerified = handleVerified
                )
            }
            LockMethod.PASSWORD -> {
                showPasswordVerifyDialog(
                    activity = activity,
                    store = store,
                    subtitle = activity.getString(R.string.security_method_password_title),
                    onVerified = handleVerified
                )
            }
        }
    }

    private fun showPasswordSetupDialog(
        activity: Activity,
        store: DoubleSecurityStore,
        onSaved: () -> Unit
    ) {
        val density = activity.resources.displayMetrics.density
        val dialog = buildSecureCardDialog(activity)
        val root = createDialogCard(activity, density)

        root.addView(makeTitle(activity, activity.getString(R.string.security_password_setup_title)))
        root.addView(makeSubtitle(activity, activity.getString(R.string.security_password_setup_desc), density))

        val etFirst = makePasswordInput(activity, activity.getString(R.string.security_password_hint), density)
        val etConfirm = makePasswordInput(activity, activity.getString(R.string.security_password_confirm_hint), density)
        val tvError = makeErrorText(activity, density)

        root.addView(etFirst)
        root.addView(etConfirm)
        root.addView(tvError)

        var busy = false
        val btnRow = makeActionRow(
            activity = activity,
            density = density,
            negativeLabel = activity.getString(R.string.cancel_button),
            positiveLabel = activity.getString(R.string.security_save_button),
            onNegative = { if (!busy) dialog.dismiss() },
            onPositive = {
                if (busy) return@makeActionRow
                val p1 = etFirst.text?.toString().orEmpty()
                val p2 = etConfirm.text?.toString().orEmpty()
                when {
                    !DoubleSecurityStore.isValidPassword(p1) -> {
                        tvError.text = activity.getString(R.string.security_password_too_short)
                        tvError.visibility = View.VISIBLE
                    }
                    p1 != p2 -> {
                        tvError.text = activity.getString(R.string.security_password_mismatch)
                        tvError.visibility = View.VISIBLE
                    }
                    else -> {
                        busy = true
                        tvError.text = activity.getString(R.string.security_saving)
                        tvError.setTextColor(ContextCompat.getColor(activity, R.color.accent_primary))
                        tvError.visibility = View.VISIBLE
                        cryptoExecutor.execute {
                            store.setPassword(p1)
                            uiHandler.post {
                                busy = false
                                if (activity.isFinishing || activity.isDestroyed) return@post
                                etFirst.setText("")
                                etConfirm.setText("")
                                if (dialog.isShowing) dialog.dismiss()
                                Toast.makeText(activity, R.string.security_password_saved_toast, Toast.LENGTH_SHORT).show()
                                onSaved()
                            }
                        }
                    }
                }
            }
        )
        root.addView(btnRow)
        dialog.setContentView(root)
        dialog.show()
    }

    private fun showPasswordVerifyDialog(
        activity: Activity,
        store: DoubleSecurityStore,
        subtitle: String,
        onVerified: () -> Unit
    ) {
        val density = activity.resources.displayMetrics.density
        val dialog = buildSecureCardDialog(activity)
        val root = createDialogCard(activity, density)

        root.addView(makeTitle(activity, activity.getString(R.string.security_verify_title)))
        root.addView(makeSubtitle(activity, subtitle, density))

        val etPassword = makePasswordInput(activity, activity.getString(R.string.security_password_hint), density)
        val tvError = makeErrorText(activity, density)
        root.addView(etPassword)
        root.addView(tvError)

        var busy = false
        val btnRow = makeActionRow(
            activity = activity,
            density = density,
            negativeLabel = activity.getString(R.string.cancel_button),
            positiveLabel = activity.getString(R.string.security_confirm_button),
            onNegative = { if (!busy) dialog.dismiss() },
            onPositive = {
                if (busy) return@makeActionRow
                val lockout = store.remainingLockoutMs()
                if (lockout > 0L) {
                    val sec = ((lockout + 999L) / 1000L).toInt()
                    tvError.setTextColor(ContextCompat.getColor(activity, R.color.danger_red))
                    tvError.text = activity.getString(R.string.security_lockout_format, sec)
                    tvError.visibility = View.VISIBLE
                    return@makeActionRow
                }
                val candidate = etPassword.text?.toString().orEmpty()
                busy = true
                tvError.setTextColor(ContextCompat.getColor(activity, R.color.accent_primary))
                tvError.text = activity.getString(R.string.security_verifying)
                tvError.visibility = View.VISIBLE
                cryptoExecutor.execute {
                    val ok = store.verifyPassword(candidate)
                    val waitMs = if (ok) 0L else store.recordFailedAttempt()
                    uiHandler.post {
                        busy = false
                        if (activity.isFinishing || activity.isDestroyed) return@post
                        etPassword.setText("")
                        if (ok) {
                            if (dialog.isShowing) dialog.dismiss()
                            onVerified()
                        } else {
                            tvError.setTextColor(ContextCompat.getColor(activity, R.color.danger_red))
                            tvError.text = if (waitMs > 0L) {
                                activity.getString(R.string.security_lockout_format, ((waitMs + 999L) / 1000L).toInt())
                            } else {
                                activity.getString(R.string.security_wrong_password)
                            }
                            tvError.visibility = View.VISIBLE
                        }
                    }
                }
            }
        )
        root.addView(btnRow)
        dialog.setContentView(root)
        dialog.show()
    }

    private fun showPatternSetupDialog(
        activity: Activity,
        store: DoubleSecurityStore,
        onSaved: () -> Unit
    ) {
        val density = activity.resources.displayMetrics.density
        val dialog = buildSecureCardDialog(activity)
        val root = createDialogCard(activity, density)
        root.gravity = Gravity.CENTER_HORIZONTAL

        val tvTitle = makeTitle(activity, activity.getString(R.string.security_pattern_setup_title))
        val tvSub = makeSubtitle(activity, activity.getString(R.string.security_pattern_draw_first), density)
        val tvError = makeErrorText(activity, density)
        val patternView = PatternLockView(activity).apply {
            val sizePx = (248 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).apply {
                topMargin = (8 * density).toInt()
                bottomMargin = (8 * density).toInt()
            }
        }

        var firstPattern: List<Int>? = null
        var busy = false
        patternView.onPatternComplete = { drawn ->
            if (!busy) {
                val normalized = DoubleSecurityStore.normalizePattern(drawn)
                if (!DoubleSecurityStore.isValidPattern(normalized)) {
                    tvError.setTextColor(ContextCompat.getColor(activity, R.color.danger_red))
                    tvError.text = activity.getString(R.string.security_pattern_too_short)
                    tvError.visibility = View.VISIBLE
                    patternView.showError()
                } else if (firstPattern == null) {
                    firstPattern = normalized
                    tvError.visibility = View.GONE
                    tvSub.text = activity.getString(R.string.security_pattern_draw_confirm)
                    patternView.clearPattern()
                } else if (firstPattern == normalized) {
                    busy = true
                    patternView.isEnabled = false
                    tvError.setTextColor(ContextCompat.getColor(activity, R.color.accent_primary))
                    tvError.text = activity.getString(R.string.security_saving)
                    tvError.visibility = View.VISIBLE
                    cryptoExecutor.execute {
                        store.setPattern(normalized)
                        uiHandler.post {
                            busy = false
                            if (activity.isFinishing || activity.isDestroyed) return@post
                            if (dialog.isShowing) dialog.dismiss()
                            Toast.makeText(activity, R.string.security_pattern_saved_toast, Toast.LENGTH_SHORT).show()
                            onSaved()
                        }
                    }
                } else {
                    tvError.setTextColor(ContextCompat.getColor(activity, R.color.danger_red))
                    tvError.text = activity.getString(R.string.security_pattern_mismatch)
                    tvError.visibility = View.VISIBLE
                    firstPattern = null
                    tvSub.text = activity.getString(R.string.security_pattern_draw_first)
                    patternView.showError()
                }
            }
        }

        root.addView(tvTitle)
        root.addView(tvSub)
        root.addView(patternView)
        root.addView(tvError)

        val cancelBtn = makeTextButton(activity, activity.getString(R.string.cancel_button), primary = false) {
            if (!busy) dialog.dismiss()
        }
        root.addView(cancelBtn)

        dialog.setContentView(root)
        dialog.show()
    }

    private fun showPatternVerifyDialog(
        activity: Activity,
        store: DoubleSecurityStore,
        subtitle: String,
        onVerified: () -> Unit
    ) {
        val density = activity.resources.displayMetrics.density
        val dialog = buildSecureCardDialog(activity)
        val root = createDialogCard(activity, density)
        root.gravity = Gravity.CENTER_HORIZONTAL

        root.addView(makeTitle(activity, activity.getString(R.string.security_verify_title)))
        root.addView(makeSubtitle(activity, subtitle, density))

        val tvError = makeErrorText(activity, density)
        val patternView = PatternLockView(activity).apply {
            val sizePx = (248 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).apply {
                topMargin = (8 * density).toInt()
                bottomMargin = (8 * density).toInt()
            }
        }

        var busy = false
        patternView.onPatternComplete = { drawn ->
            if (!busy) {
                val lockout = store.remainingLockoutMs()
                if (lockout > 0L) {
                    val sec = ((lockout + 999L) / 1000L).toInt()
                    tvError.setTextColor(ContextCompat.getColor(activity, R.color.danger_red))
                    tvError.text = activity.getString(R.string.security_lockout_format, sec)
                    tvError.visibility = View.VISIBLE
                    patternView.showError()
                } else {
                    busy = true
                    patternView.isEnabled = false
                    tvError.setTextColor(ContextCompat.getColor(activity, R.color.accent_primary))
                    tvError.text = activity.getString(R.string.security_verifying)
                    tvError.visibility = View.VISIBLE
                    val snapshot = drawn.toList()
                    cryptoExecutor.execute {
                        val ok = store.verifyPattern(snapshot)
                        val waitMs = if (ok) 0L else store.recordFailedAttempt()
                        uiHandler.post {
                            busy = false
                            patternView.isEnabled = true
                            if (activity.isFinishing || activity.isDestroyed) return@post
                            if (ok) {
                                if (dialog.isShowing) dialog.dismiss()
                                onVerified()
                            } else {
                                tvError.setTextColor(ContextCompat.getColor(activity, R.color.danger_red))
                                tvError.text = if (waitMs > 0L) {
                                    activity.getString(R.string.security_lockout_format, ((waitMs + 999L) / 1000L).toInt())
                                } else {
                                    activity.getString(R.string.security_wrong_pattern)
                                }
                                tvError.visibility = View.VISIBLE
                                patternView.showError()
                            }
                        }
                    }
                }
            }
        }

        root.addView(patternView)
        root.addView(tvError)
        root.addView(makeTextButton(activity, activity.getString(R.string.cancel_button), primary = false) {
            dialog.dismiss()
        })

        dialog.setContentView(root)
        dialog.show()
    }

    private fun buildSecureCardDialog(activity: Activity): Dialog {
        return Dialog(activity, R.style.Theme_OneUiBottomSheet).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window?.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
            window?.setLayout(
                (activity.resources.displayMetrics.widthPixels * 0.90f).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    private fun createDialogCard(activity: Activity, density: Float): LinearLayout {
        val pad = (20 * density).toInt()
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_dialog_surface)
            setPadding(pad, pad, pad, pad)
        }
    }

    private fun makeTitle(activity: Activity, text: CharSequence): TextView {
        return TextView(activity).apply {
            this.text = text
            textSize = 18f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
        }
    }

    private fun makeSubtitle(activity: Activity, text: CharSequence, density: Float): TextView {
        return TextView(activity).apply {
            this.text = text
            textSize = 13f
            setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
            setPadding(0, (4 * density).toInt(), 0, (12 * density).toInt())
        }
    }

    private fun makePasswordInput(activity: Activity, hintText: String, density: Float): EditText {
        return EditText(activity).apply {
            hint = hintText
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
            minHeight = (48 * density).toInt()
            setBackgroundResource(R.drawable.bg_search_bar)
            setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(activity, R.color.text_tertiary))
            val hp = (14 * density).toInt()
            setPadding(hp, (10 * density).toInt(), hp, (10 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10 * density).toInt()
            }
        }
    }

    private fun makeErrorText(activity: Activity, density: Float): TextView {
        return TextView(activity).apply {
            textSize = 12f
            setTextColor(ContextCompat.getColor(activity, R.color.danger_red))
            visibility = View.GONE
            setPadding(0, 0, 0, (8 * density).toInt())
        }
    }

    private fun makeActionRow(
        activity: Activity,
        density: Float,
        negativeLabel: String,
        positiveLabel: String,
        onNegative: () -> Unit,
        onPositive: () -> Unit
    ): LinearLayout {
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, (8 * density).toInt(), 0, 0)
            addView(makeTextButton(activity, negativeLabel, primary = false, onNegative))
            val pos = makeTextButton(activity, positiveLabel, primary = true, onPositive)
            (pos.layoutParams as? LinearLayout.LayoutParams)?.leftMargin = (8 * density).toInt()
            addView(pos)
        }
    }

    private fun makeTextButton(
        activity: Activity,
        label: String,
        primary: Boolean,
        onClick: () -> Unit
    ): TextView {
        val density = activity.resources.displayMetrics.density
        return TextView(activity).apply {
            text = label
            textSize = 14f
            minHeight = (48 * density).toInt()
            gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            val hp = (18 * density).toInt()
            setPadding(hp, 0, hp, 0)
            if (primary) {
                setBackgroundResource(R.drawable.bg_primary_button)
                setTextColor(ContextCompat.getColor(activity, R.color.text_on_accent))
            } else {
                setBackgroundResource(R.drawable.bg_floating_pill)
                setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
            }
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                (48 * density).toInt()
            )
            setOnClickListener { onClick() }
        }
    }

    /**
     * Controlador da tela cheia de desbloqueio exibida **apenas na abertura do app**.
     * - Permite escolher livremente qualquer método ativo (Biometria, Padrão ou Números e letras).
     * - Exibe animação de carregamento após acertar a credencial antes de abrir o app.
     * - Em bloqueio por tentativas erradas, mostra um cadeado com contagem ao vivo e, ao zerar,
     *   executa animação de 3 segundos de cadeado aberto antes de liberar nova tentativa.
     */
    class SecurityLockController(
        private val activity: Activity,
        private val store: DoubleSecurityStore,
        private val overlayRoot: View,
        private val mainShell: View,
        private val onUnlocked: () -> Unit
    ) {
        private val lockCard: View = overlayRoot.findViewById(R.id.securityLockCard)
        private val ivIcon: ImageView = overlayRoot.findViewById(R.id.ivLockMethodIcon)
        private val tvBadge: TextView = overlayRoot.findViewById(R.id.tvLockStepIndicator)
        private val methodSelectorScroll: HorizontalScrollView = overlayRoot.findViewById(R.id.lockMethodSelectorScroll)
        private val tabBio: LinearLayout = overlayRoot.findViewById(R.id.tabLockBio)
        private val ivTabBio: ImageView = overlayRoot.findViewById(R.id.ivTabLockBio)
        private val tvTabBio: TextView = overlayRoot.findViewById(R.id.tvTabLockBio)
        private val tabPattern: LinearLayout = overlayRoot.findViewById(R.id.tabLockPattern)
        private val ivTabPattern: ImageView = overlayRoot.findViewById(R.id.ivTabLockPattern)
        private val tvTabPattern: TextView = overlayRoot.findViewById(R.id.tvTabLockPattern)
        private val tabPassword: LinearLayout = overlayRoot.findViewById(R.id.tabLockPassword)
        private val ivTabPassword: ImageView = overlayRoot.findViewById(R.id.ivTabLockPassword)
        private val tvTabPassword: TextView = overlayRoot.findViewById(R.id.tvTabLockPassword)

        private val inputsContainer: LinearLayout = overlayRoot.findViewById(R.id.lockInputsContainer)
        private val tvPrompt: TextView = overlayRoot.findViewById(R.id.tvLockPrompt)
        private val verifyingRow: LinearLayout = overlayRoot.findViewById(R.id.lockVerifyingRow)
        private val tvError: TextView = overlayRoot.findViewById(R.id.tvLockError)
        private val bioContainer: LinearLayout = overlayRoot.findViewById(R.id.lockBioContainer)
        private val btnBio: LinearLayout = overlayRoot.findViewById(R.id.btnLockBiometricTrigger)
        private val tvBioProfilesHint: TextView = overlayRoot.findViewById(R.id.tvLockBioProfilesHint)
        private val patternContainer: LinearLayout = overlayRoot.findViewById(R.id.lockPatternContainer)
        private val patternView: PatternLockView = overlayRoot.findViewById(R.id.lockPatternView)
        private val passwordContainer: LinearLayout = overlayRoot.findViewById(R.id.lockPasswordContainer)
        private val etPassword: EditText = overlayRoot.findViewById(R.id.etLockPassword)
        private val btnToggleVisibility: ImageButton = overlayRoot.findViewById(R.id.btnLockPasswordToggle)
        private val btnUnlockPassword: TextView = overlayRoot.findViewById(R.id.btnLockUnlockPassword)

        private val lockoutCard: LinearLayout = overlayRoot.findViewById(R.id.lockoutCardContainer)
        private val padlockView: AnimatedPadlockView = overlayRoot.findViewById(R.id.lockoutPadlockView)
        private val tvLockoutTimer: TextView = overlayRoot.findViewById(R.id.tvLockoutTimer)
        private val tvLockoutTitle: TextView = overlayRoot.findViewById(R.id.tvLockoutTitle)
        private val tvLockoutSubtitle: TextView = overlayRoot.findViewById(R.id.tvLockoutSubtitle)

        private val successContainer: LinearLayout = overlayRoot.findViewById(R.id.lockSuccessContainer)
        private val successIconBg: FrameLayout = overlayRoot.findViewById(R.id.lockSuccessIconBg)
        private val ivSuccessIcon: ImageView = overlayRoot.findViewById(R.id.ivLockSuccessIcon)

        private val mainHandler = Handler(Looper.getMainLooper())
        private var availableMethods: List<LockMethod> = emptyList()
        private var selectedMethod: LockMethod? = null
        private var passwordVisible = false
        private var isVerifying = false
        private var verifyRequestId = 0
        private var isSuccessAnimating = false
        private var isOpenReleaseAnimating = false
        private var lockoutTimer: CountDownTimer? = null
        private var openAnimTimer: CountDownTimer? = null
        private var pendingRunnable: Runnable? = null
        private var bioSignal: CancellationSignal? = null

        init {
            tabBio.setOnClickListener { selectMethod(LockMethod.BIOMETRIC, userInitiated = true) }
            tabPattern.setOnClickListener { selectMethod(LockMethod.PATTERN, userInitiated = true) }
            tabPassword.setOnClickListener { selectMethod(LockMethod.PASSWORD, userInitiated = true) }

            btnBio.setOnClickListener { triggerBiometric() }
            btnToggleVisibility.setOnClickListener {
                passwordVisible = !passwordVisible
                etPassword.inputType = if (passwordVisible) {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                } else {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
                etPassword.setSelection(etPassword.text?.length ?: 0)
            }
            btnUnlockPassword.setOnClickListener { verifyPasswordInput() }
            etPassword.setOnEditorActionListener { _, _, _ ->
                verifyPasswordInput()
                true
            }
            patternView.onPatternComplete = { drawn -> verifyPatternInput(drawn) }
        }

        fun show() {
            availableMethods = store.activeSteps()
            if (!store.isEnabled || availableMethods.isEmpty()) {
                completeUnlock()
                return
            }
            isVerifying = false
            verifyRequestId++
            isSuccessAnimating = false
            isOpenReleaseAnimating = false
            overlayRoot.alpha = 1f
            overlayRoot.visibility = View.VISIBLE
            mainShell.visibility = View.INVISIBLE
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

            verifyingRow.visibility = View.GONE
            successContainer.visibility = View.GONE
            lockoutCard.visibility = View.GONE
            inputsContainer.visibility = View.VISIBLE

            configureMethodSelector()
            val initialMethod = availableMethods.first()
            selectedMethod = initialMethod
            updateMethodSelectorStyles()

            val remaining = store.remainingLockoutMs()
            if (remaining > 0L) {
                renderMethodInputs(initialMethod)
                startLockoutCountdown(remaining, shake = false)
            } else {
                // Nunca dispara o prompt biométrico automaticamente: o usuário toca em "Entrar com biometria".
                renderMethodInputs(initialMethod)
            }
        }

        fun isShowing(): Boolean = overlayRoot.visibility == View.VISIBLE

        fun cancelTimers() {
            verifyRequestId++
            isVerifying = false
            lockoutTimer?.cancel()
            lockoutTimer = null
            openAnimTimer?.cancel()
            openAnimTimer = null
            pendingRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingRunnable = null
            padlockView.cancelAnimations()
            bioSignal?.cancel()
            bioSignal = null
            overlayRoot.animate().cancel()
            lockCard.animate().cancel()
            successIconBg.animate().cancel()
            verifyingRow.animate().cancel()
        }

        private fun configureMethodSelector() {
            val showSelector = availableMethods.size > 1
            methodSelectorScroll.visibility = if (showSelector) View.VISIBLE else View.GONE
            tabBio.visibility = if (LockMethod.BIOMETRIC in availableMethods) View.VISIBLE else View.GONE
            tabPattern.visibility = if (LockMethod.PATTERN in availableMethods) View.VISIBLE else View.GONE
            tabPassword.visibility = if (LockMethod.PASSWORD in availableMethods) View.VISIBLE else View.GONE

            tvBadge.text = if (showSelector) {
                activity.getString(R.string.security_choose_method_badge)
            } else {
                methodLabel(availableMethods.first())
            }
        }

        private fun selectMethod(method: LockMethod, userInitiated: Boolean) {
            if (method !in availableMethods) return
            if (isVerifying || isSuccessAnimating || isOpenReleaseAnimating) return
            if (store.remainingLockoutMs() > 0L) return
            if (userInitiated && selectedMethod == method) return

            bioSignal?.cancel()
            bioSignal = null
            selectedMethod = method
            updateMethodSelectorStyles()
            tvError.visibility = View.GONE
            verifyingRow.visibility = View.GONE
            renderMethodInputs(method)
        }

        private fun updateMethodSelectorStyles() {
            val accent = ContextCompat.getColor(activity, R.color.accent_primary)
            val normal = ContextCompat.getColor(activity, R.color.text_primary)

            applyTabStyle(tabBio, ivTabBio, tvTabBio, selectedMethod == LockMethod.BIOMETRIC, accent, normal)
            applyTabStyle(tabPattern, ivTabPattern, tvTabPattern, selectedMethod == LockMethod.PATTERN, accent, normal)
            applyTabStyle(tabPassword, ivTabPassword, tvTabPassword, selectedMethod == LockMethod.PASSWORD, accent, normal)
        }

        private fun applyTabStyle(
            tab: LinearLayout,
            icon: ImageView,
            label: TextView,
            active: Boolean,
            accent: Int,
            normal: Int
        ) {
            tab.setBackgroundResource(if (active) R.drawable.bg_control_pill_active else R.drawable.bg_floating_pill)
            icon.setColorFilter(if (active) accent else normal)
            label.setTextColor(if (active) accent else normal)
        }

        private fun renderMethodInputs(method: LockMethod) {
            bioContainer.visibility = View.GONE
            patternContainer.visibility = View.GONE
            passwordContainer.visibility = View.GONE
            verifyingRow.visibility = View.GONE
            tvError.visibility = View.GONE

            val targetView: View = when (method) {
                LockMethod.BIOMETRIC -> {
                    ivIcon.setImageResource(R.drawable.ic_fingerprint)
                    tvPrompt.setText(R.string.security_lock_prompt_bio)
                    val profilesCount = store.getBiometricProfiles().size
                    if (profilesCount > 1) {
                        tvBioProfilesHint.text = activity.getString(R.string.security_bio_profiles_hint_format, profilesCount)
                        tvBioProfilesHint.visibility = View.VISIBLE
                    } else {
                        tvBioProfilesHint.visibility = View.GONE
                    }
                    bioContainer
                }
                LockMethod.PATTERN -> {
                    ivIcon.setImageResource(R.drawable.ic_pattern)
                    tvPrompt.setText(R.string.security_lock_prompt_pattern)
                    patternView.clearPattern()
                    patternContainer
                }
                LockMethod.PASSWORD -> {
                    ivIcon.setImageResource(R.drawable.ic_lock)
                    tvPrompt.setText(R.string.security_lock_prompt_password)
                    etPassword.setText("")
                    passwordContainer
                }
            }
            targetView.visibility = View.VISIBLE
            targetView.alpha = 0f
            targetView.translationY = 12f
            targetView.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(180L)
                .start()
        }

        private fun methodLabel(method: LockMethod): String {
            return when (method) {
                LockMethod.BIOMETRIC -> activity.getString(R.string.security_method_bio_title)
                LockMethod.PATTERN -> activity.getString(R.string.security_method_pattern_title)
                LockMethod.PASSWORD -> activity.getString(R.string.security_method_password_title)
            }
        }

        private fun triggerBiometric() {
            if (isVerifying || isSuccessAnimating || isOpenReleaseAnimating) return
            val remaining = store.remainingLockoutMs()
            if (remaining > 0L) {
                startLockoutCountdown(remaining, shake = true)
                return
            }
            bioSignal?.cancel()
            bioSignal = BiometricAuthHelper.authenticate(
                activity = activity,
                title = activity.getString(R.string.double_security_title),
                subtitle = activity.getString(R.string.security_bio_prompt_subtitle),
                cancelLabel = activity.getString(R.string.security_bio_retry_later),
                onSuccess = { playSuccessLoadingThenUnlock() },
                onError = { msg -> showError(msg) },
                onCancel = { showError(activity.getString(R.string.security_bio_canceled)) }
            )
        }

        private fun setVerifyingUi(verifying: Boolean) {
            isVerifying = verifying
            if (verifying) {
                tvError.visibility = View.GONE
                verifyingRow.alpha = 0f
                verifyingRow.visibility = View.VISIBLE
                verifyingRow.animate().alpha(1f).setDuration(120L).start()
                setControlsEnabled(false)
            } else {
                verifyingRow.animate().cancel()
                verifyingRow.visibility = View.GONE
                setControlsEnabled(true)
            }
        }

        private fun verifyPatternInput(drawn: List<Int>) {
            if (isVerifying || isSuccessAnimating || isOpenReleaseAnimating) return
            val remaining = store.remainingLockoutMs()
            if (remaining > 0L) {
                patternView.showError()
                startLockoutCountdown(remaining, shake = true)
                return
            }
            val requestId = ++verifyRequestId
            val snapshot = drawn.toList()
            patternView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            setVerifyingUi(true)

            cryptoExecutor.execute {
                val ok = store.verifyPattern(snapshot)
                val waitMs = if (ok) 0L else store.recordFailedAttempt()
                mainHandler.post {
                    if (requestId != verifyRequestId || activity.isFinishing || activity.isDestroyed) return@post
                    setVerifyingUi(false)
                    if (ok) {
                        patternView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        playSuccessLoadingThenUnlock()
                    } else {
                        patternView.showError()
                        handleWrongAttemptResult(waitMs, R.string.security_wrong_pattern)
                    }
                }
            }
        }

        private fun verifyPasswordInput() {
            if (isVerifying || isSuccessAnimating || isOpenReleaseAnimating) return
            val remaining = store.remainingLockoutMs()
            if (remaining > 0L) {
                startLockoutCountdown(remaining, shake = true)
                return
            }
            val candidate = etPassword.text?.toString().orEmpty()
            val requestId = ++verifyRequestId
            btnUnlockPassword.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            setVerifyingUi(true)

            cryptoExecutor.execute {
                val ok = store.verifyPassword(candidate)
                val waitMs = if (ok) 0L else store.recordFailedAttempt()
                mainHandler.post {
                    if (requestId != verifyRequestId || activity.isFinishing || activity.isDestroyed) return@post
                    etPassword.setText("")
                    setVerifyingUi(false)
                    if (ok) {
                        btnUnlockPassword.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        playSuccessLoadingThenUnlock()
                    } else {
                        handleWrongAttemptResult(waitMs, R.string.security_wrong_password)
                    }
                }
            }
        }

        private fun handleWrongAttemptResult(waitMs: Long, defaultMsgRes: Int) {
            if (waitMs > 0L) {
                startLockoutCountdown(waitMs, shake = true)
            } else {
                val baseMsg = activity.getString(defaultMsgRes)
                val left = store.remainingAttemptsBeforeLockout()
                val text = if (left in 1 until DoubleSecurityStore.MAX_ATTEMPTS_BEFORE_LOCKOUT) {
                    activity.getString(R.string.security_wrong_with_attempts_format, baseMsg, left)
                } else {
                    baseMsg
                }
                showError(text)
                shakeView(inputsContainer)
            }
        }

        private fun startLockoutCountdown(remainingMs: Long, shake: Boolean) {
            lockoutTimer?.cancel()
            openAnimTimer?.cancel()
            bioSignal?.cancel()
            bioSignal = null
            padlockView.cancelAnimations()
            isOpenReleaseAnimating = false
            verifyingRow.visibility = View.GONE

            val totalMs = store.lastLockoutDurationMs().coerceAtLeast(remainingMs).coerceAtLeast(1_000L)
            setControlsEnabled(false)
            inputsContainer.visibility = View.GONE
            successContainer.visibility = View.GONE
            lockoutCard.visibility = View.VISIBLE

            ivIcon.setImageResource(R.drawable.ic_lock)
            tvLockoutTimer.setTextColor(ContextCompat.getColor(activity, R.color.danger_red))
            tvLockoutTitle.setText(R.string.security_lockout_card_title)
            tvLockoutSubtitle.setText(R.string.security_lockout_card_subtitle)

            tvLockoutTimer.text = formatClock(remainingMs)
            padlockView.showLockedCountdown(remainingMs.toFloat() / totalMs.toFloat())
            if (shake) shakeView(lockoutCard)

            lockoutTimer = object : CountDownTimer(remainingMs, LOCKOUT_TICK_MS) {
                override fun onTick(millisUntilFinished: Long) {
                    val ratio = millisUntilFinished.toFloat() / totalMs.toFloat()
                    padlockView.showLockedCountdown(ratio)
                    tvLockoutTimer.text = formatClock(millisUntilFinished)
                }

                override fun onFinish() {
                    padlockView.showLockedCountdown(0f)
                    tvLockoutTimer.text = formatClock(0L)
                    playLockoutReleasedOpenAnimation()
                }
            }.start()
        }

        /**
         * Quando o tempo de bloqueio chega a 0, exibe o cadeado abrindo por 3 segundos
         * com halo verde pulsante e contagem regressiva de liberação antes de reabilitar os inputs.
         */
        private fun playLockoutReleasedOpenAnimation() {
            openAnimTimer?.cancel()
            isOpenReleaseAnimating = true

            val duration = AnimatedPadlockView.UNLOCK_ANIM_DURATION_MS
            tvLockoutTitle.setText(R.string.security_lockout_released_title)
            tvLockoutSubtitle.setText(R.string.security_lockout_released_subtitle)
            tvLockoutTimer.setTextColor(ContextCompat.getColor(activity, R.color.success_green))
            tvLockoutTimer.text = activity.getString(R.string.security_lockout_released_timer_format, 3)

            ivIcon.setImageResource(R.drawable.ic_unlock)
            padlockView.startOpenAnimation(duration)

            openAnimTimer = object : CountDownTimer(duration, 50L) {
                override fun onTick(millisUntilFinished: Long) {
                    val elapsedFraction = 1f - (millisUntilFinished.toFloat() / duration.toFloat())
                    padlockView.updateOpenProgress(elapsedFraction)
                    val sec = ((millisUntilFinished + 999L) / 1000L).toInt().coerceIn(1, 3)
                    tvLockoutTimer.text = activity.getString(R.string.security_lockout_released_timer_format, sec)
                }

                override fun onFinish() {
                    padlockView.updateOpenProgress(1f)
                    isOpenReleaseAnimating = false
                    padlockView.cancelAnimations()
                    lockoutCard.visibility = View.GONE
                    inputsContainer.visibility = View.VISIBLE
                    setControlsEnabled(true)
                    tvError.visibility = View.GONE
                    val method = selectedMethod ?: availableMethods.firstOrNull() ?: return
                    renderMethodInputs(method)
                }
            }.start()
        }

        /**
         * Após acertar qualquer método ativo, mostra uma animação clara de carregamento
         * antes de liberar o aplicativo.
         */
        private fun playSuccessLoadingThenUnlock() {
            if (isSuccessAnimating) return
            isSuccessAnimating = true
            store.resetFailedAttempts()
            cancelTimers()

            setControlsEnabled(false)
            methodSelectorScroll.visibility = View.GONE
            inputsContainer.visibility = View.GONE
            lockoutCard.visibility = View.GONE
            tvError.visibility = View.GONE

            ivIcon.setImageResource(R.drawable.ic_unlock)
            ivSuccessIcon.setImageResource(R.drawable.ic_unlock)
            ivSuccessIcon.setColorFilter(ContextCompat.getColor(activity, R.color.accent_primary))
            successIconBg.scaleX = 0.72f
            successIconBg.scaleY = 0.72f

            successContainer.alpha = 0f
            successContainer.visibility = View.VISIBLE
            successContainer.animate()
                .alpha(1f)
                .setDuration(220L)
                .start()
            successIconBg.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(420L)
                .setInterpolator(OvershootInterpolator(1.3f))
                .start()

            // Troca suave para check verde na metade do carregamento
            val checkRunnable = Runnable {
                if (!isSuccessAnimating) return@Runnable
                ivSuccessIcon.setImageResource(R.drawable.ic_check)
                ivSuccessIcon.setColorFilter(ContextCompat.getColor(activity, R.color.success_green))
                successIconBg.animate()
                    .scaleX(1.08f)
                    .scaleY(1.08f)
                    .setDuration(180L)
                    .withEndAction {
                        successIconBg.animate().scaleX(1f).scaleY(1f).setDuration(150L).start()
                    }
                    .start()

                val finishRunnable = Runnable {
                    if (!isSuccessAnimating) return@Runnable
                    overlayRoot.animate()
                        .alpha(0f)
                        .setDuration(200L)
                        .withEndAction { completeUnlock() }
                        .start()
                }
                pendingRunnable = finishRunnable
                mainHandler.postDelayed(finishRunnable, SUCCESS_FINISH_DELAY_MS)
            }
            pendingRunnable = checkRunnable
            mainHandler.postDelayed(checkRunnable, SUCCESS_CHECK_DELAY_MS)
        }

        private fun setControlsEnabled(enabled: Boolean) {
            val alpha = if (enabled) 1f else 0.45f
            tabBio.isEnabled = enabled
            tabBio.alpha = alpha
            tabPattern.isEnabled = enabled
            tabPattern.alpha = alpha
            tabPassword.isEnabled = enabled
            tabPassword.alpha = alpha
            btnBio.isEnabled = enabled
            btnBio.alpha = alpha
            patternView.isEnabled = enabled
            patternView.alpha = alpha
            etPassword.isEnabled = enabled
            btnUnlockPassword.isEnabled = enabled
            btnUnlockPassword.alpha = alpha
        }

        private fun shakeView(view: View) {
            val d = activity.resources.displayMetrics.density
            view.animate().cancel()
            view.translationX = 0f
            view.animate()
                .translationX(10f * d)
                .setDuration(55L)
                .withEndAction {
                    view.animate()
                        .translationX(-10f * d)
                        .setDuration(55L)
                        .withEndAction {
                            view.animate()
                                .translationX(6f * d)
                                .setDuration(50L)
                                .withEndAction {
                                    view.animate().translationX(0f).setDuration(50L).start()
                                }
                                .start()
                        }
                        .start()
                }
                .start()
        }

        private fun showError(msg: String) {
            tvError.text = msg
            tvError.visibility = View.VISIBLE
        }

        private fun formatClock(ms: Long): String {
            val totalSeconds = ((ms + 999L) / 1000L).coerceAtLeast(0L)
            val minutes = totalSeconds / 60L
            val seconds = totalSeconds % 60L
            return String.format(java.util.Locale.US, "%02d:%02d", minutes, seconds)
        }

        private fun completeUnlock() {
            cancelTimers()
            isSuccessAnimating = false
            isOpenReleaseAnimating = false
            overlayRoot.alpha = 1f
            overlayRoot.visibility = View.GONE
            mainShell.visibility = View.VISIBLE
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onUnlocked()
        }

        companion object {
            private const val LOCKOUT_TICK_MS = 100L
            private const val SUCCESS_CHECK_DELAY_MS = 380L
            private const val SUCCESS_FINISH_DELAY_MS = 320L
        }
    }
}
