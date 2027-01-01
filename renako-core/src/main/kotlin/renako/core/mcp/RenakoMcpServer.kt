package renako.core.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import renako.core.canvas.ExcalidrawCodec
import renako.core.canvas.ExcalidrawElement
import renako.core.crdt.AutomergeVaultRepository
import renako.core.folio.ObsidianMarkdownParser
import renako.core.grid.CellCoord
import renako.core.grid.GridAutoFill
import renako.core.grid.GridCodec
import renako.core.model.NoteType
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Built-in local Model Context Protocol (MCP) Streamable HTTP JSON-RPC 2.0 server
 * allowing AI assistants (Claude, Cursor, Antigravity, etc.) to inspect, search, organize,
 * and edit Renako Automerge CRDT notes (Folio, Canvas, Grid), folders, and CAS resources.
 *
 * Endpoint: `http://127.0.0.1:<port>/mcp`
 */
class RenakoMcpServer(
    private val repository: AutomergeVaultRepository,
    private val pdfTextExtractor: (ByteArray) -> String = { "" },
    private val onVaultMutated: () -> Unit = {},
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var executor: ExecutorService? = null
    @Volatile
    var isRunning: Boolean = false
        private set
    @Volatile
    var boundPort: Int = 38471
        private set

    fun start(port: Int = 38471): Result<String> = runCatching {
        stop()
        val ss = ServerSocket(port, 50, InetAddress.getByName("127.0.0.1"))
        val pool = Executors.newCachedThreadPool { r ->
            Thread(r, "renako-mcp-worker").apply { isDaemon = true }
        }
        serverSocket = ss
        executor = pool
        boundPort = ss.localPort
        isRunning = true

        pool.execute {
            while (isRunning && !ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                pool.execute { handleClient(client) }
            }
        }
        "http://127.0.0.1:$boundPort/mcp"
    }

    fun stop() {
        isRunning = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { executor?.shutdownNow() }
        executor = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            runCatching {
                sock.soTimeout = 15_000
                val input = BufferedInputStream(sock.getInputStream())
                val requestLine = readAsciiLine(input) ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val rawPath = parts[1].substringBefore('?')

                val headers = linkedMapOf<String, String>()
                while (true) {
                    val line = readAsciiLine(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                    }
                }

                val out = sock.getOutputStream()
                val corsHeaders = "Access-Control-Allow-Origin: *\r\n" +
                    "Access-Control-Allow-Headers: Content-Type, Mcp-Session-Id\r\n" +
                    "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n"

                if (rawPath == "/health") {
                    val body = """{"status":"ok","server":"renako-mcp"}""".toByteArray(Charsets.UTF_8)
                    writeHttpResponse(out, 200, "OK", "application/json; charset=utf-8", corsHeaders, body)
                    return
                }

                if (rawPath != "/mcp") {
                    writeHttpResponse(out, 404, "Not Found", "text/plain; charset=utf-8", corsHeaders, "Not Found".toByteArray())
                    return
                }

                if (method == "OPTIONS") {
                    writeHttpResponse(out, 204, "No Content", null, corsHeaders, ByteArray(0))
                    return
                }
                if (method != "POST") {
                    writeHttpResponse(out, 405, "Method Not Allowed", null, corsHeaders, ByteArray(0))
                    return
                }

                val bodyBytes = readHttpBody(input, headers)
                val reqText = bodyBytes.toString(Charsets.UTF_8)
                val respObj = handleJsonRpc(reqText)
                if (respObj == null) {
                    writeHttpResponse(out, 202, "Accepted", null, corsHeaders, ByteArray(0))
                    return
                }
                val respBytes = respObj.toString().toByteArray(Charsets.UTF_8)
                writeHttpResponse(out, 200, "OK", "application/json; charset=utf-8", corsHeaders, respBytes)
            }
        }
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream(128)
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
            b = input.read()
        }
        return baos.toString(Charsets.US_ASCII)
    }

    private fun readHttpBody(input: BufferedInputStream, headers: Map<String, String>): ByteArray {
        val te = headers["transfer-encoding"]?.lowercase().orEmpty()
        if (te.contains("chunked")) {
            val out = ByteArrayOutputStream()
            while (true) {
                val sizeLine = readAsciiLine(input)?.trim()?.substringBefore(';') ?: break
                val chunkSize = sizeLine.toIntOrNull(16) ?: break
                if (chunkSize <= 0) {
                    readAsciiLine(input)
                    break
                }
                val buf = ByteArray(chunkSize)
                var read = 0
                while (read < chunkSize) {
                    val n = input.read(buf, read, chunkSize - read)
                    if (n <= 0) break
                    read += n
                }
                out.write(buf, 0, read)
                readAsciiLine(input) // trailing CRLF
            }
            return out.toByteArray()
        }
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength <= 0) return ByteArray(0)
        val buf = ByteArray(contentLength.coerceAtMost(8 * 1024 * 1024))
        var offset = 0
        while (offset < buf.size) {
            val n = input.read(buf, offset, buf.size - offset)
            if (n <= 0) break
            offset += n
        }
        return if (offset == buf.size) buf else buf.copyOf(offset)
    }

    private fun writeHttpResponse(
        out: java.io.OutputStream,
        statusCode: Int,
        reason: String,
        contentType: String?,
        extraHeaders: String,
        body: ByteArray,
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
        sb.append(extraHeaders)
        if (contentType != null) sb.append("Content-Type: ").append(contentType).append("\r\n")
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }

    internal fun handleJsonRpc(rawBody: String): JsonObject? {
        val req = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
            ?: return errorResp(null, -32700, "Parse error")
        val id = req["id"]
        val method = req["method"]?.jsonPrimitive?.content.orEmpty()
        val params = req["params"] as? JsonObject

        if (method.startsWith("notifications/")) return null

        return when (method) {
            "initialize" -> okResp(
                id,
                buildJsonObject {
                    put("protocolVersion", "2024-11-05")
                    put("capabilities", buildJsonObject { put("tools", buildJsonObject {}) })
                    put("serverInfo", buildJsonObject {
                        put("name", "renako-mcp")
                        put("version", renako.core.update.RenakoVersion.CURRENT)
                    })
                }
            )
            "ping" -> okResp(id, buildJsonObject {})
            "tools/list" -> okResp(id, buildJsonObject { put("tools", buildToolsList()) })
            "tools/call" -> {
                val toolName = params?.get("name")?.jsonPrimitive?.content.orEmpty()
                val args = params?.get("arguments") as? JsonObject ?: buildJsonObject {}
                okResp(id, executeTool(toolName, args))
            }
            else -> errorResp(id, -32601, "Method not found: $method")
        }
    }

    private fun executeTool(name: String, args: JsonObject): JsonObject {
        return runCatching {
            val textResult = when (name) {
                "list_notes" -> {
                    val folderFilter = args["folder"]?.jsonPrimitive?.content?.trim()
                    val typeFilter = args["type"]?.jsonPrimitive?.content?.trim()?.uppercase()
                    val tagFilter = args["tag"]?.jsonPrimitive?.content?.trim()?.removePrefix("#")
                    val notes = repository.listNotes().filter { n ->
                        (folderFilter.isNullOrEmpty() || n.meta.folder.equals(folderFilter, true)) &&
                            (typeFilter.isNullOrEmpty() || n.meta.type.name == typeFilter) &&
                            (tagFilter.isNullOrEmpty() || n.meta.tags.any { it.equals(tagFilter, true) })
                    }
                    buildJsonArray {
                        notes.forEach { n ->
                            add(buildJsonObject {
                                put("id", n.meta.id)
                                put("title", n.meta.title)
                                put("type", n.meta.type.name)
                                put("folder", n.meta.folder)
                                put("pinned", n.meta.pinned)
                                put("tags", buildJsonArray { n.meta.tags.forEach { add(JsonPrimitive(it)) } })
                                put("preview", n.preview)
                            })
                        }
                    }.toString()
                }
                "read_note" -> {
                    val noteId = args["note_id"]?.jsonPrimitive?.content ?: error("Missing note_id")
                    val meta = repository.getNoteMeta(noteId) ?: error("Note not found: $noteId")
                    val body = when (meta.type) {
                        NoteType.FOLIO -> repository.readFolioContent(noteId)
                        NoteType.CANVAS -> ExcalidrawCodec.encode(repository.readCanvasDocument(noteId))
                        NoteType.GRID -> GridCodec.exportCsv(repository.readGridDocument(noteId), evaluateFormulas = true)
                    }
                    buildJsonObject {
                        put("id", meta.id)
                        put("title", meta.title)
                        put("type", meta.type.name)
                        put("folder", meta.folder)
                        put("content", body)
                    }.toString()
                }
                "create_note" -> {
                    val typeStr = args["type"]?.jsonPrimitive?.content?.uppercase() ?: "FOLIO"
                    val type = runCatching { NoteType.valueOf(typeStr) }.getOrDefault(NoteType.FOLIO)
                    val title = args["title"]?.jsonPrimitive?.content.orEmpty()
                    val folder = args["folder"]?.jsonPrimitive?.content.orEmpty()
                    val content = args["content"]?.jsonPrimitive?.content.orEmpty()
                    val meta = repository.createNote(type, title, folder)
                    if (type == NoteType.FOLIO && content.isNotEmpty()) {
                        repository.updateFolioContent(meta.id, content)
                    }
                    onVaultMutated()
                    buildJsonObject {
                        put("id", meta.id)
                        put("title", meta.title)
                        put("type", meta.type.name)
                        put("folder", meta.folder)
                    }.toString()
                }
                "rename_note" -> {
                    val noteId = args["note_id"]?.jsonPrimitive?.content ?: error("Missing note_id")
                    val title = args["title"]?.jsonPrimitive?.content ?: error("Missing title")
                    repository.renameNote(noteId, title)
                    onVaultMutated()
                    """{"status":"renamed","note_id":"$noteId","title":${JsonPrimitive(title)}}"""
                }
                "delete_note" -> {
                    val noteId = args["note_id"]?.jsonPrimitive?.content ?: error("Missing note_id")
                    repository.deleteNote(noteId)
                    onVaultMutated()
                    """{"status":"deleted","note_id":"$noteId"}"""
                }
                "toggle_pin_note" -> {
                    val noteId = args["note_id"]?.jsonPrimitive?.content ?: error("Missing note_id")
                    repository.togglePin(noteId)
                    onVaultMutated()
                    val pinned = repository.getNoteMeta(noteId)?.pinned ?: false
                    """{"status":"ok","note_id":"$noteId","pinned":$pinned}"""
                }
                "move_note_to_folder" -> {
                    val noteId = args["note_id"]?.jsonPrimitive?.content ?: error("Missing note_id")
                    val folder = args["folder"]?.jsonPrimitive?.content.orEmpty()
                    repository.moveNoteToFolder(noteId, folder)
                    onVaultMutated()
                    """{"status":"moved","note_id":"$noteId","folder":${JsonPrimitive(folder)}}"""
                }
                "update_folio" -> {
                    val noteId = args["note_id"]?.jsonPrimitive?.content ?: error("Missing note_id")
                    val markdown = args["markdown"]?.jsonPrimitive?.content ?: error("Missing markdown")
                    repository.updateFolioContent(noteId, markdown)
                    onVaultMutated()
                    """{"status":"updated","note_id":"$noteId"}"""
                }
                "append_folio" -> {
                    val noteId = args["note_id"]?.jsonPrimitive?.content ?: error("Missing note_id")
                    val markdown = args["markdown"]?.jsonPrimitive?.content ?: error("Missing markdown")
                    val current = repository.readFolioContent(noteId)
                    repository.updateFolioContent(noteId, current.trimEnd() + "\n\n" + markdown)
                    onVaultMutated()
                    """{"status":"appended","note_id":"$noteId"}"""
                }
                "replace_in_folio" -> {
                    val noteId = args["note_id"]?.jsonPrimitive?.content ?: error("Missing note_id")
                    val target = args["target"]?.jsonPrimitive?.content ?: error("Missing target")
                    val replacement = args["replacement"]?.jsonPrimitive?.content ?: error("Missing replacement")
                    val current = repository.readFolioContent(noteId)
                    if (!current.contains(target)) error("Target text not found in note $noteId")
                    val updated = current.replace(target, replacement)
                    repository.updateFolioContent(noteId, updated)
                    onVaultMutated()
                    """{"status":"replaced","note_id":"$noteId"}"""
                }
                "get_note_outline" -> {
                    val noteId = args["note_id"]?.jsonPrimitive?.content ?: error("Missing note_id")
                    val md = repository.readFolioContent(noteId)
                    val meta = ObsidianMarkdownParser.extractMetadata(md)
                    buildJsonObject {
                        put("headings", buildJsonArray {
                            meta.toc.forEach { h ->
                                add(buildJsonObject {
                                    put("level", h.level)
                                    put("text", h.text)
                                    put("line", h.lineIndex)
                                })
                            }
                        })
                        put("wikilinks", buildJsonArray { meta.wikilinks.forEach { add(JsonPrimitive(it)) } })
                        put("tags", buildJsonArray { meta.tags.forEach { add(JsonPrimitive(it)) } })
                        put("referenced_blobs", buildJsonArray { meta.referencedBlobs.forEach { add(JsonPrimitive(it)) } })
                    }.toString()
                }
                "get_backlinks" -> {
                    val title = args["title"]?.jsonPrimitive?.content?.trim() ?: error("Missing title")
                    val hits = repository.listNotes().filter { n ->
                        n.meta.type == NoteType.FOLIO &&
                            ObsidianMarkdownParser.extractMetadata(repository.readFolioContent(n.meta.id))
                                .wikilinks.any { it.equals(title, ignoreCase = true) }
                    }
                    buildJsonArray {
                        hits.forEach { n ->
                            add(buildJsonObject {
                                put("id", n.meta.id)
                                put("title", n.meta.title)
                                put("folder", n.meta.folder)
                            })
                        }
                    }.toString()
                }
                "search_notes" -> {
                    val q = args["query"]?.jsonPrimitive?.content.orEmpty().trim()
                    val matches = repository.listNotes().filter { n ->
                        n.meta.title.contains(q, true) || n.preview.contains(q, true) ||
                            (n.meta.type == NoteType.FOLIO && repository.readFolioContent(n.meta.id).contains(q, true))
                    }
                    buildJsonArray {
                        matches.forEach { n ->
                            add(buildJsonObject {
                                put("id", n.meta.id)
                                put("title", n.meta.title)
                                put("type", n.meta.type.name)
                                put("folder", n.meta.folder)
                            })
                        }
                    }.toString()
                }
                "list_folders" -> {
                    buildJsonArray {
                        repository.listFolders().forEach { add(JsonPrimitive(it)) }
                    }.toString()
                }
                "create_folder" -> {
                    val folder = args["folder"]?.jsonPrimitive?.content ?: error("Missing folder")
                    repository.createFolder(folder)
                    onVaultMutated()
                    """{"status":"created","folder":${JsonPrimitive(folder)}}"""
                }
                "rename_folder" -> {
                    val oldFolder = args["old_folder"]?.jsonPrimitive?.content ?: error("Missing old_folder")
                    val newFolder = args["new_folder"]?.jsonPrimitive?.content ?: error("Missing new_folder")
                    repository.renameFolder(oldFolder, newFolder)
                    onVaultMutated()
                    """{"status":"renamed","old_folder":${JsonPrimitive(oldFolder)},"new_folder":${JsonPrimitive(newFolder)}}"""
                }
                "delete_folder" -> {
                    val folder = args["folder"]?.jsonPrimitive?.content ?: error("Missing folder")
                    repository.deleteFolder(folder)
                    onVaultMutated()
                    """{"status":"deleted","folder":${JsonPrimitive(folder)}}"""
                }
                "update_grid_cell" -> {
                    val noteId = args["note_id"]?.jsonPrimitive?.content ?: error("Missing note_id")
                    val address = args["address"]?.jsonPrimitive?.content ?: error("Missing address")
                    val value = args["value"]?.jsonPrimitive?.content.orEmpty()
                    repository.updateGridCell(noteId, address, value)
                    onVaultMutated()
                    """{"status":"updated","note_id":"$noteId","address":"${address.uppercase()}"}"""
                }
                "autofill_grid_range" -> {
                    val noteId = args["note_id"]?.jsonPrimitive?.content ?: error("Missing note_id")
                    val srcRange = args["source_range"]?.jsonPrimitive?.content ?: error("Missing source_range (e.g. A1:A2)")
                    val tgtRange = args["target_range"]?.jsonPrimitive?.content ?: error("Missing target_range (e.g. A1:A10)")
                    val (s0, s1) = parseRange(srcRange)
                    val (t0, t1) = parseRange(tgtRange)
                    val grid = repository.readGridDocument(noteId)
                    val filled = GridAutoFill.computeAutoFill(
                        cells = grid.cells,
                        srcMinRow = minOf(s0.first, s1.first),
                        srcMaxRow = maxOf(s0.first, s1.first),
                        srcMinCol = minOf(s0.second, s1.second),
                        srcMaxCol = maxOf(s0.second, s1.second),
                        tgtMinRow = minOf(t0.first, t1.first),
                        tgtMaxRow = maxOf(t0.first, t1.first),
                        tgtMinCol = minOf(t0.second, t1.second),
                        tgtMaxCol = maxOf(t0.second, t1.second),
                    )
                    if (filled.isNotEmpty()) {
                        repository.updateGridDocument(noteId, grid.copy(cells = grid.cells + filled))
                        onVaultMutated()
                    }
                    buildJsonObject {
                        put("status", "autofilled")
                        put("filled_count", filled.size)
                        put("cells", buildJsonObject { filled.forEach { (k, v) -> put(k, v) } })
                    }.toString()
                }
                "add_canvas_element" -> {
                    val noteId = args["note_id"]?.jsonPrimitive?.content ?: error("Missing note_id")
                    val elType = args["element_type"]?.jsonPrimitive?.content?.lowercase() ?: "text"
                    val x = args["x"]?.jsonPrimitive?.doubleOrNull ?: 120.0
                    val y = args["y"]?.jsonPrimitive?.doubleOrNull ?: 120.0
                    val width = args["width"]?.jsonPrimitive?.doubleOrNull ?: 180.0
                    val height = args["height"]?.jsonPrimitive?.doubleOrNull ?: 80.0
                    val text = args["text"]?.jsonPrimitive?.content
                    val color = args["color"]?.jsonPrimitive?.content ?: "#1971c2"
                    val fileId = args["file_id"]?.jsonPrimitive?.content
                    val doc = repository.readCanvasDocument(noteId)
                    val el = ExcalidrawElement(
                        id = "mcp-${UUID.randomUUID().toString().take(8)}",
                        type = elType,
                        x = x,
                        y = y,
                        width = width,
                        height = height,
                        strokeColor = color,
                        text = text,
                        fileId = fileId,
                    )
                    repository.updateCanvasDocument(noteId, doc.copy(elements = doc.elements + el))
                    onVaultMutated()
                    """{"status":"added","element_id":"${el.id}","type":"$elType"}"""
                }
                "list_cas_resources" -> {
                    buildJsonArray {
                        repository.cas.listAllRefs().sortedBy { it.fileName.lowercase() }.forEach { r ->
                            add(buildJsonObject {
                                put("sha256", r.sha256)
                                put("file_name", r.fileName)
                                put("mime_type", r.mimeType)
                                put("size_bytes", r.sizeBytes)
                                put("uri", r.uri)
                            })
                        }
                    }.toString()
                }
                "rename_cas_resource" -> {
                    val sha = args["sha256"]?.jsonPrimitive?.content ?: error("Missing sha256")
                    val newName = args["file_name"]?.jsonPrimitive?.content ?: error("Missing file_name")
                    val updated = repository.cas.rename(sha, newName) ?: error("CAS resource not found: $sha")
                    onVaultMutated()
                    """{"status":"renamed","sha256":"${updated.sha256}","file_name":${JsonPrimitive(updated.fileName)}}"""
                }
                "delete_cas_resource" -> {
                    val sha = args["sha256"]?.jsonPrimitive?.content ?: error("Missing sha256")
                    val deleted = repository.cas.delete(sha)
                    onVaultMutated()
                    """{"status":"${if (deleted) "deleted" else "not_found"}","sha256":"$sha"}"""
                }
                "get_vault_stats" -> {
                    val allNotes = repository.listNotes()
                    val casRefs = repository.cas.listAllRefs()
                    val allTags = allNotes.flatMap { it.meta.tags }.distinct().sorted()
                    buildJsonObject {
                        put("total_notes", allNotes.size)
                        put("folio_count", allNotes.count { it.meta.type == NoteType.FOLIO })
                        put("canvas_count", allNotes.count { it.meta.type == NoteType.CANVAS })
                        put("grid_count", allNotes.count { it.meta.type == NoteType.GRID })
                        put("folder_count", repository.listFolders().size)
                        put("cas_resource_count", casRefs.size)
                        put("cas_total_bytes", casRefs.sumOf { it.sizeBytes })
                        put("tags", buildJsonArray { allTags.forEach { add(JsonPrimitive(it)) } })
                    }.toString()
                }
                "read_pdf_text" -> {
                    val sha = args["sha256"]?.jsonPrimitive?.content ?: error("Missing sha256")
                    val bytes = repository.cas.getBytes(sha) ?: error("CAS PDF not found: $sha")
                    val text = pdfTextExtractor(bytes)
                    buildJsonObject {
                        put("sha256", sha)
                        put("text", text.take(40_000))
                    }.toString()
                }
                "export_canvas_pdf_summary" -> {
                    val noteId = args["note_id"]?.jsonPrimitive?.content ?: error("Missing note_id")
                    val meta = repository.getNoteMeta(noteId) ?: error("Canvas note not found: $noteId")
                    val md = renako.core.crdt.VaultMaintenance.buildCanvasAnnotationSummaryMarkdown(meta.title, repository, noteId)
                    buildJsonObject {
                        put("canvas_id", noteId)
                        put("title", meta.title)
                        put("summary_markdown", md)
                    }.toString()
                }
                "find_orphan_cas" -> {
                    val orphans = renako.core.crdt.VaultMaintenance.findOrphanCasBlobs(repository)
                    buildJsonArray {
                        orphans.forEach { r ->
                            add(buildJsonObject {
                                put("sha256", r.sha256)
                                put("file_name", r.fileName)
                                put("size_bytes", r.sizeBytes)
                            })
                        }
                    }.toString()
                }
                "get_note_history" -> {
                    val noteId = args["note_id"]?.jsonPrimitive?.content ?: error("Missing note_id")
                    buildJsonArray {
                        repository.listHistorySnapshots(noteId).forEach { s ->
                            add(buildJsonObject {
                                put("snapshot_id", s.id)
                                put("timestamp_ms", s.timestampMs)
                                put("preview", s.preview)
                            })
                        }
                    }.toString()
                }
                else -> error("Unknown tool: $name")
            }
            buildJsonObject {
                put("content", buildJsonArray {
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", textResult)
                    })
                })
            }
        }.getOrElse { err ->
            buildJsonObject {
                put("isError", true)
                put("content", buildJsonArray {
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", err.message ?: "Tool execution failed")
                    })
                })
            }
        }
    }

    private fun parseRange(rangeStr: String): Pair<Pair<Int, Int>, Pair<Int, Int>> {
        val parts = rangeStr.trim().split(":")
        val a = CellCoord.parseAddress(parts[0].trim()) ?: error("Invalid cell address: ${parts[0]}")
        val b = if (parts.size >= 2) CellCoord.parseAddress(parts[1].trim()) ?: error("Invalid cell address: ${parts[1]}") else a
        return a to b
    }

    private fun buildToolsList(): JsonArray = buildJsonArray {
        fun tool(name: String, desc: String, props: Map<String, String>, required: List<String> = emptyList()) {
            add(buildJsonObject {
                put("name", name)
                put("description", desc)
                put("inputSchema", buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject {
                        props.forEach { (k, v) ->
                            put(k, buildJsonObject {
                                put("type", "string")
                                put("description", v)
                            })
                        }
                    })
                    if (required.isNotEmpty()) {
                        put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
                    }
                })
            })
        }

        tool("list_notes", "List notes in Renako vault with optional folder, type, or tag filter", mapOf("folder" to "Optional folder name", "type" to "FOLIO | CANVAS | GRID", "tag" to "Optional #tag filter"))
        tool("read_note", "Read full content of a note by ID", mapOf("note_id" to "Note UUID"), listOf("note_id"))
        tool("create_note", "Create a new Folio, Canvas, or Grid note", mapOf("type" to "FOLIO | CANVAS | GRID", "title" to "Note title", "folder" to "Optional folder name", "content" to "Initial Markdown content for FOLIO"), listOf("title"))
        tool("rename_note", "Rename an existing note", mapOf("note_id" to "Note UUID", "title" to "New title"), listOf("note_id", "title"))
        tool("delete_note", "Soft-delete a note by ID", mapOf("note_id" to "Note UUID"), listOf("note_id"))
        tool("toggle_pin_note", "Pin or unpin a note", mapOf("note_id" to "Note UUID"), listOf("note_id"))
        tool("move_note_to_folder", "Move a note into a folder (empty string moves to root)", mapOf("note_id" to "Note UUID", "folder" to "Target folder"), listOf("note_id"))
        tool("update_folio", "Replace Markdown content of a Folio note", mapOf("note_id" to "Note UUID", "markdown" to "Full Markdown content"), listOf("note_id", "markdown"))
        tool("append_folio", "Append Markdown content to the end of a Folio note", mapOf("note_id" to "Note UUID", "markdown" to "Markdown snippet to append"), listOf("note_id", "markdown"))
        tool("replace_in_folio", "Surgical find-and-replace inside a Folio Markdown note", mapOf("note_id" to "Note UUID", "target" to "Exact text to replace", "replacement" to "Replacement text"), listOf("note_id", "target", "replacement"))
        tool("get_note_outline", "Extract headings TOC, wikilinks, tags, and CAS blob refs of a Folio note", mapOf("note_id" to "Note UUID"), listOf("note_id"))
        tool("get_backlinks", "Find all notes that link to a given note title via [[wikilinks]]", mapOf("title" to "Target note title"), listOf("title"))
        tool("search_notes", "Search notes by title, preview, or Markdown body", mapOf("query" to "Search keyword"), listOf("query"))
        tool("list_folders", "List all folders in the vault (including empty folders)", emptyMap())
        tool("create_folder", "Create a new empty folder", mapOf("folder" to "Folder path/name"), listOf("folder"))
        tool("rename_folder", "Rename a folder and update all notes inside it", mapOf("old_folder" to "Existing folder name", "new_folder" to "New folder name"), listOf("old_folder", "new_folder"))
        tool("delete_folder", "Delete a folder (notes inside move to root)", mapOf("folder" to "Folder name"), listOf("folder"))
        tool("update_grid_cell", "Set a cell value or Excel formula in a Grid note", mapOf("note_id" to "Grid note UUID", "address" to "Cell address e.g. B2", "value" to "Raw value or =FORMULA"), listOf("note_id", "address", "value"))
        tool("autofill_grid_range", "Excel-style smart auto-fill from source_range to target_range (shifts formulas, continues sequences)", mapOf("note_id" to "Grid note UUID", "source_range" to "e.g. A1:A2", "target_range" to "e.g. A1:A10"), listOf("note_id", "source_range", "target_range"))
        tool("add_canvas_element", "Add a shape, text annotation, or CAS image onto a Canvas note", mapOf("note_id" to "Canvas note UUID", "element_type" to "rectangle | ellipse | diamond | text | image", "x" to "X coordinate", "y" to "Y coordinate", "width" to "Width", "height" to "Height", "text" to "Text content (for text)", "color" to "Hex color e.g. #1971c2", "file_id" to "CAS SHA-256 hash (for image)"), listOf("note_id"))
        tool("list_cas_resources", "List all content-addressed binary resources (images, PDFs) in the vault", emptyMap())
        tool("rename_cas_resource", "Rename a CAS resource file", mapOf("sha256" to "64-char SHA-256 hash", "file_name" to "New file name"), listOf("sha256", "file_name"))
        tool("delete_cas_resource", "Delete a CAS resource from local storage", mapOf("sha256" to "64-char SHA-256 hash"), listOf("sha256"))
        tool("get_vault_stats", "Return vault overview statistics (note counts, folders, tags, CAS storage size)", emptyMap())
        tool("read_pdf_text", "Extract full plain text from a PDF stored in CAS by its SHA-256 hash", mapOf("sha256" to "64-char SHA-256 hash of the PDF in CAS"), listOf("sha256"))
        tool("export_canvas_pdf_summary", "Generate a Markdown summary of all text annotations and highlights on a Canvas PDF note", mapOf("note_id" to "Canvas note UUID"), listOf("note_id"))
        tool("find_orphan_cas", "Find all CAS binary resources not referenced by any active note", emptyMap())
        tool("get_note_history", "List local timeline history snapshots of a note", mapOf("note_id" to "Note UUID"), listOf("note_id"))
    }

    private fun okResp(id: JsonElement?, result: JsonObject): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        if (id != null) put("id", id)
        put("result", result)
    }

    private fun errorResp(id: JsonElement?, code: Int, message: String): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        if (id != null) put("id", id)
        put("error", buildJsonObject {
            put("code", code)
            put("message", message)
        })
    }
}
