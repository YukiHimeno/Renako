package renako.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.persistentListOf
import renako.core.update.RenakoVersion
import renako.core.update.UpdateCheckResult
import ui.feice.mochi.anim.MochiSprings
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialogTextField
import ui.feice.mochi.basic.MochiIconButton
import ui.feice.mochi.basic.MochiSegmentedControl
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.icons.MochiLucideIcon
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.theme.MochiTheme

private val CuratedAccentSwatches = listOf(
    "#4F46E5" to Color(0xFF4F46E5),
    "#2563EB" to Color(0xFF2563EB),
    "#0D9488" to Color(0xFF0D9488),
    "#16A34A" to Color(0xFF16A34A),
    "#D97706" to Color(0xFFD97706),
    "#E11D48" to Color(0xFFE11D48),
    "#9333EA" to Color(0xFF9333EA),
    "#475569" to Color(0xFF475569),
)

/**
 * Spacious Mochi-styled tabbed Settings Panel (`widthIn(min = 520dp, max = 660dp)` on Desktop,
 * full-width responsive on Mobile) using official Mochi components and Mochi motionScheme animations.
 */
@Composable
fun SettingsDialog(
    visible: Boolean,
    darkMode: Boolean,
    liquidGlassEnabled: Boolean,
    scrollEdgeBlurEnabled: Boolean,
    accentColorMode: String,
    customAccentHex: String,
    uiFont: String,
    contentFont: String,
    syncBackendSummary: String,
    mcpEnabled: Boolean,
    mcpPort: Int,
    mcpRunning: Boolean,
    mcpEndpointUrl: String?,
    mcpError: String?,
    updateInfo: UpdateCheckResult?,
    isCheckingUpdate: Boolean,
    updateCheckError: String?,
    onDarkModeChange: (Boolean) -> Unit,
    onLiquidGlassChange: (Boolean) -> Unit,
    onScrollEdgeBlurChange: (Boolean) -> Unit,
    onAccentColorModeChange: (String) -> Unit,
    onCustomAccentHexChange: (String) -> Unit,
    onUiFontChange: (String) -> Unit,
    onContentFontChange: (String) -> Unit,
    onOpenSyncSettings: () -> Unit,
    onMcpSettingsChange: (enabled: Boolean, port: Int) -> Unit,
    onCheckForUpdates: () -> Unit,
    onOpenReleaseUrl: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MochiTheme.colorScheme
    val textStyles = MochiTheme.textStyles
    val motion = MochiTheme.motionScheme

    var activeTab by remember(visible) { mutableStateOf(0) }
    var portDraft by remember(visible, mcpPort) { mutableStateOf(mcpPort.toString()) }

    val tabLabels = remember { persistentListOf("外观", "字体", "同步", "MCP", "更新") }
    val accentModes = remember { listOf("DEFAULT", "SYSTEM", "CUSTOM") }
    val accentLabels = remember { persistentListOf("默认", "跟随系统", "自定义") }
    val accentIdx = accentModes.indexOf(accentColorMode).coerceAtLeast(0)

    val fontPresets = remember { listOf("DEFAULT", "SANS", "SERIF", "MONO") }
    val fontLabels = remember { persistentListOf("默认", "无衬线", "衬线", "等宽") }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = motion.fastEffects) + scaleIn(initialScale = 0.96f, animationSpec = MochiSprings.snappy()),
        exit = fadeOut(animationSpec = motion.fastEffects) + scaleOut(targetScale = 0.96f, animationSpec = MochiSprings.snappy()),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.42f))
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = onDismiss,
                )
                .padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(min = 320.dp, max = 660.dp)
                    .fillMaxWidth(0.94f)
                    .heightIn(min = 420.dp, max = 620.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(colors.surfaceContainer)
                    .border(1.dp, colors.outlineVariant.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() },
                        onClick = {},
                    )
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText(
                        text = "设置",
                        style = textStyles.titleLarge.copy(color = colors.onSurface, fontWeight = FontWeight.Bold),
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        MochiLucideIcon(name = "x", size = 16.dp, tint = colors.onSurfaceVariant)
                    }
                }

                // Category Tabs
                MochiSegmentedControl(
                    selectedIndex = activeTab,
                    onSelect = { activeTab = it },
                    items = tabLabels,
                    modifier = Modifier.fillMaxWidth(),
                )

                // Tab Content
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    when (activeTab) {
                        0 -> {
                            MochiListSection(header = "主题色") {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    MochiSegmentedControl(
                                        selectedIndex = accentIdx,
                                        onSelect = { idx -> onAccentColorModeChange(accentModes[idx]) },
                                        items = accentLabels,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    if (accentColorMode == "SYSTEM") {
                                        BasicText(
                                            text = "自动读取系统主题色（Linux XDG Portal / GTK / KDE Qt / Windows / Android）",
                                            style = textStyles.bodySmall.copy(color = colors.onSurfaceVariant),
                                        )
                                    } else if (accentColorMode == "CUSTOM") {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            CuratedAccentSwatches.forEach { (hex, swatch) ->
                                                val selected = customAccentHex.equals(hex, ignoreCase = true)
                                                Box(
                                                    modifier = Modifier
                                                        .size(26.dp)
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .background(swatch)
                                                        .border(
                                                            width = if (selected) 2.dp else 1.dp,
                                                            color = if (selected) colors.onSurface else colors.outlineVariant,
                                                            shape = RoundedCornerShape(6.dp),
                                                        )
                                                        .clickable { onCustomAccentHexChange(hex) },
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    if (selected) {
                                                        MochiLucideIcon(name = "check", size = 14.dp, tint = Color.White)
                                                    }
                                                }
                                            }
                                        }
                                        MochiDialogTextField(
                                            value = customAccentHex,
                                            onValueChange = onCustomAccentHexChange,
                                            placeholder = "自定义十六进制色值，如 #4F46E5",
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }
                            }

                            MochiListSection(header = "外观与性能") {
                                MochiListRow(
                                    title = "深色模式",
                                    subtitle = "切换浅色 / 深色 Mochi 配色方案",
                                    trailing = { MochiSwitch(checked = darkMode, onCheckedChange = onDarkModeChange) },
                                )
                                MochiListRow(
                                    title = "液态玻璃效果",
                                    subtitle = "关闭后可显著降低 GPU 与 Wayland 渲染开销",
                                    trailing = { MochiSwitch(checked = liquidGlassEnabled, onCheckedChange = onLiquidGlassChange) },
                                )
                                MochiListRow(
                                    title = "滚动边缘模糊",
                                    subtitle = "顶部与底部栏的柔和边缘模糊过渡",
                                    trailing = { MochiSwitch(checked = scrollEdgeBlurEnabled, onCheckedChange = onScrollEdgeBlurChange) },
                                )
                            }
                        }

                        1 -> {
                            MochiListSection(header = "UI 字体") {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    MochiSegmentedControl(
                                        selectedIndex = fontPresets.indexOf(uiFont.uppercase()).coerceAtLeast(0),
                                        onSelect = { idx -> onUiFontChange(fontPresets[idx]) },
                                        items = fontLabels,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    MochiDialogTextField(
                                        value = if (uiFont.uppercase() in fontPresets) "" else uiFont,
                                        onValueChange = { onUiFontChange(it.ifBlank { "DEFAULT" }) },
                                        placeholder = "或输入本机字体名（如 Noto Sans CJK SC / Inter）",
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }

                            MochiListSection(header = "内容字体（笺纸正文）") {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    MochiSegmentedControl(
                                        selectedIndex = fontPresets.indexOf(contentFont.uppercase()).coerceAtLeast(0),
                                        onSelect = { idx -> onContentFontChange(fontPresets[idx]) },
                                        items = fontLabels,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    MochiDialogTextField(
                                        value = if (contentFont.uppercase() in fontPresets) "" else contentFont,
                                        onValueChange = { onContentFontChange(it.ifBlank { "DEFAULT" }) },
                                        placeholder = "或输入本机字体名（如 Noto Serif CJK SC / LXGW WenKai）",
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }

                        2 -> {
                            MochiListSection(header = "多端无感同步") {
                                MochiListRow(
                                    title = "配置同步后端",
                                    subtitle = syncBackendSummary,
                                    chevron = true,
                                    onClick = {
                                        onDismiss()
                                        onOpenSyncSettings()
                                    },
                                )
                            }
                        }

                        3 -> {
                            MochiListSection(header = "本地 MCP 服务（供 AI 读写笔记）") {
                                MochiListRow(
                                    title = "启用 MCP 服务",
                                    subtitle = when {
                                        mcpRunning && mcpEndpointUrl != null -> "运行中：$mcpEndpointUrl"
                                        mcpError != null -> "启动失败：$mcpError"
                                        else -> "开启后可供 Claude / Cursor / Antigravity 直接操作笔记"
                                    },
                                    trailing = {
                                        MochiSwitch(
                                            checked = mcpEnabled,
                                            onCheckedChange = { enabled ->
                                                val p = portDraft.toIntOrNull() ?: mcpPort
                                                onMcpSettingsChange(enabled, p)
                                            },
                                        )
                                    },
                                )
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        MochiDialogTextField(
                                            value = portDraft,
                                            onValueChange = { portDraft = it.filter(Char::isDigit).take(5) },
                                            placeholder = "端口（默认 38471）",
                                            modifier = Modifier.weight(1f),
                                        )
                                        MochiButton(
                                            onClick = {
                                                val p = portDraft.toIntOrNull() ?: 38471
                                                onMcpSettingsChange(mcpEnabled, p)
                                            },
                                            style = MochiButtonStyle.Tonal,
                                        ) {
                                            BasicText("应用端口", style = textStyles.labelMedium.copy(color = colors.onSecondaryContainer))
                                        }
                                    }
                                    val endpoint = mcpEndpointUrl ?: "http://127.0.0.1:${portDraft.toIntOrNull() ?: mcpPort}/mcp"
                                    BasicText(
                                        text = "支持工具：list_notes / read_note / create_note / update_folio / append_folio / update_grid_cell / search_notes / delete_note\n客户端配置 URL：$endpoint",
                                        style = textStyles.labelSmall.copy(fontFamily = FontFamily.Monospace, color = colors.onSurfaceVariant),
                                    )
                                }
                            }
                        }

                        4 -> {
                            MochiListSection(header = "关于与检查更新") {
                                val updateSubtitle = when {
                                    isCheckingUpdate -> "正在检查 GitHub Releases…"
                                    updateInfo?.hasUpdate == true -> "发现新版本 v${updateInfo.latestVersion}（当前 v${RenakoVersion.CURRENT}）"
                                    updateInfo != null -> "已是最新版本 v${RenakoVersion.CURRENT}"
                                    updateCheckError != null -> "检查失败：$updateCheckError"
                                    else -> "当前版本 v${RenakoVersion.CURRENT}"
                                }
                                MochiListRow(
                                    title = "检查更新",
                                    subtitle = updateSubtitle,
                                    trailing = {
                                        MochiButton(
                                            onClick = onCheckForUpdates,
                                            style = MochiButtonStyle.Tonal,
                                            enabled = !isCheckingUpdate,
                                        ) {
                                            BasicText(
                                                text = if (isCheckingUpdate) "检查中…" else "检查",
                                                style = textStyles.labelMedium.copy(color = colors.onSecondaryContainer),
                                            )
                                        }
                                    },
                                )
                                if (updateInfo?.hasUpdate == true) {
                                    MochiListRow(
                                        title = "前往下载 v${updateInfo.latestVersion}",
                                        subtitle = updateInfo.releaseUrl,
                                        chevron = true,
                                        onClick = { onOpenReleaseUrl(updateInfo.releaseUrl) },
                                    )
                                }
                            }
                        }
                    }
                }

                // Footer
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    MochiButton(onClick = onDismiss, style = MochiButtonStyle.Filled) {
                        BasicText("完成", style = textStyles.labelLarge.copy(color = colors.onPrimary))
                    }
                }
            }
        }
    }
}
