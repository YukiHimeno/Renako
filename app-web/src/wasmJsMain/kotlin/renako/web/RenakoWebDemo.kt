package renako.web

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val MonetBluePrimary = Color(0xFF1A4B8C)
private val RenakoSeedColor = Color(0xFF4F46E5)

private enum class DemoNoteType(val label: String, val icon: String) {
    FOLIO("笺纸", "file-text"),
    CANVAS("绘板", "pen-tool"),
    GRID("算表", "table"),
}

private data class DemoNote(
    val id: String,
    val title: String,
    val folder: String,
    val type: DemoNoteType,
)

private enum class CanvasTool(val label: String, val icon: String) {
    PEN("画笔", "pen-tool"),
    RECT("矩形", "square"),
    CIRCLE("椭圆", "circle"),
    ERASER("橡皮", "eraser"),
}

private data class CanvasStroke(
    val points: List<Offset>,
    val color: Color,
    val width: Float,
    val tool: CanvasTool,
)

private val DefaultFolioWelcome = """
# Renako 全栈知识工作空间

欢迎来到 Renako Compose Multiplatform (WasmGC) 在线体验环境。你可以在浏览器中直接体验 **笺纸 (Folio)** / **绘板 (Canvas)** / **算表 (Grid)** 三位一体的本地优先知识引擎。

## 核心架构特性

- [x] 流式编辑与阅读模式统一渲染，支持 `/` 斜杠命令快速插入
- [x] 内置纯原生 Mermaid 流程图引擎与行内 LaTeX 数学公式
- [x] Automerge CRDT 无冲突协同 + SHA-256 内容寻址存储 (CAS)
- [x] S3 / WebDAV 端到端加密同步 + 本地 MCP 服务接入

## 实时 Mermaid 架构图

```mermaid
flowchart LR
A[笺纸 / 绘板 / 算表] --> B(Automerge CRDT)
B --> C{SHA-256 CAS}
C -->|E2EE 加密| D[S3 / WebDAV 同步]
C -.->|本地协议| E((内置 MCP 服务))
```

## 行内公式与双链示例

质能方程：${'$'}E = mc^2${'$'}，关联笔记：[[系统白板草图]] / [[Q1 研发预算与指标]]。
""".trimIndent()

private val DefaultMermaidDoc = """
# 同步与存储管线

修改下方 Mermaid 代码块中的节点名称或连线，右侧与下方渲染结果将实时同步更新。

```mermaid
flowchart LR
Editor[编辑器变更] --> CRDT(Automerge 增量操作)
CRDT --> CAS[SHA-256 内容寻址]
CAS --> Sync{云端同步引擎}
Sync -->|加密块| S3[S3 / WebDAV]
Sync -.->|只读检索| MCP((AI MCP 服务))
```

```mermaid
sequenceDiagram
Client->>CRDT: 提交局部编辑 Op
CRDT->>CAS: 写入去重内容块
CAS-->>Cloud: 增量上传加密分片
Cloud-->>Client: 拉取远端状态并无冲突合并
```
""".trimIndent()

private fun initialGridCells(): Map<Pair<Int, Int>, String> = mapOf(
    (0 to 0) to "模块名称",
    (0 to 1) to "预计人天",
    (0 to 2) to "已完成",
    (0 to 3) to "完成率(%)",
    (0 to 4) to "状态",
    (1 to 0) to "笺纸 Folio",
    (1 to 1) to "24",
    (1 to 2) to "24",
    (1 to 3) to "=C2/B2*100",
    (1 to 4) to "已发布",
    (2 to 0) to "绘板 Canvas",
    (2 to 1) to "20",
    (2 to 2) to "18",
    (2 to 3) to "=C3/B3*100",
    (2 to 4) to "迭代中",
    (3 to 0) to "算表 Grid",
    (3 to 1) to "18",
    (3 to 2) to "16",
    (3 to 3) to "=C4/B4*100",
    (3 to 4) to "迭代中",
    (4 to 0) to "CRDT 同步引擎",
    (4 to 1) to "16",
    (4 to 2) to "16",
    (4 to 3) to "=C5/B5*100",
    (4 to 4) to "已发布",
    (5 to 0) to "合计 / 均值",
    (5 to 1) to "=SUM(B2:B5)",
    (5 to 2) to "=SUM(C2:C5)",
    (5 to 3) to "=AVERAGE(D2:D5)",
    (5 to 4) to "自动计算",
)

private fun initialCanvasStrokes(): List<CanvasStroke> = listOf(
    CanvasStroke(
        points = listOf(Offset(60f, 70f), Offset(220f, 150f)),
        color = MonetBluePrimary,
        width = 3f,
        tool = CanvasTool.RECT,
    ),
    CanvasStroke(
        points = listOf(Offset(290f, 70f), Offset(450f, 150f)),
        color = Color(0xFF4F46E5),
        width = 3f,
        tool = CanvasTool.CIRCLE,
    ),
    CanvasStroke(
        points = listOf(
            Offset(224f, 110f),
            Offset(255f, 108f),
            Offset(286f, 110f),
        ),
        color = Color(0xFF0EA5E9),
        width = 3f,
        tool = CanvasTool.PEN,
    ),
    CanvasStroke(
        points = listOf(
            Offset(100f, 220f),
            Offset(145f, 195f),
            Offset(195f, 235f),
            Offset(260f, 200f),
            Offset(330f, 230f),
            Offset(400f, 195f),
        ),
        color = Color(0xFF10B981),
        width = 3.5f,
        tool = CanvasTool.PEN,
    ),
)

@Composable
fun RenakoWebDemoApp() {
    var darkMode by remember { mutableStateOf(false) }
    var showExplorer by remember { mutableStateOf(true) }
    var showInspector by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }

    val notes = remember {
        mutableStateListOf(
            DemoNote("folio-welcome", "Renako 架构与写作指南", "快速上手", DemoNoteType.FOLIO),
            DemoNote("canvas-arch", "系统白板草图", "快速上手", DemoNoteType.CANVAS),
            DemoNote("grid-budget", "Q1 研发预算与指标", "数据分析", DemoNoteType.GRID),
            DemoNote("folio-pipeline", "同步与存储管线", "架构设计", DemoNoteType.FOLIO),
        )
    }
    val openTabIds = remember { mutableStateListOf("folio-welcome", "canvas-arch", "grid-budget", "folio-pipeline") }
    var activeNoteId by remember { mutableStateOf("folio-welcome") }

    val folioContents = remember {
        mutableStateMapOf(
            "folio-welcome" to DefaultFolioWelcome,
            "folio-pipeline" to DefaultMermaidDoc,
        )
    }
    val canvasStrokesMap = remember {
        mutableStateMapOf(
            "canvas-arch" to initialCanvasStrokes(),
        )
    }
    val gridCellsMap = remember {
        mutableStateMapOf(
            "grid-budget" to initialGridCells(),
        )
    }

    val colors = remember(darkMode) {
        if (darkMode) mochiWebDarkColors() else mochiWebLightColors()
    }

    run {
        val border = colors.outlineVariant.copy(alpha = 0.55f)
        val activeNote = notes.firstOrNull { it.id == activeNoteId } ?: notes.first()

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.surfaceContainerLowest),
        ) {
            // Top Compact Workspace Header (40dp flat bar matching Renako Desktop)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .background(colors.surfaceContainerLow)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (darkMode) Color(0xFF1E3A5F) else Color(0xFFD3E3FD)),
                    contentAlignment = Alignment.Center,
                ) {
                    MochiWebIcon(
                        name = "umbrella",
                        tint = if (darkMode) Color(0xFF93C5FD) else MonetBluePrimary,
                        modifier = Modifier.size(14.dp),
                    )
                }
                BasicText(
                    text = "Renako Web Demo",
                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface),
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(colors.primaryContainer)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    BasicText(
                        text = "Compose WasmGC",
                        style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Medium, color = colors.onPrimaryContainer),
                    )
                }
                Spacer(Modifier.weight(1f))
                HeaderChipButton(
                    icon = if (darkMode) "sun" else "moon",
                    label = if (darkMode) "浅色模式" else "深色模式",
                    colors = colors,
                    onClick = { darkMode = !darkMode },
                )
                HeaderChipButton(
                    icon = "panel-right",
                    label = "大纲检查器",
                    active = showInspector,
                    colors = colors,
                    onClick = { showInspector = !showInspector },
                )
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(border))

            // Main 3-Pane Obsidian Workspace
            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                // 1. Left Icon Ribbon (46dp)
                Column(
                    modifier = Modifier
                        .width(46.dp)
                        .fillMaxHeight()
                        .background(colors.surfaceContainerLow)
                        .padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    RibbonBtn("panel-left", active = showExplorer, colors = colors) { showExplorer = !showExplorer }
                    RibbonBtn("file-plus", active = false, colors = colors) {
                        val id = "folio-${notes.size + 1}"
                        notes.add(DemoNote(id, "新建笺纸 ${notes.size + 1}", "工作区", DemoNoteType.FOLIO))
                        folioContents[id] = "# 新建笺纸\n\n在此输入 Markdown 内容，或使用上方斜杠快捷按钮插入公式与 Mermaid 流程图。"
                        if (id !in openTabIds) openTabIds.add(id)
                        activeNoteId = id
                    }
                    RibbonBtn("pen-tool", active = false, colors = colors) {
                        val id = "canvas-${notes.size + 1}"
                        notes.add(DemoNote(id, "新建绘板 ${notes.size + 1}", "工作区", DemoNoteType.CANVAS))
                        canvasStrokesMap[id] = emptyList()
                        if (id !in openTabIds) openTabIds.add(id)
                        activeNoteId = id
                    }
                    RibbonBtn("table", active = false, colors = colors) {
                        val id = "grid-${notes.size + 1}"
                        notes.add(DemoNote(id, "新建算表 ${notes.size + 1}", "工作区", DemoNoteType.GRID))
                        gridCellsMap[id] = initialGridCells()
                        if (id !in openTabIds) openTabIds.add(id)
                        activeNoteId = id
                    }
                    Spacer(Modifier.weight(1f))
                    RibbonBtn(if (darkMode) "sun" else "moon", active = darkMode, colors = colors) { darkMode = !darkMode }
                }
                Box(Modifier.width(1.dp).fillMaxHeight().background(border))

                // 2. Left File Explorer (248dp)
                if (showExplorer) {
                    Column(
                        modifier = Modifier
                            .width(248.dp)
                            .fillMaxHeight()
                            .background(colors.surfaceContainerLow)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // Search bar
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(32.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.surfaceContainerLowest)
                                .border(1.dp, border, RoundedCornerShape(8.dp))
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            MochiWebIcon("search", tint = colors.onSurfaceVariant, modifier = Modifier.size(14.dp))
                            Box(modifier = Modifier.weight(1f)) {
                                if (searchQuery.isEmpty()) {
                                    BasicText("搜索笔记...", style = TextStyle(fontSize = 12.sp, color = colors.onSurfaceVariant))
                                }
                                BasicTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    singleLine = true,
                                    textStyle = TextStyle(fontSize = 12.sp, color = colors.onSurface),
                                    cursorBrush = SolidColor(colors.primary),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }

                        BasicText(
                            text = "本地知识库 (${notes.size})",
                            style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant),
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                        )

                        Column(
                            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            val filtered = notes.filter {
                                searchQuery.isBlank() || it.title.contains(searchQuery, ignoreCase = true) || it.folder.contains(searchQuery, ignoreCase = true)
                            }
                            filtered.forEach { note ->
                                val selected = note.id == activeNote.id
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (selected) colors.primaryContainer.copy(alpha = 0.75f) else Color.Transparent)
                                        .clickable {
                                            if (note.id !in openTabIds) openTabIds.add(note.id)
                                            activeNoteId = note.id
                                        }
                                        .padding(horizontal = 8.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    MochiWebIcon(
                                        name = note.type.icon,
                                        tint = if (selected) colors.primary else colors.onSurfaceVariant,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        BasicText(
                                            text = note.title,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = TextStyle(
                                                fontSize = 12.sp,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (selected) colors.onPrimaryContainer else colors.onSurface,
                                            ),
                                        )
                                        BasicText(
                                            text = "${note.folder} / ${note.type.label}",
                                            style = TextStyle(fontSize = 10.sp, color = colors.onSurfaceVariant),
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Box(Modifier.width(1.dp).fillMaxHeight().background(border))
                }

                // 3. Center Multi-Tab Document Workspace
                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    // Tab Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(36.dp)
                            .background(colors.surfaceContainerLow)
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        openTabIds.forEach { tabId ->
                            val note = notes.firstOrNull { it.id == tabId } ?: return@forEach
                            val selected = note.id == activeNote.id
                            Row(
                                modifier = Modifier
                                    .height(28.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (selected) colors.surfaceContainerLowest else Color.Transparent)
                                    .border(
                                        width = if (selected) 1.dp else 0.dp,
                                        color = if (selected) border else Color.Transparent,
                                        shape = RoundedCornerShape(6.dp),
                                    )
                                    .clickable { activeNoteId = note.id }
                                    .padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                MochiWebIcon(
                                    name = note.type.icon,
                                    tint = if (selected) colors.primary else colors.onSurfaceVariant,
                                    modifier = Modifier.size(13.dp),
                                )
                                BasicText(
                                    text = note.title,
                                    maxLines = 1,
                                    style = TextStyle(
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                                        color = if (selected) colors.onSurface else colors.onSurfaceVariant,
                                    ),
                                )
                                if (openTabIds.size > 1) {
                                    MochiWebIcon(
                                        name = "x",
                                        tint = colors.onSurfaceVariant,
                                        modifier = Modifier
                                            .size(12.dp)
                                            .clickable {
                                                openTabIds.remove(tabId)
                                                if (activeNoteId == tabId && openTabIds.isNotEmpty()) {
                                                    activeNoteId = openTabIds.last()
                                                }
                                            },
                                    )
                                }
                            }
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(border))

                    // Active Editor + Right Inspector
                    Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            when (activeNote.type) {
                                DemoNoteType.FOLIO -> {
                                    val content = folioContents[activeNote.id] ?: ""
                                    FolioWebEditor(
                                        title = activeNote.title,
                                        content = content,
                                        isDark = darkMode,
                                        colors = colors,
                                        onContentChange = { folioContents[activeNote.id] = it },
                                    )
                                }
                                DemoNoteType.CANVAS -> {
                                    val strokes = canvasStrokesMap[activeNote.id] ?: emptyList()
                                    CanvasWebEditor(
                                        strokes = strokes,
                                        isDark = darkMode,
                                        colors = colors,
                                        onStrokesChange = { canvasStrokesMap[activeNote.id] = it },
                                    )
                                }
                                DemoNoteType.GRID -> {
                                    val cells = gridCellsMap[activeNote.id] ?: initialGridCells()
                                    GridWebEditor(
                                        cells = cells,
                                        isDark = darkMode,
                                        colors = colors,
                                        onCellsChange = { gridCellsMap[activeNote.id] = it },
                                    )
                                }
                            }
                        }

                        if (showInspector) {
                            Box(Modifier.width(1.dp).fillMaxHeight().background(border))
                                RightInspectorPanel(
                                    note = activeNote,
                                    folioText = folioContents[activeNote.id].orEmpty(),
                                    allNotes = notes,
                                    colors = colors,
                                    onSelectNote = { id ->
                                        if (id !in openTabIds) openTabIds.add(id)
                                        activeNoteId = id
                                    },
                                    modifier = Modifier
                                        .width(210.dp)
                                        .fillMaxHeight()
                                        .background(colors.surfaceContainerLow),
                                )
                        }
                    }
                }
            }

            // Bottom Status Bar (26dp matching RenakoApp.kt)
            Box(Modifier.fillMaxWidth().height(1.dp).background(border))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp)
                    .background(colors.surfaceContainerLow)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                BasicText(
                    text = "本地优先演示环境 | 所有修改仅保存在当前浏览器内存",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(fontSize = 11.sp, color = colors.onSurfaceVariant),
                    modifier = Modifier.weight(1f),
                )
                BasicText(
                    text = "笔记 ${notes.size}  |  模式 ${activeNote.type.label}",
                    style = TextStyle(fontSize = 11.sp, color = colors.onSurfaceVariant),
                )
            }
        }
    }
}

@Composable
private fun HeaderChipButton(
    icon: String,
    label: String,
    active: Boolean = false,
    colors: MochiWebColors,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .height(28.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(if (active) colors.primaryContainer else colors.surfaceContainerLowest)
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.6f), RoundedCornerShape(7.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        MochiWebIcon(
            name = icon,
            tint = if (active) colors.primary else colors.onSurfaceVariant,
            modifier = Modifier.size(13.dp),
        )
        BasicText(
            text = label,
            style = TextStyle(
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = if (active) colors.onPrimaryContainer else colors.onSurface,
            ),
        )
    }
}

@Composable
private fun RibbonBtn(
    icon: String,
    active: Boolean,
    colors: MochiWebColors,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) colors.primaryContainer else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        MochiWebIcon(
            name = icon,
            tint = if (active) colors.primary else colors.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun FolioWebEditor(
    title: String,
    content: String,
    isDark: Boolean,
    colors: MochiWebColors,
    onContentChange: (String) -> Unit,
) {
    val border = colors.outlineVariant.copy(alpha = 0.55f)
    var splitPreview by remember { mutableStateOf(true) }

    Column(modifier = Modifier.fillMaxSize()) {
        // 40dp Folio Toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .background(colors.surfaceContainerLowest)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            HeaderChipButton("heading-2", "/标题", colors = colors) {
                onContentChange(content + "\n\n## 新章节标题\n")
            }
            HeaderChipButton("check-square", "/待办", colors = colors) {
                onContentChange(content + "\n- [ ] 待办事项")
            }
            HeaderChipButton("git-branch", "/Mermaid", colors = colors) {
                onContentChange(
                    content + "\n\n```mermaid\nflowchart LR\nA[输入] --> B(处理)\nB --> C{完成}\n```\n",
                )
            }
            HeaderChipButton("code", "/代码", colors = colors) {
                onContentChange(content + "\n\n```kotlin\nval renako = \"Local-First\"\n```\n")
            }
            Spacer(Modifier.weight(1f))
            HeaderChipButton(
                icon = if (splitPreview) "columns-2" else "eye",
                label = if (splitPreview) "分栏编辑" else "纯阅读模式",
                active = splitPreview,
                colors = colors,
                onClick = { splitPreview = !splitPreview },
            )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(border))

        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (splitPreview) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(16.dp),
                ) {
                    BasicText(
                        text = "Markdown 源码 (实时同步渲染)",
                        style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant),
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    BasicTextField(
                        value = content,
                        onValueChange = onContentChange,
                        textStyle = TextStyle(
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            fontFamily = FontFamily.Monospace,
                            color = colors.onSurface,
                        ),
                        cursorBrush = SolidColor(colors.primary),
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                    )
                }
                Box(Modifier.width(1.dp).fillMaxHeight().background(border))
            }

            // Live Rendered Folio Preview (including 1:1 MermaidDiagramView!)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val blocks = remember(content) { parseFolioBlocks(content) }
                blocks.forEach { block ->
                    when (block) {
                        is FolioBlock.Heading -> {
                            val sz = when (block.level) {
                                1 -> 22.sp
                                2 -> 17.sp
                                else -> 15.sp
                            }
                            BasicText(
                                text = block.text,
                                style = TextStyle(fontSize = sz, fontWeight = FontWeight.Bold, color = colors.onSurface),
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                        is FolioBlock.Checklist -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                MochiWebIcon(
                                    name = if (block.checked) "check-square" else "square",
                                    tint = if (block.checked) colors.primary else colors.onSurfaceVariant,
                                    modifier = Modifier.size(15.dp),
                                )
                                BasicText(
                                    text = block.text,
                                    style = TextStyle(fontSize = 14.sp, lineHeight = 21.sp, color = colors.onSurface),
                                )
                            }
                        }
                        is FolioBlock.Mermaid -> {
                            MermaidDiagramView(
                                source = block.code,
                                isDark = isDark,
                                accent = colors.primary,
                            )
                        }
                        is FolioBlock.Code -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isDark) Color(0xFF1A1C23) else Color(0xFFF1F5F9))
                                    .border(1.dp, border, RoundedCornerShape(8.dp))
                                    .padding(12.dp),
                            ) {
                                BasicText(
                                    text = block.code,
                                    style = TextStyle(fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = colors.onSurface),
                                )
                            }
                        }
                        is FolioBlock.Paragraph -> {
                            BasicText(
                                text = block.text,
                                style = TextStyle(fontSize = 14.sp, lineHeight = 22.sp, color = colors.onSurface),
                            )
                        }
                    }
                }
            }
        }
    }
}

private sealed class FolioBlock {
    data class Heading(val level: Int, val text: String) : FolioBlock()
    data class Checklist(val checked: Boolean, val text: String) : FolioBlock()
    data class Mermaid(val code: String) : FolioBlock()
    data class Code(val code: String) : FolioBlock()
    data class Paragraph(val text: String) : FolioBlock()
}

private fun parseFolioBlocks(markdown: String): List<FolioBlock> {
    val lines = markdown.lines()
    val out = mutableListOf<FolioBlock>()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        when {
            trimmed.isEmpty() -> i++
            trimmed.startsWith("```") -> {
                val lang = trimmed.removePrefix("```").trim().lowercase()
                val buf = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    buf.appendLine(lines[i])
                    i++
                }
                if (i < lines.size) i++
                if (lang == "mermaid") {
                    out.add(FolioBlock.Mermaid(buf.toString().trimEnd()))
                } else {
                    out.add(FolioBlock.Code(buf.toString().trimEnd()))
                }
            }
            trimmed.startsWith("# ") -> {
                out.add(FolioBlock.Heading(1, trimmed.removePrefix("# ").trim()))
                i++
            }
            trimmed.startsWith("## ") -> {
                out.add(FolioBlock.Heading(2, trimmed.removePrefix("## ").trim()))
                i++
            }
            trimmed.startsWith("### ") -> {
                out.add(FolioBlock.Heading(3, trimmed.removePrefix("### ").trim()))
                i++
            }
            trimmed.startsWith("- [x] ") || trimmed.startsWith("- [X] ") -> {
                out.add(FolioBlock.Checklist(true, trimmed.drop(6)))
                i++
            }
            trimmed.startsWith("- [ ] ") -> {
                out.add(FolioBlock.Checklist(false, trimmed.drop(6)))
                i++
            }
            else -> {
                out.add(FolioBlock.Paragraph(trimmed))
                i++
            }
        }
    }
    return out
}

@Composable
private fun CanvasWebEditor(
    strokes: List<CanvasStroke>,
    isDark: Boolean,
    colors: MochiWebColors,
    onStrokesChange: (List<CanvasStroke>) -> Unit,
) {
    val border = colors.outlineVariant.copy(alpha = 0.55f)
    var activeTool by remember { mutableStateOf(CanvasTool.PEN) }
    var activeColor by remember { mutableStateOf(MonetBluePrimary) }
    var strokeWidth by remember { mutableStateOf(3.5f) }
    var currentPoints by remember { mutableStateOf<List<Offset>>(emptyList()) }

    val palette = listOf(
        MonetBluePrimary,
        Color(0xFF4F46E5),
        Color(0xFF0EA5E9),
        Color(0xFF10B981),
        Color(0xFFF59E0B),
        Color(0xFFEF4444),
        if (isDark) Color(0xFFE2E8F0) else Color(0xFF1E293B),
    )

    Column(modifier = Modifier.fillMaxSize()) {
        // 40dp Canvas Toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .background(colors.surfaceContainerLowest)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CanvasTool.entries.forEach { tool ->
                HeaderChipButton(
                    icon = tool.icon,
                    label = tool.label,
                    active = activeTool == tool,
                    colors = colors,
                    onClick = { activeTool = tool },
                )
            }
            Box(Modifier.width(1.dp).height(18.dp).background(border))
            palette.forEach { c ->
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(c)
                        .border(
                            width = if (activeColor == c) 2.dp else 1.dp,
                            color = if (activeColor == c) colors.onSurface else border,
                            shape = CircleShape,
                        )
                        .clickable { activeColor = c },
                )
            }
            Spacer(Modifier.weight(1f))
            HeaderChipButton("undo-2", "撤销", colors = colors) {
                if (strokes.isNotEmpty()) onStrokesChange(strokes.dropLast(1))
            }
            HeaderChipButton("trash-2", "清空", colors = colors) {
                onStrokesChange(emptyList())
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(border))

        val boardBg = if (isDark) Color(0xFF14171F) else Color(0xFFFCFDFE)
        val dotColor = if (isDark) Color(0xFF282E3D) else Color(0xFFE2E8F0)

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(boardBg)
                .pointerInput(activeTool, activeColor, strokeWidth, strokes) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            if (activeTool == CanvasTool.ERASER) {
                                onStrokesChange(
                                    strokes.filterNot { s ->
                                        s.points.any { p -> (p - offset).getDistance() < 24f }
                                    },
                                )
                            } else {
                                currentPoints = listOf(offset)
                            }
                        },
                        onDrag = { change, _ ->
                            val pos = change.position
                            if (activeTool == CanvasTool.ERASER) {
                                onStrokesChange(
                                    strokes.filterNot { s ->
                                        s.points.any { p -> (p - pos).getDistance() < 24f }
                                    },
                                )
                            } else if (activeTool == CanvasTool.PEN) {
                                currentPoints = currentPoints + pos
                            } else if (currentPoints.isNotEmpty()) {
                                currentPoints = listOf(currentPoints.first(), pos)
                            }
                        },
                        onDragEnd = {
                            if (activeTool != CanvasTool.ERASER && currentPoints.size >= 2) {
                                onStrokesChange(
                                    strokes + CanvasStroke(
                                        points = currentPoints,
                                        color = activeColor,
                                        width = strokeWidth,
                                        tool = activeTool,
                                    ),
                                )
                            }
                            currentPoints = emptyList()
                        },
                    )
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                // Subtle dot grid
                val step = 28f
                var x = step
                while (x < size.width) {
                    var y = step
                    while (y < size.height) {
                        drawCircle(dotColor, radius = 1.4f, center = Offset(x, y))
                        y += step
                    }
                    x += step
                }

                val allStrokes = if (currentPoints.size >= 2) {
                    strokes + CanvasStroke(currentPoints, activeColor, strokeWidth, activeTool)
                } else strokes

                allStrokes.forEach { s ->
                    when (s.tool) {
                        CanvasTool.PEN -> {
                            val path = Path().apply {
                                moveTo(s.points.first().x, s.points.first().y)
                                for (i in 1 until s.points.size) {
                                    val prev = s.points[i - 1]
                                    val curr = s.points[i]
                                    quadraticTo(prev.x, prev.y, (prev.x + curr.x) / 2f, (prev.y + curr.y) / 2f)
                                }
                            }
                            drawPath(path, s.color, style = Stroke(width = s.width, cap = StrokeCap.Round, join = StrokeJoin.Round))
                        }
                        CanvasTool.RECT -> {
                            val p1 = s.points.first()
                            val p2 = s.points.last()
                            val tl = Offset(minOf(p1.x, p2.x), minOf(p1.y, p2.y))
                            val sz = Size(kotlin.math.abs(p2.x - p1.x), kotlin.math.abs(p2.y - p1.y))
                            drawRoundRect(s.color.copy(alpha = 0.08f), tl, sz, CornerRadius(10f, 10f))
                            drawRoundRect(s.color, tl, sz, CornerRadius(10f, 10f), style = Stroke(s.width))
                        }
                        CanvasTool.CIRCLE -> {
                            val p1 = s.points.first()
                            val p2 = s.points.last()
                            val tl = Offset(minOf(p1.x, p2.x), minOf(p1.y, p2.y))
                            val sz = Size(kotlin.math.abs(p2.x - p1.x), kotlin.math.abs(p2.y - p1.y))
                            drawOval(s.color.copy(alpha = 0.08f), tl, sz)
                            drawOval(s.color, tl, sz, style = Stroke(s.width))
                        }
                        CanvasTool.ERASER -> Unit
                    }
                }
            }

            BasicText(
                text = "按住鼠标或触控笔拖拽即可绘图 | 对象橡皮擦可一键擦除整条笔迹",
                style = TextStyle(fontSize = 11.sp, color = colors.onSurfaceVariant),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp),
            )
        }
    }
}

@Composable
private fun GridWebEditor(
    cells: Map<Pair<Int, Int>, String>,
    isDark: Boolean,
    colors: MochiWebColors,
    onCellsChange: (Map<Pair<Int, Int>, String>) -> Unit,
) {
    val border = colors.outlineVariant.copy(alpha = 0.55f)
    val rows = 8
    val cols = 5
    var selectedCell by remember { mutableStateOf(5 to 1) }

    val selectedRaw = cells[selectedCell].orEmpty()
    val colLabel = ('A' + selectedCell.second).toString() + (selectedCell.first + 1).toString()

    Column(modifier = Modifier.fillMaxSize()) {
        // 40dp Formula Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .background(colors.surfaceContainerLowest)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(48.dp)
                    .height(26.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(colors.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = colLabel,
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.onPrimaryContainer),
                )
            }
            BasicText(
                text = "fx",
                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold, color = colors.primary),
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(28.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(colors.surfaceContainerLow)
                    .border(1.dp, border, RoundedCornerShape(6.dp))
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicTextField(
                    value = selectedRaw,
                    onValueChange = { next ->
                        val updated = cells.toMutableMap()
                        updated[selectedCell] = next
                        onCellsChange(updated)
                    },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = colors.onSurface),
                    cursorBrush = SolidColor(colors.primary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(border))

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Spreadsheet Grid
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .clip(RoundedCornerShape(8.dp))
                    .border(1.dp, border, RoundedCornerShape(8.dp)),
            ) {
                // Header Row (A..E)
                Row(modifier = Modifier.background(colors.surfaceContainerLow)) {
                    Box(
                        modifier = Modifier.width(42.dp).height(30.dp).border(0.5.dp, border),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText("#", style = TextStyle(fontSize = 11.sp, color = colors.onSurfaceVariant))
                    }
                    for (c in 0 until cols) {
                        Box(
                            modifier = Modifier.width(126.dp).height(30.dp).border(0.5.dp, border),
                            contentAlignment = Alignment.Center,
                        ) {
                            BasicText(
                                text = ('A' + c).toString(),
                                style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant),
                            )
                        }
                    }
                }
                for (r in 0 until rows) {
                    Row(
                        modifier = Modifier.background(
                            if (r == 0) colors.primaryContainer.copy(alpha = 0.35f)
                            else if (r == 5) colors.surfaceContainerLow.copy(alpha = 0.7f)
                            else colors.surfaceContainerLowest,
                        ),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(42.dp)
                                .height(34.dp)
                                .background(colors.surfaceContainerLow)
                                .border(0.5.dp, border),
                            contentAlignment = Alignment.Center,
                        ) {
                            BasicText("${r + 1}", style = TextStyle(fontSize = 11.sp, color = colors.onSurfaceVariant))
                        }
                        for (c in 0 until cols) {
                            val isSelected = selectedCell == (r to c)
                            val raw = cells[r to c].orEmpty()
                            val evaluated = remember(raw, cells) { GridFormulaEngine.evaluateCell(raw, cells) }
                            val isFormula = raw.trim().startsWith("=")
                            Box(
                                modifier = Modifier
                                    .width(126.dp)
                                    .height(34.dp)
                                    .border(
                                        width = if (isSelected) 1.5.dp else 0.5.dp,
                                        color = if (isSelected) colors.primary else border,
                                    )
                                    .clickable { selectedCell = r to c }
                                    .padding(horizontal = 8.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                BasicText(
                                    text = evaluated,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(
                                        fontSize = 12.sp,
                                        fontWeight = if (r == 0 || r == 5) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isFormula) colors.primary else colors.onSurface,
                                    ),
                                )
                            }
                        }
                    }
                }
            }

            // Live Mini Bar Chart synced with rows 1..4 completion rate
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isDark) Color(0xFF1A1C23) else Color(0xFFF8FAFC))
                    .border(1.dp, border, RoundedCornerShape(10.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BasicText(
                    text = "实时数据图表 (联动 D2:D5 公式结果)",
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.primary),
                )
                for (r in 1..4) {
                    val label = cells[r to 0].orEmpty().ifBlank { "项目 $r" }
                    val pct = GridFormulaEngine.evaluateCell(cells[r to 3].orEmpty(), cells).toDoubleOrNull()?.coerceIn(0.0, 100.0) ?: 0.0
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        BasicText(
                            text = label,
                            style = TextStyle(fontSize = 12.sp, color = colors.onSurface),
                            modifier = Modifier.width(108.dp),
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(10.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(colors.outlineVariant.copy(alpha = 0.35f)),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth((pct / 100.0).toFloat().coerceAtLeast(0.02f))
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(colors.primary),
                            )
                        }
                        BasicText(
                            text = "${pct.toInt()}%",
                            style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, color = colors.onSurfaceVariant),
                            modifier = Modifier.width(38.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RightInspectorPanel(
    note: DemoNote,
    folioText: String,
    allNotes: List<DemoNote>,
    colors: MochiWebColors,
    onSelectNote: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val headings = remember(folioText) {
        folioText.lines().filter { it.trim().startsWith("#") }.map { it.trim().trimStart('#').trim() }
    }
    val wikilinks = remember(folioText) {
        Regex("\\[\\[([^\\]]+)\\]\\]").findAll(folioText).map { it.groupValues[1] }.toList()
    }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BasicText(
            text = "文档检查器",
            style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface),
        )
        BasicText(
            text = "类型: ${note.type.label}\n目录: ${note.folder}",
            style = TextStyle(fontSize = 11.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant),
        )

        if (note.type == DemoNoteType.FOLIO) {
            BasicText(
                text = "大纲目录 (${headings.size})",
                style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant),
            )
            headings.forEach { h ->
                BasicText(
                    text = "- $h",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(fontSize = 11.sp, color = colors.onSurface),
                )
            }

            if (wikilinks.isNotEmpty()) {
                BasicText(
                    text = "双向链接 (${wikilinks.size})",
                    style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant),
                )
                wikilinks.forEach { link ->
                    val target = allNotes.firstOrNull { it.title == link }
                    BasicText(
                        text = "[[$link]]",
                        style = TextStyle(fontSize = 11.sp, color = colors.primary, fontWeight = FontWeight.Medium),
                        modifier = Modifier.clickable(enabled = target != null) {
                            target?.let { onSelectNote(it.id) }
                        },
                    )
                }
            }
        } else if (note.type == DemoNoteType.GRID) {
            BasicText(
                text = "支持函数\n=SUM(B2:B5)\n=AVERAGE(D2:D5)\n=MAX / =MIN / =COUNT\n支持四则运算与实时图表联动",
                style = TextStyle(fontSize = 11.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant),
            )
        } else {
            BasicText(
                text = "绘板工具\n画笔 / 矩形 / 椭圆 / 对象橡皮擦\n支持多色切换与撤销",
                style = TextStyle(fontSize = 11.sp, lineHeight = 18.sp, color = colors.onSurfaceVariant),
            )
        }
    }
}
