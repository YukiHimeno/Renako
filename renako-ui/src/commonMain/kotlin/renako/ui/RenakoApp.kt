package renako.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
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
import ui.feice.mochi.basic.MochiConfirmationDialog
import ui.feice.mochi.basic.MochiContextMenu
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiDialogTextField
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.basic.MochiIconButton
import ui.feice.mochi.basic.MochiItem
import ui.feice.mochi.basic.MochiLightbox
import ui.feice.mochi.basic.MochiNotificationHost
import ui.feice.mochi.basic.MochiSegmentedControl
import ui.feice.mochi.basic.MochiTooltip
import ui.feice.mochi.basic.rememberMochiLightboxState
import ui.feice.mochi.basic.rememberMochiNotificationState
import ui.feice.mochi.effect.content.MochiThemeRevealHost
import ui.feice.mochi.effect.content.rememberMochiThemeRevealState
import ui.feice.mochi.effect.content.revealOrChange
import ui.feice.mochi.icons.MochiLucideIcon
import ui.feice.mochi.list.MochiSwipeAction
import ui.feice.mochi.list.MochiSwipeRow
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
import ui.feice.mochi.theme.PaletteStyle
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

private sealed class ExplorerTreeEntry {
    data class Folder(
        val path: String,
        val leafName: String,
        val depth: Int,
        val expanded: Boolean,
        val noteCount: Int,
    ) : ExplorerTreeEntry()

    data class Note(
        val item: NoteSummary,
        val depth: Int,
    ) : ExplorerTreeEntry()
}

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
    val paletteStyle = remember(state.paletteStyleName) {
        runCatching { PaletteStyle.valueOf(state.paletteStyleName) }.getOrDefault(PaletteStyle.TonalSpot)
    }
    val colorScheme = remember(state.darkMode, seedColor, paletteStyle) {
        if (state.darkMode) darkColorScheme(seedColor, paletteStyle)
        else lightColorScheme(seedColor, paletteStyle)
    }
    val revealState = rememberMochiThemeRevealState()
    var pendingPurgeOrphans by remember { mutableStateOf(false) }
    var pendingResetApp by remember { mutableStateOf(false) }
    var lightboxBitmap by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    var lightboxTitle by remember { mutableStateOf("") }
    val lightboxState = rememberMochiLightboxState()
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

    MochiThemeRevealHost(state = revealState, modifier = Modifier.fillMaxSize()) {
    MochiTheme(colors = colorScheme, textStyles = textStyles, pureBlackDark = state.pureBlackDark, materials = materials, shadows = shadows) {
        val syncSummary = when (state.syncConfig.type) {
            SyncBackendType.NONE -> "未配置（S3 / WebDAV / 本地目录）"
            SyncBackendType.S3 -> "S3 对象存储"
            SyncBackendType.WEBDAV -> "WebDAV"
            SyncBackendType.LOCAL_FOLDER -> "本地目录同步"
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MochiTheme.colorScheme.background)
                .onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val mod = ev.isCtrlPressed || ev.isMetaPressed
                    if (mod) {
                        when (ev.key) {
                            Key.K, Key.P -> {
                                state.showCommandPalette = !state.showCommandPalette
                                return@onPreviewKeyEvent true
                            }
                            Key.W -> {
                                state.closeCurrentTab()
                                return@onPreviewKeyEvent true
                            }
                            Key.T if ev.isShiftPressed -> {
                                if (state.reopenLastClosedTab()) return@onPreviewKeyEvent true
                            }
                            Key.Tab -> {
                                if (ev.isShiftPressed) state.selectPrevTab() else state.selectNextTab()
                                return@onPreviewKeyEvent true
                            }
                            Key.PageDown -> {
                                state.selectNextTab()
                                return@onPreviewKeyEvent true
                            }
                            Key.PageUp -> {
                                state.selectPrevTab()
                                return@onPreviewKeyEvent true
                            }
                            Key.N -> {
                                state.quickCreateNote(NoteType.FOLIO)
                                return@onPreviewKeyEvent true
                            }
                            Key.Backslash -> {
                                state.showExplorer = !state.showExplorer
                                state.saveUiPrefs()
                                return@onPreviewKeyEvent true
                            }
                            Key.Comma -> {
                                state.showSettingsDialog = !state.showSettingsDialog
                                return@onPreviewKeyEvent true
                            }
                            Key.Slash -> {
                                state.showShortcutsDialog = !state.showShortcutsDialog
                                return@onPreviewKeyEvent true
                            }
                            else -> Unit
                        }
                    }
                    if (ev.isAltPressed && !mod) {
                        val tabIndex = when (ev.key) {
                            Key.One -> 0
                            Key.Two -> 1
                            Key.Three -> 2
                            Key.Four -> 3
                            Key.Five -> 4
                            Key.Six -> 5
                            Key.Seven -> 6
                            Key.Eight -> 7
                            Key.Nine -> (state.openTabIds.lastIndex).coerceAtLeast(0)
                            else -> -1
                        }
                        if (tabIndex >= 0) {
                            state.selectTabAt(tabIndex)
                            return@onPreviewKeyEvent true
                        }
                    }
                    false
                },
        ) {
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
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
            ) {
                MochiNotificationHost(state = state.notifications)
            }
        }

        FolderNameDialog(
            visible = state.showNewFolderDialog,
            title = if (state.newFolderParentPath.isBlank()) "新建文件夹" else "新建子文件夹 (${state.newFolderParentPath})",
            initialName = "",
            placeholder = "输入文件夹名称（支持多级路径，如 工作/项目A）",
            onDismiss = { state.showNewFolderDialog = false },
            onConfirm = { name ->
                state.createFolder(name, state.newFolderParentPath)
                state.showNewFolderDialog = false
            },
        )

        FolderNameDialog(
            visible = state.renamingFolder != null,
            title = "重命名文件夹",
            initialName = state.renamingFolder?.substringAfterLast('/').orEmpty(),
            placeholder = "输入新文件夹名或完整路径",
            onDismiss = { state.renamingFolder = null },
            onConfirm = { newName ->
                state.renamingFolder?.let { old -> state.renameFolder(old, newName) }
                state.renamingFolder = null
            },
        )

        MoveFolderTargetDialog(
            folderPath = state.movingFolderPath,
            existingFolders = state.folders,
            onDismiss = { state.movingFolderPath = null },
            onMove = { oldPath, newParent ->
                state.moveFolder(oldPath, newParent)
                state.movingFolderPath = null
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

        val renamingBlob = state.casResources.firstOrNull { it.sha256 == state.renamingBlobHash }
        FolderNameDialog(
            visible = renamingBlob != null,
            title = "重命名资源文件",
            initialName = renamingBlob?.fileName.orEmpty(),
            onDismiss = { state.renamingBlobHash = null },
            onConfirm = { newName ->
                renamingBlob?.let { state.renameCasResource(it.sha256, newName) }
                state.renamingBlobHash = null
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
            paletteStyleName = state.paletteStyleName,
            pureBlackDark = state.pureBlackDark,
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
            onDarkModeChange = { next ->
                revealState.revealOrChange(origin = null) {
                    state.darkMode = next
                    state.saveUiPrefs()
                }
            },
            onLiquidGlassChange = { state.liquidGlassEnabled = it; state.saveUiPrefs() },
            onScrollEdgeBlurChange = { state.scrollEdgeBlurEnabled = it; state.saveUiPrefs() },
            onAccentColorModeChange = { state.accentColorMode = it; state.saveUiPrefs() },
            onCustomAccentHexChange = { state.customAccentHex = it; state.saveUiPrefs() },
            onPaletteStyleChange = { state.paletteStyleName = it; state.saveUiPrefs() },
            onPureBlackDarkChange = { state.pureBlackDark = it; state.saveUiPrefs() },
            onUiFontChange = { state.uiFont = it; state.saveUiPrefs() },
            onContentFontChange = { state.contentFont = it; state.saveUiPrefs() },
            onOpenSyncSettings = { state.showSyncDialog = true },
            onExportVaultZip = { state.exportVaultZip() },
            onPurgeOrphanCas = { pendingPurgeOrphans = true },
            onResetLocalAppData = { pendingResetApp = true },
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

        CommandPaletteDialog(
            visible = state.showCommandPalette,
            state = state,
            onDismiss = { state.showCommandPalette = false },
        )

        ShortcutsHelpDialog(
            visible = state.showShortcutsDialog,
            onDismiss = { state.showShortcutsDialog = false },
        )

        NoteHistoryDialog(
            visible = state.showHistoryDialog,
            noteTitle = state.selectedNote?.meta?.title.orEmpty(),
            snapshots = state.noteHistorySnapshots,
            onRestore = { snapId -> state.restoreNoteHistory(snapId) },
            onDismiss = { state.showHistoryDialog = false },
        )

        MochiConfirmationDialog(
            visible = pendingPurgeOrphans,
            onDismissRequest = { pendingPurgeOrphans = false },
            title = "清理孤儿 CAS 资源",
            message = "将扫描并永久删除未被任何笔记引用的本地与远端附件，确定继续吗？",
            actions = persistentListOf(
                MochiDialogAction(label = "取消", role = MochiDialogActionRole.Cancel, onClick = { pendingPurgeOrphans = false }),
                MochiDialogAction(
                    label = "确认清理",
                    role = MochiDialogActionRole.Destructive,
                    onClick = {
                        pendingPurgeOrphans = false
                        state.purgeOrphanCasResources()
                    },
                ),
            ),
        )

        MochiConfirmationDialog(
            visible = pendingResetApp,
            onDismissRequest = { pendingResetApp = false },
            title = "清空本地所有数据并重置应用",
            message = "此操作将永久删除本机所有笔记、文件夹、CAS 附件、历史版本、同步配置与外观设置，且无法撤销（不会删除已同步的云端文件）。确定要重置吗？",
            actions = persistentListOf(
                MochiDialogAction(label = "取消", role = MochiDialogActionRole.Cancel, onClick = { pendingResetApp = false }),
                MochiDialogAction(
                    label = "确认重置",
                    role = MochiDialogActionRole.Destructive,
                    onClick = {
                        pendingResetApp = false
                        state.resetLocalAppData()
                    },
                ),
            ),
        )

        MochiLightbox(
            state = lightboxState,
            content = { _ ->
                val bmp = lightboxBitmap
                if (bmp != null) {
                    androidx.compose.foundation.Image(
                        bitmap = bmp,
                        contentDescription = lightboxTitle,
                        contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().padding(24.dp),
                    )
                }
            },
        )
    }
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

    val topInsets = WindowInsets.statusBars.union(WindowInsets.displayCutout)
    val navInsets = WindowInsets.navigationBars
    val imeInsets = WindowInsets.ime

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.surfaceContainerLowest)
            .then(
                if (applyEdgeToEdgeInsets) Modifier.windowInsetsPadding(imeInsets.only(WindowInsetsSides.Bottom)) else Modifier
            ),
    ) {
        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            // 1. Left Obsidian Icon Ribbon (bleeds seamlessly into top status bar & left cutout on Android tablets!)
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .background(colors.surfaceContainerLow)
                    .then(
                        if (applyEdgeToEdgeInsets) {
                            Modifier.windowInsetsPadding(topInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Start))
                        } else Modifier
                    )
                    .width(46.dp)
                    .padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MochiTooltip("切换侧边栏") {
                    RibbonIconButton("panel-left", active = state.showExplorer) { state.showExplorer = !state.showExplorer; state.saveUiPrefs() }
                }
                MochiTooltip("命令面板 (Ctrl+K)") {
                    RibbonIconButton("terminal", active = state.showCommandPalette) { state.showCommandPalette = true }
                }
                Spacer(Modifier.weight(1f))
                MochiTooltip("立即同步云端") {
                    RibbonIconButton(
                        iconName = syncStatusIcon(state.cloudSyncStatus),
                        active = state.cloudSyncStatus == CloudSyncStatus.SYNCING || state.cloudSyncStatus == CloudSyncStatus.PENDING,
                    ) { state.syncNow() }
                }
                MochiTooltip("设置") {
                    RibbonIconButton("settings", active = state.showSettingsDialog) { state.showSettingsDialog = true }
                }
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
                        modifier = Modifier
                            .width(268.dp)
                            .fillMaxHeight()
                            .background(colors.surfaceContainerLow)
                            .then(if (applyEdgeToEdgeInsets) Modifier.windowInsetsPadding(topInsets.only(WindowInsetsSides.Top)) else Modifier),
                    )
                    Box(Modifier.width(1.dp).fillMaxHeight().background(border))
                }
            }

            // 3. Center Multi-Tab Document Workspace (Inspector demoted inside active note pane!)
            MochiMaterialsScope(MochiMaterials()) {
                Column(modifier = Modifier.weight(1f).fillMaxHeight().background(colors.surfaceContainerLowest)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.surfaceContainerLow)
                            .then(
                                if (applyEdgeToEdgeInsets) {
                                    Modifier.windowInsetsPadding(topInsets.only(WindowInsetsSides.Top + WindowInsetsSides.End))
                                } else Modifier
                            ),
                    ) {
                        ObsidianTabBar(
                            state = state,
                            showInspectorToggle = allowInspectorByDefault,
                        )
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(border))
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .then(if (applyEdgeToEdgeInsets) Modifier.windowInsetsPadding(topInsets.only(WindowInsetsSides.End)) else Modifier),
                    ) {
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

        // 5. Read-only Bottom Status Bar (bleeds seamlessly behind transparent gesture navigation bar on Android!)
        Box(Modifier.fillMaxWidth().height(1.dp).background(border))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.surfaceContainerLow)
                .then(
                    if (applyEdgeToEdgeInsets) {
                        Modifier
                            .windowInsetsPadding(navInsets.only(WindowInsetsSides.Bottom))
                            .windowInsetsPadding(topInsets.only(WindowInsetsSides.Horizontal))
                    } else Modifier
                ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp)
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
}

@Composable
private fun MobileMochiWorkspace(
    state: RenakoAppState,
) {
    var sidebarOpen by remember { mutableStateOf(false) }
    var dragOffsetPx by remember { mutableStateOf(0f) }
    val colors = MochiTheme.colorScheme
    val textStyles = MochiTheme.textStyles
    val border = colors.outlineVariant.copy(alpha = 0.55f)
    val density = LocalDensity.current
    val drawerWidth = 304.dp
    val drawerWidthPx = with(density) { drawerWidth.toPx() }

    val topInsets = WindowInsets.statusBars.union(WindowInsets.displayCutout)
    val drawerProgress by animateFloatAsState(
        targetValue = if (sidebarOpen) 1f else 0f,
        animationSpec = MochiSprings.smooth(),
        label = "mobileDrawerProgress",
    )

    // TRUE Full-Bleed Edge-to-Edge Container:
    // Both the main editor AND the sliding sidebar drawer extend from physical y=0 (behind status bar)
    // all the way down to physical y=screenHeight (behind the transparent bottom gesture pill!).
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.surfaceContainerLowest),
    ) {
        MochiMaterialsScope(MochiMaterials()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.surfaceContainerLowest),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surfaceContainerLow)
                        .windowInsetsPadding(topInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RibbonIconButton("menu", active = sidebarOpen) { sidebarOpen = !sidebarOpen }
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
                ActiveNoteEditorHost(
                    state = state,
                    isCompactMobile = true,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .windowInsetsPadding(topInsets.only(WindowInsetsSides.Horizontal))
                        .windowInsetsPadding(WindowInsets.ime.only(WindowInsetsSides.Bottom)),
                )
            }
        }

        // Full-bleed edge-to-edge scrim & sliding sidebar drawer
        val effectiveProgress = (drawerProgress + dragOffsetPx / drawerWidthPx).coerceIn(0f, 1f)
        if (effectiveProgress > 0.005f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.36f * effectiveProgress))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        sidebarOpen = false
                        dragOffsetPx = 0f
                    },
            )

            Row(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(drawerWidth)
                    .offset { IntOffset(x = ((-1f + effectiveProgress) * drawerWidthPx).roundToInt(), y = 0) }
                    .pointerInput(drawerWidthPx) {
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                if (dragOffsetPx < -drawerWidthPx * 0.25f) {
                                    sidebarOpen = false
                                }
                                dragOffsetPx = 0f
                            },
                            onDragCancel = { dragOffsetPx = 0f },
                            onHorizontalDrag = { _, dragAmount ->
                                dragOffsetPx = (dragOffsetPx + dragAmount).coerceIn(-drawerWidthPx, 0f)
                            },
                        )
                    },
            ) {
                NoteExplorerColumn(
                    state = state,
                    onNoteClicked = {
                        sidebarOpen = false
                        dragOffsetPx = 0f
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .background(colors.surfaceContainerLow)
                        .windowInsetsPadding(topInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Start))
                        .windowInsetsPadding(WindowInsets.ime.only(WindowInsetsSides.Bottom)),
                )
                Box(Modifier.width(1.dp).fillMaxHeight().background(border))
            }
        }
    }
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
            ExplorerQuickBtn("folder-plus", "目录", colors.primary) { state.openNewFolderDialog(state.activeFolder) }
        }
        if (state.activeFolder.isNotBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                MochiLucideIcon(name = "folder-open", size = 12.dp, tint = colors.primary)
                BasicText(
                    text = "当前目录：/${state.activeFolder}",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MochiTheme.textStyles.labelSmall.copy(color = colors.primary),
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { state.activeFolder = "" }
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                ) {
                    BasicText("根目录", style = MochiTheme.textStyles.labelSmall.copy(color = colors.onSurfaceVariant))
                }
            }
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

        val navBottomPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = navBottomPad + 12.dp),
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

            // True Multi-Level File-Manager Folder Tree (recursive hierarchy, unlimited nesting depth!)
            val notesByFolder = regular.filter { it.meta.folder.isNotBlank() }.groupBy { state.repository.normalizeFolderPath(it.meta.folder) }
            val allFolderSet = linkedSetOf<String>()
            (state.folders + notesByFolder.keys).forEach { raw ->
                val clean = state.repository.normalizeFolderPath(raw)
                if (clean.isNotEmpty()) {
                    val parts = clean.split('/')
                    for (depth in 1..parts.size) {
                        allFolderSet.add(parts.take(depth).joinToString("/"))
                    }
                }
            }
            val childFoldersByParent = allFolderSet.groupBy { path ->
                path.substringBeforeLast('/', "")
            }.mapValues { (_, list) -> list.sortedBy { it.lowercase() } }

            fun countNotesRecursive(folderPath: String): Int {
                val prefix = "$folderPath/"
                var sum = notesByFolder[folderPath]?.size ?: 0
                for ((k, list) in notesByFolder) {
                    if (k.startsWith(prefix)) sum += list.size
                }
                return sum
            }

            val treeEntries = buildList<ExplorerTreeEntry> {
                fun walk(parent: String, depth: Int) {
                    val children = childFoldersByParent[parent].orEmpty()
                    for (fPath in children) {
                        val expanded = fPath in state.expandedFolders
                        add(
                            ExplorerTreeEntry.Folder(
                                path = fPath,
                                leafName = fPath.substringAfterLast('/'),
                                depth = depth,
                                expanded = expanded,
                                noteCount = countNotesRecursive(fPath),
                            )
                        )
                        if (expanded) {
                            walk(fPath, depth + 1)
                            notesByFolder[fPath].orEmpty().forEach { noteItem ->
                                add(ExplorerTreeEntry.Note(item = noteItem, depth = depth + 1))
                            }
                        }
                    }
                }
                walk("", 0)
            }

            val rootNotes = regular.filter { it.meta.folder.isBlank() }

            if (allFolderSet.isNotEmpty()) {
                item { MochiSidebarSectionHeader("文件夹 (${allFolderSet.size})") }
                treeEntries.forEach { entry ->
                    when (entry) {
                        is ExplorerTreeEntry.Folder -> {
                            val folderPath = entry.path
                            val isActiveFolder = state.activeFolder == folderPath
                            item(key = "folder-$folderPath") {
                                val folderMenuItems = remember {
                                    listOf(
                                        MochiItem(label = "在此新建笺纸", icon = { t -> MochiLucideIcon("file-text", size = 14.dp, tint = t) }),
                                        MochiItem(label = "在此新建绘板", icon = { t -> MochiLucideIcon("pen-tool", size = 14.dp, tint = t) }),
                                        MochiItem(label = "在此新建算表", icon = { t -> MochiLucideIcon("table", size = 14.dp, tint = t) }),
                                        MochiItem(label = "新建子文件夹", divider = true, icon = { t -> MochiLucideIcon("folder-plus", size = 14.dp, tint = t) }),
                                        MochiItem(label = "重命名文件夹", icon = { t -> MochiLucideIcon("pencil", size = 14.dp, tint = t) }),
                                        MochiItem(label = "移动到其他文件夹", icon = { t -> MochiLucideIcon("folder-input", size = 14.dp, tint = t) }),
                                        MochiItem(label = "删除文件夹", destructive = true, divider = true, icon = { t -> MochiLucideIcon("trash-2", size = 14.dp, tint = t) }),
                                    )
                                }
                                MochiContextMenu(
                                    items = folderMenuItems,
                                    blurBackdrop = state.liquidGlassEnabled,
                                    onItemClick = { idx ->
                                        when (idx) {
                                            0 -> state.quickCreateNote(NoteType.FOLIO, folderPath)
                                            1 -> state.quickCreateNote(NoteType.CANVAS, folderPath)
                                            2 -> state.quickCreateNote(NoteType.GRID, folderPath)
                                            3 -> state.openNewFolderDialog(folderPath)
                                            4 -> state.renamingFolder = folderPath
                                            5 -> state.movingFolderPath = folderPath
                                            6 -> state.deleteFolder(folderPath)
                                        }
                                    },
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = (8 + entry.depth * 14).dp, end = 8.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(if (isActiveFolder) colors.primary.copy(alpha = 0.10f) else Color.Transparent)
                                            .clickable { state.toggleFolder(folderPath) }
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                                    ) {
                                        MochiLucideIcon(
                                            name = if (entry.expanded) "chevron-down" else "chevron-right",
                                            size = 13.dp,
                                            tint = colors.onSurfaceVariant,
                                        )
                                        MochiLucideIcon(
                                            name = if (entry.expanded) "folder-open" else "folder",
                                            size = 15.dp,
                                            tint = colors.primary,
                                        )
                                        BasicText(
                                            text = "${entry.leafName} (${entry.noteCount})",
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
                        }
                        is ExplorerTreeEntry.Note -> {
                            val item = entry.item
                            item(key = "f-${item.meta.id}") {
                                Box(modifier = Modifier.padding(start = (entry.depth * 14).dp)) {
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

    val swipeActions = remember(item.meta.id, item.meta.pinned, colors) {
        listOf(
            MochiSwipeAction(
                label = if (item.meta.pinned) "取消置顶" else "置顶",
                color = colors.primary,
                onClick = onTogglePin,
                icon = { tint -> MochiLucideIcon(name = "pin", size = 15.dp, tint = tint) },
            ),
            MochiSwipeAction(
                label = "删除",
                color = colors.error,
                onClick = onDelete,
                icon = { tint -> MochiLucideIcon(name = "trash-2", size = 15.dp, tint = tint) },
            ),
        )
    }

    MochiSwipeRow(actions = swipeActions) {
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                BasicText("文档信息", style = textStyles.labelSmall.copy(fontWeight = FontWeight.SemiBold, color = colors.primary))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .clickable { state.openHistoryForCurrentNote() }
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    MochiLucideIcon(name = "history", size = 12.dp, tint = colors.primary)
                    BasicText("历史", style = textStyles.labelSmall.copy(color = colors.primary))
                }
            }
            BasicText("类型：${note.meta.type.zhName} (${note.meta.type.extension})", style = textStyles.bodySmall.copy(color = colors.onSurface))
            BasicText("存储：Automerge CRDT", style = textStyles.bodySmall.copy(color = colors.onSurfaceVariant))
        }

        val backlinks = remember(note.meta.id, note.meta.title, state.notes, state.backlinkVersion) {
            state.findBacklinksFor(note.meta.id, note.meta.title)
        }
        if (backlinks.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText("反向链接 (${backlinks.size})", style = textStyles.labelSmall.copy(fontWeight = FontWeight.SemiBold, color = colors.primary))
                backlinks.forEach { (srcNote, snippet) ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.surfaceContainer)
                            .clickable { state.selectNote(srcNote.meta.id) }
                            .padding(horizontal = 7.dp, vertical = 5.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        BasicText(srcNote.meta.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = textStyles.labelSmall.copy(color = colors.primary, fontWeight = FontWeight.SemiBold))
                        BasicText(snippet, maxLines = 2, overflow = TextOverflow.Ellipsis, style = textStyles.labelSmall.copy(color = colors.onSurfaceVariant))
                    }
                }
            }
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

        val noteRefSet = note.meta.referencedBlobs.toSet()
        val allResources = state.casResources
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                BasicText("CAS 资源 (${allResources.size})", style = textStyles.labelSmall.copy(fontWeight = FontWeight.SemiBold, color = colors.primary))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (allResources.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .clickable { state.purgeOrphanCasResources() }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BasicText("清理", style = textStyles.labelSmall.copy(color = colors.onSurfaceVariant))
                        }
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .clickable { state.importCasResource() }
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        MochiLucideIcon(name = "plus", size = 12.dp, tint = colors.primary)
                        BasicText("添加", style = textStyles.labelSmall.copy(color = colors.primary))
                    }
                }
            }
            if (allResources.isEmpty()) {
                BasicText("暂无资源，点击「添加」导入图片或 PDF", style = textStyles.bodySmall.copy(color = colors.onSurfaceVariant))
            } else {
                allResources.forEach { ref ->
                    val referenced = ref.sha256 in noteRefSet
                    val sizeText = if (ref.sizeBytes >= 1024 * 1024) {
                        "${"%.1f".format(ref.sizeBytes / (1024.0 * 1024.0))} MB"
                    } else {
                        "${(ref.sizeBytes / 1024L).coerceAtLeast(1)} KB"
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (referenced) colors.primary.copy(alpha = 0.08f) else colors.surfaceContainer)
                            .padding(horizontal = 7.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            BasicText(
                                text = ref.fileName,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = textStyles.labelSmall.copy(
                                    color = if (referenced) colors.primary else colors.onSurface,
                                    fontWeight = if (referenced) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                            )
                            BasicText(
                                text = "$sizeText  ${ref.sha256.take(8)}",
                                maxLines = 1,
                                style = textStyles.labelSmall.copy(fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant),
                            )
                        }
                        Box(
                            modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable { state.insertCasResourceIntoCurrentNote(ref) }.padding(3.dp),
                        ) {
                            MochiLucideIcon(name = "file-plus", size = 12.dp, tint = colors.primary)
                        }
                        Box(
                            modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable { state.renamingBlobHash = ref.sha256 }.padding(3.dp),
                        ) {
                            MochiLucideIcon(name = "pencil", size = 12.dp, tint = colors.onSurfaceVariant)
                        }
                        Box(
                            modifier = Modifier.clip(RoundedCornerShape(4.dp)).clickable { state.deleteCasResource(ref.sha256) }.padding(3.dp),
                        ) {
                            MochiLucideIcon(name = "trash-2", size = 12.dp, tint = colors.error)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveNoteEditorHost(
    state: RenakoAppState,
    isCompactMobile: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = MochiTheme.colorScheme
    val textStyles = MochiTheme.textStyles
    val note = state.selectedNote

    if (note == null) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            MochiEmptyState(
                "开始创作你的第一篇笔记",
                Modifier,
                "支持 Obsidian 笺纸、HandNote 绘板与 Excel 算表，全平台 CRDT 无冲突同步",
                icon = {
                    MochiLucideIcon(name = "book-open", size = 36.dp, tint = colors.primary)
                },
                action = {
                    MochiButton(onClick = { state.quickCreateNote(NoteType.FOLIO) }, style = MochiButtonStyle.Filled) {
                        BasicText("新建笺纸", style = textStyles.labelLarge.copy(color = colors.onPrimary))
                    }
                },
            )
        }
        return
    }

    when (note.meta.type) {
        NoteType.FOLIO -> {
            val contentFontFamily = remember(state.contentFont) { PlatformBridge.resolveFontFamily(state.contentFont) }
            val noteBacklinks = remember(note.meta.id, note.meta.title, state.notes, state.backlinkVersion) {
                state.findBacklinksFor(note.meta.id, note.meta.title)
            }
            FolioEditor(
                noteId = note.meta.id,
                markdown = state.activeFolioMarkdown,
                cas = state.repository.cas,
                onMarkdownChange = { state.updateFolioMarkdown(it) },
                onWikilinkClick = { state.navigateByWikilink(it) },
                onInsertImage = { state.importImageIntoFolio() },
                onExportMarkdown = { state.exportNote() },
                onExportPdf = { state.exportCurrentFolioPdf() },
                onPasteClipboardImage = { state.pasteClipboardImageIntoCas() },
                allNotes = state.notes,
                backlinks = noteBacklinks,
                onOpenNoteById = { state.selectNote(it) },
                onResolveEmbedGrid = { id -> state.repository.readGridDocument(id) },
                onResolveEmbedCanvas = { id -> state.repository.readCanvasDocument(id) },
                isCompactMobile = isCompactMobile,
                contentFontFamily = contentFontFamily,
                jumpToLineRequest = state.jumpToLineRequest,
                externalSelection = state.activeFolioSelection,
                externalSelectionToken = state.folioSelectionSyncToken,
                onGlobalSelectionChange = { state.updateFolioSelection(it) },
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
            onSummarizeAnnotations = { state.summarizeCanvasAnnotationsToFolio() },
            modifier = modifier,
        )
        NoteType.GRID -> GridEditor(
            noteId = note.meta.id,
            document = state.activeGridDoc,
            onCellChange = { addr, value -> state.updateGridCell(addr, value) },
            onUpdateDocument = { next -> state.updateGridDocumentFull(next) },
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
                placeholder = "输入路径（如 工作/项目A，留空移回根目录）",
                modifier = Modifier.fillMaxWidth(),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (folderDraft.isBlank()) colors.primary.copy(alpha = 0.14f) else Color.Transparent)
                        .clickable { folderDraft = "" }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MochiLucideIcon(name = "home", size = 14.dp, tint = colors.primary)
                    BasicText("根目录 (/)", style = textStyles.bodySmall.copy(color = colors.onSurface))
                }
                existingFolders.sorted().forEach { f ->
                    val depth = f.count { it == '/' }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (folderDraft == f) colors.primary.copy(alpha = 0.14f) else Color.Transparent)
                            .clickable { folderDraft = f }
                            .padding(start = (8 + depth * 14).dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        MochiLucideIcon(name = "folder", size = 14.dp, tint = colors.primary)
                        BasicText(
                            text = f.substringAfterLast('/'),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = textStyles.bodySmall.copy(color = colors.onSurface),
                            modifier = Modifier.weight(1f),
                        )
                        if (depth > 0) {
                            BasicText(f, maxLines = 1, overflow = TextOverflow.Ellipsis, style = textStyles.labelSmall.copy(color = colors.onSurfaceVariant))
                        }
                    }
                }
            }
            BasicText("提示：输入新路径（用 / 分隔）即可自动创建多级文件夹", style = textStyles.labelSmall.copy(color = colors.onSurfaceVariant))
        }
    }
}

@Composable
private fun MoveFolderTargetDialog(
    folderPath: String?,
    existingFolders: List<String>,
    onDismiss: () -> Unit,
    onMove: (String, String) -> Unit,
) {
    val colors = MochiTheme.colorScheme
    val textStyles = MochiTheme.textStyles
    val currentParent = folderPath?.substringBeforeLast('/', "").orEmpty()
    var targetParent by remember(folderPath) { mutableStateOf(currentParent) }
    val validTargets = remember(folderPath, existingFolders) {
        val src = folderPath ?: return@remember emptyList()
        existingFolders.filterNot { it == src || it.startsWith("$src/") }.sorted()
    }
    MochiDialog(
        visible = folderPath != null,
        onDismissRequest = onDismiss,
        title = "移动文件夹：${folderPath?.substringAfterLast('/').orEmpty()}",
        actions = persistentListOf(
            MochiDialogAction(label = "取消", role = MochiDialogActionRole.Cancel, onClick = onDismiss),
            MochiDialogAction(
                label = "移动",
                role = MochiDialogActionRole.Primary,
                onClick = { folderPath?.let { onMove(it, targetParent) } },
            ),
        ),
    ) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            BasicText("选择目标上级目录：", style = textStyles.labelSmall.copy(color = colors.onSurfaceVariant))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (targetParent.isBlank()) colors.primary.copy(alpha = 0.14f) else Color.Transparent)
                        .clickable { targetParent = "" }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MochiLucideIcon(name = "home", size = 14.dp, tint = colors.primary)
                    BasicText("根目录 (/)", style = textStyles.bodySmall.copy(color = colors.onSurface))
                }
                validTargets.forEach { f ->
                    val depth = f.count { it == '/' }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (targetParent == f) colors.primary.copy(alpha = 0.14f) else Color.Transparent)
                            .clickable { targetParent = f }
                            .padding(start = (8 + depth * 14).dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        MochiLucideIcon(name = "folder", size = 14.dp, tint = colors.primary)
                        BasicText(f.substringAfterLast('/'), style = textStyles.bodySmall.copy(color = colors.onSurface))
                    }
                }
            }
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
    placeholder: String = "输入文件夹名称（如 工作/项目A）",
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
            placeholder = placeholder,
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

private data class PaletteCommand(
    val label: String,
    val icon: String,
    val shortcut: String = "",
    val keywords: String = "",
    val action: () -> Unit,
)

@Composable
private fun CommandPaletteDialog(
    visible: Boolean,
    state: RenakoAppState,
    onDismiss: () -> Unit,
) {
    val colors = MochiTheme.colorScheme
    val textStyles = MochiTheme.textStyles
    var query by remember(visible) { mutableStateOf("") }

    val commands = remember(state.selectedNoteId, state.darkMode, state.pureBlackDark, state.liquidGlassEnabled, state.showExplorer, state.showInspector) {
        listOf(
            PaletteCommand("查阅全部快捷键", "keyboard", "Ctrl+/", "shortcut keymap 快捷键 帮助 help") { state.showShortcutsDialog = true },
            PaletteCommand("新建笺纸 (Markdown)", "file-text", "Ctrl+N", "new folio md 新建 笔记") { state.quickCreateNote(NoteType.FOLIO) },
            PaletteCommand("新建绘板 (Excalidraw)", "pen-tool", "", "new canvas draw 新建 画板") { state.quickCreateNote(NoteType.CANVAS) },
            PaletteCommand("新建算表 (Grid)", "table", "", "new grid excel 新建 表格") { state.quickCreateNote(NoteType.GRID) },
            PaletteCommand("新建文件夹", "folder-plus", "", "new folder dir 目录") { state.openNewFolderDialog(state.activeFolder) },
            PaletteCommand("关闭当前标签页", "x", "Ctrl+W", "close tab 关闭 标签") { state.closeCurrentTab() },
            PaletteCommand("恢复刚关闭的标签页", "undo-2", "Ctrl+Shift+T", "reopen tab 恢复 标签") { state.reopenLastClosedTab() },
            PaletteCommand("切换到下一个标签页", "arrow-right", "Ctrl+Tab", "next tab 下一个 标签") { state.selectNextTab() },
            PaletteCommand("切换到上一个标签页", "arrow-left", "Ctrl+Shift+Tab", "prev tab 上一个 标签") { state.selectPrevTab() },
            PaletteCommand("切换左侧文件栏", "panel-left", "Ctrl+\\", "explorer sidebar 侧边栏") { state.showExplorer = !state.showExplorer; state.saveUiPrefs() },
            PaletteCommand("切换右侧检查器", "panel-right", "", "inspector outline backlinks 检查器 大纲 反链") { state.showInspector = !state.showInspector; state.saveUiPrefs() },
            PaletteCommand("立即同步云端", "refresh-cw", "", "sync cloud webdav s3 同步") { state.syncNow() },
            PaletteCommand("配置同步后端", "cloud", "", "sync settings webdav s3 同步设置") { state.showSyncDialog = true },
            PaletteCommand("导出当前笺纸为 PDF", "file-down", "", "export pdf 导出") { state.exportCurrentFolioPdf() },
            PaletteCommand("导出当前笔记源文件", "download", "", "export md excalidraw csv 导出") { state.exportNote() },
            PaletteCommand("导出整库 ZIP 备份", "archive", "", "export vault zip 备份") { state.exportVaultZip() },
            PaletteCommand("插入图片到当前笺纸", "image", "", "insert image 图片") { state.importImageIntoFolio() },
            PaletteCommand("插入 PDF 到当前绘板", "file-plus", "", "insert pdf 批注") { state.importPdfIntoCanvas() },
            PaletteCommand("汇总绘板 PDF 批注为笺纸", "list-checks", "", "summarize pdf annotations 汇总 批注") { state.summarizeCanvasAnnotationsToFolio() },
            PaletteCommand("添加 CAS 附件资源", "paperclip", "", "cas resource 附件 资源") { state.importCasResource() },
            PaletteCommand("清理孤儿 CAS 资源", "trash-2", "", "gc clean orphan cas 清理") { state.purgeOrphanCasResources() },
            PaletteCommand("查看当前笔记历史版本", "history", "", "history snapshot 历史 版本") { state.openHistoryForCurrentNote() },
            PaletteCommand("重命名当前笔记", "pencil", "", "rename note 重命名") { state.selectedNoteId?.let { state.renamingNoteId = it } },
            PaletteCommand("移动当前笔记到文件夹", "folder-input", "", "move note folder 移动") { state.selectedNoteId?.let { state.movingNoteId = it } },
            PaletteCommand("置顶 / 取消置顶当前笔记", "pin", "", "pin note 置顶") { state.selectedNoteId?.let { state.togglePin(it) } },
            PaletteCommand("切换浅色 / 深色模式", "moon", "", "theme dark light 深色 浅色") { state.darkMode = !state.darkMode; state.saveUiPrefs() },
            PaletteCommand("切换纯黑深色 (AMOLED)", "contrast", "", "amoled black 纯黑") { state.pureBlackDark = !state.pureBlackDark; state.saveUiPrefs() },
            PaletteCommand("切换液态玻璃效果", "sparkles", "", "glass blur 液态玻璃 性能") { state.liquidGlassEnabled = !state.liquidGlassEnabled; state.saveUiPrefs() },
            PaletteCommand("检查软件更新", "arrow-up-circle", "", "update release 更新") { state.checkForUpdates(silent = false) },
            PaletteCommand("打开设置", "settings", "Ctrl+,", "settings preferences 设置") { state.showSettingsDialog = true },
        )
    }

    val matchedNotes = remember(query, state.notes) {
        val q = query.trim()
        if (q.isEmpty()) state.notes.take(5)
        else state.notes.filter { it.meta.title.contains(q, ignoreCase = true) || it.meta.folder.contains(q, ignoreCase = true) }.take(8)
    }
    val matchedCmds = remember(query, commands) {
        val q = query.trim()
        if (q.isEmpty()) commands
        else commands.filter {
            it.label.contains(q, ignoreCase = true) ||
                it.keywords.contains(q, ignoreCase = true) ||
                it.shortcut.contains(q, ignoreCase = true)
        }
    }

    MochiDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "命令面板 (Ctrl+K)",
        actions = persistentListOf(
            MochiDialogAction(label = "关闭", role = MochiDialogActionRole.Cancel, onClick = onDismiss),
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().height(420.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MochiDialogTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = "搜索笔记或命令（如 快捷键 / 标签 / PDF / 同步 / 历史）…",
                modifier = Modifier.fillMaxWidth(),
            )
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (matchedCmds.isNotEmpty()) {
                    BasicText("快捷命令 (${matchedCmds.size})", style = textStyles.labelSmall.copy(color = colors.primary, fontWeight = FontWeight.SemiBold))
                    matchedCmds.forEach { cmd ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    onDismiss()
                                    cmd.action()
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MochiLucideIcon(name = cmd.icon, size = 14.dp, tint = colors.primary)
                            BasicText(cmd.label, style = textStyles.bodySmall.copy(color = colors.onSurface), modifier = Modifier.weight(1f))
                            if (cmd.shortcut.isNotEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(colors.surfaceContainerHigh)
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    BasicText(
                                        text = cmd.shortcut,
                                        style = textStyles.labelSmall.copy(fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant),
                                    )
                                }
                            }
                        }
                    }
                }
                if (matchedNotes.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    BasicText("快速跳转笔记 (${matchedNotes.size})", style = textStyles.labelSmall.copy(color = colors.primary, fontWeight = FontWeight.SemiBold))
                    matchedNotes.forEach { n ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    state.selectNote(n.meta.id)
                                    onDismiss()
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val icon = when (n.meta.type) {
                                NoteType.FOLIO -> "file-text"
                                NoteType.CANVAS -> "pen-tool"
                                NoteType.GRID -> "table"
                            }
                            MochiLucideIcon(name = icon, size = 14.dp, tint = colors.onSurfaceVariant)
                            BasicText(n.meta.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = textStyles.bodySmall.copy(color = colors.onSurface), modifier = Modifier.weight(1f))
                            if (n.meta.folder.isNotBlank()) {
                                BasicText(n.meta.folder, style = textStyles.labelSmall.copy(color = colors.onSurfaceVariant))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShortcutsHelpDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
) {
    val colors = MochiTheme.colorScheme
    val textStyles = MochiTheme.textStyles
    val sections = remember {
        listOf(
            "全局与标签页" to listOf(
                "Ctrl+K / Ctrl+P" to "打开命令面板",
                "Ctrl+/" to "打开快捷键速查表",
                "Ctrl+N" to "新建笺纸笔记",
                "Ctrl+W" to "关闭当前标签页",
                "Ctrl+Shift+T" to "恢复刚关闭的标签页",
                "Ctrl+Tab / Ctrl+PgDn" to "切换到下一个标签页",
                "Ctrl+Shift+Tab / Ctrl+PgUp" to "切换到上一个标签页",
                "Alt+1 ~ Alt+9" to "直接跳转到第 1~9 个标签页",
                "Ctrl+\\" to "展开 / 收起左侧文件栏",
                "Ctrl+," to "打开设置面板",
            ),
            "笺纸 (Folio) 编辑" to listOf(
                "/" to "在光标处弹出斜杠命令菜单（Tab 切换 / Enter 确认）",
                "Ctrl+B / Ctrl+I / Ctrl+U" to "加粗 / 斜体 / 下划线（重复按取消）",
                "Ctrl+E / Ctrl+Shift+H / Ctrl+Shift+X" to "行内代码 / 高亮 / 删除线（重复按取消）",
                "Ctrl+1 / Ctrl+2 / Ctrl+3" to "切换一级 / 二级 / 三级标题",
                "Ctrl+Shift+T" to "切换待办复选框",
                "Tab / Shift+Tab" to "当前行或选区缩进 / 反缩进",
                "Ctrl+F" to "文档内查找与替换",
                "Ctrl+Z / Ctrl+Y" to "撤销 / 重做（含快捷键包裹操作）",
                "Ctrl++ / Ctrl+- / Ctrl+0" to "放大 / 缩小 / 重置正文缩放",
            ),
            "绘板 (Canvas)" to listOf(
                "V / H / R / D / O / A" to "选择 / 抓手 / 矩形 / 菱形 / 椭圆 / 箭头",
                "P / M / T / E / X" to "画笔 / 荧光笔 / 文字 / 整笔橡皮 / 像素橡皮",
                "S" to "开启 / 关闭「规整」自动图形识别",
                "[ / ]" to "减小 / 增大当前工具线宽或橡皮半径",
                "Ctrl+A / Ctrl+D / Del" to "全选 / 复制选中图形 / 删除选中",
                "↑ ↓ ← → (Shift 加速)" to "微移选中图形",
                "Ctrl+Z / Ctrl+Y / Ctrl+0" to "撤销 / 重做 / 重置画布视图 100%",
            ),
            "算表 (Grid)" to listOf(
                "双击 / F2 / Enter" to "在单元格内直接编辑",
                "↑ ↓ ← → / Shift+方向键" to "移动选区 / 扩展多选区域",
                "Tab / Shift+Tab" to "提交并向右 / 向左移动一格",
                "Ctrl+C / Ctrl+V / Del" to "TSV 复制 / 粘贴 / 清空选区",
                "Ctrl+B / Ctrl+I / Ctrl+F" to "加粗 / 斜体 / 打开筛选条",
                "Ctrl+Z / Ctrl+Y" to "撤销 / 重做",
            ),
        )
    }

    MochiDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "快捷键速查表",
        actions = persistentListOf(
            MochiDialogAction(label = "关闭", role = MochiDialogActionRole.Primary, onClick = onDismiss),
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().height(430.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            sections.forEach { (sectionTitle, rows) ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    BasicText(
                        text = sectionTitle,
                        style = textStyles.labelMedium.copy(color = colors.primary, fontWeight = FontWeight.Bold),
                    )
                    rows.forEach { (keys, desc) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.surfaceContainer)
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            BasicText(desc, style = textStyles.bodySmall.copy(color = colors.onSurface), modifier = Modifier.weight(1f))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(colors.surfaceContainerHigh)
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                BasicText(
                                    text = keys,
                                    style = textStyles.labelSmall.copy(fontFamily = FontFamily.Monospace, color = colors.primary),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NoteHistoryDialog(
    visible: Boolean,
    noteTitle: String,
    snapshots: List<renako.core.crdt.AutomergeVaultRepository.NoteHistorySnapshot>,
    onRestore: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MochiTheme.colorScheme
    val textStyles = MochiTheme.textStyles
    val fmt = remember { java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()) }

    MochiDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "历史版本：$noteTitle",
        actions = persistentListOf(
            MochiDialogAction(label = "关闭", role = MochiDialogActionRole.Cancel, onClick = onDismiss),
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().height(320.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (snapshots.isEmpty()) {
                BasicText("暂无历史快照，编辑后将自动记录本地版本时间轴。", style = textStyles.bodySmall.copy(color = colors.onSurfaceVariant))
            } else {
                snapshots.forEachIndexed { idx, snap ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.surfaceContainer)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            BasicText(
                                text = fmt.format(java.util.Date(snap.timestampMs)) + if (idx == 0) "（最新）" else "",
                                style = textStyles.labelSmall.copy(color = colors.primary, fontWeight = FontWeight.SemiBold),
                            )
                            BasicText(
                                text = snap.preview.ifBlank { "（空内容）" },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = textStyles.bodySmall.copy(color = colors.onSurface),
                            )
                        }
                        if (idx > 0) {
                            MochiButton(onClick = { onRestore(snap.id) }, style = MochiButtonStyle.Tonal) {
                                BasicText("恢复", style = textStyles.labelSmall.copy(color = colors.onSecondaryContainer))
                            }
                        }
                    }
                }
            }
        }
    }
}
