package renako.core.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Local folder sync backend (ideal for Syncthing, Nextcloud desktop folder, LAN mount, or testing).
 */
class LocalFolderBackend(
    private val rootDir: File,
) : RemoteStorageBackend {
    override val displayName: String = "LocalFolder(${rootDir.absolutePath})"

    init {
        rootDir.mkdirs()
    }

    override suspend fun listKeys(prefix: String): List<String> = withContext(Dispatchers.IO) {
        if (!rootDir.exists()) return@withContext emptyList()
        val normalizedPrefix = prefix.trimStart('/')
        val basePath = rootDir.toPath()
        rootDir.walkTopDown()
            .filter { it.isFile }
            .map { basePath.relativize(it.toPath()).toString().replace('\\', '/') }
            .filter { it.startsWith(normalizedPrefix) }
            .sorted()
            .toList()
    }

    override suspend fun get(key: String): ByteArray? = withContext(Dispatchers.IO) {
        val file = File(rootDir, key.trimStart('/'))
        if (file.exists() && file.isFile) file.readBytes() else null
    }

    override suspend fun put(key: String, bytes: ByteArray, contentType: String) = withContext(Dispatchers.IO) {
        val file = File(rootDir, key.trimStart('/'))
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    override suspend fun delete(key: String) = withContext(Dispatchers.IO) {
        val file = File(rootDir, key.trimStart('/'))
        if (file.exists() && file.isFile) {
            file.delete()
        }
    }

    override suspend fun exists(key: String): Boolean = withContext(Dispatchers.IO) {
        File(rootDir, key.trimStart('/')).exists()
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (!rootDir.exists()) rootDir.mkdirs()
            check(rootDir.isDirectory && rootDir.canWrite()) { "Directory is not writable: ${rootDir.absolutePath}" }
            "Connected to ${rootDir.absolutePath}"
        }
    }
}
