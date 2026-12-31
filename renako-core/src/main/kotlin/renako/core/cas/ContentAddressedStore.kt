package renako.core.cas

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import renako.core.model.BlobRef
import java.io.File
import java.security.MessageDigest

/**
 * Content-Addressed Storage (CAS) for all non-note binary resources (PDFs, images, attachments).
 *
 * Design invariant:
 * Binary resources are NEVER placed inside Automerge CRDT documents.
 * Instead, they are hashed with SHA-256 and stored immutably at:
 *   `<rootDir>/blobs/sha256/<hh>/<hh>/<sha256>`
 * with metadata stored alongside in `<rootDir>/blobs/meta/<sha256>.json`.
 */
class ContentAddressedStore(
    private val rootDir: File,
) {
    private val blobsDir = File(rootDir, "blobs/sha256")
    private val metaDir = File(rootDir, "blobs/meta")
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    init {
        blobsDir.mkdirs()
        metaDir.mkdirs()
    }

    fun put(bytes: ByteArray, fileName: String, mimeType: String): BlobRef {
        val sha256 = sha256Hex(bytes)
        val target = blobFile(sha256)
        if (!target.exists()) {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "$sha256.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
        val ref = BlobRef(
            sha256 = sha256,
            fileName = fileName,
            mimeType = mimeType,
            sizeBytes = bytes.size.toLong(),
        )
        val metaFile = metaFile(sha256)
        if (!metaFile.exists()) {
            metaFile.parentFile?.mkdirs()
            metaFile.writeText(json.encodeToString(ref))
        }
        return ref
    }

    fun putFile(sourceFile: File, mimeType: String = guessMimeType(sourceFile.name)): BlobRef {
        require(sourceFile.exists() && sourceFile.isFile) { "Source file does not exist: ${sourceFile.absolutePath}" }
        return put(sourceFile.readBytes(), sourceFile.name, mimeType)
    }

    fun getBytes(sha256: String): ByteArray? {
        val file = blobFile(sha256)
        return if (file.exists()) file.readBytes() else null
    }

    fun getFile(sha256: String): File? {
        val file = blobFile(sha256)
        return if (file.exists()) file else null
    }

    fun getMeta(sha256: String): BlobRef? {
        val file = metaFile(sha256)
        if (!file.exists()) {
            val blob = blobFile(sha256)
            return if (blob.exists()) {
                BlobRef(sha256, sha256, "application/octet-stream", blob.length())
            } else {
                null
            }
        }
        return runCatching { json.decodeFromString<BlobRef>(file.readText()) }.getOrNull()
    }

    fun exists(sha256: String): Boolean = blobFile(sha256).exists()

    fun verify(sha256: String): Boolean {
        val bytes = getBytes(sha256) ?: return false
        return sha256Hex(bytes) == sha256.lowercase()
    }

    fun listHashes(): Set<String> {
        if (!blobsDir.exists()) return emptySet()
        return blobsDir.walkTopDown()
            .filter { it.isFile && it.name.length == 64 && !it.name.endsWith(".tmp") }
            .map { it.name.lowercase() }
            .toSet()
    }

    fun listAllRefs(): List<BlobRef> = listHashes().mapNotNull { getMeta(it) }

    fun rename(sha256: String, newFileName: String): BlobRef? {
        val clean = newFileName.trim()
        if (clean.isEmpty()) return null
        val existing = getMeta(sha256) ?: return null
        val updated = existing.copy(fileName = clean)
        val mf = metaFile(sha256)
        mf.parentFile?.mkdirs()
        mf.writeText(json.encodeToString(updated))
        return updated
    }

    fun delete(sha256: String): Boolean {
        val bf = blobFile(sha256)
        val mf = metaFile(sha256)
        val d1 = if (bf.exists()) bf.delete() else false
        if (mf.exists()) mf.delete()
        return d1
    }

    fun relativeKey(sha256: String): String {
        val normalized = normalizeHash(sha256)
        return "blobs/sha256/${normalized.substring(0, 2)}/${normalized.substring(2, 4)}/$normalized"
    }

    private fun blobFile(sha256: String): File {
        val normalized = normalizeHash(sha256)
        return File(blobsDir, "${normalized.substring(0, 2)}/${normalized.substring(2, 4)}/$normalized")
    }

    private fun metaFile(sha256: String): File {
        val normalized = normalizeHash(sha256)
        return File(metaDir, "$normalized.json")
    }

    private fun normalizeHash(sha256: String): String {
        val lower = sha256.lowercase()
        require(lower.length == 64 && lower.all { it in '0'..'9' || it in 'a'..'f' }) {
            "Invalid SHA-256 hash: $sha256"
        }
        return lower
    }

    companion object {
        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun guessMimeType(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
            "pdf" -> "application/pdf"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "svg" -> "image/svg+xml"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "mp4" -> "video/mp4"
            else -> "application/octet-stream"
        }
    }
}
