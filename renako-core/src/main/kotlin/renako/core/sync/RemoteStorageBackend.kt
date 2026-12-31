package renako.core.sync

import kotlinx.serialization.Serializable

/**
 * Abstract object/file storage backend for serverless multi-device sync.
 * Implemented by [S3Backend], [WebDavBackend], and [LocalFolderBackend].
 */
interface RemoteStorageBackend {
    val displayName: String

    /** Lists relative keys starting with [prefix] (e.g. "crdt/" or "blobs/sha256/"). */
    suspend fun listKeys(prefix: String): List<String>

    /** Downloads raw bytes for [key], or returns null if not found (404). */
    suspend fun get(key: String): ByteArray?

    /** Uploads [bytes] to [key], creating parent collections if needed (WebDAV). */
    suspend fun put(key: String, bytes: ByteArray, contentType: String = "application/octet-stream")

    /** Deletes [key] if it exists remotely (404 is treated as success). */
    suspend fun delete(key: String) {}

    /** Returns true if [key] exists remotely. */
    suspend fun exists(key: String): Boolean = get(key) != null

    /** Quick connectivity check. */
    suspend fun testConnection(): Result<String>
}

@Serializable
enum class SyncBackendType {
    NONE,
    LOCAL_FOLDER,
    WEBDAV,
    S3,
}

@Serializable
data class SyncConfig(
    val type: SyncBackendType = SyncBackendType.NONE,
    val autoSyncEnabled: Boolean = true,
    val syncIntervalSeconds: Int = 8,
    // Local folder
    val localFolderPath: String = "",
    // WebDAV
    val webdavUrl: String = "",
    val webdavUsername: String = "",
    val webdavPassword: String = "",
    // S3-compatible (AWS S3, Cloudflare R2, MinIO, OSS, COS)
    val s3Endpoint: String = "",
    val s3Region: String = "auto",
    val s3Bucket: String = "",
    val s3Prefix: String = "renako",
    val s3AccessKeyId: String = "",
    val s3SecretAccessKey: String = "",
    val s3PathStyle: Boolean = true,
    // End-to-End Encryption (blank = disabled; non-blank = AES-256-GCM before upload)
    val e2eePassphrase: String = "",
) {
    fun buildBackend(): RemoteStorageBackend? = when (type) {
        SyncBackendType.NONE -> null
        SyncBackendType.LOCAL_FOLDER -> {
            if (localFolderPath.isBlank()) null else LocalFolderBackend(java.io.File(localFolderPath))
        }
        SyncBackendType.WEBDAV -> {
            if (webdavUrl.isBlank()) null
            else WebDavBackend(webdavUrl, webdavUsername, webdavPassword)
        }
        SyncBackendType.S3 -> {
            if (s3Endpoint.isBlank() || s3Bucket.isBlank()) null
            else S3Backend(
                endpoint = s3Endpoint,
                region = s3Region.ifBlank { "us-east-1" },
                bucket = s3Bucket,
                prefix = s3Prefix,
                accessKeyId = s3AccessKeyId,
                secretAccessKey = s3SecretAccessKey,
                pathStyle = s3PathStyle,
            )
        }
    }
}

data class SyncReport(
    val mergedDocs: Int,
    val uploadedDocs: Int,
    val downloadedBlobs: Int,
    val uploadedBlobs: Int,
    val mergedNoteIds: Set<String> = emptySet(),
    val indexChanged: Boolean = false,
    val errors: List<String> = emptyList(),
) {
    val isSuccess: Boolean get() = errors.isEmpty()
    val hasRemoteChanges: Boolean get() = mergedDocs > 0 || downloadedBlobs > 0 || indexChanged
}
