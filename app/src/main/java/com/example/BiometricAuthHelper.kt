package com.example

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * Integração nativa com biometria do sistema (sem dependências extras):
 * - Android 10+ (API 29+): `BiometricManager` + `BiometricPrompt`
 * - Android 9 (API 28): `BiometricPrompt` (verificando recurso de digital via `PackageManager`)
 * - Android 7–8.1 (API 24–27): reporta indisponível no SDK 37 (onde `FingerprintManager` foi removido), mantendo senha e padrão ativos.
 */
internal object BiometricAuthHelper {

    enum class Availability {
        AVAILABLE,
        NO_HARDWARE,
        NOT_ENROLLED,
        UNAVAILABLE
    }

    fun checkAvailability(activity: Activity): Availability {
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                val manager = activity.getSystemService(BiometricManager::class.java)
                    ?: return Availability.UNAVAILABLE
                val status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    manager.canAuthenticate(
                        BiometricManager.Authenticators.BIOMETRIC_STRONG or
                            BiometricManager.Authenticators.BIOMETRIC_WEAK
                    )
                } else {
                    @Suppress("DEPRECATION")
                    manager.canAuthenticate()
                }
                when (status) {
                    BiometricManager.BIOMETRIC_SUCCESS -> Availability.AVAILABLE
                    BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> Availability.NOT_ENROLLED
                    BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> Availability.NO_HARDWARE
                    else -> Availability.UNAVAILABLE
                }
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> {
                val pm = activity.packageManager
                if (pm.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)) {
                    Availability.AVAILABLE
                } else {
                    Availability.NO_HARDWARE
                }
            }
            else -> Availability.NO_HARDWARE
        }
    }

    fun authenticate(
        activity: Activity,
        title: CharSequence,
        subtitle: CharSequence,
        cancelLabel: CharSequence,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
        onCancel: () -> Unit
    ): CancellationSignal {
        val signal = CancellationSignal()
        val availability = checkAvailability(activity)
        if (availability != Availability.AVAILABLE) {
            onError(
                activity.getString(
                    when (availability) {
                        Availability.NOT_ENROLLED -> R.string.security_bio_not_enrolled
                        Availability.NO_HARDWARE -> R.string.security_bio_no_hardware
                        else -> R.string.security_bio_unavailable
                    }
                )
            )
            return signal
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val executor = ContextCompat.getMainExecutor(activity)
            val builder = BiometricPrompt.Builder(activity)
                .setTitle(title)
                .setSubtitle(subtitle)
                .setNegativeButton(cancelLabel, executor) { _, _ -> onCancel() }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.BIOMETRIC_WEAK
                )
            }

            runCatching {
                builder.build().authenticate(
                    signal,
                    executor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                            onSuccess()
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                            if (errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED ||
                                errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                            ) {
                                onCancel()
                            } else {
                                onError(errString?.toString().orEmpty().ifBlank {
                                    activity.getString(R.string.security_bio_unavailable)
                                })
                            }
                        }

                        override fun onAuthenticationFailed() {
                            // O próprio BiometricPrompt mantém a tentativa aberta e dá feedback visual
                        }
                    }
                )
            }.onFailure {
                onError(activity.getString(R.string.security_bio_unavailable))
            }
        } else {
            onError(activity.getString(R.string.security_bio_no_hardware))
        }
        return signal
    }

    /**
     * Abre diretamente a tela nativa do Android para cadastrar uma nova digital ou biometria facial.
     * Por segurança do próprio sistema operacional, apps de terceiros não armazenam biometrias brutas.
     */
    fun openBiometricEnrollment(activity: Activity): Boolean {
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(
                    Intent(Settings.ACTION_BIOMETRIC_ENROLL).apply {
                        putExtra(
                            Settings.EXTRA_BIOMETRIC_AUTHENTICATORS_ALLOWED,
                            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                                BiometricManager.Authenticators.BIOMETRIC_WEAK
                        )
                    }
                )
            }
            add(Intent(Settings.ACTION_SECURITY_SETTINGS))
            add(Intent(Settings.ACTION_SETTINGS))
        }
        for (intent in candidates) {
            try {
                activity.startActivity(intent)
                return true
            } catch (_: ActivityNotFoundException) {
                // Tenta a próxima tela do sistema
            } catch (_: SecurityException) {
                // Fallback para configurações gerais
            }
        }
        return false
    }
}
