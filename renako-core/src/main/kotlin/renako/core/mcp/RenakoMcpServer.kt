package renako.core.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import renako.core.crdt.AutomergeVaultRepository
import renako.core.model.NoteType
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * Built-in local Model Context Protocol (MCP) Streamable HTTP JSON-RPC 2.0 server
 * allowing AI assistants (Claude, Cursor, Antigravity, etc.) to read, search, create,
 * and edit Renako Automerge CRDT notes directly.
 *
 * Endpoint: `http://127.0.0.1:<port>/mcp`
 */
class RenakoMcpServer(
    private val repository: AutomergeVaultRepository,
    private val onVaultMutated: () -> Unit = {},
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private var server: com.sun.net.httpserver.HttpServer? = null
    @Volatile
    var isRunning: Boolean = false
        private set
    @Volatile
    var boundPort: Int = 38471
        private set

    fun start(port: Int = 38471): Result<String> = runCatching {
        stop()
        val http = com.sun.net.httpserver.HttpServer.create(InetSocketAddress("127.0.0.1", port), 0)
        http.executor = Executors.newCachedThreadPool()

        http.createContext("/health") { ex ->
            val body = """{"status":"ok","server":"renako-mcp"}""".toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        http.createContext("/mcp") { ex ->
            ex.responseHeaders.add("Access-Control-Allow-Origin", "*")
            ex.responseHeaders.add("Access-Control-Allow-Headers", "Content-Type, Mcp-Session-Id")
            ex.responseHeaders.add("Access-Control-Allow-Methods", "POST, OPTIONS")

            if (ex.requestMethod.equals("OPTIONS", ignoreCase = true)) {
                ex.sendResponseHeaders(204, -1)
                ex.close()
                return@createContext
            }
            if (!ex.requestMethod.equals("POST", ignoreCase = true)) {
                ex.sendResponseHeaders(405, -1)
                ex.close()
                return@createContext
            }

            val reqText = ex.requestBody.bufferedReader(Charsets.UTF_8).readText()
            val respObj = handleJsonRpc(reqText)
            if (respObj == null) {
                ex.sendResponseHeaders(202, -1)
                ex.close()
                return@createContext
            }
            val respBytes = respObj.toString().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            ex.sendResponseHeaders(200, respBytes.size.toLong())
            ex.responseBody.use { it.write(respBytes) }
        }

        http.start()
        server = http
        boundPort = http.address.port
        isRunning = true
        "http://127.0.0.1:$boundPort/mcp"
    }

    fun stop() {
        runCatching { server?.stop(0) }
        server = null
        isRunning = false
    }

    internal fun handleJsonRpc(rawBody: String): JsonObject? {
        val req = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
            ?: return errorResp(null, -32700, "Parse error")
        val id = req["id"]
        val method = req["method"]?.jsonPrimitive?.content.orEmpty()
        val params = req["params"] as? JsonObject

        // Notifications (no id) return null -> HTTP 202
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
                    val notes = repository.listNotes().filter { n ->
                        (folderFilter.isNullOrEmpty() || n.meta.folder.equals(folderFilter, true)) &&
                            (typeFilter.isNullOrEmpty() || n.meta.type.name == typeFilter)
                    }
                    buildJsonArray {
                        notes.forEach { n ->
                            add(buildJsonObject {
                                put("id", n.meta.id)
                                put("title", n.meta.title)
                                put("type", n.meta.type.name)
                                put("folder", n.meta.folder)
                                put("pinned", n.meta.pinned)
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
                        NoteType.CANVAS -> renako.core.canvas.ExcalidrawCodec.encode(repository.readCanvasDocument(noteId))
                        NoteType.GRID -> renako.core.grid.GridCodec.exportCsv(repository.readGridDocument(noteId), evaluateFormulas = true)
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
                "update_grid_cell" -> {
                    val noteId = args["note_id"]?.jsonPrimitive?.content ?: error("Missing note_id")
                    val address = args["address"]?.jsonPrimitive?.content ?: error("Missing address")
                    val value = args["value"]?.jsonPrimitive?.content.orEmpty()
                    repository.updateGridCell(noteId, address, value)
                    onVaultMutated()
                    """{"status":"updated","note_id":"$noteId","address":"${address.uppercase()}"}"""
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
                "delete_note" -> {
                    val noteId = args["note_id"]?.jsonPrimitive?.content ?: error("Missing note_id")
                    repository.deleteNote(noteId)
                    onVaultMutated()
                    """{"status":"deleted","note_id":"$noteId"}"""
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

        tool("list_notes", "List notes in Renako vault", mapOf("folder" to "Optional folder filter", "type" to "Optional FOLIO/CANVAS/GRID"))
        tool("read_note", "Read full content of a Renako note", mapOf("note_id" to "Note UUID"), listOf("note_id"))
        tool("create_note", "Create a new Renako note", mapOf("type" to "FOLIO, CANVAS, or GRID", "title" to "Note title", "folder" to "Optional folder name", "content" to "Initial Markdown content for FOLIO"), listOf("title"))
        tool("update_folio", "Replace Markdown content of a Folio note", mapOf("note_id" to "Note UUID", "markdown" to "Full Markdown text"), listOf("note_id", "markdown"))
        tool("append_folio", "Append Markdown content to a Folio note", mapOf("note_id" to "Note UUID", "markdown" to "Markdown snippet to append"), listOf("note_id", "markdown"))
        tool("update_grid_cell", "Set a cell value or formula in a Grid spreadsheet", mapOf("note_id" to "Grid note UUID", "address" to "Cell address like A1", "value" to "Value or formula like =SUM(A1:A5)"), listOf("note_id", "address", "value"))
        tool("search_notes", "Search Renako notes by keyword", mapOf("query" to "Search keyword"), listOf("query"))
        tool("delete_note", "Move a note to trash", mapOf("note_id" to "Note UUID"), listOf("note_id"))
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
