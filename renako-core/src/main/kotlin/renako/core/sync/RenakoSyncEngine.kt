package renako.core.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import renako.core.cas.ContentAddressedStore
import renako.core.crdt.AutomergeVaultRepository
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * High-speed parallel serverless multi-device synchronization engine over S3 / WebDAV / LocalFolder.
 *
 * Designed for Notion-style seamless auto-sync:
 * - [pushIncremental] pushes ONLY dirty notes/index/blobs directly by content-addressed hash with ZERO listKeys calls.
 * - [sync] runs bounded 8-way parallel pull + merge + push and reports exact [SyncReport.mergedNoteIds] so the UI
 *   can hot-merge remote Automerge CRDT edits silently without disturbing local typing.
 * - Serialized with an internal [Mutex] so rapid edits and background polls never race.
 */
class RenakoSyncEngine(
    private val repository: AutomergeVaultRepository,
) {
    private val appliedFile = File(repository.vaultDir, "sync_applied_keys.txt")
    private val configFile = File(repository.vaultDir, "sync_config.json")
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }
    private val syncMutex = Mutex()
    private val uploadedBlobHashes: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun loadConfig(): SyncConfig {
        if (!configFile.exists()) return SyncConfig()
        return runCatching { json.decodeFromString<SyncConfig>(configFile.readText()) }
            .getOrDefault(SyncConfig())
    }

    fun saveConfig(config: SyncConfig) {
        configFile.parentFile?.mkdirs()
        configFile.writeText(json.encodeToString(config))
    }

    /**
     * Ultra-fast incremental push triggered right after local edits (zero remote directory listings).
     * Because Automerge snapshots and CAS blobs are immutable & content-addressed by SHA-256,
     * pushing directly by hash is 100% conflict-free and idempotent.
     */
    suspend fun pushIncremental(
        backend: RemoteStorageBackend,
        dirtyNoteIds: Set<String>,
        dirtyIndex: Boolean,
        dirtyBlobs: Boolean,
    ): SyncReport = syncMutex.withLock {
        coroutineScope {
            val errors = Collections.synchronizedList(mutableListOf<String>())
            val uploadedDocs = AtomicInteger(0)
            val uploadedBlobs = AtomicInteger(0)
            val sem = Semaphore(8)
            val appliedKeys = Collections.synchronizedSet(loadAppliedKeys().toMutableSet())

            val jobs = mutableListOf<kotlinx.coroutines.Deferred<Unit>>()

            if (dirtyIndex) {
                jobs += async(Dispatchers.IO) {
                    runCatching {
                        val bytes = repository.exportIndexBytes()
                        val hash = ContentAddressedStore.sha256Hex(bytes)
                        val key = "crdt/index/$hash.am"
                        if (key !in appliedKeys) {
                            sem.withPermit { backend.put(key, bytes) }
                            appliedKeys.add(key)
                            uploadedDocs.incrementAndGet()
                        }
                    }.onFailure { errors.add("推送索引失败: ${it.message}") }
                    Unit
                }
            }

            for (noteId in dirtyNoteIds) {
                jobs += async(Dispatchers.IO) {
                    runCatching {
                        val bytes = repository.exportNoteDocBytes(noteId) ?: return@async
                        val hash = ContentAddressedStore.sha256Hex(bytes)
                        val key = "crdt/notes/${noteId}__$hash.am"
                        if (key !in appliedKeys) {
                            sem.withPermit { backend.put(key, bytes) }
                            appliedKeys.add(key)
                            uploadedDocs.incrementAndGet()
                        }
                    }.onFailure { errors.add("推送笔记失败 ($noteId): ${it.message}") }
                    Unit
                }
            }

            if (dirtyBlobs) {
                val localHashes = repository.cas.listHashes()
                for (hash in localHashes) {
                    if (hash in uploadedBlobHashes) continue
                    jobs += async(Dispatchers.IO) {
                        sem.withPermit {
                            runCatching {
                                val bytes = repository.cas.getBytes(hash) ?: return@withPermit
                                val meta = repository.cas.getMeta(hash)
                                backend.put(repository.cas.relativeKey(hash), bytes, meta?.mimeType ?: "application/octet-stream")
                                if (meta != null) {
                                    backend.put(
                                        "blobs/meta/$hash.json",
                                        json.encodeToString(meta).toByteArray(Charsets.UTF_8),
                                        "application/json",
                                    )
                                }
                                uploadedBlobHashes.add(hash)
                                uploadedBlobs.incrementAndGet()
                            }.onFailure { errors.add("推送资源失败 ($hash): ${it.message}") }
                        }
                        Unit
                    }
                }
            }

            jobs.awaitAll()
            if (uploadedDocs.get() > 0) {
                saveAppliedKeys(appliedKeys)
            }
            SyncReport(
                mergedDocs = 0,
                uploadedDocs = uploadedDocs.get(),
                downloadedBlobs = 0,
                uploadedBlobs = uploadedBlobs.get(),
                errors = errors.toList(),
            )
        }
    }

    /**
     * Full bidirectional parallel CRDT + CAS sync.
     * Reports exact [SyncReport.mergedNoteIds] and [SyncReport.indexChanged] for zero-flicker live UI updates.
     */
    suspend fun sync(backend: RemoteStorageBackend): SyncReport = syncMutex.withLock {
        coroutineScope {
            val errors = Collections.synchronizedList(mutableListOf<String>())
            val mergedDocs = AtomicInteger(0)
            val uploadedDocs = AtomicInteger(0)
            val downloadedBlobs = AtomicInteger(0)
            val uploadedBlobs = AtomicInteger(0)
            val mergedNoteIds = Collections.synchronizedSet(mutableSetOf<String>())
            val indexChanged = AtomicBoolean(false)
            val sem = Semaphore(8)

            val appliedKeys = Collections.synchronizedSet(loadAppliedKeys().toMutableSet())

            // 0. Parallel remote listing of all 3 prefixes at once
            val indexListDeferred = async(Dispatchers.IO) {
                runCatching { backend.listKeys("crdt/index/").filter { it.endsWith(".am") } }
                    .onFailure { errors.add("列出索引失败: ${it.message}") }
                    .getOrDefault(emptyList())
            }
            val notesListDeferred = async(Dispatchers.IO) {
                runCatching { backend.listKeys("crdt/notes/").filter { it.endsWith(".am") } }
                    .onFailure { errors.add("列出笔记失败: ${it.message}") }
                    .getOrDefault(emptyList())
            }
            val blobsListDeferred = async(Dispatchers.IO) {
                runCatching { backend.listKeys("blobs/sha256/").toSet() }
                    .onFailure { errors.add("列出资源失败: ${it.message}") }
                    .getOrDefault(emptySet())
            }

            val remoteIndexKeys = indexListDeferred.await()
            val remoteNoteKeys = notesListDeferred.await()
            val remoteBlobKeys = blobsListDeferred.await()

            // If all 3 listings failed, bail early without corrupting appliedKeys
            if (errors.size >= 3 && remoteIndexKeys.isEmpty() && remoteNoteKeys.isEmpty()) {
                return@coroutineScope SyncReport(0, 0, 0, 0, errors = errors.toList())
            }

            // 1. Parallel pull & merge index snapshots
            val newIndexKeys = remoteIndexKeys.filter { it !in appliedKeys }
            val downloadedIndex = newIndexKeys.map { key ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        runCatching { key to backend.get(key) }
                            .onFailure { errors.add("拉取索引失败 ($key): ${it.message}") }
                            .getOrNull()
                    }
                }
            }.awaitAll().filterNotNull()

            for ((key, bytes) in downloadedIndex) {
                if (bytes != null) {
                    runCatching {
                        if (repository.mergeIndexBytes(bytes)) {
                            mergedDocs.incrementAndGet()
                            indexChanged.set(true)
                        }
                        appliedKeys.add(key)
                    }.onFailure { errors.add("合并索引失败: ${it.message}") }
                }
            }

            // Push local index if not yet on remote
            val remoteIndexSet = remoteIndexKeys.toSet()
            val localIndexUpload = async(Dispatchers.IO) {
                runCatching {
                    val localIndexBytes = repository.exportIndexBytes()
                    val localIndexHash = ContentAddressedStore.sha256Hex(localIndexBytes)
                    val localIndexKey = "crdt/index/$localIndexHash.am"
                    if (localIndexKey !in remoteIndexSet) {
                        sem.withPermit { backend.put(localIndexKey, localIndexBytes) }
                        uploadedDocs.incrementAndGet()
                    }
                    appliedKeys.add(localIndexKey)
                }.onFailure { errors.add("上传索引失败: ${it.message}") }
            }

            // 2. Parallel pull & merge per-note CRDT snapshots
            // Supports BOTH flat `crdt/notes/<noteId>__<hash>.am` (fast, 1 PROPFIND) and legacy `crdt/notes/<noteId>/<hash>.am`
            val localNoteIds = repository.listLocalNoteDocIds()
            val remoteByNoteId = mutableMapOf<String, MutableSet<String>>()
            val keysToPull = mutableListOf<Pair<String, String>>()
            for (key in remoteNoteKeys) {
                val noteId = extractNoteIdFromSnapshotKey(key) ?: continue
                remoteByNoteId.getOrPut(noteId) { mutableSetOf() }.add(key)
                // Always pull if key not yet applied OR if local note doc is missing (self-heals empty synced notes!)
                if (key !in appliedKeys || noteId !in localNoteIds) {
                    keysToPull.add(noteId to key)
                }
            }

            val pulledNotes = keysToPull.map { (noteId, key) ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        runCatching { Triple(noteId, key, backend.get(key)) }
                            .onFailure { errors.add("拉取笔记失败 ($key): ${it.message}") }
                            .getOrNull()
                    }
                }
            }.awaitAll().filterNotNull()

            for ((noteId, key, bytes) in pulledNotes) {
                if (bytes != null) {
                    runCatching {
                        if (repository.mergeNoteDocBytes(noteId, bytes)) {
                            mergedDocs.incrementAndGet()
                            mergedNoteIds.add(noteId)
                        }
                        appliedKeys.add(key)
                    }.onFailure { errors.add("合并笔记失败 ($noteId): ${it.message}") }
                }
            }

            // Parallel push local notes (flat key `crdt/notes/<noteId>__<hash>.am`)
            val allNoteIds = repository.listLocalNoteDocIds() + remoteByNoteId.keys
            val noteUploadJobs = allNoteIds.map { noteId ->
                async(Dispatchers.IO) {
                    runCatching {
                        val localBytes = repository.exportNoteDocBytes(noteId) ?: return@async
                        val localHash = ContentAddressedStore.sha256Hex(localBytes)
                        val localKey = "crdt/notes/${noteId}__$localHash.am"
                        if (localKey !in remoteByNoteId[noteId].orEmpty()) {
                            sem.withPermit { backend.put(localKey, localBytes) }
                            uploadedDocs.incrementAndGet()
                        }
                        appliedKeys.add(localKey)
                    }.onFailure { errors.add("上传笔记失败 ($noteId): ${it.message}") }
                }
            }

            // 3. Parallel CAS blob upload & download (strictly outside Automerge CRDT)
            val localHashes = repository.cas.listHashes()
            val neededHashes = repository.collectAllReferencedBlobs()

            val blobUploadJobs = localHashes.mapNotNull { hash ->
                val relKey = repository.cas.relativeKey(hash)
                if (relKey in remoteBlobKeys) {
                    uploadedBlobHashes.add(hash)
                    return@mapNotNull null
                }
                async(Dispatchers.IO) {
                    sem.withPermit {
                        runCatching {
                            val bytes = repository.cas.getBytes(hash) ?: return@withPermit
                            val meta = repository.cas.getMeta(hash)
                            backend.put(relKey, bytes, meta?.mimeType ?: "application/octet-stream")
                            if (meta != null) {
                                backend.put(
                                    "blobs/meta/$hash.json",
                                    json.encodeToString(meta).toByteArray(Charsets.UTF_8),
                                    "application/json",
                                )
                            }
                            uploadedBlobHashes.add(hash)
                            uploadedBlobs.incrementAndGet()
                        }.onFailure { errors.add("上传资源失败 ($hash): ${it.message}") }
                    }
                }
            }

            val blobDownloadJobs = neededHashes.mapNotNull { hash ->
                if (repository.cas.exists(hash)) return@mapNotNull null
                async(Dispatchers.IO) {
                    sem.withPermit {
                        runCatching {
                            val relKey = repository.cas.relativeKey(hash)
                            val bytes = backend.get(relKey) ?: return@withPermit
                            val actualHash = ContentAddressedStore.sha256Hex(bytes)
                            if (actualHash != hash.lowercase()) {
                                errors.add("CAS 校验失败: $hash")
                                return@withPermit
                            }
                            val metaBytes = backend.get("blobs/meta/$hash.json")
                            val meta = metaBytes?.let {
                                runCatching { json.decodeFromString<renako.core.model.BlobRef>(it.decodeToString()) }.getOrNull()
                            }
                            repository.cas.put(
                                bytes = bytes,
                                fileName = meta?.fileName ?: hash,
                                mimeType = meta?.mimeType ?: "application/octet-stream",
                            )
                            downloadedBlobs.incrementAndGet()
                        }.onFailure { errors.add("下载资源失败 ($hash): ${it.message}") }
                    }
                }
            }

            localIndexUpload.await()
            noteUploadJobs.awaitAll()
            blobUploadJobs.awaitAll()
            blobDownloadJobs.awaitAll()

            saveAppliedKeys(appliedKeys)
            SyncReport(
                mergedDocs = mergedDocs.get(),
                uploadedDocs = uploadedDocs.get(),
                downloadedBlobs = downloadedBlobs.get(),
                uploadedBlobs = uploadedBlobs.get(),
                mergedNoteIds = mergedNoteIds.toSet(),
                indexChanged = indexChanged.get(),
                errors = errors.toList(),
            )
        }
    }

    private fun extractNoteIdFromSnapshotKey(key: String): String? {
        val parts = key.split("/")
        if (parts.size >= 4 && parts[0] == "crdt" && parts[1] == "notes") {
            return parts[2]
        }
        if (parts.size == 3 && parts[0] == "crdt" && parts[1] == "notes") {
            val fileName = parts[2].removeSuffix(".am")
            val sepIdx = fileName.indexOf("__")
            if (sepIdx > 0) return fileName.substring(0, sepIdx)
        }
        return null
    }

    private fun loadAppliedKeys(): Set<String> {
        if (!appliedFile.exists()) return emptySet()
        return appliedFile.readLines().filter { it.isNotBlank() }.toSet()
    }

    private fun saveAppliedKeys(keys: Set<String>) {
        appliedFile.parentFile?.mkdirs()
        appliedFile.writeText(keys.sorted().joinToString("\n"))
    }
}
