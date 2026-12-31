package renako.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.persistentListOf
import renako.core.folio.ObsidianMarkdownParser
import renako.core.model.NoteSummary
import renako.core.model.NoteType
import renako.core.sync.SyncBackendType
import renako.ui.components.SettingsDialog
import renako.ui.components.SyncSettingsDialog
import renako.ui.editor.canvas.CanvasEditor
import renako.ui.editor.folio.FolioEditor
import renako.ui.editor.grid.GridEditor
import renako.ui.platform.PlatformBridge
import renako.ui.state.CloudSyncStatus
import renako.ui.state.RenakoAppState
import ui.feice.mochi.anim.MochiSprings
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiContextMenu
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiDialogTextField
import ui.feice.mochi.basic.MochiIconButton
import ui.feice.mochi.basic.MochiItem
import ui.feice.mochi.basic.MochiNotificationHost
import ui.feice.mochi.basic.MochiSegmentedControl
import ui.feice.mochi.basic.rememberMochiNotificationState
import ui.feice.mochi.icons.MochiLucideIcon
import ui.feice.mochi.navigation.MochiSidebarHeader
import ui.feice.mochi.navigation.MochiSidebarHeaderButton
import ui.feice.mochi.navigation.MochiSidebarItem
import ui.feice.mochi.navigation.MochiSidebarLayout
import ui.feice.mochi.navigation.MochiSidebarSectionHeader
import ui.feice.mochi.navigation.rememberMochiSidebarState
import ui.feice.mochi.theme.MochiGlass
import ui.feice.mochi.theme.MochiMaterials
import ui.feice.mochi.theme.MochiMaterialsScope
import ui.feice.mochi.theme.MochiScrollEdge
import ui.feice.mochi.theme.MochiShadows
import ui.feice.mochi.theme.MochiTextStyles
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.theme.darkColorScheme
import ui.feice.mochi.theme.lightColorScheme
import java.io.File

private val RenakoDefaultSeedColor = Color(0xFF4F46E5)

private fun parseAccentHex(hex: String): Color? {
    val clean = hex.trim().removePrefix("#")
    val argb = when (clean.length) {
        6 -> clean.toLongOrNull(16)?.let { 0xFF000000L or it }
        8 -> clean.toLongOrNull(16)
        else -> null
    } ?: return null
    return Color(argb)
}

private fun MochiTextStyles.withFontFamily(ff: FontFamily): MochiTextStyles =
    if (ff == FontFamily.Default) this else copy(
        displayLarge = displayLarge.copy(fontFamily = ff),
        displayMedium = displayMedium.copy(fontFamily = ff),
        displaySmall = displaySmall.copy(fontFamily = ff),
        headlineLarge = headlineLarge.copy(fontFamily = ff),
        headlineMedium = headlineMedium.copy(fontFamily = ff),
        headlineSmall = headlineSmall.copy(fontFamily = ff),
        titleLarge = titleLarge.copy(fontFamily = ff),
        titleMedium = titleMedium.copy(fontFamily = ff),
        titleSmall = titleSmall.copy(fontFamily = ff),
        bodyLarge = bodyLarge.copy(fontFamily = ff),
        bodyMedium = bodyMedium.copy(fontFamily = ff),
        bodySmall = bodySmall.copy(fontFamily = ff),
        labelLarge = labelLarge.copy(fontFamily = ff),
        labelMedium = labelMedium.copy(fontFamily = ff),
        labelSmall = labelSmall.copy(fontFamily = ff),
        largeTitle = largeTitle.copy(fontFamily = ff),
        navTitle = navTitle.copy(fontFamily = ff),
        body = body.copy(fontFamily = ff),
        subhead = subhead.copy(fontFamily = ff),
        footnote = footnote.copy(fontFamily = ff),
    )

private fun noteTypeIconName(type: NoteType): String = when (type) {
    NoteType.FOLIO -> "file-text"
    NoteType.CANVAS -> "pen-tool"
    NoteType.GRID -> "table"
}

@Composable
fun RenakoApp(
    vaultDir: File = PlatformBridge.defaultVaultDir(),
    windowChrome: DesktopWindowChrome? = null,
) {
    val scope = rememberCoroutineScope()
    val notifications = rememberMochiNotificationState()
    val state = remember(vaultDir) { RenakoAppState(vaultDir = vaultDir, scope = scope, notifications = notifications) }

    DisposableEffect(state) {
        val hook = Thread { state.shutdown() }
        runCatching { Runtime.getRuntime().addShutdownHook(hook) }
        onDispose {
            state.shutdown()
            runCatching { Runtime.getRuntime().removeShutdownHook(hook) }
        }
    }

    val systemAccentArgb = remember { PlatformBridge.detectSystemAccentColorArgb() }
    val seedColor = remember(state.accentColorMode, state.customAccentHex, systemAccentArgb) {
        when (state.accentColorMode) {
            "SYSTEM" -> systemAccentArgb?.let { Color(it) } ?: RenakoDefaultSeedColor
            "CUSTOM" -> parseAccentHex(state.customAccentHex) ?: RenakoDefaultSeedColor
            else -> RenakoDefaultSeedColor
        }
    }
    val colorScheme = remember(state.darkMode, seedColor) {
        if (state.darkMode) darkColorScheme(seedColor) else lightColorScheme(seedColor)
    }
    LaunchedEffect(state.darkMode) {
        PlatformBridge.updateSystemBarsAppearance(state.darkMode)
    }
    val uiFontFamily = remember(state.uiFont) { PlatformBridge.resolveFontFamily(state.uiFont) }
    val baseTextStyles = MochiTheme.textStyles
    val textStyles = remember(baseTextStyles, uiFontFamily) { baseTextStyles.withFontFamily(uiFontFamily) }

    val materials = remember(state.liquidGlassEnabled, state.scrollEdgeBlurEnabled) {
        val scrollEdge = if (state.scrollEdgeBlurEnabled) MochiScrollEdge() else null
        if (state.liquidGlassEnabled) {
            MochiMaterials(
                bar = MochiGlass(),
                scrollEdge = scrollEdge,
                menu = MochiGlass(),
                alert = MochiGlass(),
                sheet = MochiGlass(),
            )
        } else {
            MochiMaterials(scrollEdge = scrollEdge)
        }
    }

    val shadows = remember(state.liquidGlassEnabled) {
        if (state.liquidGlassEnabled) MochiShadows() else MochiShadows.None
    }

    MochiTheme(colors = colorScheme, textStyles = textStyles, materials = materials, shadows = shadows) {
        val syncSummary = when (state.syncConfig.type) {
            SyncBackendType.NONE -> "未配置（S3 / WebDAV / 本地目录）"
            SyncBackendType.S3 -> "S3 对象存储"
            SyncBackendType.WEBDAV -> "WebDAV"
            SyncBackendType.LOCAL_FOLDER -> "本地目录同步"
        }

        Box(modifier = Modifier.fillMaxSize().background(MochiTheme.colorScheme.background)) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Self-drawn Mochi desktop window title bar (no-op on Android)
                RenakoTitleBar(chrome = windowChrome, modifier = Modifier.fillMaxWidth())

                // Smooth 3-tier responsive layout reacting live to window resize:
                // < 720dp  : Compact Mobile layout (drawer + single-pane)
                // 720..1099: Medium Tablet layout (ribbon + explorer + tabs, inspector on demand)
                // >= 1100dp: Expanded Desktop layout (full 4-zone Obsidian workspace)
                BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        maxWidth < 720.dp -> MobileMochiWorkspace(state = state)
                        else -> ObsidianDesktopWorkspace(
                            state = state,
                            allowInspectorByDefault = maxWidth >= 1100.dp,
                            applyEdgeToEdgeInsets = windowChrome == null,
                        )
                    }
                }
            }
            MochiNotificationHost(state = state.notifications)
        }

        FolderNameDialog(
            visible = state.showNewFolderDialog,
            title = "新建文件夹",
            initialName = "",
            onDismiss = { state.showNewFolderDialog = false },
            onConfirm = { name ->
                state.createFolder(name)
                state.showNewFolderDialog = false
            },
        )

        FolderNameDialog(
            visible = state.renamingFolder != null,
            title = "重命名文件夹",
            initialName = state.renamingFolder.orEmpty(),
            onDismiss = { state.renamingFolder = null },
            onConfirm = { newName ->
                state.renamingFolder?.let { old -> state.renameFolder(old, newName) }
                state.renamingFolder = null
            },
        )

        RenameNoteDialog(
            note = state.notes.firstOrNull { it.meta.id == state.renamingNoteId },
            onDismiss = { state.renamingNoteId = null },
            onRename = { id, newTitle ->
                state.renameNote(id, newTitle)
                state.renamingNoteId = null
            },
        )

        MoveFolderDialog(
            note = state.notes.firstOrNull { it.meta.id == state.movingNoteId },
            existingFolders = state.folders,
            onDismiss = { state.movingNoteId = null },
            onMove = { id, folder ->
                state.moveNoteToFolder(id, folder)
                state.movingNoteId = null
            },
        )

        SettingsDialog(
            visible = state.showSettingsDialog,
            darkMode = state.darkMode,
            liquidGlassEnabled = state.liquidGlassEnabled,
            scrollEdgeBlurEnabled = state.scrollEdgeBlurEnabled,
            accentColorMode = state.accentColorMode,
            customAccentHex = state.customAccentHex,
            uiFont = state.uiFont,
            contentFont = state.contentFont,
            syncBackendSummary = syncSummary,
            mcpEnabled = state.mcpEnabled,
            mcpPort = state.mcpPort,
            mcpRunning = state.mcpRunning,
            mcpEndpointUrl = state.mcpEndpointUrl,
            mcpError = state.mcpError,
            updateInfo = state.updateInfo,
            isCheckingUpdate = state.isCheckingUpdate,
            updateCheckError = state.updateCheckError,
            onDarkModeChange = { state.darkMode = it; state.saveUiPrefs() },
            onLiquidGlassChange = { state.liquidGlassEnabled = it; state.saveUiPrefs() },
            onScrollEdgeBlurChange = { state.scrollEdgeBlurEnabled = it; state.saveUiPrefs() },
            onAccentColorModeChange = { state.accentColorMode = it; state.saveUiPrefs() },
            onCustomAccentHexChange = { state.customAccentHex = it; state.saveUiPrefs() },
            onUiFontChange = { state.uiFont = it; state.saveUiPrefs() },
            onContentFontChange = { state.contentFont = it; state.saveUiPrefs() },
            onOpenSyncSettings = { state.showSyncDialog = true },
            onMcpSettingsChange = { enabled, port -> state.applyMcpServerState(enabled, port) },
            onCheckForUpdates = { state.checkForUpdates(silent = false) },
            onOpenReleaseUrl = { url -> PlatformBridge.openUrl(url) },
            onDismiss = { state.showSettingsDialog = false },
        )

        SyncSettingsDialog(
            visible = state.showSyncDialog,
            initialConfig = state.syncConfig,
            onDismiss = { state.showSyncDialog = false },
            onSaveAndSync = { cfg ->
                state.saveSyncConfig(cfg)
                state.showSyncDialog = false
                state.syncNow()
            },
        )
    }
}

/**
 * Unified Obsidian-style Desktop/Tablet Workspace with ZERO duplicate buttons:
 * - Ribbon: Explorer toggle, Sync, Inspector toggle, Settings (each exists ONLY once!)
 * - Explorer: Search + single New Note (`+`) button + Type filter + Note list with MochiContextMenu
 * - Center: Multi-tab bar + Active editor (opted out of liquid glass)
 * - Right Inspector: TOC, Wikilinks, Tags, CAS Blobs (auto-collapses below 1100dp)
 */
@Composable
private fun ObsidianDesktopWorkspace(
    state: RenakoAppState,
    allowInspectorByDefault: Boolean,
    applyEdgeToEdgeInsets: Boolean = false,
) {
    val colors = MochiTheme.colorScheme
    val textStyles = MochiTheme.textStyles
    val border = colors.outlineVariant.copy(alpha = 0.55f)
    val inspectorVisible = state.showInspector && allowInspectorByDefault

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.surfaceContainer)
            .then(if (applyEdgeToEdgeInsets) Modifier.statusBarsPadding().displayCutoutPadding().navigationBarsPadding().imePadding() else Modifier)
            .background(colors.background),
    ) {
        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            // 1. Left Obsidian Icon Ribbon (strictly non-duplicated actions)
            Column(
                modifier = Modifier
                    .width(46.dp)
                    .fillMaxHeight()
                    .background(colors.surfaceContainer)
                    .padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RibbonIconButton("panel-left", active = state.showExplorer) { state.showExplorer = !state.showExplorer; state.saveUiPrefs() }
                Spacer(Modifier.weight(1f))
                RibbonIconButton(
                    iconName = syncStatusIcon(state.cloudSyncStatus),
                    active = state.cloudSyncStatus == CloudSyncStatus.SYNCING || state.cloudSyncStatus == CloudSyncStatus.PENDING,
                ) { state.syncNow() }
                RibbonIconButton("settings", active = state.showSettingsDialog) { state.showSettingsDialog = true }
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(border))

            // 2. Left Collapsible File Explorer (Mochi spring + motionScheme)
            val motion = MochiTheme.motionScheme
            AnimatedVisibility(
                visible = state.showExplorer,
                enter = expandHorizontally(animationSpec = MochiSprings.smooth()) + fadeIn(animationSpec = motion.fastEffects),
                exit = shrinkHorizontally(animationSpec = MochiSprings.smooth()) + fadeOut(animationSpec = motion.fastEffects),
            ) {
                Row(modifier = Modifier.fillMaxHeight()) {
                    NoteExplorerColumn(
                        state = state,
                        modifier = Modifier.width(268.dp).fillMaxHeight().background(colors.surfaceContainerLow),
                    )
                    Box(Modifier.width(1.dp).fillMaxHeight().background(border))
                }
            }

            // 3. Center Multi-Tab Document Workspace (Inspector demoted inside active note pane!)
            MochiMaterialsScope(MochiMaterials()) {
                Column(modifier = Modifier.weight(1f).fillMaxHeight().background(colors.surfaceContainerLowest)) {
                    ObsidianTabBar(
                        state = state,
                        showInspectorToggle = allowInspectorByDefault,
                    )
                    Box(Modifier.fillMaxWidth().height(1.dp).background(border))
                    Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        ActiveNoteEditorHost(state = state, modifier = Modifier.weight(1f).fillMaxHeight())
                        AnimatedVisibility(
                            visible = inspectorVisible,
                            enter = expandHorizontally(animationSpec = MochiSprings.smooth()) + fadeIn(animationSpec = motion.fastEffects),
                            exit = shrinkHorizontally(animationSpec = MochiSprings.smooth()) + fadeOut(animationSpec = motion.fastEffects),
                        ) {
                            Row(modifier = Modifier.fillMaxHeight()) {
                                Box(Modifier.width(1.dp).fillMaxHeight().background(border))
                                ObsidianRightInspector(
                                    state = state,
                                    modifier = Modifier.width(216.dp).fillMaxHeight().background(colors.surfaceContainerLow),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 5. Read-only Bottom Status Bar (no duplicate settings buttons)
        Box(Modifier.fillMaxWidth().height(1.dp).background(border))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(26.dp)
                .background(colors.surfaceContainer)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            BasicText(
                text = state.statusBanner.orEmpty(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = textStyles.labelSmall.copy(color = colors.onSurfaceVariant),
                modifier = Modifier.weight(1f),
            )
            CloudSyncStatusPill(
                status = state.cloudSyncStatus,
                onClick = { state.syncNow() },
            )
            BasicText(
                text = "笔记 ${state.notes.size}  |  CAS ${state.casBlobCount}",
                style = textStyles.labelSmall.copy(color = colors.onSurfaceVariant),
            )
        }
    }
}

@Composable
private fun MobileMochiWorkspace(
    state: RenakoAppState,
) {
    val sidebarState = rememberMochiSidebarState(initiallyOpen = false)
    val colors = MochiTheme.colorScheme
    val textStyles = MochiTheme.textStyles
    val border = colors.outlineVariant.copy(alpha = 0.55f)

    MochiSidebarLayout(
        state = sidebarState,
        sidebar = {
            NoteExplorerColumn(
                state = state,
                onNoteClicked = { sidebarState.close() },
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.surfaceContainerLow)
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            )
        },
        content = {
            MochiMaterialsScope(MochiMaterials()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.surfaceContainerLowest)
                        .navigationBarsPadding()
                        .imePadding(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.surfaceContainerLow)
                            .statusBarsPadding()
                            .displayCutoutPadding(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            RibbonIconButton("menu", active = sidebarState.isOpen) { sidebarState.toggle() }
                            BasicText(
                                text = state.selectedNote?.meta?.title ?: "Renako",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = textStyles.titleMedium.copy(color = colors.onSurface, fontWeight = FontWeight.SemiBold),
                                modifier = Modifier.weight(1f),
                            )
                            CloudSyncStatusPill(status = state.cloudSyncStatus, onClick = { state.syncNow() })
                            RibbonIconButton("settings", active = state.showSettingsDialog) { state.showSettingsDialog = true }
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(border))
                    ActiveNoteEditorHost(state = state, modifier = Modifier.weight(1f).fillMaxWidth())
                }
            }
        },
    )
}

@Composable
private fun NoteExplorerColumn(
    state: RenakoAppState,
    onNoteClicked: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = MochiTheme.colorScheme

    Column(modifier = modifier) {
        // Unified Search header + File-Manager Quick-Create Bar (zero duplicate buttons!)
        MochiSidebarHeader(
            query = state.searchQuery,
            onQueryChange = { state.searchQuery = it },
            placeholder = "搜索笔记",
        )

        // Standard File-Manager Quick Action Strip: New Folio / Canvas / Grid / Folder
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ExplorerQuickBtn("file-text", "笺纸", colors.onSurfaceVariant) { state.quickCreateNote(NoteType.FOLIO) }
            ExplorerQuickBtn("pen-tool", "绘板", colors.onSurfaceVariant) { state.quickCreateNote(NoteType.CANVAS) }
            ExplorerQuickBtn("table", "算表", colors.onSurfaceVariant) { state.quickCreateNote(NoteType.GRID) }
            Spacer(Modifier.weight(1f))
            ExplorerQuickBtn("folder-plus", "目录", colors.primary) { state.showNewFolderDialog = true }
        }

        val filterOptions = remember { listOf(null, NoteType.FOLIO, NoteType.CANVAS, NoteType.GRID) }
        val filterLabels = remember { persistentListOf("全部", "笺纸", "绘板", "算表") }
        val filterIndex = filterOptions.indexOf(state.filterType).coerceAtLeast(0)
        MochiSegmentedControl(
            selectedIndex = filterIndex,
            onSelect = { idx -> state.filterType = filterOptions[idx] },
            items = filterLabels,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
        )

        val pinned = state.filteredNotes.filter { it.meta.pinned }
        val regular = state.filteredNotes.filterNot { it.meta.pinned }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            if (pinned.isNotEmpty()) {
                item { MochiSidebarSectionHeader("已置顶") }
                items(pinned, key = { "pin-${it.meta.id}" }) { item ->
                    NoteExplorerRowWithContextMenu(
                        item = item,
                        selected = item.meta.id == state.selectedNoteId,
                        blurBackdrop = state.liquidGlassEnabled,
                        onSelect = {
                            state.selectNote(item.meta.id)
                            onNoteClicked()
                        },
                        onRename = { state.renamingNoteId = item.meta.id },
                        onMoveFolder = { state.movingNoteId = item.meta.id },
                        onTogglePin = { state.togglePin(item.meta.id) },
                        onExport = { state.exportNote(item.meta.id) },
                        onDelete = { state.deleteNote(item.meta.id) },
                    )
                }
            }

            // First-class Collapsible Folder Tree (includes empty folders + right-click context menu!)
            val notesByFolder = regular.filter { it.meta.folder.isNotBlank() }.groupBy { it.meta.folder }
            val allFolderNames = (state.folders + notesByFolder.keys).distinct().sorted()
            val rootNotes = regular.filter { it.meta.folder.isBlank() }

            if (allFolderNames.isNotEmpty()) {
                item { MochiSidebarSectionHeader("文件夹 (${allFolderNames.size})") }
                allFolderNames.forEach { folderName ->
                    val folderNotes = notesByFolder[folderName].orEmpty()
                    val expanded = folderName in state.expandedFolders
                    val isActiveFolder = state.activeFolder == folderName
                    item(key = "folder-$folderName") {
                        val folderMenuItems = remember {
                            listOf(
                                MochiItem(label = "在此新建笺纸", icon = { t -> MochiLucideIcon("file-text", size = 14.dp, tint = t) }),
                                MochiItem(label = "在此新建绘板", icon = { t -> MochiLucideIcon("pen-tool", size = 14.dp, tint = t) }),
                                MochiItem(label = "在此新建算表", icon = { t -> MochiLucideIcon("table", size = 14.dp, tint = t) }),
                                MochiItem(label = "重命名文件夹", divider = true, icon = { t -> MochiLucideIcon("pencil", size = 14.dp, tint = t) }),
                                MochiItem(label = "删除文件夹", destructive = true, icon = { t -> MochiLucideIcon("trash-2", size = 14.dp, tint = t) }),
                            )
                        }
                        MochiContextMenu(
                            items = folderMenuItems,
                            blurBackdrop = state.liquidGlassEnabled,
                            onItemClick = { idx ->
                                when (idx) {
                                    0 -> state.quickCreateNote(NoteType.FOLIO, folderName)
                                    1 -> state.quickCreateNote(NoteType.CANVAS, folderName)
                                    2 -> state.quickCreateNote(NoteType.GRID, folderName)
                                    3 -> state.renamingFolder = folderName
                                    4 -> state.deleteFolder(folderName)
                                }
                            },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isActiveFolder) colors.primary.copy(alpha = 0.10f) else Color.Transparent)
                                    .clickable { state.toggleFolder(folderName) }
                                    .padding(horizontal = 8.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                MochiLucideIcon(
                                    name = if (expanded) "chevron-down" else "chevron-right",
                                    size = 13.dp,
                                    tint = colors.onSurfaceVariant,
                                )
                                MochiLucideIcon(
                                    name = if (expanded) "folder-open" else "folder",
                                    size = 15.dp,
                                    tint = colors.primary,
                                )
                                BasicText(
                                    text = "$folderName (${folderNotes.size})",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MochiTheme.textStyles.labelMedium.copy(
                                        color = colors.onSurface,
                                        fontWeight = if (isActiveFolder) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                    if (expanded) {
                        items(folderNotes, key = { "f-${it.meta.id}" }) { item ->
                            Box(modifier = Modifier.padding(start = 16.dp)) {
                                NoteExplorerRowWithContextMenu(
                                    item = item,
                                    selected = item.meta.id == state.selectedNoteId,
                                    blurBackdrop = state.liquidGlassEnabled,
                                    onSelect = {
                                        state.selectNote(item.meta.id)
                                        onNoteClicked()
                                    },
                                    onRename = { state.renamingNoteId = item.meta.id },
                                    onMoveFolder = { state.movingNoteId = item.meta.id },
                                    onTogglePin = { state.togglePin(item.meta.id) },
                                    onExport = { state.exportNote(item.meta.id) },
                                    onDelete = { state.deleteNote(item.meta.id) },
                                )
                            }
                        }
                    }
                }
            }

            item {
                Box(modifier = Modifier.fillMaxWidth().clickable { state.activeFolder = "" }) {
                    MochiSidebarSectionHeader("根目录 (${rootNotes.size})")
                }
            }
            items(rootNotes, key = { it.meta.id }) { item ->
                NoteExplorerRowWithContextMenu(
                    item = item,
                    selected = item.meta.id == state.selectedNoteId,
                    blurBackdrop = state.liquidGlassEnabled,
                    onSelect = {
                        state.selectNote(item.meta.id)
                        onNoteClicked()
                    },
                    onRename = { state.renamingNoteId = item.meta.id },
                    onMoveFolder = { state.movingNoteId = item.meta.id },
                    onTogglePin = { state.togglePin(item.meta.id) },
                    onExport = { state.exportNote(item.meta.id) },
                    onDelete = { state.deleteNote(item.meta.id) },
                )
            }
        }
    }
}

@Composable
private fun NoteExplorerRowWithContextMenu(
    item: NoteSummary,
    selected: Boolean,
    blurBackdrop: Boolean,
    onSelect: () -> Unit,
    onRename: () -> Unit,
    onMoveFolder: () -> Unit,
    onTogglePin: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MochiTheme.colorScheme
    val menuItems = remember(item.meta.pinned) {
        listOf(
            MochiItem(
                label = "重命名",
                icon = { tint -> MochiLucideIcon(name = "pencil", size = 15.dp, tint = tint) },
            ),
            MochiItem(
                label = "移动到文件夹",
                icon = { tint -> MochiLucideIcon(name = "folder-input", size = 15.dp, tint = tint) },
            ),
            MochiItem(
                label = if (item.meta.pinned) "取消置顶" else "置顶笔记",
                icon = { tint -> MochiLucideIcon(name = "pin", size = 15.dp, tint = tint) },
            ),
            MochiItem(
                label = "导出 (${item.meta.type.extension})",
                icon = { tint -> MochiLucideIcon(name = "download", size = 15.dp, tint = tint) },
            ),
            MochiItem(
                label = "删除笔记",
                destructive = true,
                divider = true,
                icon = { tint -> MochiLucideIcon(name = "trash-2", size = 15.dp, tint = tint) },
            ),
        )
    }

    MochiContextMenu(
        items = menuItems,
        blurBackdrop = blurBackdrop,
        onItemClick = { index ->
            when (index) {
                0 -> onRename()
                1 -> onMoveFolder()
                2 -> onTogglePin()
                3 -> onExport()
                4 -> onDelete()
            }
        },
    ) {
        MochiSidebarItem(
            title = item.meta.title,
            selected = selected,
            onClick = onSelect,
            leading = {
                MochiLucideIcon(
                    name = noteTypeIconName(item.meta.type),
                    size = 16.dp,
                    tint = if (selected) colors.primary else colors.onSurfaceVariant,
                )
            },
        )
    }
}

@Composable
private fun ObsidianTabBar(
    state: RenakoAppState,
    showInspectorToggle: Boolean = true,
) {
    val colors = MochiTheme.colorScheme
    val shapes = MochiTheme.shapes
    val textStyles = MochiTheme.textStyles
    val tabs = state.openTabs

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .background(colors.surfaceContainerLow)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { tab ->
                val active = tab.meta.id == state.selectedNoteId
                Row(
                    modifier = Modifier
                        .clip(shapes.small)
                        .background(if (active) colors.surfaceContainerLowest else Color.Transparent)
                        .clickable { state.selectNote(tab.meta.id) }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MochiLucideIcon(
                        name = noteTypeIconName(tab.meta.type),
                        size = 13.dp,
                        tint = if (active) colors.primary else colors.onSurfaceVariant,
                    )
                    BasicText(
                        text = tab.meta.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = textStyles.labelMedium.copy(
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (active) colors.onSurface else colors.onSurfaceVariant,
                        ),
                    )
                    Box(
                        modifier = Modifier
                            .clip(shapes.extraSmall)
                            .clickable { state.closeTab(tab.meta.id) }
                            .padding(2.dp),
                    ) {
                        MochiLucideIcon(name = "x", size = 12.dp, tint = colors.onSurfaceVariant)
                    }
                }
            }
        }
        if (showInspectorToggle) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (state.showInspector) colors.primary.copy(alpha = 0.12f) else Color.Transparent)
                    .clickable { state.showInspector = !state.showInspector; state.saveUiPrefs() },
                contentAlignment = Alignment.Center,
            ) {
                MochiLucideIcon(
                    name = "panel-right",
                    size = 15.dp,
                    tint = if (state.showInspector) colors.primary else colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ObsidianRightInspector(
    state: RenakoAppState,
    modifier: Modifier = Modifier,
) {
    val colors = MochiTheme.colorScheme
    val textStyles = MochiTheme.textStyles
    val note = state.selectedNote
    val folioMeta = remember(note?.meta?.id, state.activeFolioMarkdown) {
        if (note?.meta?.type == NoteType.FOLIO) ObsidianMarkdownParser.extractMetadata(state.activeFolioMarkdown) else null
    }

    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BasicText("检查器", style = textStyles.labelMedium.copy(fontWeight = FontWeight.Bold, color = colors.onSurfaceVariant))

        if (note == null) {
            BasicText("未选择笔记", style = textStyles.bodySmall.copy(color = colors.onSurfaceVariant))
            return
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText("文档信息", style = textStyles.labelSmall.copy(fontWeight = FontWeight.SemiBold, color = colors.primary))
            BasicText("类型：${note.meta.type.zhName} (${note.meta.type.extension})", style = textStyles.bodySmall.copy(color = colors.onSurface))
            BasicText("存储：Automerge CRDT", style = textStyles.bodySmall.copy(color = colors.onSurfaceVariant))
        }

        if (folioMeta != null && folioMeta.toc.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText("大纲 (${folioMeta.toc.size})", style = textStyles.labelSmall.copy(fontWeight = FontWeight.SemiBold, color = colors.primary))
                folioMeta.toc.forEach { h ->
                    BasicText(
                        text = h.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = textStyles.bodySmall.copy(color = colors.onSurface),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MochiTheme.shapes.extraSmall)
                            .clickable { state.jumpToHeadingLine(h.lineIndex) }
                            .padding(start = ((h.level - 1) * 8).dp, top = 3.dp, bottom = 3.dp, end = 4.dp),
                    )
                }
            }
        }

        if (folioMeta != null && folioMeta.wikilinks.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText("双向出链", style = textStyles.labelSmall.copy(fontWeight = FontWeight.SemiBold, color = colors.primary))
                folioMeta.wikilinks.forEach { link ->
                    BasicText(
                        text = "[[$link]]",
                        style = textStyles.bodySmall.copy(color = colors.primary),
                        modifier = Modifier.clickable { state.navigateByWikilink(link) }.padding(vertical = 2.dp),
                    )
                }
            }
        }

        if (folioMeta != null && folioMeta.tags.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText("标签", style = textStyles.labelSmall.copy(fontWeight = FontWeight.SemiBold, color = colors.primary))
                BasicText(
                    text = folioMeta.tags.joinToString("  ") { "#$it" },
                    style = textStyles.bodySmall.copy(color = colors.onSurfaceVariant),
                )
            }
        }

        val blobs = note.meta.referencedBlobs
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText("CAS 资源 (${blobs.size})", style = textStyles.labelSmall.copy(fontWeight = FontWeight.SemiBold, color = colors.primary))
            if (blobs.isEmpty()) {
                BasicText("无外部二进制引用", style = textStyles.bodySmall.copy(color = colors.onSurfaceVariant))
            } else {
                blobs.forEach { hash ->
                    val meta = state.repository.cas.getMeta(hash)
                    BasicText(
                        text = "${meta?.fileName ?: "blob"} (${hash.take(10)}…)",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = textStyles.labelSmall.copy(fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant),
                    )
                }
            }
        }
    }
}

@Composable
private fun ActiveNoteEditorHost(state: RenakoAppState, modifier: Modifier = Modifier) {
    val colors = MochiTheme.colorScheme
    val textStyles = MochiTheme.textStyles
    val note = state.selectedNote

    if (note == null) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                BasicText("打开左侧笔记或新建一篇开始创作", style = textStyles.titleMedium.copy(color = colors.onSurfaceVariant))
                MochiButton(onClick = { state.quickCreateNote(NoteType.FOLIO) }, style = MochiButtonStyle.Filled) {
                    BasicText("新建笺纸", style = textStyles.labelLarge.copy(color = colors.onPrimary))
                }
            }
        }
        return
    }

    when (note.meta.type) {
        NoteType.FOLIO -> {
            val contentFontFamily = remember(state.contentFont) { PlatformBridge.resolveFontFamily(state.contentFont) }
            FolioEditor(
                noteId = note.meta.id,
                markdown = state.activeFolioMarkdown,
                cas = state.repository.cas,
                onMarkdownChange = { state.updateFolioMarkdown(it) },
                onWikilinkClick = { state.navigateByWikilink(it) },
                onInsertImage = { state.importImageIntoFolio() },
                onExportMarkdown = { state.exportNote() },
                contentFontFamily = contentFontFamily,
                jumpToLineRequest = state.jumpToLineRequest,
                modifier = modifier,
            )
        }
        NoteType.CANVAS -> CanvasEditor(
            noteId = note.meta.id,
            document = state.activeCanvasDoc,
            cas = state.repository.cas,
            onDocumentChange = { state.updateCanvasDocument(it) },
            onInsertPdf = { state.importPdfIntoCanvas() },
            onImportExcalidraw = { state.importExcalidrawIntoCanvas() },
            onExportExcalidraw = { state.exportNote() },
            modifier = modifier,
        )
        NoteType.GRID -> GridEditor(
            noteId = note.meta.id,
            document = state.activeGridDoc,
            onCellChange = { addr, value -> state.updateGridCell(addr, value) },
            onResize = { r, c -> state.updateGridSize(r, c) },
            onImportCsv = { state.importCsvIntoGrid() },
            onAddUrlDataSource = { name, url -> state.addUrlDataSourceToGrid(name, url) },
            onRefreshDataSource = { ds -> state.refreshGridDataSource(ds) },
            onRemoveDataSource = { dsId -> state.removeGridDataSource(dsId) },
            modifier = modifier,
        )
    }
}

@Composable
private fun RibbonIconButton(iconName: String, active: Boolean, onClick: () -> Unit) {
    val colors = MochiTheme.colorScheme
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(if (active) colors.primary.copy(alpha = 0.13f) else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        MochiLucideIcon(
            name = iconName,
            size = 16.dp,
            tint = if (active) colors.primary else colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun RenameNoteDialog(
    note: NoteSummary?,
    onDismiss: () -> Unit,
    onRename: (String, String) -> Unit,
) {
    var draft by remember(note?.meta?.id) { mutableStateOf(note?.meta?.title.orEmpty()) }
    MochiDialog(
        visible = note != null,
        onDismissRequest = onDismiss,
        title = "重命名笔记",
        actions = persistentListOf(
            MochiDialogAction(label = "取消", role = MochiDialogActionRole.Cancel, onClick = onDismiss),
            MochiDialogAction(
                label = "保存",
                role = MochiDialogActionRole.Primary,
                onClick = { note?.let { onRename(it.meta.id, draft) } },
            ),
        ),
    ) {
        MochiDialogTextField(
            value = draft,
            onValueChange = { draft = it },
            placeholder = "输入新标题",
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun MoveFolderDialog(
    note: NoteSummary?,
    existingFolders: List<String>,
    onDismiss: () -> Unit,
    onMove: (String, String) -> Unit,
) {
    val colors = MochiTheme.colorScheme
    val textStyles = MochiTheme.textStyles
    var folderDraft by remember(note?.meta?.id) { mutableStateOf(note?.meta?.folder.orEmpty()) }
    MochiDialog(
        visible = note != null,
        onDismissRequest = onDismiss,
        title = "移动到文件夹",
        actions = persistentListOf(
            MochiDialogAction(label = "取消", role = MochiDialogActionRole.Cancel, onClick = onDismiss),
            MochiDialogAction(
                label = "确定",
                role = MochiDialogActionRole.Primary,
                onClick = { note?.let { onMove(it.meta.id, folderDraft) } },
            ),
        ),
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MochiDialogTextField(
                value = folderDraft,
                onValueChange = { folderDraft = it },
                placeholder = "输入文件夹名（留空移回根目录）",
                modifier = Modifier.fillMaxWidth(),
            )
            if (existingFolders.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    existingFolders.forEach { f ->
                        MochiChip(
                            label = f,
                            selected = folderDraft == f,
                            onClick = { folderDraft = f },
                        )
                    }
                }
            }
            BasicText("提示：输入新名称即可自动创建文件夹", style = textStyles.labelSmall.copy(color = colors.onSurfaceVariant))
        }
    }
}

@Composable
private fun ExplorerQuickBtn(icon: String, label: String, tint: Color, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        MochiLucideIcon(name = icon, size = 13.dp, tint = tint)
        BasicText(label, style = MochiTheme.textStyles.labelSmall.copy(color = tint))
    }
}

@Composable
private fun FolderNameDialog(
    visible: Boolean,
    title: String,
    initialName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var draft by remember(visible, initialName) { mutableStateOf(initialName) }
    MochiDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = title,
        actions = persistentListOf(
            MochiDialogAction(label = "取消", role = MochiDialogActionRole.Cancel, onClick = onDismiss),
            MochiDialogAction(
                label = "确定",
                role = MochiDialogActionRole.Primary,
                onClick = { if (draft.isNotBlank()) onConfirm(draft) },
            ),
        ),
    ) {
        MochiDialogTextField(
            value = draft,
            onValueChange = { draft = it },
            placeholder = "输入文件夹名称（如 工作 / 学习）",
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun syncStatusIcon(status: CloudSyncStatus): String = when (status) {
    CloudSyncStatus.DISABLED -> "cloud"
    CloudSyncStatus.SYNCED -> "cloud"
    CloudSyncStatus.PENDING -> "cloud-upload"
    CloudSyncStatus.SYNCING -> "refresh-cw"
    CloudSyncStatus.OFFLINE -> "cloud-off"
}

@Composable
private fun CloudSyncStatusPill(
    status: CloudSyncStatus,
    onClick: () -> Unit,
) {
    val colors = MochiTheme.colorScheme
    val textStyles = MochiTheme.textStyles
    val (label, tint) = when (status) {
        CloudSyncStatus.DISABLED -> "仅本地" to colors.onSurfaceVariant
        CloudSyncStatus.SYNCED -> "已同步" to colors.primary
        CloudSyncStatus.PENDING -> "待推送" to colors.secondary
        CloudSyncStatus.SYNCING -> "同步中" to colors.primary
        CloudSyncStatus.OFFLINE -> "离线已保存" to colors.error
    }
    Row(
        modifier = Modifier
            .clip(MochiTheme.shapes.small)
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        MochiLucideIcon(name = syncStatusIcon(status), size = 12.dp, tint = tint)
        BasicText(
            text = label,
            style = textStyles.labelSmall.copy(color = tint),
        )
    }
}
