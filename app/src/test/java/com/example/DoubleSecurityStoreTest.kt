package com.example

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DoubleSecurityStoreTest {

    private lateinit var context: Context
    private var fakeNowMs: Long = 1_000_000L
    private lateinit var store: DoubleSecurityStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(DoubleSecurityStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        fakeNowMs = 1_000_000L
        store = DoubleSecurityStore(context) { fakeNowMs }
    }

    @Test
    fun `password is stored hashed with salt and not in plaintext`() {
        val secret = "Med1aDoc99"
        assertTrue(store.setPassword(secret))
        assertTrue(store.isPasswordEnabled())
        assertTrue(store.verifyPassword(secret))
        assertFalse(store.verifyPassword("Med1aDoc98"))
        assertFalse(store.verifyPassword("med1adoc99"))

        val rawValues = context
            .getSharedPreferences(DoubleSecurityStore.PREFS_NAME, Context.MODE_PRIVATE)
            .all
            .values
            .map { it.toString() }
        assertTrue("Password must never be stored in plaintext", rawValues.none { it.contains(secret) })
    }

    @Test
    fun `short password and short pattern are rejected`() {
        assertFalse(store.setPassword("ab1"))
        assertFalse(store.isPasswordEnabled())

        assertFalse(store.setPattern(listOf(0, 1, 2)))
        assertFalse(store.isPatternEnabled())
    }

    @Test
    fun `pattern normalizes collinear intermediate nodes and verifies`() {
        // 0 -> 2 deve incluir 1; 2 -> 8 deve incluir 5.
        val normalized = DoubleSecurityStore.normalizePattern(listOf(0, 2, 8))
        assertEquals(listOf(0, 1, 2, 5, 8), normalized)

        assertTrue(store.setPattern(listOf(0, 2, 8)))
        assertTrue(store.isPatternEnabled())
        assertTrue(store.verifyPattern(listOf(0, 1, 2, 5, 8)))
        assertTrue(store.verifyPattern(listOf(0, 2, 8)))
        assertFalse(store.verifyPattern(listOf(0, 1, 2, 4, 8)))
    }

    @Test
    fun `active steps follow fixed order and control launch lock`() {
        assertFalse(store.shouldLockOnLaunch())
        assertTrue(store.activeSteps().isEmpty())

        store.setPassword("Abc123")
        store.isBiometricEnabled = true
        store.setPattern(listOf(0, 3, 6, 7))
        assertFalse("Must not lock when master switch is off", store.shouldLockOnLaunch())

        store.isEnabled = true
        assertTrue(store.shouldLockOnLaunch())
        assertEquals(
            listOf(
                DoubleSecurityStore.LockMethod.BIOMETRIC,
                DoubleSecurityStore.LockMethod.PATTERN,
                DoubleSecurityStore.LockMethod.PASSWORD
            ),
            store.activeSteps()
        )

        store.clearPassword()
        store.clearPattern()
        store.disableBiometric()
        assertFalse("Master switch must turn off when last method is removed", store.shouldLockOnLaunch())
    }

    @Test
    fun `escalating lockout triggers after five failures and resets on success`() {
        // 4 primeiras falhas decrementam tentativas restantes
        assertEquals(5, store.remainingAttemptsBeforeLockout())
        assertEquals(0L, store.recordFailedAttempt())
        assertEquals(4, store.remainingAttemptsBeforeLockout())
        repeat(3) {
            assertEquals(0L, store.recordFailedAttempt())
            assertEquals(0L, store.remainingLockoutMs())
        }
        assertEquals(1, store.remainingAttemptsBeforeLockout())

        // 5ª falha: 30s
        assertEquals(30_000L, store.recordFailedAttempt())
        assertEquals(30_000L, store.remainingLockoutMs())
        assertEquals(30_000L, store.lastLockoutDurationMs())
        assertEquals(0, store.remainingAttemptsBeforeLockout())

        fakeNowMs += 10_000L
        assertEquals(20_000L, store.remainingLockoutMs())

        // 6ª falha: 60s
        assertEquals(60_000L, store.recordFailedAttempt())
        assertEquals(60_000L, store.remainingLockoutMs())
        assertEquals(60_000L, store.lastLockoutDurationMs())

        // Sucesso zera tentativas e espera
        store.resetFailedAttempts()
        assertEquals(0, store.failedAttempts())
        assertEquals(0L, store.remainingLockoutMs())
        assertEquals(5, store.remainingAttemptsBeforeLockout())
    }

    @Test
    fun `activity main layout includes selector, loading and live padlock views`() {
        val root = LayoutInflater.from(context).inflate(R.layout.activity_main, null, false)
        assertNotNull("Expected btnDoubleSecurity in activity_main.xml", root.findViewById<View>(R.id.btnDoubleSecurity))
        assertNotNull("Expected securityLockOverlay in activity_main.xml", root.findViewById<View>(R.id.securityLockOverlay))
        assertNotNull("Expected lockPatternView in activity_main.xml", root.findViewById<View>(R.id.lockPatternView))
        assertNotNull("Expected etLockPassword in activity_main.xml", root.findViewById<View>(R.id.etLockPassword))
        assertNotNull("Expected btnLockBiometricTrigger in activity_main.xml", root.findViewById<View>(R.id.btnLockBiometricTrigger))

        // Novos componentes: seletor livre de métodos ativos, carregamento pós-acerto, feedback instantâneo e cadeado animado ao vivo
        assertNotNull("Expected lockMethodSelectorScroll", root.findViewById<View>(R.id.lockMethodSelectorScroll))
        assertNotNull("Expected tabLockBio", root.findViewById<View>(R.id.tabLockBio))
        assertNotNull("Expected tabLockPattern", root.findViewById<View>(R.id.tabLockPattern))
        assertNotNull("Expected tabLockPassword", root.findViewById<View>(R.id.tabLockPassword))
        assertNotNull("Expected lockBioContainer", root.findViewById<View>(R.id.lockBioContainer))
        assertNotNull("Expected tvLockBioProfilesHint", root.findViewById<View>(R.id.tvLockBioProfilesHint))
        assertNotNull("Expected lockVerifyingRow", root.findViewById<View>(R.id.lockVerifyingRow))
        assertNotNull("Expected lockoutCardContainer", root.findViewById<View>(R.id.lockoutCardContainer))
        assertNotNull("Expected lockoutPadlockView", root.findViewById<AnimatedPadlockView>(R.id.lockoutPadlockView))
        assertNotNull("Expected tvLockoutTimer", root.findViewById<View>(R.id.tvLockoutTimer))
        assertNotNull("Expected lockSuccessContainer", root.findViewById<View>(R.id.lockSuccessContainer))
        assertNotNull("Expected lockSuccessProgress", root.findViewById<View>(R.id.lockSuccessProgress))
    }

    @Test
    fun `multiple biometric profiles can be added deduped and removed`() {
        assertTrue(store.getBiometricProfiles().isEmpty())
        val p1 = store.addBiometricProfile("Indicador direito")
        val p2 = store.addBiometricProfile("Polegar esquerdo")
        val dup = store.addBiometricProfile("indicador direito")

        assertNotNull(p1)
        assertNotNull(p2)
        assertEquals(p1?.id, dup?.id)
        assertTrue(store.isBiometricEnabled)
        assertEquals(2, store.getBiometricProfiles().size)

        store.removeBiometricProfile(p1!!.id)
        assertEquals(1, store.getBiometricProfiles().size)
        assertTrue("Biometric must stay enabled while another profile remains", store.isBiometricEnabled)

        store.removeBiometricProfile(p2!!.id)
        assertTrue(store.getBiometricProfiles().isEmpty())
        assertFalse("Biometric must turn off when last profile is removed", store.isBiometricEnabled)
    }
}
