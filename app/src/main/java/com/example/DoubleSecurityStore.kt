package com.example

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import org.json.JSONArray
import org.json.JSONObject

/**
 * Armazenamento local seguro para o recurso **Segurança dobrada** (bloqueio somente na abertura do app).
 * - Nunca persiste senhas ou padrões em texto puro: usa PBKDF2 com salt aleatório de 16 bytes por credencial.
 * - Verifica credenciais em tempo constante ([MessageDigest.isEqual]).
 * - Aplica bloqueio temporário progressivo após 5 tentativas consecutivas incorretas.
 * - O arquivo `mediadoc_security_prefs` é excluído do backup em nuvem/transferência.
 */
internal class DoubleSecurityStore(
    context: Context,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {

    enum class LockMethod {
        BIOMETRIC,
        PATTERN,
        PASSWORD
    }

    data class BiometricProfile(
        val id: String,
        val label: String,
        val addedAtMs: Long
    )

    private data class DerivedCredential(
        val algorithm: String,
        val iterations: Int,
        val salt: ByteArray,
        val hash: ByteArray
    )

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val secureRandom = SecureRandom()

    var isEnabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        }

    var isBiometricEnabled: Boolean
        get() = prefs.getBoolean(KEY_BIOMETRIC_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_BIOMETRIC_ENABLED, value).apply()
        }

    fun hasPasswordConfigured(): Boolean {
        return !prefs.getString(KEY_PASSWORD_HASH, null).isNullOrBlank() &&
            !prefs.getString(KEY_PASSWORD_SALT, null).isNullOrBlank()
    }

    fun isPasswordEnabled(): Boolean {
        return prefs.getBoolean(KEY_PASSWORD_ENABLED, false) && hasPasswordConfigured()
    }

    fun hasPatternConfigured(): Boolean {
        return !prefs.getString(KEY_PATTERN_HASH, null).isNullOrBlank() &&
            !prefs.getString(KEY_PATTERN_SALT, null).isNullOrBlank()
    }

    fun isPatternEnabled(): Boolean {
        return prefs.getBoolean(KEY_PATTERN_ENABLED, false) && hasPatternConfigured()
    }

    /**
     * Lista ordenada de etapas exigidas na abertura do app quando a Segurança dobrada está ativa.
     */
    fun activeSteps(): List<LockMethod> {
        return buildList {
            if (isBiometricEnabled) add(LockMethod.BIOMETRIC)
            if (isPatternEnabled()) add(LockMethod.PATTERN)
            if (isPasswordEnabled()) add(LockMethod.PASSWORD)
        }
    }

    fun shouldLockOnLaunch(): Boolean {
        return isEnabled && activeSteps().isNotEmpty()
    }

    fun setPassword(password: String): Boolean {
        if (!isValidPassword(password)) return false
        val derived = deriveHash(password.toCharArray())
        prefs.edit()
            .putString(KEY_PASSWORD_ALGO, derived.algorithm)
            .putInt(KEY_PASSWORD_ITERS, derived.iterations)
            .putString(KEY_PASSWORD_SALT, encode(derived.salt))
            .putString(KEY_PASSWORD_HASH, encode(derived.hash))
            .putBoolean(KEY_PASSWORD_ENABLED, true)
            .apply()
        return true
    }

    fun clearPassword() {
        prefs.edit()
            .remove(KEY_PASSWORD_ALGO)
            .remove(KEY_PASSWORD_ITERS)
            .remove(KEY_PASSWORD_SALT)
            .remove(KEY_PASSWORD_HASH)
            .putBoolean(KEY_PASSWORD_ENABLED, false)
            .apply()
        ensureMasterConsistency()
    }

    fun verifyPassword(candidate: String): Boolean {
        if (!hasPasswordConfigured()) return false
        val algo = prefs.getString(KEY_PASSWORD_ALGO, null) ?: return false
        val iters = prefs.getInt(KEY_PASSWORD_ITERS, DEFAULT_ITERATIONS)
        val salt = decode(prefs.getString(KEY_PASSWORD_SALT, null)) ?: return false
        val expectedHash = decode(prefs.getString(KEY_PASSWORD_HASH, null)) ?: return false
        val computed = computeHash(candidate.toCharArray(), salt, iters, algo) ?: return false
        return MessageDigest.isEqual(expectedHash, computed)
    }

    fun setPattern(nodes: List<Int>): Boolean {
        val normalized = normalizePattern(nodes)
        if (!isValidPattern(normalized)) return false
        val encodedPattern = normalized.joinToString(separator = "-")
        val derived = deriveHash(encodedPattern.toCharArray())
        prefs.edit()
            .putString(KEY_PATTERN_ALGO, derived.algorithm)
            .putInt(KEY_PATTERN_ITERS, derived.iterations)
            .putString(KEY_PATTERN_SALT, encode(derived.salt))
            .putString(KEY_PATTERN_HASH, encode(derived.hash))
            .putBoolean(KEY_PATTERN_ENABLED, true)
            .apply()
        return true
    }

    fun clearPattern() {
        prefs.edit()
            .remove(KEY_PATTERN_ALGO)
            .remove(KEY_PATTERN_ITERS)
            .remove(KEY_PATTERN_SALT)
            .remove(KEY_PATTERN_HASH)
            .putBoolean(KEY_PATTERN_ENABLED, false)
            .apply()
        ensureMasterConsistency()
    }

    fun verifyPattern(candidateNodes: List<Int>): Boolean {
        if (!hasPatternConfigured()) return false
        val normalized = normalizePattern(candidateNodes)
        if (!isValidPattern(normalized)) return false
        val algo = prefs.getString(KEY_PATTERN_ALGO, null) ?: return false
        val iters = prefs.getInt(KEY_PATTERN_ITERS, DEFAULT_ITERATIONS)
        val salt = decode(prefs.getString(KEY_PATTERN_SALT, null)) ?: return false
        val expectedHash = decode(prefs.getString(KEY_PATTERN_HASH, null)) ?: return false
        val candidateChars = normalized.joinToString(separator = "-").toCharArray()
        val computed = computeHash(candidateChars, salt, iters, algo) ?: return false
        return MessageDigest.isEqual(expectedHash, computed)
    }

    fun getBiometricProfiles(): List<BiometricProfile> {
        val raw = prefs.getString(KEY_BIOMETRIC_PROFILES, null)
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val label = obj.optString("label").trim()
                    val addedAt = obj.optLong("addedAtMs", 0L)
                    if (id.isNotEmpty() && label.isNotEmpty()) {
                        add(BiometricProfile(id = id, label = label, addedAtMs = addedAt))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun addBiometricProfile(label: String): BiometricProfile? {
        val cleaned = label.trim().take(MAX_BIO_LABEL_LENGTH)
        if (cleaned.isEmpty()) return null
        val current = getBiometricProfiles().toMutableList()
        if (current.size >= MAX_BIO_PROFILES) return null
        val existing = current.firstOrNull { it.label.equals(cleaned, ignoreCase = true) }
        if (existing != null) {
            isBiometricEnabled = true
            return existing
        }
        val idBytes = ByteArray(8).also { secureRandom.nextBytes(it) }
        val profile = BiometricProfile(
            id = idBytes.joinToString("") { "%02x".format(it) },
            label = cleaned,
            addedAtMs = nowMs()
        )
        current.add(profile)
        saveBiometricProfiles(current)
        isBiometricEnabled = true
        return profile
    }

    fun removeBiometricProfile(id: String) {
        val current = getBiometricProfiles()
        val updated = current.filterNot { it.id == id }
        saveBiometricProfiles(updated)
        if (updated.isEmpty()) {
            disableBiometric()
        }
    }

    private fun saveBiometricProfiles(profiles: List<BiometricProfile>) {
        val array = JSONArray()
        profiles.forEach { profile ->
            array.put(
                JSONObject()
                    .put("id", profile.id)
                    .put("label", profile.label)
                    .put("addedAtMs", profile.addedAtMs)
            )
        }
        prefs.edit().putString(KEY_BIOMETRIC_PROFILES, array.toString()).apply()
    }

    fun disableBiometric() {
        prefs.edit()
            .putBoolean(KEY_BIOMETRIC_ENABLED, false)
            .remove(KEY_BIOMETRIC_PROFILES)
            .apply()
        ensureMasterConsistency()
    }

    fun disableAllAndReset() {
        prefs.edit()
            .clear()
            .apply()
    }

    private fun ensureMasterConsistency() {
        if (activeSteps().isEmpty()) {
            isEnabled = false
        }
    }

    fun remainingLockoutMs(): Long {
        val until = prefs.getLong(KEY_LOCKOUT_UNTIL_MS, 0L)
        val remaining = until - nowMs()
        return if (remaining > 0L) remaining else 0L
    }

    fun failedAttempts(): Int = prefs.getInt(KEY_FAILED_ATTEMPTS, 0)

    fun lastLockoutDurationMs(): Long {
        val saved = prefs.getLong(KEY_LOCKOUT_DURATION_MS, 0L)
        return if (saved > 0L) saved else BASE_LOCKOUT_MS
    }

    fun remainingAttemptsBeforeLockout(): Int {
        return (MAX_ATTEMPTS_BEFORE_LOCKOUT - failedAttempts()).coerceAtLeast(0)
    }

    /**
     * Registra uma tentativa incorreta e aplica espera progressiva a partir de 5 erros seguidos.
     * Retorna os milissegundos de bloqueio aplicados (0 se ainda não bloqueou).
     */
    fun recordFailedAttempt(): Long {
        val attempts = prefs.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
        var lockoutMs = 0L
        if (attempts >= MAX_ATTEMPTS_BEFORE_LOCKOUT) {
            val tier = (attempts - MAX_ATTEMPTS_BEFORE_LOCKOUT).coerceAtLeast(0).coerceAtMost(4)
            lockoutMs = (BASE_LOCKOUT_MS shl tier).coerceAtMost(MAX_LOCKOUT_MS)
        }
        val editor = prefs.edit().putInt(KEY_FAILED_ATTEMPTS, attempts)
        if (lockoutMs > 0L) {
            editor.putLong(KEY_LOCKOUT_UNTIL_MS, nowMs() + lockoutMs)
            editor.putLong(KEY_LOCKOUT_DURATION_MS, lockoutMs)
        }
        editor.apply()
        return lockoutMs
    }

    fun resetFailedAttempts() {
        prefs.edit()
            .putInt(KEY_FAILED_ATTEMPTS, 0)
            .remove(KEY_LOCKOUT_UNTIL_MS)
            .remove(KEY_LOCKOUT_DURATION_MS)
            .apply()
    }

    private fun deriveHash(secret: CharArray): DerivedCredential {
        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val primaryAlgo = preferredPbkdf2Algorithm()
        return try {
            val primaryHash = computeHash(secret.copyOf(), salt, DEFAULT_ITERATIONS, primaryAlgo)
            val (usedAlgo, hash) = if (primaryHash != null) {
                primaryAlgo to primaryHash
            } else {
                val fallbackHash = computeHash(secret.copyOf(), salt, DEFAULT_ITERATIONS, ALGO_FALLBACK)
                    ?: error("Algoritmo PBKDF2 indisponível")
                ALGO_FALLBACK to fallbackHash
            }
            DerivedCredential(
                algorithm = usedAlgo,
                iterations = DEFAULT_ITERATIONS,
                salt = salt,
                hash = hash
            )
        } finally {
            secret.fill('\u0000')
        }
    }

    private fun preferredPbkdf2Algorithm(): String {
        return try {
            SecretKeyFactory.getInstance(ALGO_PRIMARY)
            ALGO_PRIMARY
        } catch (_: NoSuchAlgorithmException) {
            ALGO_FALLBACK
        }
    }

    private fun computeHash(
        secret: CharArray,
        salt: ByteArray,
        iterations: Int,
        algorithm: String
    ): ByteArray? {
        return try {
            val spec = PBEKeySpec(secret, salt, iterations, KEY_LENGTH_BITS)
            try {
                SecretKeyFactory.getInstance(algorithm).generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        } catch (_: Exception) {
            null
        } finally {
            secret.fill('\u0000')
        }
    }

    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun decode(raw: String?): ByteArray? {
        if (raw.isNullOrBlank()) return null
        return runCatching { Base64.decode(raw, Base64.NO_WRAP) }.getOrNull()
    }

    companion object {
        const val PREFS_NAME = "mediadoc_security_prefs"
        private const val KEY_ENABLED = "double_security_enabled"
        private const val KEY_BIOMETRIC_ENABLED = "biometric_enabled"
        private const val KEY_BIOMETRIC_PROFILES = "biometric_profiles"
        private const val MAX_BIO_PROFILES = 10
        private const val MAX_BIO_LABEL_LENGTH = 36
        private const val KEY_PASSWORD_ENABLED = "password_enabled"
        private const val KEY_PASSWORD_ALGO = "password_algo"
        private const val KEY_PASSWORD_ITERS = "password_iters"
        private const val KEY_PASSWORD_SALT = "password_salt"
        private const val KEY_PASSWORD_HASH = "password_hash"
        private const val KEY_PATTERN_ENABLED = "pattern_enabled"
        private const val KEY_PATTERN_ALGO = "pattern_algo"
        private const val KEY_PATTERN_ITERS = "pattern_iters"
        private const val KEY_PATTERN_SALT = "pattern_salt"
        private const val KEY_PATTERN_HASH = "pattern_hash"
        private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
        private const val KEY_LOCKOUT_UNTIL_MS = "lockout_until_ms"
        private const val KEY_LOCKOUT_DURATION_MS = "lockout_duration_ms"

        private const val ALGO_PRIMARY = "PBKDF2WithHmacSHA256"
        private const val ALGO_FALLBACK = "PBKDF2WithHmacSHA1"
        private const val SALT_BYTES = 16
        private const val KEY_LENGTH_BITS = 256
        private const val DEFAULT_ITERATIONS = 100_000

        const val MIN_PASSWORD_LENGTH = 4
        const val MIN_PATTERN_NODES = 4
        const val MAX_ATTEMPTS_BEFORE_LOCKOUT = 5
        const val BASE_LOCKOUT_MS = 30_000L
        const val MAX_LOCKOUT_MS = 300_000L

        fun isValidPassword(password: String): Boolean = password.length >= MIN_PASSWORD_LENGTH

        fun isValidPattern(nodes: List<Int>): Boolean {
            return nodes.size >= MIN_PATTERN_NODES &&
                nodes.all { it in 0..8 } &&
                nodes.toSet().size == nodes.size
        }

        /**
         * Preenche nós intermediários colineares (ex.: 0→2 inclui 1, 0→8 inclui 4) e remove duplicatas,
         * seguindo o mesmo comportamento do padrão de desbloqueio do Android.
         */
        fun normalizePattern(rawNodes: List<Int>): List<Int> {
            val result = mutableListOf<Int>()
            for (node in rawNodes) {
                if (node !in 0..8) continue
                if (result.isEmpty()) {
                    result.add(node)
                    continue
                }
                val last = result.last()
                if (node == last || node in result) continue
                val mid = intermediateNode(last, node)
                if (mid != null && mid !in result) {
                    result.add(mid)
                }
                result.add(node)
            }
            return result
        }

        fun intermediateNode(a: Int, b: Int): Int? {
            if (a !in 0..8 || b !in 0..8 || a == b) return null
            val r1 = a / 3
            val c1 = a % 3
            val r2 = b / 3
            val c2 = b % 3
            val dr = r2 - r1
            val dc = c2 - c1
            return if (dr % 2 == 0 && dc % 2 == 0) {
                val mr = r1 + dr / 2
                val mc = c1 + dc / 2
                mr * 3 + mc
            } else {
                null
            }
        }
    }
}
