package renako.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.launch
import renako.core.sync.SyncBackendType
import renako.core.sync.SyncConfig
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiDialogTextField
import ui.feice.mochi.basic.MochiSegmentedControl
import ui.feice.mochi.theme.MochiTheme

@Composable
fun SyncSettingsDialog(
    visible: Boolean,
    initialConfig: SyncConfig,
    onDismiss: () -> Unit,
    onSaveAndSync: (SyncConfig) -> Unit,
) {
    val colors = MochiTheme.colorScheme
    val textStyles = MochiTheme.textStyles
    val scope = rememberCoroutineScope()

    var draft by remember(visible, initialConfig) {
        mutableStateOf(
            if (initialConfig.type == SyncBackendType.NONE) {
                initialConfig.copy(type = SyncBackendType.S3)
            } else {
                initialConfig
            }
        )
    }
    var testResult by remember(visible) { mutableStateOf<String?>(null) }
    var testing by remember(visible) { mutableStateOf(false) }

    val backendOptions = remember {
        listOf(
            SyncBackendType.S3,
            SyncBackendType.WEBDAV,
            SyncBackendType.LOCAL_FOLDER,
        )
    }
    val backendLabels = remember { persistentListOf("S3 / R2", "WebDAV", "本地目录") }
    val selectedIdx = backendOptions.indexOf(draft.type).coerceAtLeast(0)

    MochiDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "多端同步设置",
        actions = persistentListOf(
            MochiDialogAction(label = "取消", role = MochiDialogActionRole.Cancel, onClick = onDismiss),
            MochiDialogAction(
                label = "保存并同步",
                role = MochiDialogActionRole.Primary,
                onClick = { onSaveAndSync(draft) },
            ),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp)
                .verticalScroll(rememberScrollState())
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BasicText(
                text = "Automerge CRDT 与 SHA-256 内容寻址资源无锁同步：",
                style = textStyles.bodySmall.copy(color = colors.onSurfaceVariant),
            )

            ui.feice.mochi.list.MochiListRow(
                title = "无感自动同步",
                subtitle = "编辑后自动增量推送，后台静默合并多端变更",
                trailing = {
                    ui.feice.mochi.basic.MochiSwitch(
                        checked = draft.autoSyncEnabled,
                        onCheckedChange = { draft = draft.copy(autoSyncEnabled = it) },
                    )
                },
            )

            if (draft.autoSyncEnabled) {
                val intervals = remember { listOf(5, 8, 20) }
                val intervalLabels = remember { persistentListOf("5 秒轮询", "8 秒轮询", "20 秒轮询") }
                val intervalIdx = intervals.indexOf(draft.syncIntervalSeconds).let { if (it >= 0) it else 1 }
                MochiSegmentedControl(
                    selectedIndex = intervalIdx,
                    onSelect = { idx -> draft = draft.copy(syncIntervalSeconds = intervals[idx]) },
                    items = intervalLabels,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            MochiSegmentedControl(
                selectedIndex = selectedIdx,
                onSelect = { idx ->
                    draft = draft.copy(type = backendOptions[idx])
                    testResult = null
                },
                items = backendLabels,
                modifier = Modifier.fillMaxWidth(),
            )

            when (draft.type) {
                SyncBackendType.S3 -> {
                    MochiDialogTextField(
                        value = draft.s3Endpoint,
                        onValueChange = { draft = draft.copy(s3Endpoint = it) },
                        placeholder = "Endpoint (https://...)",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MochiDialogTextField(
                        value = draft.s3Bucket,
                        onValueChange = { draft = draft.copy(s3Bucket = it) },
                        placeholder = "Bucket 名称",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MochiDialogTextField(
                        value = draft.s3Region,
                        onValueChange = { draft = draft.copy(s3Region = it) },
                        placeholder = "Region (如 auto / us-east-1)",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MochiDialogTextField(
                        value = draft.s3Prefix,
                        onValueChange = { draft = draft.copy(s3Prefix = it) },
                        placeholder = "目录前缀 (默认 renako)",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MochiDialogTextField(
                        value = draft.s3AccessKeyId,
                        onValueChange = { draft = draft.copy(s3AccessKeyId = it) },
                        placeholder = "Access Key ID",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MochiDialogTextField(
                        value = draft.s3SecretAccessKey,
                        onValueChange = { draft = draft.copy(s3SecretAccessKey = it) },
                        placeholder = "Secret Access Key",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ui.feice.mochi.list.MochiListRow(
                        title = "Path-Style 路径模式",
                        subtitle = "MinIO / Cloudflare R2 开启；阿里云 OSS / 腾讯云 COS 关闭",
                        trailing = {
                            ui.feice.mochi.basic.MochiSwitch(
                                checked = draft.s3PathStyle,
                                onCheckedChange = { draft = draft.copy(s3PathStyle = it) },
                            )
                        },
                    )
                }
                SyncBackendType.WEBDAV -> {
                    MochiDialogTextField(
                        value = draft.webdavUrl,
                        onValueChange = { draft = draft.copy(webdavUrl = it) },
                        placeholder = "WebDAV 地址 (https://...)",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MochiDialogTextField(
                        value = draft.webdavUsername,
                        onValueChange = { draft = draft.copy(webdavUsername = it) },
                        placeholder = "用户名",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MochiDialogTextField(
                        value = draft.webdavPassword,
                        onValueChange = { draft = draft.copy(webdavPassword = it) },
                        placeholder = "密码 / 应用专用密码",
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                SyncBackendType.LOCAL_FOLDER -> {
                    MochiDialogTextField(
                        value = draft.localFolderPath,
                        onValueChange = { draft = draft.copy(localFolderPath = it) },
                        placeholder = "同步目录绝对路径",
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                SyncBackendType.NONE -> Unit
            }

            if (draft.type != SyncBackendType.NONE) {
                MochiDialogTextField(
                    value = draft.e2eePassphrase,
                    onValueChange = { draft = draft.copy(e2eePassphrase = it) },
                    placeholder = "端到端加密口令（可选，AES-256-GCM 本地加密后上传）",
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            MochiButton(
                onClick = {
                    val backend = draft.buildBackend()
                    if (backend == null) {
                        testResult = "请先填写完整连接信息"
                        return@MochiButton
                    }
                    scope.launch {
                        testing = true
                        val res = backend.testConnection()
                        testing = false
                        testResult = res.fold(
                            onSuccess = { it },
                            onFailure = { "连接失败：${it.message}" },
                        )
                    }
                },
                style = MochiButtonStyle.Tonal,
                enabled = !testing,
                modifier = Modifier.fillMaxWidth(),
            ) {
                BasicText(
                    if (testing) "测试中…" else "测试连接",
                    style = textStyles.labelMedium.copy(color = colors.onSecondaryContainer),
                )
            }

            testResult?.let { msg ->
                BasicText(
                    text = msg,
                    style = textStyles.bodySmall.copy(
                        color = if (msg.startsWith("连接失败") || msg.startsWith("请先")) colors.error else colors.primary,
                    ),
                )
            }
        }
    }
}
