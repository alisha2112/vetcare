package com.alisha2112.vetcare.data.owner

import com.alisha2112.vetcare.data.auth.SessionOperationGate
import com.alisha2112.vetcare.data.auth.StaleSessionException
import com.alisha2112.vetcare.security.AesGcmTokenCipher
import com.alisha2112.vetcare.security.AndroidKeystoreKeyProvider
import com.alisha2112.vetcare.security.TokenCipher
import com.alisha2112.vetcare.security.TokenCipherException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

val OWNER_A = DataOwner(userId = 101L, loginId = "login-a")
val OWNER_B = DataOwner(userId = 202L, loginId = "login-b")

/**
 * Керована «сесія» для тестів: активний лише один власник.
 * Оренда — справжній [SessionOperationGate]; [switchTo] повторює порядок
 * SessionManager (закрити → дочекатися операцій → опублікувати).
 */
class TestAccessGuard(initial: DataOwner? = null) : DataAccessGuard {
    val active = MutableStateFlow(initial)
    private val gate = SessionOperationGate().apply { open(GATE_KEY) }

    /** Викликається всередині оренди перед операцією (для тестів гонок). */
    @Volatile
    var insideLease: (suspend () -> Unit)? = null

    suspend fun switchTo(owner: DataOwner?) {
        gate.close()
        gate.awaitDrained()
        active.value = owner
        gate.open(GATE_KEY)
    }

    override fun current(): DataOwner? = active.value
    override fun isActive(owner: DataOwner): Boolean = active.value == owner
    override fun observeActive(owner: DataOwner): Flow<Boolean> =
        active.map { it == owner }.distinctUntilChanged()

    override suspend fun <T> withAccess(owner: DataOwner, block: suspend () -> T): T =
        try {
            gate.withLease(GATE_KEY, precondition = { active.value == owner }) {
                insideLease?.invoke()
                block()
            }
        } catch (exception: StaleSessionException) {
            throw DataAccessDeniedException()
        }

    private companion object {
        const val GATE_KEY = "test-session"
    }
}

/**
 * Справжній AES-GCM на тимчасовому тестовому alias
 * (production-ключ vetcare_notes_key не використовується).
 */
class TestNotesKey {
    val alias = "vetcare_test_db_notes_${UUID.randomUUID()}"
    val cipher: TokenCipher = AesGcmTokenCipher(
        AndroidKeystoreKeyProvider(alias, allowInvalidation = false),
        "vetcare:notes:test"
    )

    fun delete() {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }
}

/** Імітує збій шифрування після [allowedEncryptions] успішних викликів. */
class FlakyCipher(
    private val delegate: TokenCipher,
    @Volatile var allowedEncryptions: Int = Int.MAX_VALUE
) : TokenCipher {
    val encryptCalls = AtomicInteger()

    override fun encrypt(plainText: String): String {
        if (encryptCalls.incrementAndGet() > allowedEncryptions) {
            throw TokenCipherException(TokenCipherException.Reason.KEY_UNAVAILABLE)
        }
        return delegate.encrypt(plainText)
    }

    override fun decrypt(storedValue: String): String = delegate.decrypt(storedValue)
}
