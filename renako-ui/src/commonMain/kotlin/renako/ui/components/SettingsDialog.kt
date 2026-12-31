package renako.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.persistentListOf
import renako.core.update.RenakoVersion
import renako.core.update.UpdateCheckResult
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiDialogTextField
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
 * Official Mochi inset-grouped settings dialog (`MochiListSection` + `MochiListRow` + `MochiSwitch` +
 * `MochiSegmentedControl` + `MochiDialogTextField` + `MochiButton`).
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
    onCheckForUpdates: () -> Unit,
    onOpenReleaseUrl: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MochiTheme.colorScheme
    val textStyles = MochiTheme.textStyles

    val accentModes = remember { listOf("DEFAULT", "SYSTEM", "CUSTOM") }
    val accentLabels = remember { persistentListOf("默认", "跟随系统", "自定义") }
    val accentIdx = accentModes.indexOf(accentColorMode).coerceAtLeast(0)

    val fontPresets = remember { listOf("DEFAULT", "SANS", "SERIF", "MONO") }
    val fontLabels = remember { persistentListOf("默认", "无衬线", "衬线", "等宽") }

    MochiDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "设置",
        actions = persistentListOf(
            MochiDialogAction(label = "完成", role = MochiDialogActionRole.Primary, onClick = onDismiss),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
                .verticalScroll(rememberScrollState())
                .padding(vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. 主题色
            MochiListSection(header = "主题色") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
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
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CuratedAccentSwatches.forEach { (hex, swatch) ->
                                val selected = customAccentHex.equals(hex, ignoreCase = true)
                                Box(
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .background(swatch)
                                        .border(
                                            width = if (selected) 2.5.dp else 1.dp,
                                            color = if (selected) colors.onSurface else colors.outlineVariant,
                                            shape = CircleShape,
                                        )
                                        .clickable { onCustomAccentHexChange(hex) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (selected) {
                                        MochiLucideIcon(name = "check", size = 13.dp, tint = Color.White)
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

            // 2. 字体设置 (UI 字体 & 内容字体)
            MochiListSection(header = "字体") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BasicText("UI 字体", style = textStyles.labelMedium.copy(color = colors.onSurface))
                    MochiSegmentedControl(
                        selectedIndex = fontPresets.indexOf(uiFont.uppercase()).coerceAtLeast(0),
                        onSelect = { idx -> onUiFontChange(fontPresets[idx]) },
                        items = fontLabels,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MochiDialogTextField(
                        value = if (uiFont.uppercase() in fontPresets) "" else uiFont,
                        onValueChange = { onUiFontChange(it.ifBlank { "DEFAULT" }) },
                        placeholder = "或输入系统字体名（如 Noto Sans CJK SC / Inter）",
                        modifier = Modifier.fillMaxWidth(),
                    )

                    BasicText(
                        "内容字体（笺纸）",
                        style = textStyles.labelMedium.copy(color = colors.onSurface),
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    MochiSegmentedControl(
                        selectedIndex = fontPresets.indexOf(contentFont.uppercase()).coerceAtLeast(0),
                        onSelect = { idx -> onContentFontChange(fontPresets[idx]) },
                        items = fontLabels,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MochiDialogTextField(
                        value = if (contentFont.uppercase() in fontPresets) "" else contentFont,
                        onValueChange = { onContentFontChange(it.ifBlank { "DEFAULT" }) },
                        placeholder = "或输入系统字体名（如 Noto Serif CJK SC / LXGW WenKai）",
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // 3. 外观与材质
            MochiListSection(header = "外观与材质") {
                MochiListRow(
                    title = "深色模式",
                    subtitle = "切换浅色 / 深色 Mochi 配色方案",
                    trailing = {
                        MochiSwitch(
                            checked = darkMode,
                            onCheckedChange = onDarkModeChange,
                        )
                    },
                )
                MochiListRow(
                    title = "液态玻璃效果",
                    subtitle = "关闭后可显著降低 GPU/Wayland 渲染开销",
                    trailing = {
                        MochiSwitch(
                            checked = liquidGlassEnabled,
                            onCheckedChange = onLiquidGlassChange,
                        )
                    },
                )
                MochiListRow(
                    title = "滚动边缘模糊",
                    subtitle = "顶部/底部栏的柔和边缘模糊过渡",
                    trailing = {
                        MochiSwitch(
                            checked = scrollEdgeBlurEnabled,
                            onCheckedChange = onScrollEdgeBlurChange,
                        )
                    },
                )
            }

            // 4. 多端同步
            MochiListSection(header = "多端同步") {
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

            // 5. 关于与检查更新
            MochiListSection(header = "关于与更新") {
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
