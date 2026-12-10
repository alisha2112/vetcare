package com.alisha2112.vetcare.di

import com.alisha2112.vetcare.security.AesGcmTokenCipher
import com.alisha2112.vetcare.security.AndroidKeystoreKeyProvider
import com.alisha2112.vetcare.security.KeyInvalidator
import com.alisha2112.vetcare.security.TokenCipher
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier
import javax.inject.Singleton

/** Шифр для токенів сесії (ключ `vetcare_session_key`). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class SessionCipher

/** Шифр для майбутнього шифрування приміток (ключ `vetcare_notes_key`). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class NotesCipher

@Module
@InstallIn(SingletonComponent::class)
object CryptoModule {

    const val SESSION_KEY_ALIAS = "vetcare_session_key"
    const val NOTES_KEY_ALIAS = "vetcare_notes_key"

    // AAD різні: шифротекст токена неможливо підставити як примітку і навпаки.
    const val SESSION_AAD = "vetcare:session:v1"
    const val NOTES_AAD = "vetcare:notes:v1"

    // Один екземпляр провайдера для шифру й інвалідації,
    // щоб інвалідація очищала саме той кеш ключа, який використовує шифр.
    @Provides
    @Singleton
    @SessionCipher
    fun provideSessionKeyProvider(): AndroidKeystoreKeyProvider =
        AndroidKeystoreKeyProvider(SESSION_KEY_ALIAS, allowInvalidation = true)

    @Provides
    @Singleton
    @SessionCipher
    fun provideSessionCipher(
        @SessionCipher keyProvider: AndroidKeystoreKeyProvider
    ): TokenCipher =
        AesGcmTokenCipher(
            keyProvider = keyProvider,
            associatedData = SESSION_AAD
        )

    @Provides
    @Singleton
    @SessionCipher
    fun provideSessionKeyInvalidator(
        @SessionCipher keyProvider: AndroidKeystoreKeyProvider
    ): KeyInvalidator = keyProvider

    // Ключ приміток не має інвалідатора і заборонений до видалення.
    @Provides
    @Singleton
    @NotesCipher
    fun provideNotesCipher(): TokenCipher =
        AesGcmTokenCipher(
            keyProvider = AndroidKeystoreKeyProvider(NOTES_KEY_ALIAS, allowInvalidation = false),
            associatedData = NOTES_AAD
        )
}
