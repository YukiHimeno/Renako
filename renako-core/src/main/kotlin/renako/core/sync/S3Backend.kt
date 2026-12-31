package renako.core.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import renako.core.cas.ContentAddressedStore
import java.net.URI
import java.net.URLEncoder
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * S3-compatible object storage backend implementing AWS Signature Version 4 (AWS4-HMAC-SHA256)
 * using OkHttp (works identically on JDK 21 Desktop AND Android 8-16).
 * Works with AWS S3, Cloudflare R2, MinIO, Backblaze B2, Aliyun OSS, Tencent COS, etc.
 */
class S3Backend(
    endpoint: String,
    private val region: String,
    private val bucket: String,
    prefix: String = "renako",
    private val accessKeyId: String,
    private val secretAccessKey: String,
    private val pathStyle: Boolean = true,
) : RemoteStorageBackend {
    private val cleanEndpoint: String = normalizeEndpoint(endpoint)
    private val cleanPrefix: String = prefix.trim('/')
    override val displayName: String = "S3($bucket/$cleanPrefix)"

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    override suspend fun listKeys(prefix: String): List<String> = withContext(Dispatchers.IO) {
        val fullPrefix = joinPrefix(prefix.trimStart('/'))
        val keys = mutableListOf<String>()
        var continuationToken: String? = null

        do {
            val queryParams = mutableListOf(
                "list-type" to "2",
                "prefix" to fullPrefix,
            )
            if (continuationToken != null) {
                queryParams.add("continuation-token" to continuationToken)
            }
            val (code, body) = signedRequest("GET", "", queryParams, ByteArray(0), null)
            if (code == 404) return@withContext emptyList()
            if (code !in 200..299) {
                error("S3 ListObjectsV2 failed (HTTP $code): ${body.decodeToString().take(300)}")
            }
            val xml = body.decodeToString()
            val keyRegex = Regex("<Key>(.*?)</Key>")
            keyRegex.findAll(xml).forEach { m ->
                val rawKey = unescapeXml(m.groupValues[1])
                val rel = if (cleanPrefix.isEmpty()) rawKey else rawKey.removePrefix("$cleanPrefix/")
                keys.add(rel)
            }
            val nextTokenRegex = Regex("<NextContinuationToken>(.*?)</NextContinuationToken>")
            continuationToken = nextTokenRegex.find(xml)?.groupValues?.get(1)?.let(::unescapeXml)
        } while (continuationToken != null)

        keys.sorted()
    }

    override suspend fun get(key: String): ByteArray? = withContext(Dispatchers.IO) {
        val objectKey = joinPrefix(key.trimStart('/'))
        val (code, body) = signedRequest("GET", objectKey, emptyList(), ByteArray(0), null)
        when (code) {
            in 200..299 -> body
            404 -> null
            else -> error("S3 GET failed (HTTP $code) for $objectKey: ${body.decodeToString().take(200)}")
        }
    }

    override suspend fun put(key: String, bytes: ByteArray, contentType: String) = withContext(Dispatchers.IO) {
        val objectKey = joinPrefix(key.trimStart('/'))
        val (code, body) = signedRequest("PUT", objectKey, emptyList(), bytes, contentType)
        if (code !in 200..299) {
            error("S3 PUT failed (HTTP $code) for $objectKey: ${body.decodeToString().take(300)}")
        }
    }

    override suspend fun delete(key: String) = withContext(Dispatchers.IO) {
        val objectKey = joinPrefix(key.trimStart('/'))
        val (code, body) = signedRequest("DELETE", objectKey, emptyList(), ByteArray(0), null)
        if (code !in 200..299 && code != 404) {
            error("S3 DELETE failed (HTTP $code) for $objectKey: ${body.decodeToString().take(200)}")
        }
    }

    override suspend fun exists(key: String): Boolean = withContext(Dispatchers.IO) {
        val objectKey = joinPrefix(key.trimStart('/'))
        val (code, _) = signedRequest("HEAD", objectKey, emptyList(), ByteArray(0), null)
        code in 200..299
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val (code, body) = signedRequest(
                "GET",
                "",
                listOf("list-type" to "2", "max-keys" to "1"),
                ByteArray(0),
                null,
            )
            check(code in 200..299) {
                "S3 返回 HTTP $code: ${body.decodeToString().take(200)}"
            }
            "S3 存储桶 '$bucket' 连接成功"
        }
    }

    private fun joinPrefix(relKey: String): String =
        if (cleanPrefix.isEmpty()) relKey else "$cleanPrefix/$relKey"

    private fun signedRequest(
        method: String,
        objectKey: String,
        queryParams: List<Pair<String, String>>,
        payload: ByteArray,
        contentType: String?,
    ): Pair<Int, ByteArray> {
        val endpointUri = URI.create(cleanEndpoint)
        val scheme = endpointUri.scheme ?: "https"
        val isDefaultPort = (scheme == "https" && endpointUri.port == 443) ||
            (scheme == "http" && endpointUri.port == 80) ||
            endpointUri.port <= 0
        val portPart = if (isDefaultPort) "" else ":${endpointUri.port}"
        val host = if (pathStyle) "${endpointUri.host}$portPart" else "$bucket.${endpointUri.host}$portPart"

        val encodedKey = objectKey.split("/").filter { it.isNotEmpty() }.joinToString("/") { awsUriEncode(it) }
        val canonicalUri = if (pathStyle) {
            if (encodedKey.isEmpty()) "/$bucket" else "/$bucket/$encodedKey"
        } else {
            if (encodedKey.isEmpty()) "/" else "/$encodedKey"
        }

        val sortedQuery = queryParams
            .sortedBy { it.first }
            .joinToString("&") { "${awsUriEncode(it.first)}=${awsUriEncode(it.second)}" }

        val now = ZonedDateTime.now(ZoneOffset.UTC)
        val amzDate = now.format(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'"))
        val dateStamp = now.format(DateTimeFormatter.ofPattern("yyyyMMdd"))
        val payloadHash = ContentAddressedStore.sha256Hex(payload)

        val headers = linkedMapOf(
            "host" to host,
            "x-amz-content-sha256" to payloadHash,
            "x-amz-date" to amzDate,
        )
        if (contentType != null) {
            headers["content-type"] = contentType
        }
        val sortedHeaders = headers.toSortedMap()
        val canonicalHeaders = sortedHeaders.entries.joinToString("") { "${it.key}:${it.value.trim()}\n" }
        val signedHeaders = sortedHeaders.keys.joinToString(";")

        val canonicalRequest = listOf(
            method,
            canonicalUri,
            sortedQuery,
            canonicalHeaders,
            signedHeaders,
            payloadHash,
        ).joinToString("\n")

        val credentialScope = "$dateStamp/$region/s3/aws4_request"
        val stringToSign = listOf(
            "AWS4-HMAC-SHA256",
            amzDate,
            credentialScope,
            ContentAddressedStore.sha256Hex(canonicalRequest.toByteArray(Charsets.UTF_8)),
        ).joinToString("\n")

        val signingKey = getSignatureKey(secretAccessKey, dateStamp, region, "s3")
        val signature = hmacSha256(signingKey, stringToSign.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

        val authorization = "AWS4-HMAC-SHA256 Credential=$accessKeyId/$credentialScope, SignedHeaders=$signedHeaders, Signature=$signature"

        val fullUrl = buildString {
            append("$scheme://$host$canonicalUri")
            if (sortedQuery.isNotEmpty()) append("?$sortedQuery")
        }

        val reqBuilder = Request.Builder()
            .url(fullUrl)
            .header("x-amz-date", amzDate)
            .header("x-amz-content-sha256", payloadHash)
            .header("Authorization", authorization)

        when (method) {
            "GET" -> reqBuilder.get()
            "HEAD" -> reqBuilder.head()
            "PUT" -> reqBuilder.put(payload.toRequestBody(contentType?.toMediaType()))
            else -> reqBuilder.method(method, payload.toRequestBody(contentType?.toMediaType()))
        }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            return resp.code to (resp.body?.bytes() ?: ByteArray(0))
        }
    }

    private fun getSignatureKey(key: String, dateStamp: String, regionName: String, serviceName: String): ByteArray {
        val kDate = hmacSha256("AWS4$key".toByteArray(Charsets.UTF_8), dateStamp.toByteArray(Charsets.UTF_8))
        val kRegion = hmacSha256(kDate, regionName.toByteArray(Charsets.UTF_8))
        val kService = hmacSha256(kRegion, serviceName.toByteArray(Charsets.UTF_8))
        return hmacSha256(kService, "aws4_request".toByteArray(Charsets.UTF_8))
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun awsUriEncode(value: String): String =
        URLEncoder.encode(value, "UTF-8")
            .replace("+", "%20")
            .replace("*", "%2A")
            .replace("%7E", "~")

    private fun unescapeXml(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")

    companion object {
        private fun normalizeEndpoint(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                trimmed
            } else {
                "https://$trimmed"
            }
        }
    }
}
