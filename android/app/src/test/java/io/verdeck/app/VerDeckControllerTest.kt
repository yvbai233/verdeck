package io.verdeck.app

import io.verdeck.app.core.AppUpsertRequest
import io.verdeck.app.core.ImportSummary
import io.verdeck.app.core.InstalledAppSnapshot
import io.verdeck.app.core.MergedAppItem
import io.verdeck.app.core.SortMode
import io.verdeck.app.core.TrackedApp
import io.verdeck.app.core.UpdateCheckBatchResult
import io.verdeck.app.core.UpdateCheckItemResult
import io.verdeck.app.core.UpdateSource
import io.verdeck.app.core.VerDeckCodec
import io.verdeck.app.core.VerDeckEngineApi
import io.verdeck.app.core.VersionStatus
import io.verdeck.app.data.InstalledPackageSource
import io.verdeck.app.ui.ActiveSheet
import io.verdeck.app.ui.UiEvent
import io.verdeck.app.ui.VerDeckController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VerDeckControllerTest {

    @Test
    fun deserializesRustJsonEnvelopeAndSealedUpdateSource() {
        val raw = """
            {
              "ok": true,
              "data": [
                {
                  "packageName": "org.mihon",
                  "displayName": "Mihon",
                  "appName": "Mihon",
                  "installedVersion": "0.18.0",
                  "installedVersionCode": 18,
                  "isInstalled": true,
                  "canLaunch": true,
                  "isSystemApp": false,
                  "customUrl": "https://github.com/mihonapp/mihon",
                  "customLabel": "",
                  "note": "漫画",
                  "pinned": true,
                  "sortOrder": 0,
                  "updateSource": {
                    "kind": "gitHub",
                    "owner": "mihonapp",
                    "repo": "mihon"
                  },
                  "versionStatus": "updateAvailable",
                  "latestVersion": "v0.19.0",
                  "actionUrl": "https://github.com/mihonapp/mihon/releases/tag/v0.19.0",
                  "lastCheckedAtEpochMs": 1700000000000,
                  "lastCheckError": null,
                  "addedAtEpochMs": 1690000000000,
                  "tracked": {
                    "packageName": "org.mihon",
                    "customUrl": "https://github.com/mihonapp/mihon",
                    "customLabel": "",
                    "note": "漫画",
                    "pinned": true,
                    "sortOrder": 0,
                    "lastRemoteVersion": "v0.19.0",
                    "lastRemoteUrl": "https://github.com/mihonapp/mihon/releases/tag/v0.19.0",
                    "lastCheckedAtEpochMs": 1700000000000,
                    "lastCheckError": null,
                    "addedAtEpochMs": 1690000000000
                  }
                }
              ]
            }
        """.trimIndent()

        val decoded = VerDeckCodec.decodeEnvelope(
            raw,
            ListSerializer(MergedAppItem.serializer()),
        )
        assertTrue(decoded.isSuccess)
        val item = decoded.getOrThrow().single()
        assertEquals(UpdateSource.GitHub("mihonapp", "mihon"), item.updateSource)
        assertEquals(VersionStatus.UPDATE_AVAILABLE, item.versionStatus)
        assertEquals("v0.19.0", item.latestVersion)

        val gitlab = VerDeckCodec.decodeEnvelope(
            """{"ok":true,"data":{"kind":"gitLab","host":"gitlab.com","projectPath":"AuroraOSS/AuroraStore"}}""",
            UpdateSource.serializer(),
        )
        assertEquals(UpdateSource.GitLab("gitlab.com", "AuroraOSS/AuroraStore"), gitlab.getOrThrow())

        val customWeb = VerDeckCodec.decodeEnvelope(
            """{"ok":true,"data":{"kind":"customWeb"}}""",
            UpdateSource.serializer(),
        )
        assertEquals(UpdateSource.CustomWeb, customWeb.getOrThrow())

        val noneSource = VerDeckCodec.decodeEnvelope(
            """{"ok":true,"data":{"kind":"none"}}""",
            UpdateSource.serializer(),
        )
        assertEquals(UpdateSource.None, noneSource.getOrThrow())

        val errEnv = VerDeckCodec.decodeEnvelope(
            """{"ok":false,"error":"网址格式无效"}""",
            String.serializer(),
        )
        assertTrue(errEnv.isFailure)
        assertEquals("网址格式无效", errEnv.exceptionOrNull()?.message)
    }

    @Test
    fun controllerHandlesAddSearchRemoveUndoAndUpdateCheck() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val engine = FakeEngine()
        val pkgSource = FakePackageSource(
            listOf(
                InstalledAppSnapshot("org.mihon", "Mihon", "0.18.0", 18, isSystemApp = false, canLaunch = true),
                InstalledAppSnapshot("org.localsend", "LocalSend", "1.16.1", 50, isSystemApp = false, canLaunch = true),
            ),
        )
        val controller = VerDeckController(
            engine = engine,
            packageSource = pkgSource,
            dataDir = "/tmp/verdeck",
            scope = controllerScope,
            observePackageChanges = false,
        )

        val events = mutableListOf<UiEvent>()
        val collectJob = backgroundScope.launch(dispatcher) {
            controller.events.collect { events.add(it) }
        }

        controller.refreshAll(showLoading = true)
        controllerScope.advanceUntilIdle()
        assertEquals(0, controller.uiState.value.totalTrackedCount)
        assertFalse(controller.uiState.value.isLoadingShelf)

        // Add Mihon via Picker -> Editor -> Save
        controller.openPicker()
        controllerScope.advanceUntilIdle()
        assertEquals(2, controller.uiState.value.pickerApps.size)

        controller.selectInstalledAppForAdd(pkgSource.apps[0])
        assertTrue(controller.uiState.value.activeSheet is ActiveSheet.Editor)
        controller.onEditorUrlChange("https://github.com/mihonapp/mihon")
        controllerScope.advanceUntilIdle()
        assertEquals(UpdateSource.GitHub("mihonapp", "mihon"), controller.uiState.value.editorSourcePreview)

        controller.saveEditor()
        controllerScope.advanceUntilIdle()
        assertEquals(ActiveSheet.None, controller.uiState.value.activeSheet)
        assertEquals(1, controller.uiState.value.totalTrackedCount)
        assertEquals(1, controller.uiState.value.autoCheckableCount)

        // Add LocalSend too
        controller.selectInstalledAppForAdd(pkgSource.apps[1])
        controller.onEditorUrlChange("https://localsend.org/download")
        controller.saveEditor()
        controllerScope.advanceUntilIdle()
        assertEquals(2, controller.uiState.value.totalTrackedCount)

        // Check updates finds Mihon update
        controller.checkUpdates(null)
        controllerScope.advanceUntilIdle()
        assertEquals(1, controller.uiState.value.updatableCount)

        // Search filter keeps total summary accurate
        controller.onSearchQueryChange("LocalSend")
        controllerScope.advanceUntilIdle()
        assertEquals(1, controller.uiState.value.items.size)
        assertEquals(2, controller.uiState.value.totalTrackedCount)
        assertEquals(1, controller.uiState.value.updatableCount)

        // Remove and undo
        val localSendItem = controller.uiState.value.items.single()
        controller.removeApp(localSendItem)
        controllerScope.advanceUntilIdle()
        assertEquals(1, controller.uiState.value.totalTrackedCount)
        assertTrue(events.any { it is UiEvent.ShowMessage && it.undoPackageName == "org.localsend" })

        controller.undoLastRemove()
        controllerScope.advanceUntilIdle()
        assertEquals(2, controller.uiState.value.totalTrackedCount)

        collectJob.cancel()
        controller.dispose()
    }

    @Test
    fun pickerCachesPerIncludeSystemFlagAndInvalidatesOnlyOnPackageChangeOrExplicitInvalidation() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val engine = FakeEngine()
        val userApp = InstalledAppSnapshot("org.mihon", "Mihon", "0.18.0", 18, isSystemApp = false, canLaunch = true)
        val sysApp = InstalledAppSnapshot("com.android.settings", "Settings", "15", 35, isSystemApp = true, canLaunch = true)
        val newlyInstalledApp = InstalledAppSnapshot("org.localsend", "LocalSend", "1.16.1", 50, isSystemApp = false, canLaunch = true)
        val pkgSource = FakePackageSource(listOf(userApp, sysApp))

        val controller = VerDeckController(
            engine = engine,
            packageSource = pkgSource,
            dataDir = "/tmp/verdeck",
            scope = controllerScope,
            observePackageChanges = true,
        )

        controller.refreshAll(showLoading = true)
        controllerScope.advanceUntilIdle()

        // First open with includeSystem = false queries once
        controller.openPicker()
        controllerScope.advanceUntilIdle()
        assertEquals(listOf(false), pkgSource.queryAllCalls)
        assertEquals(listOf(userApp), controller.uiState.value.pickerApps)
        assertFalse(controller.uiState.value.isLoadingPicker)

        // Closing and reopening uses cached list without re-querying
        controller.dismissSheet()
        controller.openPicker()
        controllerScope.advanceUntilIdle()
        assertEquals(listOf(false), pkgSource.queryAllCalls)
        assertEquals(listOf(userApp), controller.uiState.value.pickerApps)

        // Toggling to includeSystem = true queries once for true
        controller.onToggleIncludeSystemInPicker(true)
        controllerScope.advanceUntilIdle()
        assertEquals(listOf(false, true), pkgSource.queryAllCalls)
        assertEquals(listOf(userApp, sysApp), controller.uiState.value.pickerApps)

        // Toggling back to false hits cache for false
        controller.onToggleIncludeSystemInPicker(false)
        controllerScope.advanceUntilIdle()
        assertEquals(listOf(false, true), pkgSource.queryAllCalls)
        assertEquals(listOf(userApp), controller.uiState.value.pickerApps)

        // Saving an app and refreshing shelf must NOT invalidate picker cache
        controller.selectInstalledAppForAdd(userApp)
        controller.onEditorUrlChange("https://github.com/mihonapp/mihon")
        controller.saveEditor()
        controllerScope.advanceUntilIdle()
        controller.openPicker()
        controllerScope.advanceUntilIdle()
        assertEquals(listOf(false, true), pkgSource.queryAllCalls)

        // Package change while picker is open invalidates cache and immediately reloads active picker
        pkgSource.apps = listOf(userApp, sysApp, newlyInstalledApp)
        pkgSource.emitPackageChange()
        controllerScope.advanceUntilIdle()
        assertEquals(listOf(false, true, false), pkgSource.queryAllCalls)
        assertEquals(listOf(userApp, newlyInstalledApp), controller.uiState.value.pickerApps)

        // Explicit invalidation while picker is closed clears cache and reloads on next open
        controller.dismissSheet()
        pkgSource.apps = listOf(userApp, sysApp)
        controller.invalidatePickerCache()
        assertEquals(emptyList<InstalledAppSnapshot>(), controller.uiState.value.pickerApps)
        assertEquals(listOf(false, true, false), pkgSource.queryAllCalls)

        controller.openPicker()
        controllerScope.advanceUntilIdle()
        assertEquals(listOf(false, true, false, false), pkgSource.queryAllCalls)
        assertEquals(listOf(userApp), controller.uiState.value.pickerApps)

        controller.dispose()
    }

    @Test
    fun editorFlowPrepopulatesTrackedAppEvenUnderActiveShelfSearchAndHandlesErrorAndDismiss() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val engine = FakeEngine()
        val mihon = InstalledAppSnapshot("org.mihon", "Mihon", "0.18.0", 18, isSystemApp = false, canLaunch = true)
        val localSend = InstalledAppSnapshot("org.localsend", "LocalSend", "1.16.1", 50, isSystemApp = false, canLaunch = true)
        val pkgSource = FakePackageSource(listOf(mihon, localSend))

        val controller = VerDeckController(
            engine = engine,
            packageSource = pkgSource,
            dataDir = "/tmp/verdeck",
            scope = controllerScope,
            observePackageChanges = false,
        )

        val events = mutableListOf<UiEvent>()
        val collectJob = backgroundScope.launch(dispatcher) {
            controller.events.collect { events.add(it) }
        }

        controller.refreshAll(showLoading = true)
        controllerScope.advanceUntilIdle()

        // Track LocalSend with custom metadata
        controller.selectInstalledAppForAdd(localSend)
        controller.onEditorUrlChange("https://github.com/localsend/localsend")
        controller.onEditorLabelChange("LocalSend 互传")
        controller.onEditorNoteChange("局域网传输")
        controller.onEditorPinnedChange(true)
        controller.saveEditor()
        controllerScope.advanceUntilIdle()

        // Filter shelf so LocalSend is hidden from uiState.items
        controller.onSearchQueryChange("Mihon")
        controllerScope.advanceUntilIdle()
        assertTrue(controller.uiState.value.items.isEmpty())
        assertTrue("org.localsend" in controller.uiState.value.trackedPackageNames)

        // Selecting LocalSend from picker must still open existing editor state, not blank add flow
        controller.openPicker()
        controllerScope.advanceUntilIdle()
        controller.selectInstalledAppForAdd(localSend)
        controllerScope.advanceUntilIdle()

        val editor = controller.uiState.value.activeSheet as ActiveSheet.Editor
        assertTrue(editor.isExisting)
        assertEquals("https://github.com/localsend/localsend", controller.uiState.value.editorUrl)
        assertEquals("LocalSend 互传", controller.uiState.value.editorLabel)
        assertEquals("局域网传输", controller.uiState.value.editorNote)
        assertTrue(controller.uiState.value.editorPinned)
        assertEquals(UpdateSource.GitHub("localsend", "localsend"), controller.uiState.value.editorSourcePreview)

        // Save failure keeps editor open and exposes error
        engine.upsertError = IllegalArgumentException("网址格式无效")
        controller.onEditorUrlChange("not-a-url")
        controller.saveEditor()
        controllerScope.advanceUntilIdle()
        assertTrue(controller.uiState.value.activeSheet is ActiveSheet.Editor)
        assertFalse(controller.uiState.value.isSavingEditor)
        assertEquals("网址格式无效", controller.uiState.value.editorError)

        // Dismiss clears sheet and error
        controller.dismissSheet()
        assertEquals(ActiveSheet.None, controller.uiState.value.activeSheet)
        assertEquals(null, controller.uiState.value.editorError)

        // Query failure in picker stops loading indicator and emits error
        engine.upsertError = null
        controller.invalidatePickerCache()
        pkgSource.queryAllError = IllegalStateException("PackageManager 异常")
        controller.openPicker()
        controllerScope.advanceUntilIdle()
        assertFalse(controller.uiState.value.isLoadingPicker)
        assertTrue(events.any { it is UiEvent.ShowMessage && it.message == "PackageManager 异常" })

        // Actions sheet -> Edit existing -> Save updates shelf
        pkgSource.queryAllError = null
        controller.dismissSheet()
        controller.onSearchQueryChange("")
        controllerScope.advanceUntilIdle()
        val trackedItem = controller.uiState.value.items.single()
        controller.openActionsForItem(trackedItem)
        assertTrue(controller.uiState.value.activeSheet is ActiveSheet.Actions)
        controller.openEditorForItem(trackedItem)
        assertTrue(controller.uiState.value.activeSheet is ActiveSheet.Editor)
        controller.onEditorNoteChange("新备注")
        controller.saveEditor()
        controllerScope.advanceUntilIdle()
        assertEquals(ActiveSheet.None, controller.uiState.value.activeSheet)
        assertEquals("新备注", controller.uiState.value.items.single().note)

        collectJob.cancel()
        controller.dispose()
    }

    @Test
    fun pickerCancelsStaleInFlightScanOnInvalidationAndIgnoresDuplicateToggle() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val controllerScope = TestScope(dispatcher)
        val engine = FakeEngine()
        val userApp = InstalledAppSnapshot("org.mihon", "Mihon", "0.18.0", 18, isSystemApp = false, canLaunch = true)
        val sysApp = InstalledAppSnapshot("com.android.settings", "Settings", "15", 35, isSystemApp = true, canLaunch = true)
        val freshApp = InstalledAppSnapshot("org.localsend", "LocalSend", "1.16.1", 50, isSystemApp = false, canLaunch = true)
        val pkgSource = FakePackageSource(listOf(userApp, sysApp))

        val controller = VerDeckController(
            engine = engine,
            packageSource = pkgSource,
            dataDir = "/tmp/verdeck",
            scope = controllerScope,
            observePackageChanges = false,
        )

        controller.refreshAll(showLoading = true)
        controllerScope.advanceUntilIdle()

        // First scan suspends on a gate
        val firstScanGate = CompletableDeferred<Unit>()
        pkgSource.nextQueryGate = firstScanGate
        controller.openPicker()
        assertTrue(controller.uiState.value.isLoadingPicker)
        assertEquals(listOf(false), pkgSource.queryAllCalls)

        // Duplicate toggle with same flag must not cancel or re-trigger scan
        controller.onToggleIncludeSystemInPicker(false)
        assertEquals(listOf(false), pkgSource.queryAllCalls)

        // Invalidate while first scan is still pending; second scan completes immediately with updated list
        val secondScanGate = CompletableDeferred<Unit>()
        pkgSource.apps = listOf(userApp, sysApp, freshApp)
        pkgSource.nextQueryGate = secondScanGate
        controller.invalidatePickerCache()
        assertEquals(listOf(false, false), pkgSource.queryAllCalls)

        // Even if the stale first scan gate opens first, it is cancelled and cannot overwrite fresh cache
        firstScanGate.complete(Unit)
        controllerScope.advanceUntilIdle()
        assertTrue(controller.uiState.value.isLoadingPicker)

        secondScanGate.complete(Unit)
        controllerScope.advanceUntilIdle()
        assertFalse(controller.uiState.value.isLoadingPicker)
        assertEquals(listOf(userApp, freshApp), controller.uiState.value.pickerApps)

        controller.dispose()
    }

    private class FakePackageSource(var apps: List<InstalledAppSnapshot>) : InstalledPackageSource {
        private val changes = MutableSharedFlow<Unit>()
        val queryAllCalls = mutableListOf<Boolean>()
        var queryAllError: Throwable? = null
        var nextQueryGate: CompletableDeferred<Unit>? = null

        override suspend fun queryTrackedPackages(packageNames: Collection<String>): List<InstalledAppSnapshot> =
            apps.filter { it.packageName in packageNames }

        override suspend fun queryAllInstalledApps(includeSystem: Boolean): List<InstalledAppSnapshot> {
            queryAllCalls.add(includeSystem)
            val gate = nextQueryGate
            nextQueryGate = null
            gate?.await()
            queryAllError?.let { throw it }
            return apps.filter { includeSystem || !it.isSystemApp }
        }

        override fun observePackageChanges(): Flow<Unit> = changes

        suspend fun emitPackageChange() {
            changes.emit(Unit)
        }
    }

    private class FakeEngine : VerDeckEngineApi {
        private val store = linkedMapOf<String, TrackedApp>()
        var upsertError: Throwable? = null

        override suspend fun getTrackedPackages(dataDir: String): Result<List<String>> =
            Result.success(store.keys.toList())

        override suspend fun listShelf(
            dataDir: String,
            installed: List<InstalledAppSnapshot>,
            searchQuery: String,
            sortMode: SortMode,
        ): Result<List<MergedAppItem>> {
            val map = installed.associateBy { it.packageName }
            val q = searchQuery.trim().lowercase()
            val list = store.values.mapNotNull { t ->
                val snap = map[t.packageName]
                val appName = snap?.appName ?: t.packageName
                val display = t.customLabel.ifBlank { appName }
                if (q.isNotEmpty() && !display.lowercase().contains(q) && !t.packageName.lowercase().contains(q)) {
                    return@mapNotNull null
                }
                val source = detectSourceSync(t.customUrl)
                val status = when {
                    snap == null -> VersionStatus.NOT_INSTALLED
                    t.lastRemoteVersion != null && t.lastRemoteVersion != snap.versionName -> VersionStatus.UPDATE_AVAILABLE
                    t.lastRemoteVersion != null -> VersionStatus.UP_TO_DATE
                    source.supportsAutoCheck() -> VersionStatus.UNKNOWN
                    else -> VersionStatus.MANUAL_ONLY
                }
                MergedAppItem(
                    packageName = t.packageName,
                    displayName = display,
                    appName = appName,
                    installedVersion = snap?.versionName ?: "",
                    installedVersionCode = snap?.versionCode,
                    isInstalled = snap != null,
                    canLaunch = snap?.canLaunch ?: false,
                    isSystemApp = snap?.isSystemApp ?: false,
                    customUrl = t.customUrl,
                    customLabel = t.customLabel,
                    note = t.note,
                    pinned = t.pinned,
                    sortOrder = t.sortOrder,
                    updateSource = source,
                    versionStatus = status,
                    latestVersion = t.lastRemoteVersion,
                    actionUrl = t.lastRemoteUrl ?: t.customUrl,
                    lastCheckedAtEpochMs = t.lastCheckedAtEpochMs,
                    lastCheckError = t.lastCheckError,
                    addedAtEpochMs = t.addedAtEpochMs,
                    tracked = t,
                )
            }
            return Result.success(list)
        }

        override suspend fun upsertApp(dataDir: String, request: AppUpsertRequest): Result<TrackedApp> {
            upsertError?.let { return Result.failure(it) }
            val existing = store[request.packageName]
            val item = TrackedApp(
                packageName = request.packageName,
                customUrl = request.customUrl,
                customLabel = request.customLabel,
                note = request.note,
                pinned = request.pinned,
                sortOrder = existing?.sortOrder ?: store.size.toLong(),
            )
            store[request.packageName] = item
            return Result.success(item)
        }

        override suspend fun removeApp(dataDir: String, packageName: String): Result<TrackedApp> {
            val removed = store.remove(packageName) ?: return Result.failure(IllegalArgumentException("missing"))
            return Result.success(removed)
        }

        override suspend fun restoreApp(dataDir: String, trackedApp: TrackedApp): Result<TrackedApp> {
            store[trackedApp.packageName] = trackedApp
            return Result.success(trackedApp)
        }

        override suspend fun togglePin(dataDir: String, packageName: String): Result<TrackedApp> {
            val existing = store[packageName] ?: return Result.failure(IllegalArgumentException("missing"))
            val updated = existing.copy(pinned = !existing.pinned)
            store[packageName] = updated
            return Result.success(updated)
        }

        override suspend fun moveApp(dataDir: String, packageName: String, moveUp: Boolean): Result<Boolean> =
            Result.success(true)

        override suspend fun detectUrlSource(rawUrl: String): Result<UpdateSource> =
            Result.success(detectSourceSync(rawUrl))

        override suspend fun checkUpdates(
            dataDir: String,
            installed: List<InstalledAppSnapshot>,
            optionalPackageName: String?,
            searchQuery: String,
            sortMode: SortMode,
        ): Result<UpdateCheckBatchResult> {
            val results = mutableListOf<UpdateCheckItemResult>()
            store.values.filter { detectSourceSync(it.customUrl).supportsAutoCheck() }.forEach { t ->
                val updated = t.copy(
                    lastRemoteVersion = "v0.19.0",
                    lastRemoteUrl = "${t.customUrl}/releases/tag/v0.19.0",
                )
                store[t.packageName] = updated
                results.add(UpdateCheckItemResult(t.packageName, true, "v0.19.0", updated.lastRemoteUrl, null))
            }
            val items = listShelf(dataDir, installed, searchQuery, sortMode).getOrThrow()
            return Result.success(
                UpdateCheckBatchResult(
                    checkedCount = results.size,
                    successCount = results.size,
                    failureCount = 0,
                    updatedCount = items.count { it.versionStatus == VersionStatus.UPDATE_AVAILABLE },
                    results = results,
                    items = items,
                ),
            )
        }

        override suspend fun exportBackup(dataDir: String): Result<String> = Result.success("{}")

        override suspend fun importBackup(dataDir: String, backupJson: String, replaceExisting: Boolean): Result<ImportSummary> =
            Result.success(ImportSummary(0, 0, 0, 0))

        private fun detectSourceSync(url: String): UpdateSource {
            if (url.contains("github.com/")) {
                val parts = url.substringAfter("github.com/").split('/').filter { it.isNotEmpty() }
                if (parts.size >= 2) return UpdateSource.GitHub(parts[0], parts[1])
            }
            return if (url.isBlank()) UpdateSource.None else UpdateSource.CustomWeb
        }
    }
}
