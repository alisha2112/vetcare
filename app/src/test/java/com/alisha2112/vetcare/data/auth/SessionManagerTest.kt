package com.alisha2112.vetcare.data.auth

import org.junit.Assert.fail
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.alisha2112.vetcare.security.AesGcmTokenCipher
import com.alisha2112.vetcare.security.SoftwareKeyProvider
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import java.io.IOException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var scope: CoroutineScope
    private lateinit var file: File
    private lateinit var dataStore: FlakyDataStore
    private lateinit var keyProvider: SoftwareKeyProvider
    private lateinit var storage: DataStoreSessionStorage

    private val userA = UserProfile(id = 1, username = "user_a", firstName = "Анна")
    private val userB = UserProfile(id = 2, username = "user_b")
    private val tokensA = AuthTokens("access-A-1", "refresh-A-1")
    private val tokensB = AuthTokens("access-B-1", "refresh-B-1")

    @Before
    fun setUp() {
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        file = File(tempFolder.root, "vetcare_session.preferences_pb")
        dataStore = FlakyDataStore(
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
        )
        keyProvider = SoftwareKeyProvider()
        storage = DataStoreSessionStorage(
            dataStore,
            AesGcmTokenCipher(keyProvider, "vetcare:session:v1"),
            keyProvider,
            Json { ignoreUnknownKeys = true }
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    /** Новий SessionManager над тим самим сховищем імітує перезапуск процесу. */
    private suspend fun restartedManager(): SessionManager =
        SessionManager(storage).also { it.restore() }

    private fun fileText(): String = if (file.exists()) file.readText(Charsets.ISO_8859_1) else ""

    @Test
    fun rememberedSessionIsRestoredEncryptedWithSameLoginId() = runTest {
        val manager = SessionManager(storage)
        val started = manager.startSession(userA, tokensA, rememberMe = true)

        val restored = restartedManager()
        val state = restored.state.value as SessionState.Authenticated

        assertEquals(started.loginId, state.loginId)
        assertEquals(userA, state.user)
        assertTrue(state.rememberMe)
        assertEquals("access-A-1", restored.snapshot()?.accessToken)
        assertEquals("refresh-A-1", restored.refreshTokenFor(state.loginId))

        val raw = fileText()
        assertTrue(raw.isNotEmpty())
        listOf("access-A-1", "refresh-A-1", "user_a", "Анна").forEach {
            assertFalse("Відкриті дані у файлі: $it", raw.contains(it))
        }
    }

    @Test
    fun loginWithoutRememberIsMemoryOnlyAndClearsPreviousSession() = runTest {
        val manager = SessionManager(storage)
        val first = manager.startSession(userA, tokensA, rememberMe = true)
        val second = manager.startSession(userB, tokensB, rememberMe = false)

        assertNotEquals(first.loginId, second.loginId)
        assertEquals(2L, (manager.state.value as SessionState.Authenticated).userId)
        assertEquals(SessionReadResult.Empty, storage.read())

        val restored = restartedManager()
        assertEquals(SessionState.Unauthenticated(), restored.state.value)
        assertNull(restored.snapshot())
    }

    @Test
    fun tokenPairIsUpdatedAtomicallyAndPersisted() = runTest {
        val manager = SessionManager(storage)
        val session = manager.startSession(userA, tokensA, rememberMe = true)

        val snapshot = manager.updateTokens(session.loginId, AuthTokens("access-A-2", "refresh-A-2"))
        assertEquals("access-A-2", snapshot?.accessToken)

        val restored = restartedManager()
        assertEquals("access-A-2", restored.snapshot()?.accessToken)
        assertEquals("refresh-A-2", restored.refreshTokenFor(session.loginId))
        assertEquals(session.loginId, restored.snapshot()?.loginId)
    }

    @Test
    fun logoutClearsMemoryAndStorage() = runTest {
        val manager = SessionManager(storage)
        manager.startSession(userA, tokensA, rememberMe = true)

        assertTrue(manager.logout())

        assertNull(manager.snapshot())
        assertEquals(
            SessionState.Unauthenticated(SessionState.Unauthenticated.Reason.LOGGED_OUT),
            manager.state.value
        )
        assertEquals(SessionReadResult.Empty, storage.read())
        assertFalse(fileText().contains("v1:"))
    }

    @Test
    fun corruptedStoredSessionEndsRestoreSafely() = runTest {
        dataStore.edit { it[stringPreferencesKey("session_v1")] = "v1:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" }

        val manager = restartedManager()

        assertEquals(
            SessionState.Unauthenticated(SessionState.Unauthenticated.Reason.RESTORE_FAILED),
            manager.state.value
        )
        assertNull(manager.snapshot())
        assertEquals(SessionReadResult.Empty, storage.read())
    }

    @Test
    fun staleRefreshAfterLogoutDoesNotResurrectSession() = runTest {
        val manager = SessionManager(storage)
        val session = manager.startSession(userA, tokensA, rememberMe = true)
        manager.logout()

        assertNull(manager.updateTokens(session.loginId, AuthTokens("late-access", "late-refresh")))
        assertFalse(manager.expireSession(session.loginId))

        assertNull(manager.snapshot())
        assertEquals(SessionReadResult.Empty, storage.read())
    }

    @Test
    fun staleRefreshOrExpiryOfPreviousLoginDoesNotTouchNewAccount() = runTest {
        val manager = SessionManager(storage)
        val sessionA = manager.startSession(userA, tokensA, rememberMe = true)
        val sessionB = manager.startSession(userB, tokensB, rememberMe = true)

        assertNull(manager.updateTokens(sessionA.loginId, AuthTokens("late-A", "late-A-r")))
        assertFalse(manager.expireSession(sessionA.loginId))
        assertFalse(manager.updateProfile(sessionA.loginId, userA))

        val restored = restartedManager()
        val state = restored.state.value as SessionState.Authenticated
        assertEquals(sessionB.loginId, state.loginId)
        assertEquals(2L, state.userId)
        assertEquals("access-B-1", restored.snapshot()?.accessToken)
    }

    // ---------- Стійка інвалідація при відмові сховища ----------

    @Test
    fun failedDataStoreClearFallsBackToSessionKeyInvalidation() = runTest {
        SessionManager(storage).startSession(userA, tokensA, rememberMe = true)
        val manager = restartedManager()
        dataStore.failWrites = true

        assertTrue(manager.logout())

        assertNull(keyProvider.existingKey())
        assertTrue(fileText().contains("v1:")) // запис лишився, але ключа вже немає

        val restarted = restartedManager()
        assertFalse(restarted.state.value is SessionState.Authenticated)
        assertNull(restarted.snapshot())
    }

    @Test
    fun logoutReportsFailureWhenAllMechanismsFailAndCanBeRetried() = runTest {
        val manager = SessionManager(storage)
        manager.startSession(userA, tokensA, rememberMe = true)
        dataStore.failWrites = true
        keyProvider.failInvalidation = true

        assertFalse(manager.logout())
        assertNull(manager.snapshot()) // пам'ять очищено в будь-якому разі

        dataStore.failWrites = false
        keyProvider.failInvalidation = false
        assertTrue(manager.logout())

        assertEquals(SessionState.Unauthenticated(), restartedManager().state.value)
    }

    @Test
    fun expiredSessionIsNotRestoredWhenDataStoreClearFails() = runTest {
        val manager = SessionManager(storage)
        val session = manager.startSession(userA, tokensA, rememberMe = true)
        dataStore.failWrites = true

        assertTrue(manager.expireSession(session.loginId))

        assertNull(keyProvider.existingKey())
        assertFalse(restartedManager().state.value is SessionState.Authenticated)
    }

    @Test
    fun staleRefreshAfterInvalidatedLogoutAndNextAccountWorkCorrectly() = runTest {
        val manager = SessionManager(storage)
        val sessionA = manager.startSession(userA, tokensA, rememberMe = true)
        dataStore.failWrites = true
        assertTrue(manager.logout())
        dataStore.failWrites = false

        // Запізнілий refresh старої сесії нічого не відновлює.
        assertNull(manager.updateTokens(sessionA.loginId, AuthTokens("late", "late-r")))

        // Новий вхід створює новий ключ і нормально зберігається.
        val sessionB = manager.startSession(userB, tokensB, rememberMe = true)
        val restored = restartedManager()
        assertEquals(sessionB.loginId, (restored.state.value as SessionState.Authenticated).loginId)
        assertEquals("access-B-1", restored.snapshot()?.accessToken)
    }

    /** Чекає, доки нові оренди сесії почнуть відхилятися (перехід розпочато). */
    private suspend fun awaitLeaseRejected(manager: SessionManager, loginId: String, userId: Long) {
        withTimeout(5_000) {
            while (true) {
                try {
                    manager.withSessionLease(loginId, userId) {}
                    delay(5)
                } catch (expected: StaleSessionException) {
                    return@withTimeout
                }
            }
        }
    }

    @Test
    fun logoutWaitsForActiveLocalOperationAndRejectsNewOnes() = runBlocking {
        val manager = SessionManager(storage)
        val a = manager.startSession(userA, tokensA, rememberMe = false)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val operation = async(Dispatchers.Default) {
            manager.withSessionLease(a.loginId, a.userId) {
                entered.complete(Unit)
                release.await()
                "written"
            }
        }
        entered.await()
        val logout = async(Dispatchers.Default) { manager.logout() }

        awaitLeaseRejected(manager, a.loginId, a.userId)
        // Розпочата операція ще триває: стан не опубліковано, logout чекає.
        assertTrue(manager.state.value is SessionState.Authenticated)
        assertFalse(logout.isCompleted)

        release.complete(Unit)
        assertEquals("written", operation.await())
        assertTrue(logout.await())
        assertTrue(manager.state.value is SessionState.Unauthenticated)
    }

    @Test
    fun expireSessionAlsoWaitsForActiveLocalOperation() = runBlocking {
        val manager = SessionManager(storage)
        val a = manager.startSession(userA, tokensA, rememberMe = false)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val operation = async(Dispatchers.Default) {
            manager.withSessionLease(a.loginId, a.userId) {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()
        val expire = async(Dispatchers.Default) { manager.expireSession(a.loginId) }

        awaitLeaseRejected(manager, a.loginId, a.userId)
        assertFalse(expire.isCompleted)
        release.complete(Unit)
        operation.await()
        assertTrue(expire.await())
        assertTrue(manager.state.value is SessionState.Unauthenticated)
    }

    @Test
    fun leaseOfPreviousLoginIsRejectedForNextAccount() = runBlocking {
        val manager = SessionManager(storage)
        val a = manager.startSession(userA, tokensA, rememberMe = false)
        assertTrue(manager.logout())
        val b = manager.startSession(userB, tokensB, rememberMe = false)

        assertLeaseRejected { manager.withSessionLease(a.loginId, a.userId) {} }
        // loginId нового входу з чужим userId — також відхиляється.
        assertLeaseRejected { manager.withSessionLease(b.loginId, a.userId) {} }
        assertEquals(42, manager.withSessionLease(b.loginId, b.userId) { 42 })
    }

    private suspend fun assertLeaseRejected(block: suspend () -> Unit) {
        try {
            block()
            fail("Очікувалась StaleSessionException")
        } catch (expected: StaleSessionException) {
            // очікувано
        }
    }
}

/** Обгортка DataStore, що вміє імітувати відмову запису на диск. */
class FlakyDataStore(
    private val delegate: DataStore<Preferences>
) : DataStore<Preferences> {

    @Volatile
    var failWrites = false

    override val data: Flow<Preferences> get() = delegate.data

    override suspend fun updateData(
        transform: suspend (t: Preferences) -> Preferences
    ): Preferences {
        if (failWrites) throw IOException("Disk write failed")
        return delegate.updateData(transform)
    }
}
