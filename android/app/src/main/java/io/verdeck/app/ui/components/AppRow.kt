package io.verdeck.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.verdeck.app.core.MergedAppItem
import io.verdeck.app.core.VersionStatus
import io.verdeck.app.data.AppIconCache
import io.verdeck.app.ui.theme.VersionReadoutStyle

@Composable
fun AppIconTile(
    packageName: String,
    displayName: String,
    isInstalled: Boolean,
    iconCache: AppIconCache,
    size: Dp = 44.dp,
    modifier: Modifier = Modifier,
) {
    val sizePx = with(LocalDensity.current) { size.roundToPx() }
    val cacheVersion = iconCache.cacheVersion
    var bitmap by remember(packageName, isInstalled, cacheVersion) {
        mutableStateOf(if (isInstalled) iconCache.peek(packageName) else null)
    }

    if (isInstalled && bitmap == null) {
        LaunchedEffect(packageName, sizePx, cacheVersion) {
            bitmap = iconCache.load(packageName, sizePx)
        }
    }

    val shape = RoundedCornerShape(11.dp)
    if (bitmap != null) {
        Image(
            bitmap = bitmap!!,
            contentDescription = null,
            modifier = modifier
                .size(size)
                .clip(shape),
        )
    } else {
        val letter = displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
        Box(
            modifier = modifier
                .size(size)
                .clip(shape)
                .background(
                    if (isInstalled) {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    } else {
                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = letter,
                style = MaterialTheme.typography.titleMedium,
                color = if (isInstalled) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onErrorContainer
                },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppRow(
    item: MergedAppItem,
    iconCache: AppIconCache,
    isCheckingThis: Boolean,
    onLaunchApp: () -> Unit,
    onUpdateAction: () -> Unit,
    onOpenActions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val rowBackground by animateColorAsState(
        targetValue = when {
            item.versionStatus == VersionStatus.UPDATE_AVAILABLE ->
                MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.20f)
            item.pinned -> MaterialTheme.colorScheme.surfaceContainerLow
            else -> MaterialTheme.colorScheme.surface
        },
        label = "rowBg",
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 72.dp)
                .background(rowBackground)
                .combinedClickable(
                    onClick = onLaunchApp,
                    onLongClick = onOpenActions,
                )
                .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIconTile(
                packageName = item.packageName,
                displayName = item.displayName,
                isInstalled = item.isInstalled,
                iconCache = iconCache,
                size = 44.dp,
            )

            Spacer(modifier = Modifier.width(14.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = item.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (item.pinned) {
                        Icon(
                            imageVector = VerDeckIcons.Pin,
                            contentDescription = "已置顶",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(3.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!item.isInstalled) {
                        Text(
                            text = "未安装",
                            style = VersionReadoutStyle,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else {
                        Text(
                            text = item.installedVersion,
                            style = VersionReadoutStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }

                    when (item.versionStatus) {
                        VersionStatus.UPDATE_AVAILABLE -> {
                            item.latestVersion?.let { remote ->
                                Surface(
                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                    shape = RoundedCornerShape(6.dp),
                                ) {
                                    Text(
                                        text = "新 $remote",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                        VersionStatus.UP_TO_DATE -> {
                            Text(
                                text = "最新",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                        }
                        VersionStatus.NOT_INSTALLED -> {
                            item.latestVersion?.let { remote ->
                                Text(
                                    text = "远端 $remote",
                                    style = VersionReadoutStyle,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        VersionStatus.MANUAL_ONLY, VersionStatus.UNKNOWN -> Unit
                    }
                }

                val subLine = when {
                    isCheckingThis -> "正在检查更新..."
                    !item.lastCheckError.isNullOrBlank() -> item.lastCheckError
                    item.note.isNotBlank() -> item.note
                    else -> null
                }
                if (subLine != null) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (!item.lastCheckError.isNullOrBlank() && !isCheckingThis) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            RowActionButton(
                item = item,
                onClick = onUpdateAction,
            )

            IconButton(
                onClick = onOpenActions,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = VerDeckIcons.MoreVert,
                    contentDescription = "更多操作",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant,
        )
    }
}

@Composable
private fun RowActionButton(
    item: MergedAppItem,
    onClick: () -> Unit,
) {
    val hasUrl = item.actionUrl.isNotBlank()
    when {
        item.versionStatus == VersionStatus.UPDATE_AVAILABLE && hasUrl -> {
            Surface(
                onClick = onClick,
                color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                shape = RoundedCornerShape(10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 36.dp)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = "更新",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Icon(
                        imageVector = VerDeckIcons.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
        hasUrl -> {
            OutlinedButton(
                onClick = onClick,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                contentPadding = PaddingValues(horizontal = 11.dp, vertical = 0.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.primary,
                ),
                modifier = Modifier.defaultMinSize(minWidth = 56.dp, minHeight = 36.dp),
            ) {
                Text(
                    text = "网页",
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        else -> {
            TextButton(
                onClick = onClick,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                modifier = Modifier.defaultMinSize(minWidth = 56.dp, minHeight = 36.dp),
            ) {
                Text(
                    text = "设网址",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
