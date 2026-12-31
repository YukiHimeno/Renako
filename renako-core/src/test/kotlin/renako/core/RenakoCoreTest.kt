package renako.core

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import renako.core.canvas.ExcalidrawCodec
import renako.core.canvas.ExcalidrawDocument
import renako.core.canvas.ExcalidrawElement
import renako.core.canvas.PdfCanvasPage
import renako.core.cas.ContentAddressedStore
import renako.core.crdt.AutomergeVaultRepository
import renako.core.folio.MarkdownBlock
import renako.core.folio.ObsidianMarkdownParser
import renako.core.grid.CellValue
import renako.core.grid.FormulaEngine
import renako.core.grid.GridCodec
import renako.core.grid.GridDocument
import renako.core.model.NoteType
import renako.core.sync.LocalFolderBackend
import renako.core.sync.RenakoSyncEngine
import java.io.File

class RenakoCoreTest {

    @Test
    fun `content addressed store deduplicates and verifies sha256`(@TempDir tempDir: File) {
        val cas = ContentAddressedStore(tempDir)
        val payload = "%PDF-1.4 sample pdf binary payload".toByteArray()
        val ref1 = cas.put(payload, "paper.pdf", "application/pdf")
        val ref2 = cas.put(payload, "duplicate.pdf", "application/pdf")

        assertEquals(ref1.sha256, ref2.sha256)
        assertEquals(64, ref1.sha256.length)
        assertTrue(cas.exists(ref1.sha256))
        assertTrue(cas.verify(ref1.sha256))
        assertEquals(1, cas.listHashes().size)
        assertEquals("paper.pdf", cas.getMeta(ref1.sha256)?.fileName)
    }

    @Test
    fun `obsidian markdown parser handles headings tasks callouts wikilinks tags and cas embeds`() {
        val fakeHash = "a".repeat(64)
        val md = """
            # Renako Architecture
            - [ ] Implement CRDT sync #sync
            - [x] Implement CAS storage

            > [!NOTE] Important
            > Links to [[Design Doc]]

            | Engine | Format |
            | --- | --- |
            | Folio | .md |

            ![diagram](renako-blob://$fakeHash)
        """.trimIndent()

        val blocks = ObsidianMarkdownParser.parseBlocks(md)
        assertTrue(blocks.any { it is MarkdownBlock.Heading && it.level == 1 })
        assertTrue(blocks.any { it is MarkdownBlock.TaskItem && !it.checked })
        assertTrue(blocks.any { it is MarkdownBlock.TaskItem && it.checked })
        assertTrue(blocks.any { it is MarkdownBlock.Callout && it.kind == "note" })
        assertTrue(blocks.any { it is MarkdownBlock.Table && it.headers == listOf("Engine", "Format") })
        assertTrue(blocks.any { it is MarkdownBlock.ImageEmbed && it.blobSha256 == fakeHash })

        val meta = ObsidianMarkdownParser.extractMetadata(md)
        assertEquals(listOf("Design Doc"), meta.wikilinks)
        assertEquals(listOf("sync"), meta.tags)
        assertEquals(listOf(fakeHash), meta.referencedBlobs)

        val toggled = ObsidianMarkdownParser.toggleTaskAtLine(md, 1)
        assertTrue(toggled.lines()[1].contains("[x]"))
    }

    @Test
    fun `formula engine evaluates arithmetic ranges functions conditionals and detects cycles`() {
        val cells = mapOf(
            "A1" to "10",
            "A2" to "20",
            "A3" to "30",
            "B1" to "=SUM(A1:A3)",
            "B2" to "=AVERAGE(A1:A3)",
            "B3" to "=IF(B1>=60, \"OK\", \"LOW\")",
            "B4" to "=ROUND(10/3, 2)",
            "C1" to "=C2+1",
            "C2" to "=C1+1",
            "D1" to "=10/0",
        )
        val engine = FormulaEngine(cells)
        assertEquals("60", engine.evaluate("B1").displayString())
        assertEquals("20", engine.evaluate("B2").displayString())
        assertEquals("OK", engine.evaluate("B3").displayString())
        assertEquals("3.33", engine.evaluate("B4").displayString())
        assertEquals(CellValue.ErrorVal("#CYCLE!"), engine.evaluate("C1"))
        assertEquals(CellValue.ErrorVal("#DIV/0!"), engine.evaluate("D1"))

        val csv = GridCodec.exportCsv(GridDocument(cells = mapOf("A1" to "Total", "B1" to "=10+5")))
        assertTrue(csv.contains("Total,15"))
    }

    @Test
    fun `multi-device automerge crdt sync merges concurrent edits and syncs cas pdf blobs outside crdt`(@TempDir tempDir: File) = runBlocking {
        val deviceADir = File(tempDir, "deviceA")
        val deviceBDir = File(tempDir, "deviceB")
        val remoteDir = File(tempDir, "remoteS3Sim")

        val repoA = AutomergeVaultRepository(deviceADir)
        val repoB = AutomergeVaultRepository(deviceBDir)
        val syncA = RenakoSyncEngine(repoA)
        val syncB = RenakoSyncEngine(repoB)
        val remote = LocalFolderBackend(remoteDir)

        // Device A creates a Grid note and a Canvas note with a PDF attachment stored in CAS
        val grid = repoA.createNote(NoteType.GRID, "Shared Budget")
        repoA.updateGridCell(grid.id, "A1", "100")

        val pdfBytes = "%PDF-1.7 Renako PDF Annotation Test".toByteArray()
        val pdfRef = repoA.cas.put(pdfBytes, "spec.pdf", "application/pdf")
        val canvas = repoA.createNote(NoteType.CANVAS, "Annotated PDF")
        repoA.updateCanvasDocument(
            canvas.id,
            ExcalidrawDocument(
                elements = listOf(
                    ExcalidrawElement(id = "stroke-a", type = "freedraw", x = 50.0, y = 60.0, strokeColor = "#eab308", opacity = 40)
                ),
                renakoPdfPages = listOf(
                    PdfCanvasPage(id = "pdf-p0", pdfBlobSha256 = pdfRef.sha256, fileName = "spec.pdf", pageIndex = 0, totalPages = 1, x = 0.0, y = 0.0)
                ),
            ),
        )

        // Verify raw Automerge CRDT bytes do NOT contain the PDF binary payload
        val crdtBytes = repoA.exportNoteDocBytes(canvas.id)!!
        assertFalse(crdtBytes.decodeToString().contains("Renako PDF Annotation Test"))

        // Sync A -> Remote -> B
        val reportA1 = syncA.sync(remote)
        assertTrue(reportA1.isSuccess)
        assertEquals(1, reportA1.uploadedBlobs)

        val reportB1 = syncB.sync(remote)
        assertTrue(reportB1.isSuccess)
        assertEquals(1, reportB1.downloadedBlobs)
        assertTrue(repoB.cas.exists(pdfRef.sha256))
        assertTrue(repoB.cas.verify(pdfRef.sha256))

        // Concurrent edits on Device A and Device B (offline!)
        repoA.updateGridCell(grid.id, "A2", "200")
        repoB.updateGridCell(grid.id, "A3", "=SUM(A1:A2)")

        // Concurrent Canvas annotations on Device A and Device B
        val canvasA = repoA.readCanvasDocument(canvas.id)
        repoA.updateCanvasDocument(
            canvas.id,
            canvasA.copy(elements = canvasA.elements + ExcalidrawElement(id = "rect-a", type = "rectangle", x = 10.0, y = 10.0, width = 80.0, height = 40.0)),
        )
        val canvasB = repoB.readCanvasDocument(canvas.id)
        repoB.updateCanvasDocument(
            canvas.id,
            canvasB.copy(elements = canvasB.elements + ExcalidrawElement(id = "text-b", type = "text", x = 120.0, y = 120.0, text = "Note from B")),
        )

        // Sync both ways: A -> Remote, B -> Remote, A -> Remote
        assertTrue(syncA.sync(remote).isSuccess)
        assertTrue(syncB.sync(remote).isSuccess)
        assertTrue(syncA.sync(remote).isSuccess)

        // Verify both devices converged with ALL concurrent edits preserved!
        val mergedGridA = repoA.readGridDocument(grid.id)
        val mergedGridB = repoB.readGridDocument(grid.id)
        assertEquals(mergedGridA.cells, mergedGridB.cells)
        assertEquals("300", FormulaEngine(mergedGridA.cells).evaluate("A3").displayString())

        val mergedCanvasA = repoA.readCanvasDocument(canvas.id)
        val mergedCanvasB = repoB.readCanvasDocument(canvas.id)
        assertEquals(setOf("stroke-a", "rect-a", "text-b"), mergedCanvasA.elements.map { it.id }.toSet())
        assertEquals(mergedCanvasA.elements.map { it.id }.toSet(), mergedCanvasB.elements.map { it.id }.toSet())
        assertNotNull(ExcalidrawCodec.encode(mergedCanvasA))
    }

    @Test
    fun `webdav backend works on jdk 21 without reflection errors`(@TempDir tempDir: File) = runBlocking {
        val store = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/dav") { ex ->
            val rel = ex.requestURI.path.removePrefix("/dav").trim('/')
            when (ex.requestMethod) {
                "OPTIONS" -> {
                    ex.sendResponseHeaders(200, -1)
                }
                "MKCOL" -> {
                    ex.sendResponseHeaders(201, -1)
                }
                "PUT" -> {
                    store[rel] = ex.requestBody.readBytes()
                    ex.sendResponseHeaders(201, -1)
                }
                "GET" -> {
                    val data = store[rel]
                    if (data != null) {
                        ex.sendResponseHeaders(200, data.size.toLong())
                        ex.responseBody.write(data)
                    } else {
                        ex.sendResponseHeaders(404, -1)
                    }
                }
                "PROPFIND" -> {
                    val xml = buildString {
                        append("""<?xml version="1.0" encoding="utf-8"?><d:multistatus xmlns:d="DAV:">""")
                        store.keys.filter { rel.isEmpty() || it.startsWith(rel) }.forEach { k ->
                            append("<d:response><d:href>/dav/$k</d:href><d:propstat><d:prop><d:resourcetype/></d:prop></d:propstat></d:response>")
                        }
                        append("</d:multistatus>")
                    }.toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(207, xml.size.toLong())
                    ex.responseBody.write(xml)
                }
                else -> ex.sendResponseHeaders(405, -1)
            }
            ex.close()
        }
        server.start()
        try {
            val port = server.address.port
            val webdav = renako.core.sync.WebDavBackend("http://127.0.0.1:$port/dav", "user", "pass")
            assertTrue(webdav.testConnection().isSuccess)
            val repo = AutomergeVaultRepository(File(tempDir, "webdavVault"))
            val note = repo.createNote(NoteType.FOLIO, "WebDAV Test")
            repo.updateFolioContent(note.id, "# WebDAV 同步测试\n\n这段正文必须在另一台设备上完整同步出来！")
            val sync = RenakoSyncEngine(repo)
            val report = sync.sync(webdav)
            assertTrue(report.isSuccess, "Sync errors: ${report.errors}")
            assertTrue(report.uploadedDocs >= 2)

            // Device B pulls from the same WebDAV server and MUST see full non-empty note content!
            val repoB = AutomergeVaultRepository(File(tempDir, "webdavVaultB"))
            val syncB = RenakoSyncEngine(repoB)
            val reportB = syncB.sync(webdav)
            assertTrue(reportB.isSuccess, "SyncB errors: ${reportB.errors}")
            assertEquals(1, repoB.listNotes().size)
            assertTrue(repoB.readFolioContent(note.id).contains("这段正文必须在另一台设备上完整同步出来"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `latex mermaid sumif countif and concurrent folio crdt text merge work end to end`(@TempDir tempDir: File) = runBlocking {
        // 1. LaTeX & Mermaid AST parsing
        val md = """
            # Math & Graph

            $$\int_0^1 x^2\,dx = \frac{1}{3}$$

            ```mermaid
            flowchart LR
              A[Start] --> B[End]
            ```
        """.trimIndent()
        val blocks = ObsidianMarkdownParser.parseBlocks(md)
        assertTrue(blocks.any { it is MarkdownBlock.LatexBlock && it.expression.contains("\\frac{1}{3}") })
        assertTrue(blocks.any { it is MarkdownBlock.MermaidDiagram && it.source.contains("A[Start]") })

        // 2. Extended GridCraft formula functions (SUMIF, COUNTIF, SQRT, AND/OR, LEFT/RIGHT)
        val cells = mapOf(
            "A1" to "10", "A2" to "25", "A3" to "5", "A4" to "40",
            "B1" to "=SUMIF(A1:A4, \">=20\")",
            "B2" to "=COUNTIF(A1:A4, \">10\")",
            "B3" to "=SQRT(81)",
            "B4" to "=LEFT(\"Renako\", 3)",
            "B5" to "=AND(A1>0, A4=40)",
        )
        val fe = FormulaEngine(cells)
        assertEquals("65", fe.evaluate("B1").displayString())
        assertEquals("2", fe.evaluate("B2").displayString())
        assertEquals("9", fe.evaluate("B3").displayString())
        assertEquals("Ren", fe.evaluate("B4").displayString())
        assertEquals("TRUE", fe.evaluate("B5").displayString())

        // 3. Concurrent Automerge TEXT edits on two devices merge cleanly
        val repoA = AutomergeVaultRepository(File(tempDir, "folioA"))
        val repoB = AutomergeVaultRepository(File(tempDir, "folioB"))
        val remote = LocalFolderBackend(File(tempDir, "folioRemote"))
        val syncA = RenakoSyncEngine(repoA)
        val syncB = RenakoSyncEngine(repoB)

        val note = repoA.createNote(NoteType.FOLIO, "Shared Doc")
        repoA.updateFolioContent(note.id, "Line 1\nLine 2\n")
        assertTrue(syncA.sync(remote).isSuccess)
        assertTrue(syncB.sync(remote).isSuccess)

        // Device A edits top, Device B appends at bottom offline
        repoA.updateFolioContent(note.id, "# Header\nLine 1\nLine 2\n")
        repoB.updateFolioContent(note.id, "Line 1\nLine 2\nLine 3 from B")

        assertTrue(syncA.sync(remote).isSuccess)
        assertTrue(syncB.sync(remote).isSuccess)
        assertTrue(syncA.sync(remote).isSuccess)

        val mergedA = repoA.readFolioContent(note.id)
        val mergedB = repoB.readFolioContent(note.id)
        assertEquals(mergedA, mergedB)
        assertTrue(mergedA.contains("# Header"))
        assertTrue(mergedA.contains("Line 3 from B"))
    }

    @Test
    fun `seamless incremental push skips listKeys and reports exact mergedNoteIds`(@TempDir tempDir: File) = runBlocking {
        val backing = LocalFolderBackend(File(tempDir, "remote"))
        var listCalls = 0
        val spyBackend = object : renako.core.sync.RemoteStorageBackend by backing {
            override suspend fun listKeys(prefix: String): List<String> {
                listCalls++
                return backing.listKeys(prefix)
            }
        }

        val repoA = AutomergeVaultRepository(File(tempDir, "devA"))
        val repoB = AutomergeVaultRepository(File(tempDir, "devB"))
        val syncA = RenakoSyncEngine(repoA)
        val syncB = RenakoSyncEngine(repoB)

        val note = repoA.createNote(NoteType.FOLIO, "Notion Live")
        repoA.updateFolioContent(note.id, "Initial paragraph\n")

        // 1. Incremental push from Device A: ZERO listKeys calls!
        listCalls = 0
        val push1 = syncA.pushIncremental(spyBackend, dirtyNoteIds = setOf(note.id), dirtyIndex = true, dirtyBlobs = false)
        assertTrue(push1.isSuccess)
        assertEquals(0, listCalls, "pushIncremental must not call listKeys")
        assertEquals(2, push1.uploadedDocs, "Should upload index + dirty note")

        // 2. Duplicate incremental push with no edits uploads 0 docs
        val pushDup = syncA.pushIncremental(spyBackend, dirtyNoteIds = setOf(note.id), dirtyIndex = true, dirtyBlobs = false)
        assertTrue(pushDup.isSuccess)
        assertEquals(0, pushDup.uploadedDocs, "Identical snapshot must be deduplicated")

        // 3. Device B background poll pulls and receives exact mergedNoteIds
        val pullB = syncB.sync(spyBackend)
        assertTrue(pullB.isSuccess)
        assertTrue(pullB.hasRemoteChanges)
        assertTrue(pullB.indexChanged)
        assertTrue(note.id in pullB.mergedNoteIds)
        assertEquals("Initial paragraph\n", repoB.readFolioContent(note.id))

        // 4. Device B edits and pushes incrementally; Device A polls and hot-merges
        repoB.updateFolioContent(note.id, "Initial paragraph\nEdited silently on B")
        listCalls = 0
        val pushB = syncB.pushIncremental(spyBackend, dirtyNoteIds = setOf(note.id), dirtyIndex = false, dirtyBlobs = false)
        assertTrue(pushB.isSuccess)
        assertEquals(0, listCalls)
        assertEquals(1, pushB.uploadedDocs)

        val pullA = syncA.sync(spyBackend)
        assertTrue(pullA.isSuccess)
        assertEquals(setOf(note.id), pullA.mergedNoteIds)
        assertTrue(repoA.readFolioContent(note.id).contains("Edited silently on B"))
    }

    @Test
    fun `obsidian-graphs parser math evaluator and semver update comparator work`() {
        val src = """
            title: Demo Graph
            bounds: [-8, 5, 8, -5]
            elements:
              - {type: slider, def: [[1, 3], [5, 3], [0.5, 2, 4]], att: {name: "a"}}
              - {type: functiongraph, def: ["f:a * Math.sin(x)"], att: {name: "a*sin(x)"}}
              - {type: point, def: [1, 2], att: {name: "P"}}
        """.trimIndent()
        val parsed = renako.core.folio.FunctionGraphParser.parse(src)
        assertEquals("Demo Graph", parsed.title)
        assertEquals(-8.0, parsed.bounds.xMin)
        assertEquals(5.0, parsed.bounds.yMax)
        assertEquals(3, parsed.elements.size)

        val y1 = renako.core.folio.MathExpressionEvaluator.evaluate("a * sin(x)", kotlin.math.PI / 2.0, mapOf("a" to 2.5))
        assertEquals(2.5, y1, 1e-6)
        val y2 = renako.core.folio.MathExpressionEvaluator.evaluate("2x^2 + 3x - 1", 3.0)
        assertEquals(26.0, y2, 1e-6)

        assertTrue(renako.core.update.RenakoUpdateChecker.compareSemver("1.1.0", "1.0.0") > 0)
        assertEquals(0, renako.core.update.RenakoUpdateChecker.compareSemver("v1.0.0", "1.0.0"))
        assertTrue(renako.core.update.RenakoUpdateChecker.compareSemver("0.9.9", "1.0.0") < 0)
    }

    @Test
    fun `mcp server folders grid csv import and formula precedents work`(@TempDir tempDir: File) {
        val repo = AutomergeVaultRepository(File(tempDir, "mcpVault"))
        var mutated = 0
        val mcp = renako.core.mcp.RenakoMcpServer(repo) { mutated++ }

        val initResp = mcp.handleJsonRpc("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""")
        assertNotNull(initResp)
        assertTrue(initResp.toString().contains("renako-mcp"))

        val createResp = mcp.handleJsonRpc(
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"create_note","arguments":{"type":"FOLIO","title":"AI Note","folder":"工作","content":"# Hello from AI"}}}"""
        )
        assertNotNull(createResp)
        assertTrue(createResp.toString().contains("AI Note"))
        assertEquals(1, mutated)

        val notes = repo.listNotes()
        assertEquals(1, notes.size)
        assertEquals("工作", notes.first().meta.folder)
        assertEquals("# Hello from AI", repo.readFolioContent(notes.first().meta.id))

        repo.moveNoteToFolder(notes.first().meta.id, "归档")
        assertEquals("归档", repo.getNoteMeta(notes.first().meta.id)?.folder)

        // Grid CSV import & Formula precedent extraction
        val csvDoc = renako.core.grid.GridCodec.importCsv("Name,Price,Qty\nApple,10,3\nBanana,5,4\n")
        assertEquals("Apple", csvDoc.cells["A2"])
        assertEquals("10", csvDoc.cells["B2"])

        val refs = FormulaEngine.extractPrecedents("=SUM(D2:D4) + B2 * C2")
        assertEquals(listOf("D2:D4", "B2", "C2"), refs.map { it.token })
        assertEquals(listOf("D2", "D3", "D4"), refs[0].cells)
    }
}
