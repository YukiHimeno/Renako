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
                "DELETE" -> {
                    store.remove(rel)
                    ex.sendResponseHeaders(204, -1)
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

        // LaTeX syntax inside obsidian-graphs blocks!
        val latexGraph = renako.core.folio.FunctionGraphParser.parse(
            """
            title: $\frac{\sin(x)}{x}$
            f(x) = \frac{\sin(x)}{x}
            y = \sqrt{x^{2} + 3} + \cos(\pi)
            """.trimIndent()
        )
        val curves = latexGraph.elements.filterIsInstance<renako.core.folio.GraphElement.FunctionCurve>()
        assertEquals(2, curves.size)
        assertEquals(kotlin.math.sin(1.0) / 1.0, renako.core.folio.MathExpressionEvaluator.evaluate(curves[0].expression, 1.0), 1e-6)
        assertEquals(1.0, renako.core.folio.MathExpressionEvaluator.evaluate(curves[1].expression, 1.0), 1e-6)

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

    @Test
    fun `first-class folders support empty creation rename and delete with persistence`(@TempDir tempDir: File) {
        val vaultDir = File(tempDir, "folderVault")
        val repo1 = AutomergeVaultRepository(vaultDir)

        // Create empty folders
        repo1.createFolder("待整理")
        repo1.createFolder("工作/项目A")
        assertTrue("待整理" in repo1.listFolders())
        assertTrue("工作/项目A" in repo1.listFolders())

        // Create note inside folder
        val n1 = repo1.createNote(NoteType.FOLIO, "需求文档", folder = "工作/项目A")
        assertEquals("工作/项目A", repo1.getNoteMeta(n1.id)?.folder)

        // Rename folder -> updates note folder and folder list
        repo1.renameFolder("工作/项目A", "工作/项目B")
        assertFalse("工作/项目A" in repo1.listFolders())
        assertTrue("工作/项目B" in repo1.listFolders())
        assertEquals("工作/项目B", repo1.getNoteMeta(n1.id)?.folder)

        // Re-open repo from disk -> empty folder and renamed folder persist
        val repo2 = AutomergeVaultRepository(vaultDir)
        assertTrue("待整理" in repo2.listFolders())
        assertTrue("工作/项目B" in repo2.listFolders())
        assertEquals("工作/项目B", repo2.getNoteMeta(n1.id)?.folder)

        // Delete nested folder -> note moves up to parent folder ("工作")
        repo2.deleteFolder("工作/项目B")
        assertFalse("工作/项目B" in repo2.listFolders())
        assertTrue("工作" in repo2.listFolders())
        assertEquals("工作", repo2.getNoteMeta(n1.id)?.folder)

        // Multi-level nested folder rename & move
        repo2.createFolder("工作/子目录/深层")
        val n2 = repo2.createNote(NoteType.FOLIO, "深层文档", folder = "工作/子目录/深层")
        repo2.renameFolder("工作", "研发")
        assertTrue("研发/子目录/深层" in repo2.listFolders())
        assertFalse("工作/子目录/深层" in repo2.listFolders())
        assertEquals("研发/子目录/深层", repo2.getNoteMeta(n2.id)?.folder)

        // Delete top-level folder -> notes move to root ("")
        repo2.deleteFolder("研发")
        assertFalse("研发" in repo2.listFolders())
        assertFalse("研发/子目录/深层" in repo2.listFolders())
        assertEquals("", repo2.getNoteMeta(n1.id)?.folder)
        assertEquals("", repo2.getNoteMeta(n2.id)?.folder)
    }

    @Test
    fun `v2 sync overwrites per-device slots in place without piling up files and cleans legacy crdt bloat`(@TempDir tempDir: File) = runBlocking {
        val remoteDir = File(tempDir, "remoteV2")
        val remote = LocalFolderBackend(remoteDir)

        // Seed legacy v1 bloat files
        remote.put("crdt/index/oldhash1.am", byteArrayOf(1, 2, 3))
        remote.put("crdt/notes/fake__oldhash2.am", byteArrayOf(4, 5, 6))

        val repoA = AutomergeVaultRepository(File(tempDir, "devA"))
        val syncA = RenakoSyncEngine(repoA)
        val note = repoA.createNote(NoteType.FOLIO, "不断编辑的笔记")

        // Edit and push 20 times in a row
        for (i in 1..20) {
            repoA.updateFolioContent(note.id, "# 第 $i 次编辑\n\n内容更新 #$i")
            val r = syncA.pushIncremental(remote, dirtyNoteIds = setOf(note.id), dirtyIndex = true, dirtyBlobs = false)
            assertTrue(r.isSuccess, "Errors: ${r.errors}")
        }

        // Full sync cleans legacy crdt/ bloat
        val full = syncA.sync(remote)
        assertTrue(full.isSuccess, "Errors: ${full.errors}")

        // Legacy crdt/ files must be completely deleted
        assertEquals(0, remote.listKeys("crdt/").size)

        // Total remote v2 files for 1 device + 1 note MUST be exactly 3 (1 manifest + 1 index + 1 note), NOT 20+!
        val allV2 = remote.listKeys("v2/")
        assertEquals(3, allV2.size, "Expected exactly 3 v2 files, got: $allV2")
    }

    @Test
    fun `grid autofill handles formulas sequences weekdays and expanded mcp tools work`(@TempDir tempDir: File) {
        // 1. Excel Auto-Fill: numbers, text+num, Chinese weekdays, relative & $locked formulas
        val cells = mapOf(
            "A1" to "10", "A2" to "20",
            "B1" to "第1周",
            "C1" to "周一",
            "D1" to "=A1*\$E\$1",
        )
        val numFill = renako.core.grid.GridAutoFill.computeAutoFill(cells, 0, 1, 0, 0, 0, 4, 0, 0)
        assertEquals(mapOf("A3" to "30", "A4" to "40", "A5" to "50"), numFill)

        val txtFill = renako.core.grid.GridAutoFill.computeAutoFill(cells, 0, 0, 1, 1, 0, 2, 1, 1)
        assertEquals(mapOf("B2" to "第2周", "B3" to "第3周"), txtFill)

        val dayFill = renako.core.grid.GridAutoFill.computeAutoFill(cells, 0, 0, 2, 2, 0, 2, 2, 2)
        assertEquals(mapOf("C2" to "周二", "C3" to "周三"), dayFill)

        val formulaFill = renako.core.grid.GridAutoFill.computeAutoFill(cells, 0, 0, 3, 3, 0, 2, 3, 3)
        assertEquals(mapOf("D2" to "=A2*\$E\$1", "D3" to "=A3*\$E\$1"), formulaFill)

        // 2. Expanded MCP server tools (folders, replace_in_folio, outline, backlinks, autofill, canvas, CAS, stats)
        val repo = AutomergeVaultRepository(File(tempDir, "mcpExpanded"))
        val mcp = renako.core.mcp.RenakoMcpServer(repo)
        val toolsResp = mcp.handleJsonRpc("""{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}""").toString()
        assertTrue(toolsResp.contains("autofill_grid_range"))
        assertTrue(toolsResp.contains("add_canvas_element"))
        assertTrue(toolsResp.contains("list_cas_resources"))
        assertTrue(toolsResp.contains("get_vault_stats"))

        val f1 = repo.createNote(NoteType.FOLIO, "目标文档")
        val f2 = repo.createNote(NoteType.FOLIO, "引用文档")
        repo.updateFolioContent(f2.id, "# 章节一\n参考 [[目标文档]] #ai")

        val backlinks = mcp.handleJsonRpc("""{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"get_backlinks","arguments":{"title":"目标文档"}}}""").toString()
        assertTrue(backlinks.contains("引用文档"))

        val rep = mcp.handleJsonRpc("""{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"replace_in_folio","arguments":{"note_id":"${f2.id}","target":"章节一","replacement":"总览"}}}""").toString()
        assertTrue(rep.contains("replaced"))
        assertTrue(repo.readFolioContent(f2.id).contains("# 总览"))

        val stats = mcp.handleJsonRpc("""{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"get_vault_stats","arguments":{}}}""").toString()
        assertTrue(stats.contains("folio_count"))
    }

    @Test
    fun `e2ee sync encrypts remote blobs and vault maintenance zip orphan gc and history restore work`(@TempDir tempDir: File) = runBlocking {
        val remoteDir = File(tempDir, "e2eeRemote")
        val remote = LocalFolderBackend(remoteDir)
        val pass = "renako-secret-2027"

        val repoA = AutomergeVaultRepository(File(tempDir, "e2eeA"))
        val repoB = AutomergeVaultRepository(File(tempDir, "e2eeB"))
        val syncA = RenakoSyncEngine(repoA)
        val syncB = RenakoSyncEngine(repoB)

        val n = repoA.createNote(NoteType.FOLIO, "机密笔记")
        repoA.updateFolioContent(n.id, "第一版机密内容")
        repoA.recordHistorySnapshot(n.id, minIntervalMs = 0L)
        Thread.sleep(15)
        repoA.updateFolioContent(n.id, "第二版机密内容")
        repoA.recordHistorySnapshot(n.id, minIntervalMs = 0L)

        // History restore back to version 1
        val snaps = repoA.listHistorySnapshots(n.id)
        assertTrue(snaps.size >= 2)
        assertTrue(repoA.restoreHistorySnapshot(n.id, snaps.last().id))
        assertEquals("第一版机密内容", repoA.readFolioContent(n.id))

        // E2EE sync A -> remote -> B
        assertTrue(syncA.sync(remote, e2eePassphrase = pass).isSuccess)
        val rawRemoteNote = remote.listKeys("v2/notes/").first().let { remote.get(it)!! }
        assertTrue(renako.core.sync.VaultCrypto.isEncrypted(rawRemoteNote))
        assertFalse(rawRemoteNote.decodeToString().contains("第一版机密内容"))

        assertTrue(syncB.sync(remote, e2eePassphrase = pass).isSuccess)
        assertEquals("第一版机密内容", repoB.readFolioContent(n.id))

        // Orphan CAS GC + Vault ZIP export
        val orphan = repoA.cas.put("unused binary".toByteArray(), "orphan.bin", "application/octet-stream")
        assertEquals(1, renako.core.crdt.VaultMaintenance.findOrphanCasBlobs(repoA).size)
        assertEquals(1, renako.core.crdt.VaultMaintenance.purgeOrphanCasBlobs(repoA))
        assertFalse(repoA.cas.exists(orphan.sha256))

        val zipBytes = renako.core.crdt.VaultMaintenance.exportVaultZipBytes(repoA)
        assertTrue(zipBytes.size > 100)
    }

    @Test
    fun `gridcraft formula engine supports absolute refs, lookup, percent, concat, sort and row ops`() {
        val cells = mapOf(
            "A1" to "商品", "B1" to "价格", "C1" to "折扣",
            "A2" to "香蕉", "B2" to "30", "C2" to "80%",
            "A3" to "苹果", "B3" to "10", "C3" to "50%",
            "A4" to "樱桃", "B4" to "20", "C4" to "100%",
            "D2" to "=\$B\$2*C2",
            "D3" to "=VLOOKUP(\"苹果\", A2:B4, 2, FALSE)",
            "D4" to "=XLOOKUP(\"樱桃\", A2:A4, B2:B4, 0)",
            "E2" to "=A2 & \":\" & B2",
            "E3" to "=IFERROR(1/0, 999)",
            "E4" to "=MEDIAN(B2:B4)",
            "F2" to "=INDEX(B2:B4, MATCH(\"樱桃\", A2:A4, 0), 1)",
        )
        val eval = FormulaEngine(cells).evaluateAll()
        assertEquals("24", eval["D2"]?.displayString())
        assertEquals("10", eval["D3"]?.displayString())
        assertEquals("20", eval["D4"]?.displayString())
        assertEquals("香蕉:30", eval["E2"]?.displayString())
        assertEquals("999", eval["E3"]?.displayString())
        assertEquals("20", eval["E4"]?.displayString())
        assertEquals("20", eval["F2"]?.displayString())
        assertEquals("¥24.00", eval["D2"]?.displayString(renako.core.grid.NumberFormat.CURRENCY))

        // Sort by column B ascending (preserving header row 1)
        val doc = GridDocument(rowCount = 10, colCount = 6, cells = mapOf(
            "A1" to "商品", "B1" to "价格",
            "A2" to "香蕉", "B2" to "30",
            "A3" to "苹果", "B3" to "10",
            "A4" to "樱桃", "B4" to "20",
        ))
        val sorted = renako.core.grid.GridOperations.sortByColumn(doc, col = 1, ascending = true, preserveHeader = true)
        assertEquals("苹果", sorted.cells["A2"])
        assertEquals("10", sorted.cells["B2"])
        assertEquals("樱桃", sorted.cells["A3"])
        assertEquals("香蕉", sorted.cells["A4"])

        // Insert row shifts formulas cleanly
        val withSum = doc.copy(cells = doc.cells + ("B5" to "=SUM(B2:B4)"))
        val inserted = renako.core.grid.GridOperations.insertRowAt(withSum, atRow = 1)
        assertEquals("=SUM(B3:B5)", inserted.cells["B6"])
    }
}
