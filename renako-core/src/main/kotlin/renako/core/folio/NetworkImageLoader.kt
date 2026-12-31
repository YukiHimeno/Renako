package renako.core.folio

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Lightweight network & local image byte fetcher (OkHttp — works on Desktop & Android)
 * for Markdown `![alt](https://...)` images.
 */
object NetworkImageLoader {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val byteCache = ConcurrentHashMap<String, ByteArray>()

    fun fetchBytes(urlOrPath: String): ByteArray? {
        val target = urlOrPath.trim()
        if (target.isEmpty()) return null
        byteCache[target]?.let { return it }

        val bytes = when {
            target.startsWith("http://", true) || target.startsWith("https://", true) -> runCatching {
                val req = Request.Builder()
                    .url(target)
                    .header("User-Agent", "Renako/1.0")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.code in 200..299) resp.body?.bytes() else null
                }
            }.getOrNull()
            target.startsWith("file://", true) -> runCatching {
                File(java.net.URI(target)).takeIf { it.exists() && it.isFile }?.readBytes()
            }.getOrNull()
            else -> runCatching {
                File(target).takeIf { it.exists() && it.isFile }?.readBytes()
            }.getOrNull()
        } ?: return null

        if (byteCache.size > 64) byteCache.clear()
        byteCache[target] = bytes
        return bytes
    }
}
