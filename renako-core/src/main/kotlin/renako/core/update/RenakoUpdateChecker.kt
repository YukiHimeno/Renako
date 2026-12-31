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
    const val CURRENT: String = "27.1.1.1"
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
 * Checks GitHub Releases API for newer versions of Renako (OkHttp — Desktop & Android compatible).
 */
object RenakoUpdateChecker {
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun checkForUpdates(
        repo: String = RenakoVersion.GITHUB_REPO,
        currentVersion: String = RenakoVersion.CURRENT,
    ): Result<UpdateCheckResult> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("https://api.github.com/repos/$repo/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Renako/$currentVersion")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.code == 404) {
                    return@runCatching UpdateCheckResult(
                        currentVersion = currentVersion,
                        latestVersion = currentVersion,
                        hasUpdate = false,
                        releaseUrl = "https://github.com/$repo/releases",
                        releaseNotes = "暂未发布正式 Release",
                    )
                }
                if (resp.code !in 200..299) {
                    error("HTTP ${resp.code}")
                }
                val bodyStr = resp.body?.string().orEmpty()
                val obj = json.parseToJsonElement(bodyStr).jsonObject
                val tag = obj["tag_name"]?.jsonPrimitive?.content.orEmpty().trim()
                val htmlUrl = obj["html_url"]?.jsonPrimitive?.content.orEmpty().ifBlank { "https://github.com/$repo/releases" }
                val body = obj["body"]?.jsonPrimitive?.content.orEmpty()
                val normalizedLatest = tag.removePrefix("v").removePrefix("V").ifBlank { currentVersion }
                val hasNewer = compareSemver(normalizedLatest, currentVersion) > 0
                UpdateCheckResult(
                    currentVersion = currentVersion,
                    latestVersion = normalizedLatest,
                    hasUpdate = hasNewer,
                    releaseUrl = htmlUrl,
                    releaseNotes = body,
                )
            }
        }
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
