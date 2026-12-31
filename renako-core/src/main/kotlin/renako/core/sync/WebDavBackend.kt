package renako.core.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Standard WebDAV backend using OkHttp (works identically on JDK 21 Desktop AND Android 8-16,
 * native PROPFIND / MKCOL / OPTIONS support with zero reflection).
 *
 * Works with Nextcloud, OwnCloud, Alist, Jianguoyun (坚果云), Nginx WebDAV, Caddy WebDAV, etc.
 */
class WebDavBackend(
    baseUrl: String,
    private val username: String,
    private val password: String,
) : RemoteStorageBackend {
    private val normalizedBase: String = normalizeBaseUrl(baseUrl)
    override val displayName: String = "WebDAV($normalizedBase)"

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val authHeader: String? =
        if (username.isNotBlank() || password.isNotBlank()) {
            "Basic " + Base64.getEncoder().encodeToString("$username:$password".toByteArray(Charsets.UTF_8))
        } else {
            null
        }

    override suspend fun listKeys(prefix: String): List<String> = withContext(Dispatchers.IO) {
        val cleanPrefix = prefix.trim('/')
        val results = mutableListOf<String>()
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(cleanPrefix)

        while (queue.isNotEmpty()) {
            val dir = queue.removeFirst()
            if (!visited.add(dir)) continue
            val url = buildUrl(dir, trailingSlash = true)
            val entries = propfindDepth1(url) ?: continue
            for ((href, isCollection) in entries) {
                val rel = extractRelativePath(href) ?: continue
                if (rel == dir || rel.isEmpty()) continue
                if (isCollection) {
                    val subDir = rel.trimEnd('/')
                    if (subDir !in visited) queue.add(subDir)
                } else if (cleanPrefix.isEmpty() || rel.startsWith(cleanPrefix)) {
                    results.add(rel)
                }
            }
        }
        results.distinct().sorted()
    }

    override suspend fun get(key: String): ByteArray? = withContext(Dispatchers.IO) {
        val req = requestBuilder(buildUrl(key.trimStart('/')))
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            when (resp.code) {
                in 200..299 -> resp.body?.bytes() ?: ByteArray(0)
                404 -> null
                else -> error("WebDAV GET failed (HTTP ${resp.code}) for $key")
            }
        }
    }

    override suspend fun put(key: String, bytes: ByteArray, contentType: String) = withContext(Dispatchers.IO) {
        val cleanKey = key.trimStart('/')
        ensureParentCollections(cleanKey)
        val req = requestBuilder(buildUrl(cleanKey))
            .put(bytes.toRequestBody(contentType.toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code !in 200..299) {
                val body = resp.body?.string().orEmpty().take(200)
                error("WebDAV PUT failed (HTTP ${resp.code}) for $cleanKey: $body")
            }
        }
    }

    override suspend fun delete(key: String) = withContext(Dispatchers.IO) {
        val cleanKey = key.trimStart('/')
        val req = requestBuilder(buildUrl(cleanKey))
            .delete()
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code !in 200..299 && resp.code != 404) {
                error("WebDAV DELETE failed (HTTP ${resp.code}) for $cleanKey")
            }
        }
    }

    override suspend fun exists(key: String): Boolean = withContext(Dispatchers.IO) {
        val req = requestBuilder(buildUrl(key.trimStart('/')))
            .head()
            .build()
        client.newCall(req).execute().use { resp ->
            resp.code in 200..299
        }
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val req = requestBuilder("$normalizedBase/")
                .method("OPTIONS", null)
                .build()
            val code = client.newCall(req).execute().use { it.code }
            if (code == 401 || code == 403) {
                error("认证失败 (HTTP $code)，请检查用户名与密码/应用专用密码")
            }
            if (code !in 200..299 && code != 207) {
                val pf = requestBuilder("$normalizedBase/")
                    .header("Depth", "0")
                    .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_MEDIA_TYPE))
                    .build()
                val pfCode = client.newCall(pf).execute().use { it.code }
                check(pfCode in 200..299 || pfCode == 207) {
                    "WebDAV 服务返回 HTTP $pfCode"
                }
                return@runCatching "WebDAV 连接成功 (HTTP $pfCode)"
            }
            "WebDAV 连接成功 (HTTP $code)"
        }
    }

    private fun ensureParentCollections(cleanKey: String) {
        val parts = cleanKey.split("/")
        if (parts.size <= 1) return
        val acc = StringBuilder()
        for (i in 0 until parts.size - 1) {
            if (acc.isNotEmpty()) acc.append("/")
            acc.append(parts[i])
            val req = requestBuilder(buildUrl(acc.toString(), trailingSlash = true))
                .method("MKCOL", EMPTY_BODY)
                .build()
            // 201 Created, 405 Method Not Allowed (already exists), 301/409 are safe to continue
            client.newCall(req).execute().close()
        }
    }

    private fun propfindDepth1(url: String): List<Pair<String, Boolean>>? {
        val req = requestBuilder(url)
            .header("Depth", "1")
            .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_MEDIA_TYPE))
            .build()
        client.newCall(req).execute().use { resp ->
            val code = resp.code
            if (code == 404) return null
            if (code == 401 || code == 403) {
                error("WebDAV 认证失败 (HTTP $code)")
            }
            if (code !in 200..299 && code != 207) return null
            val xml = resp.body?.string().orEmpty()
            return parsePropfindXml(xml)
        }
    }

    private fun parsePropfindXml(xml: String): List<Pair<String, Boolean>> {
        val responseRegex = Regex(
            "<(?:[a-zA-Z0-9_-]+:)?response\\b[^>]*>(.*?)</(?:[a-zA-Z0-9_-]+:)?response>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        )
        val hrefRegex = Regex(
            "<(?:[a-zA-Z0-9_-]+:)?href\\b[^>]*>(.*?)</(?:[a-zA-Z0-9_-]+:)?href>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        )
        val collectionRegex = Regex(
            "<(?:[a-zA-Z0-9_-]+:)?collection\\b[^>]*/?>",
            RegexOption.IGNORE_CASE,
        )
        return responseRegex.findAll(xml).mapNotNull { m ->
            val body = m.groupValues[1]
            val rawHref = hrefRegex.find(body)?.groupValues?.get(1)?.trim() ?: return@mapNotNull null
            val decodedHref = runCatching { URLDecoder.decode(rawHref, Charsets.UTF_8.name()) }.getOrDefault(rawHref)
            val isCol = collectionRegex.containsMatchIn(body) || decodedHref.endsWith("/")
            decodedHref to isCol
        }.toList()
    }

    private fun extractRelativePath(href: String): String? {
        val basePath = runCatching {
            URLDecoder.decode(URI(normalizedBase).rawPath.orEmpty(), Charsets.UTF_8.name())
        }.getOrDefault(URI(normalizedBase).path.orEmpty()).trimEnd('/')

        val rawHrefPath = runCatching {
            if (href.startsWith("http://", true) || href.startsWith("https://", true)) {
                URI(href).path
            } else {
                href.substringBefore("?")
            }
        }.getOrDefault(href).trimEnd('/')

        if (basePath.isNotEmpty()) {
            if (rawHrefPath == basePath) return ""
            if (rawHrefPath.startsWith("$basePath/")) {
                return rawHrefPath.removePrefix("$basePath/").trimStart('/')
            }
            return null
        }
        return rawHrefPath.trimStart('/')
    }

    private fun buildUrl(relPath: String, trailingSlash: Boolean = false): String {
        val encoded = relPath.split("/")
            .filter { it.isNotEmpty() }
            .joinToString("/") { URLEncoder.encode(it, Charsets.UTF_8.name()).replace("+", "%20") }
        return buildString {
            append(normalizedBase)
            if (encoded.isNotEmpty()) {
                append("/")
                append(encoded)
            }
            if (trailingSlash) append("/")
        }
    }

    private fun requestBuilder(url: String): Request.Builder {
        val b = Request.Builder().url(url)
        authHeader?.let { b.header("Authorization", it) }
        return b
    }

    companion object {
        private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()
        private val EMPTY_BODY = ByteArray(0).toRequestBody(null)
        private const val PROPFIND_BODY =
            """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>"""

        private fun normalizeBaseUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                trimmed
            } else {
                "https://$trimmed"
            }
        }
    }
}
