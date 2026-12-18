package io.verdeck.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.verdeck.app.core.MergedAppItem
import io.verdeck.app.core.SortMode
import io.verdeck.app.data.AppIconCache
import io.verdeck.app.ui.theme.VersionReadoutStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppActionsSheet(
    item: MergedAppItem,
    sortMode: SortMode,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    iconCache: AppIconCache,
    onLaunchApp: () -> Unit,
    onOpenUrl: () -> Unit,
    onCheckSingleUpdate: () -> Unit,
    onEdit: () -> Unit,
    onTogglePin: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onCopyInfo: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = { WindowInsets.navigationBars.only(WindowInsetsSides.Bottom) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 12.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppIconTile(
                    packageName = item.packageName,
                    displayName = item.displayName,
                    isInstalled = item.isInstalled,
                    iconCache = iconCache,
                    size = 40.dp,
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (item.isInstalled) {
                            "${item.installedVersion}  ${item.packageName}"
                        } else {
                            "未安装  ${item.packageName}"
                        },
                        style = VersionReadoutStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)

            if (item.isInstalled) {
                ActionRow(
                    icon = VerDeckIcons.OpenInNew,
                    label = if (item.canLaunch) "打开应用" else "打开系统应用详情",
                    onClick = onLaunchApp,
                )
            }

            if (item.actionUrl.isNotBlank()) {
                ActionRow(
                    icon = VerDeckIcons.OpenInNew,
                    label = "在浏览器中打开更新网址",
                    onClick = onOpenUrl,
                )
            }

            if (item.updateSource.supportsAutoCheck()) {
                ActionRow(
                    icon = VerDeckIcons.Refresh,
                    label = "立即检查此应用新版本",
                    onClick = onCheckSingleUpdate,
                )
            }

            ActionRow(
                icon = VerDeckIcons.Edit,
                label = "编辑网址、名称与备注",
                onClick = onEdit,
            )

            ActionRow(
                icon = VerDeckIcons.Pin,
                label = if (item.pinned) "取消置顶" else "置顶到列表顶部",
                onClick = onTogglePin,
            )

            if (sortMode == SortMode.MANUAL) {
                if (canMoveUp) {
                    ActionRow(
                        icon = VerDeckIcons.ArrowUp,
                        label = "上移一位",
                        onClick = onMoveUp,
                    )
                }
                if (canMoveDown) {
                    ActionRow(
                        icon = VerDeckIcons.ArrowDown,
                        label = "下移一位",
                        onClick = onMoveDown,
                    )
                }
            }

            ActionRow(
                icon = VerDeckIcons.Info,
                label = "系统应用详情",
                onClick = onOpenAppInfo,
            )

            ActionRow(
                icon = VerDeckIcons.Copy,
                label = "复制包名与版本号",
                onClick = onCopyInfo,
            )

            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)

            ActionRow(
                icon = VerDeckIcons.Delete,
                label = "从版匣移除",
                tint = MaterialTheme.colorScheme.error,
                onClick = onRemove,
            )
        }
    }
}

@Composable
private fun ActionRow(
    icon: ImageVector,
    label: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 50.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = tint,
        )
    }
}
