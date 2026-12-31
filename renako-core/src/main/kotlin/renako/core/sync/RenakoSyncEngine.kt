package renako.core.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import renako.core.cas.ContentAddressedStore
import renako.core.crdt.AutomergeVaultRepository
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@Serializable
private data class DeviceManifest(
    val deviceId: String,
    val indexHash: String = "",
    val notes: Map<String, String> = emptyMap(),
    val updatedAt: Long = 0L,
)

@Serializable
private data class SyncV2State(
    var uploadedIndexHash: String = "",
    val uploadedNoteHashes: MutableMap<String, String> = mutableMapOf(),
    val mergedRemoteHashes: MutableMap<String, String> = mutableMapOf(),
    var legacyCleaned: Boolean = false,
)

/**
 * Compact, fixed-file-count serverless multi-device CRDT + CAS sync engine (v2).
 *
 * Remote storage layout (zero file accumulation!):
 *   v2/manifest/<deviceId>.json           — Tiny per-device hash manifest (1 file per device)
 *   v2/index/<deviceId>.am                — Per-device Automerge index (overwritten in-place)
 *   v2/notes/<noteId>__<deviceId>.am      — Per-note per-device Automerge doc (overwritten in-place)
 *   blobs/sha256/<aa>/<bb>/<hash>         — Immutable deduplicated CAS media blobs
 *   blobs/meta/<hash>.json                — CAS blob metadata
 *
 * Because each device only writes its own `<deviceId>` slots, concurrent offline edits never
 * overwrite each other, and repeated edits overwrite the same slot in-place instead of piling up files.
 */
class RenakoSyncEngine(
    private val repository: AutomergeVaultRepository,
) {
    private val deviceIdFile = File(repository.vaultDir, "device_id.txt")
    private val stateFile = File(repository.vaultDir, "sync_v2_state.json")
    private val configFile = File(repository.vaultDir, "sync_config.json")
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }
    private val syncMutex = Mutex()
    private val uploadedBlobHashes: MutableSet<String> = ConcurrentHashMap.newKeySet()

    val deviceId: String = loadOrCreateDeviceId()

    fun loadConfig(): SyncConfig {
        if (!configFile.exists()) return SyncConfig()
        return runCatching { json.decodeFromString<SyncConfig>(configFile.readText()) }
            .getOrDefault(SyncConfig())
    }

    fun saveConfig(config: SyncConfig) {
        configFile.parentFile?.mkdirs()
        configFile.writeText(json.encodeToString(config))
    }

    private fun activePassphrase(): String = loadConfig().e2eePassphrase

    private fun enc(bytes: ByteArray, passphrase: String): ByteArray =
        if (passphrase.isBlank()) bytes else VaultCrypto.encrypt(bytes, passphrase)

    private fun dec(bytes: ByteArray, passphrase: String): ByteArray =
        VaultCrypto.decrypt(bytes, passphrase)

    /**
     * Ultra-fast incremental push triggered right after local edits (ZERO listKeys calls, ZERO extra files).
     * Overwrites only this device's dirty note/index slots and updates its tiny manifest in-place.
     */
    suspend fun pushIncremental(
        backend: RemoteStorageBackend,
        dirtyNoteIds: Set<String>,
        dirtyIndex: Boolean,
        dirtyBlobs: Boolean,
        e2eePassphrase: String = activePassphrase(),
    ): SyncReport = syncMutex.withLock {
        coroutineScope {
            val errors = Collections.synchronizedList(mutableListOf<String>())
            val uploadedDocs = AtomicInteger(0)
            val uploadedBlobs = AtomicInteger(0)
            val sem = Semaphore(8)
            val state = loadState()
            val manifestChanged = AtomicBoolean(false)

            val jobs = mutableListOf<kotlinx.coroutines.Deferred<Unit>>()

            if (dirtyIndex) {
                jobs += async(Dispatchers.IO) {
                    runCatching {
                        val bytes = repository.exportIndexBytes()
                        val hash = ContentAddressedStore.sha256Hex(bytes)
                        if (hash != state.uploadedIndexHash) {
                            sem.withPermit { backend.put(indexKey(deviceId), enc(bytes, e2eePassphrase)) }
                            synchronized(state) { state.uploadedIndexHash = hash }
                            uploadedDocs.incrementAndGet()
                            manifestChanged.set(true)
                        }
                    }.onFailure { errors.add("推送索引失败: ${it.message}") }
                    Unit
                }
            }

            for (noteId in dirtyNoteIds) {
                jobs += async(Dispatchers.IO) {
                    runCatching {
                        val meta = repository.getNoteMeta(noteId)
                        if (meta?.deleted == true) {
                            val hadSlot = synchronized(state) { state.uploadedNoteHashes.remove(noteId) != null }
                            if (hadSlot) {
                                sem.withPermit { backend.delete(noteKey(noteId, deviceId)) }
                                manifestChanged.set(true)
                            }
                            return@async
                        }
                        val bytes = repository.exportNoteDocBytes(noteId) ?: return@async
                        val hash = ContentAddressedStore.sha256Hex(bytes)
                        val prev = synchronized(state) { state.uploadedNoteHashes[noteId] }
                        if (hash != prev) {
                            sem.withPermit { backend.put(noteKey(noteId, deviceId), enc(bytes, e2eePassphrase)) }
                            synchronized(state) { state.uploadedNoteHashes[noteId] = hash }
                            uploadedDocs.incrementAndGet()
                            manifestChanged.set(true)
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
                                backend.put(repository.cas.relativeKey(hash), enc(bytes, e2eePassphrase), meta?.mimeType ?: "application/octet-stream")
                                if (meta != null) {
                                    backend.put(
                                        "blobs/meta/$hash.json",
                                        enc(json.encodeToString(meta).toByteArray(Charsets.UTF_8), e2eePassphrase),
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

            if (manifestChanged.get()) {
                runCatching {
                    val manifest = DeviceManifest(
                        deviceId = deviceId,
                        indexHash = state.uploadedIndexHash,
                        notes = state.uploadedNoteHashes.toMap(),
                        updatedAt = System.currentTimeMillis(),
                    )
                    backend.put(
                        manifestKey(deviceId),
                        json.encodeToString(manifest).toByteArray(Charsets.UTF_8),
                        "application/json",
                    )
                }.onFailure { errors.add("更新清单失败: ${it.message}") }
                saveState(state)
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
     * Full bidirectional parallel CRDT + CAS sync (v2).
     * Lists only `v2/manifest/` (1 tiny JSON per device) and `blobs/sha256/`, downloads only
     * remote slots whose SHA-256 changed, merges via Automerge, and overwrites our own slots in-place.
     */
    suspend fun sync(
        backend: RemoteStorageBackend,
        e2eePassphrase: String = activePassphrase(),
    ): SyncReport = syncMutex.withLock {
        coroutineScope {
            val errors = Collections.synchronizedList(mutableListOf<String>())
            val mergedDocs = AtomicInteger(0)
            val uploadedDocs = AtomicInteger(0)
            val downloadedBlobs = AtomicInteger(0)
            val uploadedBlobs = AtomicInteger(0)
            val mergedNoteIds = Collections.synchronizedSet(mutableSetOf<String>())
            val indexChanged = AtomicBoolean(false)
            val sem = Semaphore(8)
            val state = loadState()

            // 0. One-time cleanup of legacy v1 `crdt/` snapshot bloat (if any exists on remote)
            if (!state.legacyCleaned) {
                runCatching {
                    val legacyIndex = runCatching { backend.listKeys("crdt/index/") }.getOrDefault(emptyList())
                    val legacyNotes = runCatching { backend.listKeys("crdt/notes/") }.getOrDefault(emptyList())
                    val legacyAll = (legacyIndex + legacyNotes).filter { it.endsWith(".am") }
                    if (legacyAll.isNotEmpty()) {
                        legacyAll.map { oldKey ->
                            async(Dispatchers.IO) {
                                sem.withPermit { runCatching { backend.delete(oldKey) } }
                            }
                        }.awaitAll()
                    }
                    state.legacyCleaned = true
                }
            }

            // 1. Parallel listing of device manifests & CAS blobs
            val manifestListDeferred = async(Dispatchers.IO) {
                runCatching { backend.listKeys("v2/manifest/").filter { it.endsWith(".json") } }
                    .onFailure { errors.add("列出设备清单失败: ${it.message}") }
                    .getOrDefault(emptyList())
            }
            val blobsListDeferred = async(Dispatchers.IO) {
                runCatching { backend.listKeys("blobs/sha256/").toSet() }
                    .onFailure { errors.add("列出资源失败: ${it.message}") }
                    .getOrDefault(emptySet())
            }

            val remoteManifestKeys = manifestListDeferred.await()
            val remoteBlobKeys = blobsListDeferred.await()
            if (errors.size >= 2 && remoteManifestKeys.isEmpty()) {
                return@coroutineScope SyncReport(0, 0, 0, 0, errors = errors.toList())
            }

            // 2. Download all OTHER devices' manifests
            val myManifestKey = manifestKey(deviceId)
            val otherManifests = remoteManifestKeys
                .filter { it != myManifestKey }
                .map { key ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            runCatching {
                                val bytes = backend.get(key) ?: return@runCatching null
                                json.decodeFromString<DeviceManifest>(bytes.decodeToString())
                            }.onFailure { errors.add("读取设备清单失败 ($key): ${it.message}") }.getOrNull()
                        }
                    }
                }.awaitAll().filterNotNull()

            // 3. Pull & merge changed remote indices
            val remoteIndexJobs = otherManifests.mapNotNull { m ->
                if (m.indexHash.isBlank()) return@mapNotNull null
                val key = indexKey(m.deviceId)
                if (state.mergedRemoteHashes[key] == m.indexHash) return@mapNotNull null
                async(Dispatchers.IO) {
                    sem.withPermit {
                        runCatching { Triple(key, m.indexHash, backend.get(key)) }
                            .onFailure { errors.add("拉取索引失败 ($key): ${it.message}") }
                            .getOrNull()
                    }
                }
            }
            for ((key, remoteHash, bytes) in remoteIndexJobs.awaitAll().filterNotNull()) {
                if (bytes != null) {
                    runCatching {
                        val plain = dec(bytes, e2eePassphrase)
                        if (repository.mergeIndexBytes(plain)) {
                            mergedDocs.incrementAndGet()
                            indexChanged.set(true)
                        }
                        state.mergedRemoteHashes[key] = remoteHash
                    }.onFailure { errors.add("合并索引失败: ${it.message}") }
                }
            }

            // 4. Pull & merge changed remote notes
            val localNoteIds = repository.listLocalNoteDocIds()
            val notePullJobs = mutableListOf<kotlinx.coroutines.Deferred<Triple<String, Pair<String, String>, ByteArray?>?>>()
            for (m in otherManifests) {
                for ((noteId, remoteHash) in m.notes) {
                    val key = noteKey(noteId, m.deviceId)
                    if (state.mergedRemoteHashes[key] == remoteHash && noteId in localNoteIds) continue
                    notePullJobs += async(Dispatchers.IO) {
                        sem.withPermit {
                            runCatching { Triple(noteId, key to remoteHash, backend.get(key)) }
                                .onFailure { errors.add("拉取笔记失败 ($key): ${it.message}") }
                                .getOrNull()
                        }
                    }
                }
            }
            for ((noteId, keyAndHash, bytes) in notePullJobs.awaitAll().filterNotNull()) {
                if (bytes != null) {
                    runCatching {
                        val plain = dec(bytes, e2eePassphrase)
                        if (repository.mergeNoteDocBytes(noteId, plain)) {
                            mergedDocs.incrementAndGet()
                            mergedNoteIds.add(noteId)
                        }
                        state.mergedRemoteHashes[keyAndHash.first] = keyAndHash.second
                    }.onFailure { errors.add("合并笔记失败 ($noteId): ${it.message}") }
                }
            }

            // 5. Overwrite OUR OWN device slots in-place (only if changed!)
            val manifestDirty = AtomicBoolean(myManifestKey !in remoteManifestKeys)

            val localIndexUpload = async(Dispatchers.IO) {
                runCatching {
                    val localIndexBytes = repository.exportIndexBytes()
                    val localIndexHash = ContentAddressedStore.sha256Hex(localIndexBytes)
                    if (localIndexHash != state.uploadedIndexHash || myManifestKey !in remoteManifestKeys) {
                        sem.withPermit { backend.put(indexKey(deviceId), enc(localIndexBytes, e2eePassphrase)) }
                        synchronized(state) { state.uploadedIndexHash = localIndexHash }
                        uploadedDocs.incrementAndGet()
                        manifestDirty.set(true)
                    }
                }.onFailure { errors.add("上传索引失败: ${it.message}") }
            }

            val activeNoteIds = repository.listNotes(includeDeleted = false).map { it.meta.id }.toSet()
            val allLocalIds = repository.listLocalNoteDocIds()

            // Remove deleted notes from our own remote slots so remote stays spotless
            val deletedSlots = synchronized(state) { state.uploadedNoteHashes.keys.filter { it !in activeNoteIds } }
            val deleteJobs = deletedSlots.map { delId ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        runCatching {
                            backend.delete(noteKey(delId, deviceId))
                            synchronized(state) { state.uploadedNoteHashes.remove(delId) }
                            manifestDirty.set(true)
                        }
                    }
                }
            }

            val noteUploadJobs = allLocalIds.filter { it in activeNoteIds }.map { noteId ->
                async(Dispatchers.IO) {
                    runCatching {
                        val localBytes = repository.exportNoteDocBytes(noteId) ?: return@async
                        val localHash = ContentAddressedStore.sha256Hex(localBytes)
                        val prev = synchronized(state) { state.uploadedNoteHashes[noteId] }
                        if (localHash != prev || myManifestKey !in remoteManifestKeys) {
                            sem.withPermit { backend.put(noteKey(noteId, deviceId), enc(localBytes, e2eePassphrase)) }
                            synchronized(state) { state.uploadedNoteHashes[noteId] = localHash }
                            uploadedDocs.incrementAndGet()
                            manifestDirty.set(true)
                        }
                    }.onFailure { errors.add("上传笔记失败 ($noteId): ${it.message}") }
                }
            }

            // 6. Parallel CAS blob upload & download (strictly outside Automerge CRDT)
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
                            backend.put(relKey, enc(bytes, e2eePassphrase), meta?.mimeType ?: "application/octet-stream")
                            if (meta != null) {
                                backend.put(
                                    "blobs/meta/$hash.json",
                                    enc(json.encodeToString(meta).toByteArray(Charsets.UTF_8), e2eePassphrase),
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
                            val rawBytes = backend.get(relKey) ?: return@withPermit
                            val bytes = dec(rawBytes, e2eePassphrase)
                            val actualHash = ContentAddressedStore.sha256Hex(bytes)
                            if (actualHash != hash.lowercase()) {
                                errors.add("CAS 校验失败: $hash")
                                return@withPermit
                            }
                            val metaBytes = backend.get("blobs/meta/$hash.json")?.let { dec(it, e2eePassphrase) }
                            val meta = metaBytes?.let {
                                runCatching { json.decodeFromString<renako.core.model.BlobRef>(it.decodeToString()) }.getOrNull()
                            }
                            repository.cas.put(
                                bytes = bytes,
                                fileName = meta?.fileName ?: "$hash.bin",
                                mimeType = meta?.mimeType ?: "application/octet-stream",
                            )
                            downloadedBlobs.incrementAndGet()
                        }.onFailure { errors.add("下载资源失败 ($hash): ${it.message}") }
                    }
                }
            }

            localIndexUpload.await()
            deleteJobs.awaitAll()
            noteUploadJobs.awaitAll()
            blobUploadJobs.awaitAll()
            blobDownloadJobs.awaitAll()

            if (manifestDirty.get()) {
                runCatching {
                    val manifest = DeviceManifest(
                        deviceId = deviceId,
                        indexHash = state.uploadedIndexHash,
                        notes = state.uploadedNoteHashes.toMap(),
                        updatedAt = System.currentTimeMillis(),
                    )
                    backend.put(
                        myManifestKey,
                        json.encodeToString(manifest).toByteArray(Charsets.UTF_8),
                        "application/json",
                    )
                }.onFailure { errors.add("更新设备清单失败: ${it.message}") }
            }

            saveState(state)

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

    private fun manifestKey(devId: String): String = "v2/manifest/$devId.json"
    private fun indexKey(devId: String): String = "v2/index/$devId.am"
    private fun noteKey(noteId: String, devId: String): String = "v2/notes/${noteId}__$devId.am"

    private fun loadOrCreateDeviceId(): String {
        if (deviceIdFile.exists()) {
            val existing = deviceIdFile.readText().trim()
            if (existing.length in 6..32 && existing.all { it.isLetterOrDigit() }) return existing
        }
        val created = UUID.randomUUID().toString().replace("-", "").take(8)
        deviceIdFile.parentFile?.mkdirs()
        deviceIdFile.writeText(created)
        return created
    }

    private fun loadState(): SyncV2State {
        if (!stateFile.exists()) return SyncV2State()
        return runCatching { json.decodeFromString<SyncV2State>(stateFile.readText()) }
            .getOrDefault(SyncV2State())
    }

    private fun saveState(state: SyncV2State) {
        stateFile.parentFile?.mkdirs()
        val tmp = File(stateFile.parentFile, "${stateFile.name}.tmp")
        tmp.writeText(json.encodeToString(state))
        if (!tmp.renameTo(stateFile)) {
            tmp.copyTo(stateFile, overwrite = true)
            tmp.delete()
        }
    }
}
