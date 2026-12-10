package com.alisha2112.vetcare.di

import com.alisha2112.vetcare.BuildConfig
import com.alisha2112.vetcare.data.auth.AuthApi
import com.alisha2112.vetcare.data.auth.AuthConfig
import com.alisha2112.vetcare.data.auth.AuthEndpointPolicy
import com.alisha2112.vetcare.data.auth.AuthInterceptor
import com.alisha2112.vetcare.data.auth.SessionManager
import com.alisha2112.vetcare.data.auth.TokenAuthenticator
import com.alisha2112.vetcare.data.auth.TokenRefreshApi
import com.alisha2112.vetcare.data.auth.TokenRefresher
import com.alisha2112.vetcare.data.remote.WeatherApi
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/** Клієнт Open-Meteo (без авторизації). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class WeatherNetwork

/** Клієнт DummyJSON з AuthInterceptor і TokenAuthenticator. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AuthNetwork

/** Окремий клієнт для auth/refresh без interceptor і authenticator. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class RefreshNetwork

/** Клієнт для завантаження аватарів: без interceptor та authenticator. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AvatarNetwork

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    private val BASE_URL = BuildConfig.WEATHER_BASE_URL

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
    }

    // ---------- Open-Meteo: поведінка без змін ----------

    @Provides
    @Singleton
    @WeatherNetwork
    fun provideOkHttpClient(): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()

    @Provides
    @Singleton
    @WeatherNetwork
    fun provideRetrofit(
        @WeatherNetwork client: OkHttpClient,
        json: Json
    ): Retrofit = buildRetrofit(BASE_URL.toHttpUrl(), client, json)

    @Provides
    @Singleton
    fun provideWeatherApi(
        @WeatherNetwork retrofit: Retrofit
    ): WeatherApi =
        retrofit.create(WeatherApi::class.java)

    // ---------- DummyJSON: авторизація ----------

    @Provides
    @Singleton
    @AuthNetwork
    fun provideAuthBaseUrl(): HttpUrl = AuthConfig.BASE_URL.toHttpUrl()

    @Provides
    @Singleton
    fun provideAuthEndpointPolicy(@AuthNetwork baseUrl: HttpUrl): AuthEndpointPolicy =
        AuthEndpointPolicy(baseUrl)

    @Provides
    @Singleton
    @RefreshNetwork
    fun provideRefreshOkHttpClient(): OkHttpClient =
        baseAuthClientBuilder().build()

    @Provides
    @Singleton
    fun provideTokenRefreshApi(
        @AuthNetwork baseUrl: HttpUrl,
        @RefreshNetwork client: OkHttpClient,
        json: Json
    ): TokenRefreshApi =
        buildRetrofit(baseUrl, client, json).create(TokenRefreshApi::class.java)

    @Provides
    @Singleton
    fun provideTokenRefresher(api: TokenRefreshApi): TokenRefresher = TokenRefresher(api)

    @Provides
    @Singleton
    @AuthNetwork
    fun provideAuthOkHttpClient(
        sessionManager: SessionManager,
        policy: AuthEndpointPolicy,
        refresher: TokenRefresher
    ): OkHttpClient =
        baseAuthClientBuilder()
            .addInterceptor(AuthInterceptor(sessionManager, policy))
            .authenticator(TokenAuthenticator(sessionManager, refresher, policy))
            .build()

    @Provides
    @Singleton
    fun provideAuthApi(
        @AuthNetwork baseUrl: HttpUrl,
        @AuthNetwork client: OkHttpClient,
        json: Json
    ): AuthApi =
        buildRetrofit(baseUrl, client, json).create(AuthApi::class.java)

    @Provides
    @Singleton
    @AvatarNetwork
    fun provideAvatarOkHttpClient(): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()

    /**
     * Спільні налаштування клієнтів DummyJSON. Перенаправлення вимкнено,
     * щоб запит із токеном не пішов на інший хост. Логування тіл немає.
     */
    fun baseAuthClientBuilder(): OkHttpClient.Builder =
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)

    fun buildRetrofit(baseUrl: HttpUrl, client: OkHttpClient, json: Json): Retrofit =
        Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(client)
            .addConverterFactory(
                json.asConverterFactory(
                    "application/json".toMediaType()
                )
            )
            .build()
}
