package io.verdeck.app.ui

import io.verdeck.app.core.AppUpsertRequest
import io.verdeck.app.core.InstalledAppSnapshot
import io.verdeck.app.core.MergedAppItem
import io.verdeck.app.core.SortMode
import io.verdeck.app.core.TrackedApp
import io.verdeck.app.core.UpdateSource
import io.verdeck.app.core.VerDeckEngineApi
import io.verdeck.app.core.VersionStatus
import io.verdeck.app.data.InstalledPackageSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

sealed interface ActiveSheet {
    data object None : ActiveSheet
    data object Picker : ActiveSheet
    data class Editor(
        val packageName: String,
        val appName: String,
        val installedVersion: String,
        val isInstalled: Boolean,
        val initialUrl: String,
        val initialLabel: String,
        val initialNote: String,
        val initialPinned: Boolean,
        val isExisting: Boolean,
    ) : ActiveSheet

    data class Actions(val item: MergedAppItem) : ActiveSheet
}

sealed interface UiEvent {
    data class ShowMessage(
        val message: String,
        val undoPackageName: String? = null,
    ) : UiEvent
}

data class ShelfUiState(
    val items: List<MergedAppItem> = emptyList(),
    val totalTrackedCount: Int = 0,
    val updatableCount: Int = 0,
    val autoCheckableCount: Int = 0,
    val isLoadingShelf: Boolean = true,
    val isCheckingUpdates: Boolean = false,
    val checkingPackageName: String? = null,
    val searchQuery: String = "",
    val sortMode: SortMode = SortMode.MANUAL,
    val activeSheet: ActiveSheet = ActiveSheet.None,
    val pickerApps: List<InstalledAppSnapshot> = emptyList(),
    val isLoadingPicker: Boolean = false,
    val includeSystemInPicker: Boolean = false,
    val pickerSearchQuery: String = "",
    val trackedPackageNames: Set<String> = emptySet(),
    val editorUrl: String = "",
    val editorLabel: String = "",
    val editorNote: String = "",
    val editorPinned: Boolean = false,
    val editorSourcePreview: UpdateSource = UpdateSource.None,
    val editorError: String? = null,
    val isSavingEditor: Boolean = false,
    val canUndoRemove: Boolean = false,
)

class VerDeckController(
    private val engine: VerDeckEngineApi,
    private val packageSource: InstalledPackageSource,
    private val dataDir: String,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    observePackageChanges: Boolean = true,
) {
    private val _uiState = MutableStateFlow(ShelfUiState())
    val uiState: StateFlow<ShelfUiState> = _uiState.asStateFlow()

    private val _events = Channel<UiEvent>(Channel.BUFFERED)
    val events: Flow<UiEvent> = _events.receiveAsFlow()

    private var cachedInstalledSnapshots: List<InstalledAppSnapshot> = emptyList()
    private var allMergedItems: List<MergedAppItem> = emptyList()
    private val cachedPickerApps = ConcurrentHashMap<Boolean, List<InstalledAppSnapshot>>()
    private var lastRemovedApp: TrackedApp? = null
    private var refreshJob: Job? = null
    private var rebuildJob: Job? = null
    private var pickerLoadJob: Job? = null
    private var checkUpdatesJob: Job? = null
    private var detectSourceJob: Job? = null

    init {
        if (observePackageChanges) {
            scope.launch {
                packageSource.observePackageChanges().collect {
                    invalidatePickerCache()
                    refreshAll(showLoading = false)
                }
            }
        }
    }

    fun refreshAll(showLoading: Boolean = false) {
        refreshJob?.cancel()
        refreshJob = scope.launch {
            if (showLoading) {
                _uiState.update { it.copy(isLoadingShelf = true) }
            }
            val trackedResult = engine.getTrackedPackages(dataDir)
            if (trackedResult.isFailure) {
                _uiState.update { it.copy(isLoadingShelf = false) }
                emitMessage(trackedResult.exceptionOrNull()?.message ?: "读取列表失败")
                return@launch
            }
            val trackedPkgs = trackedResult.getOrDefault(emptyList())
            val installed = packageSource.queryTrackedPackages(trackedPkgs)
            cachedInstalledSnapshots = installed

            _uiState.update { it.copy(trackedPackageNames = trackedPkgs.toSet()) }
            rebuildShelfFromCache()
        }
    }

    private suspend fun rebuildShelfFromCache() {
        val state = _uiState.value
        val visibleResult = engine.listShelf(
            dataDir = dataDir,
            installed = cachedInstalledSnapshots,
            searchQuery = state.searchQuery,
            sortMode = state.sortMode,
        )
        if (visibleResult.isFailure) {
            _uiState.update { it.copy(isLoadingShelf = false) }
            emitMessage(visibleResult.exceptionOrNull()?.message ?: "加载应用列表失败")
            return
        }

        val visibleItems = visibleResult.getOrThrow()
        val allItems = if (state.searchQuery.isBlank()) {
            visibleItems
        } else {
            engine.listShelf(
                dataDir = dataDir,
                installed = cachedInstalledSnapshots,
                searchQuery = "",
                sortMode = state.sortMode,
            ).getOrDefault(visibleItems)
        }

        allMergedItems = allItems
        _uiState.update {
            it.copy(
                items = visibleItems,
                totalTrackedCount = allItems.size,
                updatableCount = allItems.count { item -> item.versionStatus == VersionStatus.UPDATE_AVAILABLE },
                autoCheckableCount = allItems.count { item -> item.updateSource.supportsAutoCheck() },
                trackedPackageNames = allItems.map { item -> item.packageName }.toSet(),
                isLoadingShelf = false,
            )
        }
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        rebuildJob?.cancel()
        rebuildJob = scope.launch {
            rebuildShelfFromCache()
        }
    }

    fun onSortModeChange(mode: SortMode) {
        _uiState.update { it.copy(sortMode = mode) }
        rebuildJob?.cancel()
        rebuildJob = scope.launch {
            rebuildShelfFromCache()
        }
    }

    fun openPicker() {
        val includeSystem = _uiState.value.includeSystemInPicker
        val cached = cachedPickerApps[includeSystem]
        if (cached != null) {
            pickerLoadJob?.cancel()
            _uiState.update {
                it.copy(
                    activeSheet = ActiveSheet.Picker,
                    pickerSearchQuery = "",
                    pickerApps = cached,
                    isLoadingPicker = false,
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                activeSheet = ActiveSheet.Picker,
                pickerSearchQuery = "",
            )
        }
        loadPickerApps(includeSystem = includeSystem)
    }

    fun onPickerSearchChange(query: String) {
        _uiState.update { it.copy(pickerSearchQuery = query) }
    }

    fun onToggleIncludeSystemInPicker(include: Boolean) {
        if (_uiState.value.includeSystemInPicker == include) return
        val cached = cachedPickerApps[include]
        if (cached != null) {
            pickerLoadJob?.cancel()
            _uiState.update {
                it.copy(
                    includeSystemInPicker = include,
                    pickerApps = cached,
                    isLoadingPicker = false,
                )
            }
            return
        }
        _uiState.update { it.copy(includeSystemInPicker = include) }
        loadPickerApps(includeSystem = include)
    }

    fun invalidatePickerCache() {
        cachedPickerApps.clear()
        pickerLoadJob?.cancel()
        if (_uiState.value.activeSheet == ActiveSheet.Picker) {
            loadPickerApps(includeSystem = _uiState.value.includeSystemInPicker)
        } else {
            _uiState.update { it.copy(pickerApps = emptyList(), isLoadingPicker = false) }
        }
    }

    private fun loadPickerApps(includeSystem: Boolean) {
        pickerLoadJob?.cancel()
        pickerLoadJob = scope.launch {
            _uiState.update { it.copy(isLoadingPicker = true) }
            val apps = try {
                packageSource.queryAllInstalledApps(includeSystem)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _uiState.update { it.copy(isLoadingPicker = false) }
                emitMessage(t.message ?: "读取已安装软件失败")
                return@launch
            }
            currentCoroutineContext().ensureActive()
            cachedPickerApps[includeSystem] = apps
            _uiState.update {
                it.copy(
                    pickerApps = apps,
                    isLoadingPicker = false,
                )
            }
        }
    }

    fun selectInstalledAppForAdd(snapshot: InstalledAppSnapshot) {
        val existing = allMergedItems.firstOrNull { it.packageName == snapshot.packageName }
            ?: _uiState.value.items.firstOrNull { it.packageName == snapshot.packageName }
        if (existing != null) {
            openEditorForItem(existing)
            return
        }
        _uiState.update {
            it.copy(
                activeSheet = ActiveSheet.Editor(
                    packageName = snapshot.packageName,
                    appName = snapshot.appName,
                    installedVersion = snapshot.versionName,
                    isInstalled = true,
                    initialUrl = "",
                    initialLabel = "",
                    initialNote = "",
                    initialPinned = false,
                    isExisting = false,
                ),
                editorUrl = "",
                editorLabel = "",
                editorNote = "",
                editorPinned = false,
                editorSourcePreview = UpdateSource.None,
                editorError = null,
                isSavingEditor = false,
            )
        }
    }

    fun openEditorForItem(item: MergedAppItem) {
        _uiState.update {
            it.copy(
                activeSheet = ActiveSheet.Editor(
                    packageName = item.packageName,
                    appName = item.appName,
                    installedVersion = item.installedVersion,
                    isInstalled = item.isInstalled,
                    initialUrl = item.customUrl,
                    initialLabel = item.customLabel,
                    initialNote = item.note,
                    initialPinned = item.pinned,
                    isExisting = true,
                ),
                editorUrl = item.customUrl,
                editorLabel = item.customLabel,
                editorNote = item.note,
                editorPinned = item.pinned,
                editorSourcePreview = item.updateSource,
                editorError = null,
                isSavingEditor = false,
            )
        }
    }

    fun openActionsForItem(item: MergedAppItem) {
        _uiState.update { it.copy(activeSheet = ActiveSheet.Actions(item)) }
    }

    fun dismissSheet() {
        _uiState.update { it.copy(activeSheet = ActiveSheet.None, editorError = null) }
    }

    fun onEditorUrlChange(url: String) {
        _uiState.update { it.copy(editorUrl = url, editorError = null) }
        detectSourceJob?.cancel()
        detectSourceJob = scope.launch {
            val source = engine.detectUrlSource(url).getOrDefault(UpdateSource.None)
            _uiState.update { it.copy(editorSourcePreview = source) }
        }
    }

    fun onEditorLabelChange(label: String) {
        _uiState.update { it.copy(editorLabel = label, editorError = null) }
    }

    fun onEditorNoteChange(note: String) {
        _uiState.update { it.copy(editorNote = note, editorError = null) }
    }

    fun onEditorPinnedChange(pinned: Boolean) {
        _uiState.update { it.copy(editorPinned = pinned) }
    }

    fun saveEditor() {
        val editor = _uiState.value.activeSheet as? ActiveSheet.Editor ?: return
        val state = _uiState.value
        if (state.isSavingEditor) return

        scope.launch {
            _uiState.update { it.copy(isSavingEditor = true, editorError = null) }
            val result = engine.upsertApp(
                dataDir,
                AppUpsertRequest(
                    packageName = editor.packageName,
                    customUrl = state.editorUrl,
                    customLabel = state.editorLabel,
                    note = state.editorNote,
                    pinned = state.editorPinned,
                ),
            )
            if (result.isFailure) {
                _uiState.update {
                    it.copy(
                        isSavingEditor = false,
                        editorError = result.exceptionOrNull()?.message ?: "保存失败",
                    )
                }
                return@launch
            }

            _uiState.update {
                it.copy(
                    isSavingEditor = false,
                    activeSheet = ActiveSheet.None,
                )
            }
            refreshAll(showLoading = false)
            emitMessage(if (editor.isExisting) "已保存修改" else "已添加到版匣")
        }
    }

    fun togglePin(packageName: String) {
        scope.launch {
            val res = engine.togglePin(dataDir, packageName)
            if (res.isFailure) {
                emitMessage(res.exceptionOrNull()?.message ?: "置顶操作失败")
                return@launch
            }
            dismissSheet()
            rebuildShelfFromCache()
        }
    }

    fun moveApp(packageName: String, moveUp: Boolean) {
        scope.launch {
            val res = engine.moveApp(dataDir, packageName, moveUp)
            if (res.isFailure) {
                emitMessage(res.exceptionOrNull()?.message ?: "调整顺序失败")
                return@launch
            }
            dismissSheet()
            rebuildShelfFromCache()
        }
    }

    fun removeApp(item: MergedAppItem) {
        scope.launch {
            val res = engine.removeApp(dataDir, item.packageName)
            if (res.isFailure) {
                emitMessage(res.exceptionOrNull()?.message ?: "移除失败")
                return@launch
            }
            lastRemovedApp = res.getOrNull()
            dismissSheet()
            _uiState.update { it.copy(canUndoRemove = lastRemovedApp != null) }
            refreshAll(showLoading = false)
            _events.trySend(
                UiEvent.ShowMessage(
                    message = "已移出「${item.displayName}」",
                    undoPackageName = item.packageName,
                ),
            )
        }
    }

    fun undoLastRemove() {
        val removed = lastRemovedApp ?: return
        lastRemovedApp = null
        scope.launch {
            _uiState.update { it.copy(canUndoRemove = false) }
            val res = engine.restoreApp(dataDir, removed)
            if (res.isFailure) {
                emitMessage(res.exceptionOrNull()?.message ?: "恢复失败")
                return@launch
            }
            refreshAll(showLoading = false)
        }
    }

    fun checkUpdates(packageName: String? = null) {
        if (_uiState.value.isCheckingUpdates) return
        if (packageName == null && _uiState.value.autoCheckableCount == 0) {
            emitMessage("当前没有配置 GitHub 或 GitLab 更新地址")
            return
        }

        checkUpdatesJob = scope.launch {
            _uiState.update {
                it.copy(
                    isCheckingUpdates = true,
                    checkingPackageName = packageName,
                )
            }
            if (packageName != null) {
                dismissSheet()
            }

            // Ensure snapshots are fresh before comparing versions
            val trackedPkgs = engine.getTrackedPackages(dataDir).getOrDefault(emptyList())
            val freshInstalled = packageSource.queryTrackedPackages(trackedPkgs)
            cachedInstalledSnapshots = freshInstalled

            val state = _uiState.value
            val result = engine.checkUpdates(
                dataDir = dataDir,
                installed = freshInstalled,
                optionalPackageName = packageName,
                searchQuery = state.searchQuery,
                sortMode = state.sortMode,
            )

            _uiState.update {
                it.copy(
                    isCheckingUpdates = false,
                    checkingPackageName = null,
                )
            }

            if (result.isFailure) {
                emitMessage(result.exceptionOrNull()?.message ?: "检查更新失败")
                return@launch
            }

            val batch = result.getOrThrow()
            rebuildShelfFromCache()

            val msg = when {
                batch.checkedCount == 0 -> "该应用未配置可自动检测的 GitHub / GitLab 链接"
                batch.failureCount > 0 && batch.successCount == 0 ->
                    batch.results.firstOrNull()?.error ?: "检查更新失败，请检查网络连接"
                batch.updatedCount > 0 ->
                    "发现 ${batch.updatedCount} 个软件有新版本"
                batch.failureCount > 0 ->
                    "已检查 ${batch.successCount} 个应用，${batch.failureCount} 个请求失败"
                else -> "已是最新状态（共检查 ${batch.successCount} 个）"
            }
            emitMessage(msg)
        }
    }

    suspend fun exportBackupJson(): Result<String> = engine.exportBackup(dataDir)

    fun importBackupJson(rawJson: String, replaceExisting: Boolean) {
        scope.launch {
            val res = engine.importBackup(dataDir, rawJson, replaceExisting)
            if (res.isFailure) {
                emitMessage(res.exceptionOrNull()?.message ?: "导入备份失败")
                return@launch
            }
            val summary = res.getOrThrow()
            refreshAll(showLoading = false)
            emitMessage("导入完成：新增 ${summary.addedCount} 个，更新 ${summary.updatedCount} 个")
        }
    }

    fun emitMessage(message: String) {
        _events.trySend(UiEvent.ShowMessage(message = message))
    }

    fun dispose() {
        refreshJob?.cancel()
        rebuildJob?.cancel()
        pickerLoadJob?.cancel()
        checkUpdatesJob?.cancel()
        detectSourceJob?.cancel()
        _events.close()
        scope.cancel()
    }
}
