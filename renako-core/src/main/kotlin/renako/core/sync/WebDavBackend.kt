package renako.core.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64

/**
 * Standard WebDAV backend using JDK HttpClient (native PROPFIND / MKCOL support,
 * zero reflection, compatible with JDK 21 strong encapsulation).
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

    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NORMAL)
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
            .GET()
            .build()
        val resp = client.send(req, HttpResponse.BodyHandlers.ofByteArray())
        when (resp.statusCode()) {
            in 200..299 -> resp.body()
            404 -> null
            else -> error("WebDAV GET failed (HTTP ${resp.statusCode()}) for $key")
        }
    }

    override suspend fun put(key: String, bytes: ByteArray, contentType: String) = withContext(Dispatchers.IO) {
        val cleanKey = key.trimStart('/')
        ensureParentCollections(cleanKey)
        val req = requestBuilder(buildUrl(cleanKey))
            .header("Content-Type", contentType)
            .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes))
            .build()
        val resp = client.send(req, HttpResponse.BodyHandlers.ofString())
        if (resp.statusCode() !in 200..299) {
            error("WebDAV PUT failed (HTTP ${resp.statusCode()}) for $cleanKey: ${resp.body().take(200)}")
        }
    }

    override suspend fun exists(key: String): Boolean = withContext(Dispatchers.IO) {
        val req = requestBuilder(buildUrl(key.trimStart('/')))
            .method("HEAD", HttpRequest.BodyPublishers.noBody())
            .build()
        val resp = client.send(req, HttpResponse.BodyHandlers.discarding())
        resp.statusCode() in 200..299
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val req = requestBuilder("$normalizedBase/")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .build()
            val resp = client.send(req, HttpResponse.BodyHandlers.discarding())
            val code = resp.statusCode()
            if (code == 401 || code == 403) {
                error("认证失败 (HTTP $code)，请检查用户名与密码/应用专用密码")
            }
            if (code !in 200..299 && code != 207) {
                // Fallback to PROPFIND Depth:0 (some WebDAV servers disallow OPTIONS)
                val pf = requestBuilder("$normalizedBase/")
                    .header("Depth", "0")
                    .header("Content-Type", "application/xml; charset=utf-8")
                    .method("PROPFIND", HttpRequest.BodyPublishers.ofString(PROPFIND_BODY))
                    .build()
                val pfResp = client.send(pf, HttpResponse.BodyHandlers.discarding())
                check(pfResp.statusCode() in 200..299 || pfResp.statusCode() == 207) {
                    "WebDAV 服务返回 HTTP ${pfResp.statusCode()}"
                }
                return@runCatching "WebDAV 连接成功 (HTTP ${pfResp.statusCode()})"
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
                .method("MKCOL", HttpRequest.BodyPublishers.noBody())
                .build()
            // 201 Created, 405 Method Not Allowed (already exists), 301/409 are safe to continue
            client.send(req, HttpResponse.BodyHandlers.discarding())
        }
    }

    private fun propfindDepth1(url: String): List<Pair<String, Boolean>>? {
        val req = requestBuilder(url)
            .header("Depth", "1")
            .header("Content-Type", "application/xml; charset=utf-8")
            .method("PROPFIND", HttpRequest.BodyPublishers.ofString(PROPFIND_BODY))
            .build()
        val resp = client.send(req, HttpResponse.BodyHandlers.ofString(Charsets.UTF_8))
        val code = resp.statusCode()
        if (code == 404) return null
        if (code == 401 || code == 403) {
            error("WebDAV 认证失败 (HTTP $code)")
        }
        if (code !in 200..299 && code != 207) return null
        return parsePropfindXml(resp.body())
    }

    private fun parsePropfindXml(xml: String): List<Pair<String, Boolean>> {
        val responseRegex = Regex(
            "<(?:[a-zA-Z0-9_-]+:)?response\\b[^>]*>(.*?)</(?:[a-zA-Z0-9_-]+:)?response>",
            RegexOption.DOT_MATCHES_ALL,
        )
        val hrefRegex = Regex(
            "<(?:[a-zA-Z0-9_-]+:)?href\\b[^>]*>(.*?)</(?:[a-zA-Z0-9_-]+:)?href>",
            RegexOption.DOT_MATCHES_ALL,
        )
        val collectionRegex = Regex("<(?:[a-zA-Z0-9_-]+:)?collection\\s*/?>")
        return responseRegex.findAll(xml).mapNotNull { m ->
            val body = m.groupValues[1]
            val href = hrefRegex.find(body)?.groupValues?.get(1)?.trim() ?: return@mapNotNull null
            val isCol = collectionRegex.containsMatchIn(body)
            URLDecoder.decode(href, Charsets.UTF_8) to isCol
        }.toList()
    }

    private fun extractRelativePath(href: String): String? {
        val basePath = URI(normalizedBase).path.trimEnd('/')
        val hrefPath = runCatching { URI(href).path }.getOrDefault(href).trimEnd('/')
        if (basePath.isNotEmpty() && !hrefPath.startsWith(basePath)) return null
        return hrefPath.removePrefix(basePath).trimStart('/')
    }

    private fun buildUrl(relPath: String, trailingSlash: Boolean = false): String {
        val encoded = relPath.split("/")
            .filter { it.isNotEmpty() }
            .joinToString("/") { URLEncoder.encode(it, Charsets.UTF_8).replace("+", "%20") }
        return buildString {
            append(normalizedBase)
            if (encoded.isNotEmpty()) {
                append("/")
                append(encoded)
            }
            if (trailingSlash) append("/")
        }
    }

    private fun requestBuilder(url: String): HttpRequest.Builder {
        val b = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(30))
        authHeader?.let { b.header("Authorization", it) }
        return b
    }

    companion object {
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
