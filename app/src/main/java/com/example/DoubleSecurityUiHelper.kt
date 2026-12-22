package com.example

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.CancellationSignal
import android.os.CountDownTimer
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.example.DoubleSecurityStore.LockMethod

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

            // 2. Biometria
            val bioAvailability = BiometricAuthHelper.checkAvailability(activity)
            val bioSubtitle = when {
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
                    if (store.isBiometricEnabled) {
                        verifyCurrentIfProtected(activity, store) {
                            store.disableBiometric()
                            Toast.makeText(activity, R.string.security_method_removed_toast, Toast.LENGTH_SHORT).show()
                            onStateChanged()
                            renderSheet()
                        }
                    } else {
                        if (bioAvailability != BiometricAuthHelper.Availability.AVAILABLE) {
                            Toast.makeText(activity, bioSubtitle, Toast.LENGTH_LONG).show()
                            renderSheet()
                        } else {
                            verifyCurrentIfProtected(activity, store) {
                                BiometricAuthHelper.authenticate(
                                    activity = activity,
                                    title = activity.getString(R.string.security_bio_prompt_title),
                                    subtitle = activity.getString(R.string.security_bio_setup_subtitle),
                                    cancelLabel = activity.getString(R.string.cancel_button),
                                    onSuccess = {
                                        store.isBiometricEnabled = true
                                        store.isEnabled = true
                                        Toast.makeText(activity, R.string.security_bio_enabled_toast, Toast.LENGTH_SHORT).show()
                                        onStateChanged()
                                        renderSheet()
                                    },
                                    onError = { msg ->
                                        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                                        renderSheet()
                                    },
                                    onCancel = { renderSheet() }
                                )
                            }
                        }
                    }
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
        OneUiBottomSheet(activity, title)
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
            .show()
    }

    private fun verifyCurrentIfProtected(
        activity: Activity,
        store: DoubleSecurityStore,
        onVerified: () -> Unit
    ) {
        val steps = store.activeSteps()
        if (!store.isEnabled || steps.isEmpty()) {
            onVerified()
            return
        }
        verifyStepSequence(activity, store, steps, 0, onVerified)
    }

    private fun verifyStepSequence(
        activity: Activity,
        store: DoubleSecurityStore,
        steps: List<LockMethod>,
        index: Int,
        onAllVerified: () -> Unit
    ) {
        if (index >= steps.size) {
            store.resetFailedAttempts()
            onAllVerified()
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
        when (steps[index]) {
            LockMethod.BIOMETRIC -> {
                BiometricAuthHelper.authenticate(
                    activity = activity,
                    title = activity.getString(R.string.security_verify_title),
                    subtitle = activity.getString(R.string.security_step_format, index + 1, steps.size, activity.getString(R.string.security_method_bio_title)),
                    cancelLabel = activity.getString(R.string.cancel_button),
                    onSuccess = { verifyStepSequence(activity, store, steps, index + 1, onAllVerified) },
                    onError = { msg -> Toast.makeText(activity, msg, Toast.LENGTH_LONG).show() },
                    onCancel = {}
                )
            }
            LockMethod.PATTERN -> {
                showPatternVerifyDialog(
                    activity = activity,
                    store = store,
                    subtitle = activity.getString(R.string.security_step_format, index + 1, steps.size, activity.getString(R.string.security_method_pattern_title)),
                    onVerified = { verifyStepSequence(activity, store, steps, index + 1, onAllVerified) }
                )
            }
            LockMethod.PASSWORD -> {
                showPasswordVerifyDialog(
                    activity = activity,
                    store = store,
                    subtitle = activity.getString(R.string.security_step_format, index + 1, steps.size, activity.getString(R.string.security_method_password_title)),
                    onVerified = { verifyStepSequence(activity, store, steps, index + 1, onAllVerified) }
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

        val btnRow = makeActionRow(
            activity = activity,
            density = density,
            negativeLabel = activity.getString(R.string.cancel_button),
            positiveLabel = activity.getString(R.string.security_save_button),
            onNegative = { dialog.dismiss() },
            onPositive = {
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
                        store.setPassword(p1)
                        etFirst.setText("")
                        etConfirm.setText("")
                        dialog.dismiss()
                        Toast.makeText(activity, R.string.security_password_saved_toast, Toast.LENGTH_SHORT).show()
                        onSaved()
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

        val btnRow = makeActionRow(
            activity = activity,
            density = density,
            negativeLabel = activity.getString(R.string.cancel_button),
            positiveLabel = activity.getString(R.string.security_confirm_button),
            onNegative = { dialog.dismiss() },
            onPositive = {
                val lockout = store.remainingLockoutMs()
                if (lockout > 0L) {
                    val sec = ((lockout + 999L) / 1000L).toInt()
                    tvError.text = activity.getString(R.string.security_lockout_format, sec)
                    tvError.visibility = View.VISIBLE
                    return@makeActionRow
                }
                val candidate = etPassword.text?.toString().orEmpty()
                if (store.verifyPassword(candidate)) {
                    etPassword.setText("")
                    dialog.dismiss()
                    onVerified()
                } else {
                    etPassword.setText("")
                    val waitMs = store.recordFailedAttempt()
                    tvError.text = if (waitMs > 0L) {
                        activity.getString(R.string.security_lockout_format, ((waitMs + 999L) / 1000L).toInt())
                    } else {
                        activity.getString(R.string.security_wrong_password)
                    }
                    tvError.visibility = View.VISIBLE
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
        patternView.onPatternComplete = { drawn ->
            val normalized = DoubleSecurityStore.normalizePattern(drawn)
            if (!DoubleSecurityStore.isValidPattern(normalized)) {
                tvError.text = activity.getString(R.string.security_pattern_too_short)
                tvError.visibility = View.VISIBLE
                patternView.showError()
            } else if (firstPattern == null) {
                firstPattern = normalized
                tvError.visibility = View.GONE
                tvSub.text = activity.getString(R.string.security_pattern_draw_confirm)
                patternView.clearPattern()
            } else if (firstPattern == normalized) {
                store.setPattern(normalized)
                dialog.dismiss()
                Toast.makeText(activity, R.string.security_pattern_saved_toast, Toast.LENGTH_SHORT).show()
                onSaved()
            } else {
                tvError.text = activity.getString(R.string.security_pattern_mismatch)
                tvError.visibility = View.VISIBLE
                firstPattern = null
                tvSub.text = activity.getString(R.string.security_pattern_draw_first)
                patternView.showError()
            }
        }

        root.addView(tvTitle)
        root.addView(tvSub)
        root.addView(patternView)
        root.addView(tvError)

        val cancelBtn = makeTextButton(activity, activity.getString(R.string.cancel_button), primary = false) {
            dialog.dismiss()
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

        patternView.onPatternComplete = { drawn ->
            val lockout = store.remainingLockoutMs()
            if (lockout > 0L) {
                val sec = ((lockout + 999L) / 1000L).toInt()
                tvError.text = activity.getString(R.string.security_lockout_format, sec)
                tvError.visibility = View.VISIBLE
                patternView.showError()
            } else if (store.verifyPattern(drawn)) {
                dialog.dismiss()
                onVerified()
            } else {
                val waitMs = store.recordFailedAttempt()
                tvError.text = if (waitMs > 0L) {
                    activity.getString(R.string.security_lockout_format, ((waitMs + 999L) / 1000L).toInt())
                } else {
                    activity.getString(R.string.security_wrong_pattern)
                }
                tvError.visibility = View.VISIBLE
                patternView.showError()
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
     */
    class SecurityLockController(
        private val activity: Activity,
        private val store: DoubleSecurityStore,
        private val overlayRoot: View,
        private val mainShell: View,
        private val onUnlocked: () -> Unit
    ) {
        private val ivIcon: ImageView = overlayRoot.findViewById(R.id.ivLockMethodIcon)
        private val tvStep: TextView = overlayRoot.findViewById(R.id.tvLockStepIndicator)
        private val tvPrompt: TextView = overlayRoot.findViewById(R.id.tvLockPrompt)
        private val tvError: TextView = overlayRoot.findViewById(R.id.tvLockError)
        private val btnBio: LinearLayout = overlayRoot.findViewById(R.id.btnLockBiometricTrigger)
        private val patternContainer: LinearLayout = overlayRoot.findViewById(R.id.lockPatternContainer)
        private val patternView: PatternLockView = overlayRoot.findViewById(R.id.lockPatternView)
        private val passwordContainer: LinearLayout = overlayRoot.findViewById(R.id.lockPasswordContainer)
        private val etPassword: EditText = overlayRoot.findViewById(R.id.etLockPassword)
        private val btnToggleVisibility: ImageButton = overlayRoot.findViewById(R.id.btnLockPasswordToggle)
        private val btnUnlockPassword: TextView = overlayRoot.findViewById(R.id.btnLockUnlockPassword)

        private var steps: List<LockMethod> = emptyList()
        private var currentStepIndex = 0
        private var passwordVisible = false
        private var lockoutTimer: CountDownTimer? = null
        private var bioSignal: CancellationSignal? = null

        init {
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
            steps = store.activeSteps()
            if (!store.isEnabled || steps.isEmpty()) {
                completeUnlock()
                return
            }
            currentStepIndex = 0
            overlayRoot.visibility = View.VISIBLE
            mainShell.visibility = View.INVISIBLE
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            renderCurrentStep()
            checkAndStartLockoutCountdown()
        }

        fun isShowing(): Boolean = overlayRoot.visibility == View.VISIBLE

        fun cancelTimers() {
            lockoutTimer?.cancel()
            lockoutTimer = null
            bioSignal?.cancel()
            bioSignal = null
        }

        private fun renderCurrentStep() {
            val method = steps.getOrNull(currentStepIndex) ?: return completeUnlock()
            tvError.visibility = View.GONE
            val methodLabel = when (method) {
                LockMethod.BIOMETRIC -> activity.getString(R.string.security_method_bio_title)
                LockMethod.PATTERN -> activity.getString(R.string.security_method_pattern_title)
                LockMethod.PASSWORD -> activity.getString(R.string.security_method_password_title)
            }
            tvStep.text = activity.getString(
                R.string.security_step_format,
                currentStepIndex + 1,
                steps.size,
                methodLabel
            )

            btnBio.visibility = View.GONE
            patternContainer.visibility = View.GONE
            passwordContainer.visibility = View.GONE

            when (method) {
                LockMethod.BIOMETRIC -> {
                    ivIcon.setImageResource(R.drawable.ic_fingerprint)
                    tvPrompt.setText(R.string.security_lock_prompt_bio)
                    btnBio.visibility = View.VISIBLE
                    if (store.remainingLockoutMs() == 0L) {
                        triggerBiometric()
                    }
                }
                LockMethod.PATTERN -> {
                    ivIcon.setImageResource(R.drawable.ic_pattern)
                    tvPrompt.setText(R.string.security_lock_prompt_pattern)
                    patternContainer.visibility = View.VISIBLE
                    patternView.clearPattern()
                }
                LockMethod.PASSWORD -> {
                    ivIcon.setImageResource(R.drawable.ic_lock)
                    tvPrompt.setText(R.string.security_lock_prompt_password)
                    passwordContainer.visibility = View.VISIBLE
                    etPassword.setText("")
                }
            }
        }

        private fun triggerBiometric() {
            if (store.remainingLockoutMs() > 0L) {
                checkAndStartLockoutCountdown()
                return
            }
            bioSignal?.cancel()
            bioSignal = BiometricAuthHelper.authenticate(
                activity = activity,
                title = activity.getString(R.string.double_security_title),
                subtitle = activity.getString(R.string.security_bio_prompt_subtitle),
                cancelLabel = activity.getString(R.string.security_bio_retry_later),
                onSuccess = { advanceStep() },
                onError = { msg -> showError(msg) },
                onCancel = { showError(activity.getString(R.string.security_bio_canceled)) }
            )
        }

        private fun verifyPatternInput(drawn: List<Int>) {
            if (store.remainingLockoutMs() > 0L) {
                checkAndStartLockoutCountdown()
                patternView.showError()
                return
            }
            if (store.verifyPattern(drawn)) {
                advanceStep()
            } else {
                patternView.showError()
                handleWrongAttempt(R.string.security_wrong_pattern)
            }
        }

        private fun verifyPasswordInput() {
            if (store.remainingLockoutMs() > 0L) {
                checkAndStartLockoutCountdown()
                return
            }
            val candidate = etPassword.text?.toString().orEmpty()
            if (store.verifyPassword(candidate)) {
                etPassword.setText("")
                advanceStep()
            } else {
                etPassword.setText("")
                handleWrongAttempt(R.string.security_wrong_password)
            }
        }

        private fun handleWrongAttempt(defaultMsgRes: Int) {
            val waitMs = store.recordFailedAttempt()
            if (waitMs > 0L) {
                checkAndStartLockoutCountdown()
            } else {
                showError(activity.getString(defaultMsgRes))
            }
        }

        private fun checkAndStartLockoutCountdown() {
            val remaining = store.remainingLockoutMs()
            lockoutTimer?.cancel()
            if (remaining <= 0L) {
                setInputsEnabled(true)
                return
            }
            setInputsEnabled(false)
            lockoutTimer = object : CountDownTimer(remaining, 1_000L) {
                override fun onTick(millisUntilFinished: Long) {
                    val sec = ((millisUntilFinished + 999L) / 1000L).toInt()
                    showError(activity.getString(R.string.security_lockout_format, sec))
                }

                override fun onFinish() {
                    setInputsEnabled(true)
                    tvError.visibility = View.GONE
                }
            }.start()
        }

        private fun setInputsEnabled(enabled: Boolean) {
            btnBio.isEnabled = enabled
            btnBio.alpha = if (enabled) 1f else 0.45f
            patternView.isEnabled = enabled
            patternView.alpha = if (enabled) 1f else 0.45f
            etPassword.isEnabled = enabled
            btnUnlockPassword.isEnabled = enabled
            btnUnlockPassword.alpha = if (enabled) 1f else 0.45f
        }

        private fun showError(msg: String) {
            tvError.text = msg
            tvError.visibility = View.VISIBLE
        }

        private fun advanceStep() {
            currentStepIndex++
            if (currentStepIndex >= steps.size) {
                store.resetFailedAttempts()
                completeUnlock()
            } else {
                renderCurrentStep()
            }
        }

        private fun completeUnlock() {
            cancelTimers()
            overlayRoot.visibility = View.GONE
            mainShell.visibility = View.VISIBLE
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onUnlocked()
        }
    }
}
