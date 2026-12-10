package com.alisha2112.vetcare.data.auth

import kotlinx.serialization.Serializable

/** Профіль користувача без жодних секретів — безпечний для UI. */
@Serializable
data class UserProfile(
    val id: Long,
    val username: String,
    val firstName: String = "",
    val lastName: String = "",
    val email: String = "",
    val imageUrl: String? = null
)

/** Публічний стан сесії. Токени сюди навмисно не входять. */
sealed interface SessionState {

    data object Restoring : SessionState

    data class Unauthenticated(
        val reason: Reason = Reason.NONE
    ) : SessionState {
        enum class Reason {
            NONE,
            LOGGED_OUT,
            SESSION_EXPIRED,

            /** Збережена сесія пошкоджена або ключ недоступний; її видалено. */
            RESTORE_FAILED,

            /** Тимчасова помилка читання сховища: дані збережено, можна повторити. */
            STORAGE_UNAVAILABLE,

            /**
             * Сесію завершено в пам'яті, але збережену копію не вдалося
             * інвалідувати. Новий вхід заблоковано до успішного повтору logout.
             */
            CLEANUP_PENDING
        }
    }

    data class Authenticated(
        val user: UserProfile,
        val loginId: String,
        val rememberMe: Boolean
    ) : SessionState {
        val userId: Long get() = user.id
    }
}

/** Пара токенів; toString приховує значення. */
@Serializable
data class AuthTokens(
    val accessToken: String,
    val refreshToken: String
) {
    override fun toString(): String = "AuthTokens(***)"
}

/** Повна сесія (лише для шару даних). */
@Serializable
data class StoredSession(
    val user: UserProfile,
    val tokens: AuthTokens,
    val rememberMe: Boolean,
    val loginId: String
) {
    val userId: Long get() = user.id

    override fun toString(): String =
        "StoredSession(userId=${user.id}, loginId=$loginId, rememberMe=$rememberMe)"
}

/**
 * Знімок для мережевого шару: ідентифікує сесію, з якою
 * було надіслано конкретний запит.
 */
data class AuthSnapshot(
    val loginId: String,
    val userId: Long,
    val accessToken: String
) {
    override fun toString(): String = "AuthSnapshot(userId=$userId, loginId=$loginId)"
}
