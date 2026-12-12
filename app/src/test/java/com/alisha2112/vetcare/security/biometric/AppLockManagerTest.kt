package com.alisha2112.vetcare.security.biometric

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.alisha2112.vetcare.data.auth.AuthTokens
import com.alisha2112.vetcare.data.auth.SessionManager
import com.alisha2112.vetcare.data.auth.SessionReadResult
import com.alisha2112.vetcare.data.auth.SessionStorage
import com.alisha2112.vetcare.data.auth.StoredSession
import com.alisha2112.vetcare.data.auth.UserProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private class MemoryStorage : SessionStorage {
    var stored: StoredSession? = null
    override suspend fun read(): SessionReadResult =
        stored?.let { SessionReadResult.Restored(it) } ?: SessionReadResult.Empty
    override suspend fun save(session: StoredSession) { stored = session }
    override suspend fun clear() { stored = null }
}

class AppLockManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var scope: CoroutineScope
    private lateinit var settings: BiometricSettingsRepository
    private val storage = MemoryStorage()

    private val userA = UserProfile(id = 1, username = "user_a")
    private val userB = UserProfile(id = 2, username = "user_b")
    private val tokens = AuthTokens("access", "refresh")

    @Before
    fun setUp() {
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        settings = BiometricSettingsRepository(
            PreferenceDataStoreFactory.create(
                scope = scope,
                produceFile = { File(tempFolder.root, "lock.preferences_pb") }
            )
        )
    }

    @After
    fun tearDown() = scope.cancel()

    /** Новий SessionManager над тим самим сховищем — перезапуск процесу. */
    private suspend fun restarted(): Pair<SessionManager, AppLockManager> {
        val manager = SessionManager(storage).also { it.restore() }
        return manager to AppLockManager(manager, settings)
    }

    @Test
    fun restoredSessionWithProtectionIsLockedUntilUnlocked() = runBlocking {
        val loginId = SessionManager(storage).startSession(userA, tokens, rememberMe = true).loginId
        settings.setEnabled(userA.id, true)

        val (_, lock) = restarted()
        assertEquals(AppLockState.Locked(loginId, userA.id), lock.state.first())

        assertFalse(lock.unlock("other-login"))
        assertTrue(lock.state.first() is AppLockState.Locked)

        assertTrue(lock.unlock(loginId))
        assertEquals(AppLockState.Unlocked(loginId), lock.state.first())
    }

    @Test
    fun passwordLoginAndDisabledSettingDoNotLock() = runBlocking {
        settings.setEnabled(userA.id, true)
        val manager = SessionManager(storage)
        val fresh = manager.startSession(userA, tokens, rememberMe = true)
        // Щойно введений пароль — повторна перевірка не потрібна.
        assertEquals(AppLockState.Unlocked(fresh.loginId), AppLockManager(manager, settings).state.first())

        settings.setEnabled(userA.id, false)
        val (restoredManager, lock) = restarted()
        val loginId = (restoredManager.state.value as com.alisha2112.vetcare.data.auth.SessionState.Authenticated).loginId
        assertEquals(AppLockState.Unlocked(loginId), lock.state.first())
    }

    @Test
    fun settingIsIsolatedPerAccount() = runBlocking {
        settings.setEnabled(userA.id, true)
        SessionManager(storage).startSession(userB, tokens, rememberMe = true)

        val (_, lock) = restarted()
        assertTrue(lock.state.first() is AppLockState.Unlocked)
        assertTrue(settings.enabled(userA.id).first())
        assertFalse(settings.enabled(userB.id).first())
    }

    @Test
    fun logoutRemovesLockAndOldUnlockDoesNotApply() = runBlocking {
        val loginId = SessionManager(storage).startSession(userA, tokens, rememberMe = true).loginId
        settings.setEnabled(userA.id, true)
        val (manager, lock) = restarted()
        assertTrue(lock.state.first() is AppLockState.Locked)

        manager.logout()
        assertEquals(AppLockState.Unlocked(null), lock.state.first())
        assertFalse(lock.unlock(loginId))
    }

    @Test
    fun enablingProtectionInOpenSessionDoesNotLockIt() = runBlocking {
        SessionManager(storage).startSession(userA, tokens, rememberMe = true)
        val (manager, lock) = restarted()
        val loginId = (manager.state.value as com.alisha2112.vetcare.data.auth.SessionState.Authenticated).loginId
        assertEquals(AppLockState.Unlocked(loginId), lock.state.first())

        settings.setEnabled(userA.id, true)
        assertEquals(AppLockState.Unlocked(loginId), lock.state.first())
        // Наступний запуск процесу вже потребує перевірки.
        assertTrue(restarted().second.state.first() is AppLockState.Locked)
    }
}
