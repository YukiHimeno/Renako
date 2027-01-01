package renako.core.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

object RenakoVersion {
    const val CURRENT: String = "27.1.2.1"
    const val GITHUB_REPO: String = "YukiHimeno/Renako"
    const val RELEASES_PAGE_URL: String = "https://github.com/$GITHUB_REPO/releases"
}

data class UpdateCheckResult(
    val currentVersion: String,
    val latestVersion: String,
    val hasUpdate: Boolean,
    val releaseUrl: String,
    val releaseNotes: String,
)

/**
 * Rate-limit-proof Update Checker for Renako (Desktop & Android):
 *
 * 1. **Zero-API-Quota Web Redirect Probe (Primary)**:
 *    `HEAD https://github.com/<repo>/releases/latest` (without following redirects) returns
 *    `302 Location: .../releases/tag/vX.Y.Z` in ~200 bytes and NEVER consumes GitHub REST API's
 *    60 req/hr unauthenticated IP quota!
 * 2. **Atom Feed with ETag Conditional Request (Secondary)**:
 *    `GET https://github.com/<repo>/releases.atom` with `If-None-Match` (`304 Not Modified`),
 *    also exempt from REST API rate limits.
 * 3. **Conditional GitHub REST API (Fallback)**:
 *    Only used if both web probe & Atom feed fail, using `If-None-Match` ETag caching.
 * 4. **Built-in Cooldown Cache**:
 *    Avoids redundant network requests within TTL (30 min silent / 45 s manual).
 */
object RenakoUpdateChecker {
    private val json = Json { ignoreUnknownKeys = true }

    // Non-redirecting client for zero-quota 302 Location probe
    private val noRedirectHttp = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    // Standard client for Atom feed / ETag fallback
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    @Volatile
    private var cachedResult: UpdateCheckResult? = null

    @Volatile
    private var cachedAtMs: Long = 0L

    @Volatile
    private var cachedRepo: String? = null

    @Volatile
    private var cachedAtomEtag: String? = null

    @Volatile
    private var cachedApiEtag: String? = null

    private const val SILENT_TTL_MS = 30L * 60L * 1000L // 30 minutes
    private const val MANUAL_TTL_MS = 45L * 1000L       // 45 seconds anti-spam

    suspend fun checkForUpdates(
        repo: String = RenakoVersion.GITHUB_REPO,
        currentVersion: String = RenakoVersion.CURRENT,
        silent: Boolean = false,
        forceRefresh: Boolean = false,
    ): Result<UpdateCheckResult> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val ttl = if (silent) SILENT_TTL_MS else MANUAL_TTL_MS
        val cached = cachedResult
        if (!forceRefresh && cached != null && cachedRepo == repo && cached.currentVersion == currentVersion && (now - cachedAtMs) < ttl) {
            return@withContext Result.success(cached)
        }

        runCatching {
            // Tier 1: Zero-API-quota HTTP 302 redirect probe on github.com/<repo>/releases/latest
            val fromRedirect = probeViaWebRedirect(repo, currentVersion)
            if (fromRedirect != null) {
                cache(repo, fromRedirect)
                return@runCatching fromRedirect
            }

            // Tier 2: Zero-API-quota Atom feed with ETag (304 Not Modified)
            val fromAtom = probeViaAtomFeed(repo, currentVersion)
            if (fromAtom != null) {
                cache(repo, fromAtom)
                return@runCatching fromAtom
            }

            // Tier 3: Fallback to GitHub REST API with ETag conditional request
            val fromApi = probeViaGitHubApi(repo, currentVersion)
            cache(repo, fromApi)
            fromApi
        }.recoverCatching { err ->
            // On transient rate-limit / network failure, gracefully return last cached result if available
            val fallback = cachedResult
            if (fallback != null && cachedRepo == repo) fallback else throw err
        }
    }

    private fun cache(repo: String, result: UpdateCheckResult) {
        cachedRepo = repo
        cachedResult = result
        cachedAtMs = System.currentTimeMillis()
    }

    private fun probeViaWebRedirect(repo: String, currentVersion: String): UpdateCheckResult? = runCatching {
        val latestUrl = "https://github.com/$repo/releases/latest"
        val headReq = Request.Builder()
            .url(latestUrl)
            .header("User-Agent", "Renako/$currentVersion")
            .head()
            .build()

        var location: String? = null
        var statusCode = 0
        noRedirectHttp.newCall(headReq).execute().use { resp ->
            statusCode = resp.code
            location = resp.header("Location")
        }

        // Some corporate proxies reject HEAD -> retry lightweight GET without following redirects
        if (location == null && (statusCode == 405 || statusCode == 400 || statusCode == 0)) {
            val getReq = Request.Builder()
                .url(latestUrl)
                .header("User-Agent", "Renako/$currentVersion")
                .get()
                .build()
            noRedirectHttp.newCall(getReq).execute().use { resp ->
                statusCode = resp.code
                location = resp.header("Location")
            }
        }

        if (statusCode == 404) {
            return@runCatching UpdateCheckResult(
                currentVersion = currentVersion,
                latestVersion = currentVersion,
                hasUpdate = false,
                releaseUrl = "https://github.com/$repo/releases",
                releaseNotes = "暂未发布正式 Release",
            )
        }

        val loc = location ?: return@runCatching null
        val tag = extractTagFromReleaseUrl(loc) ?: return@runCatching null
        val normalizedLatest = tag.removePrefix("v").removePrefix("V").ifBlank { currentVersion }
        val resolvedUrl = if (loc.startsWith("http", ignoreCase = true)) loc else "https://github.com$loc"
        UpdateCheckResult(
            currentVersion = currentVersion,
            latestVersion = normalizedLatest,
            hasUpdate = compareSemver(normalizedLatest, currentVersion) > 0,
            releaseUrl = resolvedUrl,
            releaseNotes = "",
        )
    }.getOrNull()

    private fun probeViaAtomFeed(repo: String, currentVersion: String): UpdateCheckResult? = runCatching {
        val reqBuilder = Request.Builder()
            .url("https://github.com/$repo/releases.atom")
            .header("User-Agent", "Renako/$currentVersion")
            .header("Accept", "application/atom+xml, application/xml")
            .get()
        cachedAtomEtag?.let { reqBuilder.header("If-None-Match", it) }

        http.newCall(reqBuilder.build()).execute().use { resp ->
            if (resp.code == 304) {
                return@runCatching cachedResult?.copy(
                    currentVersion = currentVersion,
                    hasUpdate = compareSemver(cachedResult!!.latestVersion, currentVersion) > 0,
                )
            }
            if (resp.code !in 200..299) return@runCatching null
            resp.header("ETag")?.let { cachedAtomEtag = it }
            val xml = resp.body?.string().orEmpty()
            val entry = Regex("<entry>([\\s\\S]*?)</entry>").find(xml)?.groupValues?.get(1) ?: return@runCatching null
            val href = Regex("""href="([^"]*/releases/tag/[^"]+)"""").find(entry)?.groupValues?.get(1) ?: return@runCatching null
            val tag = extractTagFromReleaseUrl(href) ?: return@runCatching null
            val normalizedLatest = tag.removePrefix("v").removePrefix("V").ifBlank { currentVersion }
            val resolvedUrl = if (href.startsWith("http", ignoreCase = true)) href else "https://github.com$href"
            UpdateCheckResult(
                currentVersion = currentVersion,
                latestVersion = normalizedLatest,
                hasUpdate = compareSemver(normalizedLatest, currentVersion) > 0,
                releaseUrl = resolvedUrl,
                releaseNotes = "",
            )
        }
    }.getOrNull()

    private fun probeViaGitHubApi(repo: String, currentVersion: String): UpdateCheckResult {
        val reqBuilder = Request.Builder()
            .url("https://api.github.com/repos/$repo/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Renako/$currentVersion")
            .get()
        cachedApiEtag?.let { reqBuilder.header("If-None-Match", it) }

        http.newCall(reqBuilder.build()).execute().use { resp ->
            if (resp.code == 304 && cachedResult != null) {
                val prev = cachedResult!!
                return prev.copy(
                    currentVersion = currentVersion,
                    hasUpdate = compareSemver(prev.latestVersion, currentVersion) > 0,
                )
            }
            if (resp.code == 404) {
                return UpdateCheckResult(
                    currentVersion = currentVersion,
                    latestVersion = currentVersion,
                    hasUpdate = false,
                    releaseUrl = "https://github.com/$repo/releases",
                    releaseNotes = "暂未发布正式 Release",
                )
            }
            if (resp.code == 403 || resp.code == 429) {
                error("请求过于频繁，请稍后再试")
            }
            if (resp.code !in 200..299) {
                error("HTTP ${resp.code}")
            }
            resp.header("ETag")?.let { cachedApiEtag = it }
            val bodyStr = resp.body?.string().orEmpty()
            val obj = json.parseToJsonElement(bodyStr).jsonObject
            val tag = obj["tag_name"]?.jsonPrimitive?.content.orEmpty().trim()
            val htmlUrl = obj["html_url"]?.jsonPrimitive?.content.orEmpty().ifBlank { "https://github.com/$repo/releases" }
            val body = obj["body"]?.jsonPrimitive?.content.orEmpty()
            val normalizedLatest = tag.removePrefix("v").removePrefix("V").ifBlank { currentVersion }
            return UpdateCheckResult(
                currentVersion = currentVersion,
                latestVersion = normalizedLatest,
                hasUpdate = compareSemver(normalizedLatest, currentVersion) > 0,
                releaseUrl = htmlUrl,
                releaseNotes = body,
            )
        }
    }

    internal fun extractTagFromReleaseUrl(url: String): String? {
        val marker = "/releases/tag/"
        val idx = url.indexOf(marker)
        if (idx == -1) return null
        return url.substring(idx + marker.length)
            .substringBefore('?')
            .substringBefore('#')
            .trim('/')
            .takeIf { it.isNotEmpty() }
    }

    internal fun compareSemver(a: String, b: String): Int {
        val pa = a.removePrefix("v").removePrefix("V").substringBefore("-").split(".").map { it.toIntOrNull() ?: 0 }
        val pb = b.removePrefix("v").removePrefix("V").substringBefore("-").split(".").map { it.toIntOrNull() ?: 0 }
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }
}
