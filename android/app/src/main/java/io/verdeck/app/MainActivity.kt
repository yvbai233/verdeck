package io.verdeck.app

import android.app.Application
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.verdeck.app.core.VerDeckEngine
import io.verdeck.app.data.AppIconCache
import io.verdeck.app.data.NavOutcome
import io.verdeck.app.data.PackageRepository
import io.verdeck.app.data.SystemNavigator
import io.verdeck.app.ui.UiEvent
import io.verdeck.app.ui.VerDeckController
import io.verdeck.app.ui.screens.ShelfScreen
import io.verdeck.app.ui.theme.VerDeckTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class VerDeckHostViewModel(application: Application) : AndroidViewModel(application) {
    private val packageRepo = PackageRepository(application)
    val iconCache = AppIconCache(application)
    val controller: VerDeckController

    init {
        val dataDir = File(application.filesDir, "verdeck").absolutePath
        controller = VerDeckController(
            engine = VerDeckEngine,
            packageSource = packageRepo,
            dataDir = dataDir,
            scope = viewModelScope,
            observePackageChanges = false,
        )
        viewModelScope.launch {
            packageRepo.observePackageChanges().collect {
                iconCache.invalidate()
                controller.invalidatePickerCache()
                controller.refreshAll(showLoading = false)
            }
        }
        controller.refreshAll(showLoading = true)
    }

    override fun onCleared() {
        controller.dispose()
        super.onCleared()
    }
}

class MainActivity : ComponentActivity() {
    private val hostViewModel: VerDeckHostViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            VerDeckTheme {
                VerDeckAppRoot(hostViewModel)
            }
        }
    }
}

@Composable
private fun VerDeckAppRoot(hostViewModel: VerDeckHostViewModel) {
    val controller = hostViewModel.controller
    val state by controller.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    // Refresh installed app versions whenever returning from browser or installer
    DisposableEffect(lifecycleOwner) {
        var pausedSinceLastResume = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> pausedSinceLastResume = true
                Lifecycle.Event.ON_RESUME -> if (pausedSinceLastResume) {
                    pausedSinceLastResume = false
                    controller.refreshAll(showLoading = false)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(controller) {
        controller.events.collect { event ->
            when (event) {
                is UiEvent.ShowMessage -> {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    val result = snackbarHostState.showSnackbar(
                        message = event.message,
                        actionLabel = if (event.undoPackageName != null) "撤销" else null,
                        duration = if (event.undoPackageName != null) {
                            SnackbarDuration.Long
                        } else {
                            SnackbarDuration.Short
                        },
                    )
                    if (result == SnackbarResult.ActionPerformed && event.undoPackageName != null) {
                        controller.undoLastRemove()
                    }
                }
            }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            val exportRes = controller.exportBackupJson()
            if (exportRes.isFailure) {
                controller.emitMessage(exportRes.exceptionOrNull()?.message ?: "导出备份失败")
                return@launch
            }
            val payload = exportRes.getOrThrow()
            val writeRes = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(payload.toByteArray(Charsets.UTF_8))
                    } ?: error("无法写入目标文件")
                }
            }
            if (writeRes.isSuccess) {
                controller.emitMessage("已导出 JSON 备份")
            } else {
                controller.emitMessage(writeRes.exceptionOrNull()?.message ?: "写入备份文件失败")
            }
        }
    }

    val pendingReplaceFlag = remember { androidx.compose.runtime.mutableStateOf(false) }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val replaceExisting = pendingReplaceFlag.value
        coroutineScope.launch {
            val readRes = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val bytes = input.readBytes()
                        if (bytes.size > 5 * 1024 * 1024) {
                            error("所选文件过大，请确认是 VerDeck 备份 JSON")
                        }
                        bytes.toString(Charsets.UTF_8)
                    } ?: error("无法读取所选文件")
                }
            }
            if (readRes.isFailure) {
                controller.emitMessage(readRes.exceptionOrNull()?.message ?: "读取备份文件失败")
                return@launch
            }
            controller.importBackupJson(readRes.getOrThrow(), replaceExisting)
        }
    }

    fun handleNavOutcome(outcome: NavOutcome) {
        when (outcome) {
            NavOutcome.Ok -> Unit
            is NavOutcome.Info -> controller.emitMessage(outcome.message)
            is NavOutcome.Error -> controller.emitMessage(outcome.message)
        }
    }

    ShelfScreen(
        state = state,
        iconCache = hostViewModel.iconCache,
        snackbarHostState = snackbarHostState,
        onCheckAllUpdates = { controller.checkUpdates(null) },
        onSearchQueryChange = controller::onSearchQueryChange,
        onSortModeChange = controller::onSortModeChange,
        onOpenPicker = controller::openPicker,
        onLaunchApp = { item ->
            if (!item.isInstalled) {
                if (item.actionUrl.isNotBlank()) {
                    handleNavOutcome(SystemNavigator.openExternalUrl(context, item.actionUrl))
                } else {
                    controller.emitMessage("「${item.displayName}」当前未安装，长按可编辑或移除")
                }
            } else {
                handleNavOutcome(SystemNavigator.launchApp(context, item.packageName))
            }
        },
        onRowUpdateAction = { item ->
            if (item.actionUrl.isNotBlank()) {
                handleNavOutcome(SystemNavigator.openExternalUrl(context, item.actionUrl))
            } else {
                controller.openEditorForItem(item)
            }
        },
        onOpenActions = controller::openActionsForItem,
        onOpenEditor = controller::openEditorForItem,
        onOpenAppInfo = { item ->
            handleNavOutcome(SystemNavigator.openAppInfo(context, item.packageName))
        },
        onCopyAppInfo = { item ->
            val infoText = buildString {
                append(item.displayName)
                if (item.isInstalled) append(" (${item.installedVersion})")
                append("\n")
                append(item.packageName)
                if (item.actionUrl.isNotBlank()) {
                    append("\n")
                    append(item.actionUrl)
                }
            }
            if (SystemNavigator.copyToClipboard(context, item.displayName, infoText)) {
                controller.emitMessage("已复制应用信息")
            }
        },
        onTogglePin = controller::togglePin,
        onMoveApp = controller::moveApp,
        onCheckSingleUpdate = { pkg -> controller.checkUpdates(pkg) },
        onRemoveApp = controller::removeApp,
        onPickerSearchChange = controller::onPickerSearchChange,
        onToggleIncludeSystem = controller::onToggleIncludeSystemInPicker,
        onSelectInstalledApp = controller::selectInstalledAppForAdd,
        onEditorUrlChange = controller::onEditorUrlChange,
        onEditorLabelChange = controller::onEditorLabelChange,
        onEditorNoteChange = controller::onEditorNoteChange,
        onEditorPinnedChange = controller::onEditorPinnedChange,
        onSaveEditor = controller::saveEditor,
        onDismissSheet = controller::dismissSheet,
        onExportBackup = {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
            exportLauncher.launch("verdeck-backup-$stamp.json")
        },
        onImportBackupMerge = {
            pendingReplaceFlag.value = false
            importLauncher.launch(arrayOf("application/json", "text/*", "application/octet-stream", "*/*"))
        },
        onImportBackupReplace = {
            pendingReplaceFlag.value = true
            importLauncher.launch(arrayOf("application/json", "text/*", "application/octet-stream", "*/*"))
        },
    )
}
