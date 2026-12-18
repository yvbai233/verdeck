package io.verdeck.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.verdeck.app.core.MergedAppItem
import io.verdeck.app.core.SortMode
import io.verdeck.app.data.AppIconCache
import io.verdeck.app.ui.ActiveSheet
import io.verdeck.app.ui.ShelfUiState
import io.verdeck.app.ui.components.AppActionsSheet
import io.verdeck.app.ui.components.AppRow
import io.verdeck.app.ui.components.VerDeckIcons

@Composable
fun ShelfScreen(
    state: ShelfUiState,
    iconCache: AppIconCache,
    snackbarHostState: SnackbarHostState,
    onCheckAllUpdates: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSortModeChange: (SortMode) -> Unit,
    onOpenPicker: () -> Unit,
    onLaunchApp: (MergedAppItem) -> Unit,
    onRowUpdateAction: (MergedAppItem) -> Unit,
    onOpenActions: (MergedAppItem) -> Unit,
    onOpenEditor: (MergedAppItem) -> Unit,
    onOpenAppInfo: (MergedAppItem) -> Unit,
    onCopyAppInfo: (MergedAppItem) -> Unit,
    onTogglePin: (String) -> Unit,
    onMoveApp: (String, Boolean) -> Unit,
    onCheckSingleUpdate: (String) -> Unit,
    onRemoveApp: (MergedAppItem) -> Unit,
    onPickerSearchChange: (String) -> Unit,
    onToggleIncludeSystem: (Boolean) -> Unit,
    onSelectInstalledApp: (io.verdeck.app.core.InstalledAppSnapshot) -> Unit,
    onEditorUrlChange: (String) -> Unit,
    onEditorLabelChange: (String) -> Unit,
    onEditorNoteChange: (String) -> Unit,
    onEditorPinnedChange: (Boolean) -> Unit,
    onSaveEditor: () -> Unit,
    onDismissSheet: () -> Unit,
    onExportBackup: () -> Unit,
    onImportBackupMerge: () -> Unit,
    onImportBackupReplace: () -> Unit,
) {
    val shelfListState = rememberLazyListState()

    when (val sheet = state.activeSheet) {
        ActiveSheet.Picker -> {
            AppPickerScreen(
                apps = state.pickerApps,
                isLoading = state.isLoadingPicker,
                includeSystem = state.includeSystemInPicker,
                searchQuery = state.pickerSearchQuery,
                trackedPackageNames = state.trackedPackageNames,
                iconCache = iconCache,
                snackbarHostState = snackbarHostState,
                onSearchChange = onPickerSearchChange,
                onToggleSystem = onToggleIncludeSystem,
                onSelectApp = onSelectInstalledApp,
                onDismiss = onDismissSheet,
            )
        }
        is ActiveSheet.Editor -> {
            AppEditorScreen(
                editor = sheet,
                url = state.editorUrl,
                label = state.editorLabel,
                note = state.editorNote,
                pinned = state.editorPinned,
                sourcePreview = state.editorSourcePreview,
                error = state.editorError,
                isSaving = state.isSavingEditor,
                iconCache = iconCache,
                onUrlChange = onEditorUrlChange,
                onLabelChange = onEditorLabelChange,
                onNoteChange = onEditorNoteChange,
                onPinnedChange = onEditorPinnedChange,
                onSave = onSaveEditor,
                onDismiss = onDismissSheet,
            )
        }
        ActiveSheet.None, is ActiveSheet.Actions -> {
            ShelfMainContent(
                state = state,
                shelfListState = shelfListState,
                iconCache = iconCache,
                snackbarHostState = snackbarHostState,
                onCheckAllUpdates = onCheckAllUpdates,
                onSearchQueryChange = onSearchQueryChange,
                onSortModeChange = onSortModeChange,
                onOpenPicker = onOpenPicker,
                onLaunchApp = onLaunchApp,
                onRowUpdateAction = onRowUpdateAction,
                onOpenActions = onOpenActions,
                onExportBackup = onExportBackup,
                onImportBackupMerge = onImportBackupMerge,
                onImportBackupReplace = onImportBackupReplace,
            )

            if (sheet is ActiveSheet.Actions) {
                val item = state.items.firstOrNull { it.packageName == sheet.item.packageName } ?: sheet.item
                val samePinGroup = state.items.filter { it.pinned == item.pinned }
                val indexInGroup = samePinGroup.indexOfFirst { it.packageName == item.packageName }
                val allowReorder = state.sortMode == SortMode.MANUAL && state.searchQuery.isBlank()

                AppActionsSheet(
                    item = item,
                    sortMode = state.sortMode,
                    canMoveUp = allowReorder && indexInGroup > 0,
                    canMoveDown = allowReorder && indexInGroup >= 0 && indexInGroup + 1 < samePinGroup.size,
                    iconCache = iconCache,
                    onLaunchApp = {
                        onDismissSheet()
                        onLaunchApp(item)
                    },
                    onOpenUrl = {
                        onDismissSheet()
                        onRowUpdateAction(item)
                    },
                    onCheckSingleUpdate = { onCheckSingleUpdate(item.packageName) },
                    onEdit = { onOpenEditor(item) },
                    onTogglePin = { onTogglePin(item.packageName) },
                    onMoveUp = { onMoveApp(item.packageName, true) },
                    onMoveDown = { onMoveApp(item.packageName, false) },
                    onOpenAppInfo = {
                        onDismissSheet()
                        onOpenAppInfo(item)
                    },
                    onCopyInfo = {
                        onDismissSheet()
                        onCopyAppInfo(item)
                    },
                    onRemove = { onRemoveApp(item) },
                    onDismiss = onDismissSheet,
                )
            }
        }
    }
}

@Composable
private fun ShelfMainContent(
    state: ShelfUiState,
    shelfListState: LazyListState,
    iconCache: AppIconCache,
    snackbarHostState: SnackbarHostState,
    onCheckAllUpdates: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSortModeChange: (SortMode) -> Unit,
    onOpenPicker: () -> Unit,
    onLaunchApp: (MergedAppItem) -> Unit,
    onRowUpdateAction: (MergedAppItem) -> Unit,
    onOpenActions: (MergedAppItem) -> Unit,
    onExportBackup: () -> Unit,
    onImportBackupMerge: () -> Unit,
    onImportBackupReplace: () -> Unit,
) {
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        floatingActionButton = {
            if (state.totalTrackedCount > 0) {
                ExtendedFloatingActionButton(
                    onClick = onOpenPicker,
                    icon = {
                        Icon(
                            imageVector = VerDeckIcons.Add,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                    },
                    text = { Text("添加应用") },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            ShelfHeader(
                state = state,
                showOverflowMenu = showOverflowMenu,
                onToggleOverflow = { showOverflowMenu = it },
                onCheckAllUpdates = onCheckAllUpdates,
                onExportBackup = {
                    showOverflowMenu = false
                    onExportBackup()
                },
                onImportBackupMerge = {
                    showOverflowMenu = false
                    onImportBackupMerge()
                },
                onImportBackupReplace = {
                    showOverflowMenu = false
                    onImportBackupReplace()
                },
            )

            if (state.isCheckingUpdates) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = MaterialTheme.colorScheme.tertiary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainer,
                )
            } else {
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
            }

            if (state.totalTrackedCount > 0) {
                SearchAndSortBar(
                    searchQuery = state.searchQuery,
                    sortMode = state.sortMode,
                    showSortMenu = showSortMenu,
                    onSearchQueryChange = onSearchQueryChange,
                    onToggleSortMenu = { showSortMenu = it },
                    onSortModeSelect = { mode ->
                        showSortMenu = false
                        onSortModeChange(mode)
                    },
                )
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
            }

            when {
                state.isLoadingShelf -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(strokeWidth = 2.5.dp)
                    }
                }
                state.totalTrackedCount == 0 -> {
                    EmptyShelfView(
                        onAddFirstApp = onOpenPicker,
                        onImportBackup = onImportBackupMerge,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )
                }
                state.items.isEmpty() -> {
                    NoSearchMatchesView(
                        query = state.searchQuery,
                        onClearSearch = { onSearchQueryChange("") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )
                }
                else -> {
                    LazyColumn(
                        state = shelfListState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentPadding = PaddingValues(bottom = 92.dp),
                    ) {
                        items(
                            items = state.items,
                            key = { it.packageName },
                            contentType = { "shelf_app_row" },
                        ) { item ->
                            AppRow(
                                item = item,
                                iconCache = iconCache,
                                isCheckingThis = state.isCheckingUpdates &&
                                    ((state.checkingPackageName == null && item.updateSource.supportsAutoCheck()) ||
                                        state.checkingPackageName == item.packageName),
                                onLaunchApp = { onLaunchApp(item) },
                                onUpdateAction = { onRowUpdateAction(item) },
                                onOpenActions = { onOpenActions(item) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShelfHeader(
    state: ShelfUiState,
    showOverflowMenu: Boolean,
    onToggleOverflow: (Boolean) -> Unit,
    onCheckAllUpdates: () -> Unit,
    onExportBackup: () -> Unit,
    onImportBackupMerge: () -> Unit,
    onImportBackupReplace: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "版匣",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (state.totalTrackedCount > 0) {
                    FilledTonalButton(
                        onClick = onCheckAllUpdates,
                        enabled = !state.isCheckingUpdates,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        modifier = Modifier.defaultMinSize(minHeight = 36.dp),
                    ) {
                        Icon(
                            imageVector = VerDeckIcons.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (state.isCheckingUpdates) "检查中" else "检查更新",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }

                Box {
                    IconButton(onClick = { onToggleOverflow(true) }) {
                        Icon(
                            imageVector = VerDeckIcons.MoreVert,
                            contentDescription = "备份与更多",
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    DropdownMenu(
                        expanded = showOverflowMenu,
                        onDismissRequest = { onToggleOverflow(false) },
                    ) {
                        DropdownMenuItem(
                            text = { Text("导出 JSON 备份") },
                            leadingIcon = {
                                Icon(
                                    imageVector = VerDeckIcons.Export,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = onExportBackup,
                        )
                        DropdownMenuItem(
                            text = { Text("导入备份（合并）") },
                            leadingIcon = {
                                Icon(
                                    imageVector = VerDeckIcons.Import,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = onImportBackupMerge,
                        )
                        DropdownMenuItem(
                            text = { Text("导入备份（覆盖当前）") },
                            leadingIcon = {
                                Icon(
                                    imageVector = VerDeckIcons.Import,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = onImportBackupReplace,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        val summary = buildAnnotatedString {
            when {
                state.totalTrackedCount == 0 -> {
                    append("集中管理非商店应用的版本与更新链接")
                }
                state.updatableCount > 0 -> {
                    append("共 ${state.totalTrackedCount} 个应用，")
                    withStyle(
                        SpanStyle(
                            color = MaterialTheme.colorScheme.tertiary,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    ) {
                        append("${state.updatableCount} 个有新版本")
                    }
                }
                else -> {
                    append("共 ${state.totalTrackedCount} 个应用")
                }
            }
        }

        Text(
            text = summary,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SearchAndSortBar(
    searchQuery: String,
    sortMode: SortMode,
    showSortMenu: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onToggleSortMenu: (Boolean) -> Unit,
    onSortModeSelect: (SortMode) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .weight(1f)
                .height(42.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = VerDeckIcons.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = "搜索名称、包名或备注",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = onSearchQueryChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (searchQuery.isNotEmpty()) {
                    IconButton(
                        onClick = { onSearchQueryChange("") },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = VerDeckIcons.Close,
                            contentDescription = "清空搜索",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
        }

        Box {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .height(42.dp)
                    .clickable { onToggleSortMenu(true) },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = VerDeckIcons.Sort,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = sortMode.displayTitle,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            DropdownMenu(
                expanded = showSortMenu,
                onDismissRequest = { onToggleSortMenu(false) },
            ) {
                SortMode.entries.forEach { mode ->
                    DropdownMenuItem(
                        text = { Text(mode.displayTitle) },
                        trailingIcon = if (mode == sortMode) {
                            {
                                Icon(
                                    imageVector = VerDeckIcons.Check,
                                    contentDescription = "当前",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        } else {
                            null
                        },
                        onClick = { onSortModeSelect(mode) },
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyShelfView(
    onAddFirstApp: () -> Unit,
    onImportBackup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = "还没有添加应用",
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "从手机已安装的软件里挑出需要手动更新的条目，填上官网或 GitHub 网址，之后就能在一个界面看版本号、直接打开或跳去下载更新。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = onAddFirstApp,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.height(48.dp),
            ) {
                Icon(
                    imageVector = VerDeckIcons.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("选择已装软件")
            }
            TextButton(
                onClick = onImportBackup,
                modifier = Modifier.height(48.dp),
            ) {
                Text("从备份导入")
            }
        }
    }
}

@Composable
private fun NoSearchMatchesView(
    query: String,
    onClearSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = "找不到「$query」",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "没有名称、包名或备注匹配该关键词的应用。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(14.dp))
        TextButton(onClick = onClearSearch) {
            Text("清除搜索")
        }
    }
}
