package com.alisha2112.vetcare.data.account

import com.alisha2112.vetcare.di.AvatarNetwork
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Завантажує аватар окремим клієнтом без AuthInterceptor:
 * токени до сервера зображень не передаються. Coil показує отримані байти.
 */
@Singleton
class AvatarLoader @Inject constructor(
    @AvatarNetwork private val client: OkHttpClient
) {

    /** Повертає null для не-HTTPS адрес, помилок або завеликих файлів. */
    suspend fun load(url: String?): ByteArray? = withContext(Dispatchers.IO) {
        val httpUrl = url?.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return@withContext null

        try {
            client.newCall(Request.Builder().url(httpUrl).build()).execute().use { response ->
                val body = response.body ?: return@use null
                if (!response.isSuccessful) return@use null
                if (body.contentLength() > MAX_BYTES) return@use null

                body.source().use { source ->
                    // Читаємо не більше ліміту, навіть якщо довжина невідома.
                    if (source.request(MAX_BYTES + 1)) null else source.buffer.readByteArray()
                }
            }
        } catch (_: IOException) {
            null
        }
    }

    private companion object {
        const val MAX_BYTES = 2L * 1024 * 1024
    }
}
