package io.verdeck.app.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

interface VerDeckEngineApi {
    suspend fun getTrackedPackages(dataDir: String): Result<List<String>>
    suspend fun listShelf(
        dataDir: String,
        installed: List<InstalledAppSnapshot>,
        searchQuery: String,
        sortMode: SortMode,
    ): Result<List<MergedAppItem>>

    suspend fun upsertApp(dataDir: String, request: AppUpsertRequest): Result<TrackedApp>
    suspend fun removeApp(dataDir: String, packageName: String): Result<TrackedApp>
    suspend fun restoreApp(dataDir: String, trackedApp: TrackedApp): Result<TrackedApp>
    suspend fun togglePin(dataDir: String, packageName: String): Result<TrackedApp>
    suspend fun moveApp(dataDir: String, packageName: String, moveUp: Boolean): Result<Boolean>
    suspend fun detectUrlSource(rawUrl: String): Result<UpdateSource>
    suspend fun checkUpdates(
        dataDir: String,
        installed: List<InstalledAppSnapshot>,
        optionalPackageName: String? = null,
        searchQuery: String = "",
        sortMode: SortMode = SortMode.MANUAL,
    ): Result<UpdateCheckBatchResult>

    suspend fun exportBackup(dataDir: String): Result<String>
    suspend fun importBackup(
        dataDir: String,
        backupJson: String,
        replaceExisting: Boolean,
    ): Result<ImportSummary>
}

object VerDeckCodec {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun <T> decodeEnvelope(rawJson: String?, dataSerializer: KSerializer<T>): Result<T> {
        if (rawJson.isNullOrBlank()) {
            return Result.failure(IllegalStateException("核心引擎返回空响应"))
        }
        return runCatching {
            val env = json.decodeFromString(JniEnvelope.serializer(dataSerializer), rawJson)
            if (env.ok && env.data != null) {
                env.data
            } else {
                throw IllegalStateException(env.error ?: "未知引擎错误")
            }
        }
    }
}

object VerDeckEngine : VerDeckEngineApi {
    init {
        System.loadLibrary("verdeck_core")
    }

    private external fun nativeTrackedPackages(dataDir: String): String
    private external fun nativeListShelf(
        dataDir: String,
        installedJson: String,
        searchQuery: String,
        sortMode: String,
    ): String

    private external fun nativeUpsertApp(dataDir: String, requestJson: String): String
    private external fun nativeRemoveApp(dataDir: String, packageName: String): String
    private external fun nativeRestoreApp(dataDir: String, trackedAppJson: String): String
    private external fun nativeTogglePin(dataDir: String, packageName: String): String
    private external fun nativeMoveApp(dataDir: String, packageName: String, moveUp: Boolean): String
    private external fun nativeDetectUrlSource(rawUrl: String): String
    private external fun nativeCheckUpdates(
        dataDir: String,
        installedJson: String,
        optionalPackageName: String?,
        searchQuery: String,
        sortMode: String,
    ): String

    private external fun nativeExportBackup(dataDir: String): String
    private external fun nativeImportBackup(
        dataDir: String,
        backupJson: String,
        replaceExisting: Boolean,
    ): String

    override suspend fun getTrackedPackages(dataDir: String): Result<List<String>> =
        withContext(Dispatchers.IO) {
            VerDeckCodec.decodeEnvelope(
                nativeTrackedPackages(dataDir),
                ListSerializer(String.serializer()),
            )
        }

    override suspend fun listShelf(
        dataDir: String,
        installed: List<InstalledAppSnapshot>,
        searchQuery: String,
        sortMode: SortMode,
    ): Result<List<MergedAppItem>> = withContext(Dispatchers.IO) {
        val installedJson = VerDeckCodec.json.encodeToString(
            ListSerializer(InstalledAppSnapshot.serializer()),
            installed,
        )
        VerDeckCodec.decodeEnvelope(
            nativeListShelf(dataDir, installedJson, searchQuery, sortMode.wireValue),
            ListSerializer(MergedAppItem.serializer()),
        )
    }

    override suspend fun upsertApp(
        dataDir: String,
        request: AppUpsertRequest,
    ): Result<TrackedApp> = withContext(Dispatchers.IO) {
        val reqJson = VerDeckCodec.json.encodeToString(AppUpsertRequest.serializer(), request)
        VerDeckCodec.decodeEnvelope(nativeUpsertApp(dataDir, reqJson), TrackedApp.serializer())
    }

    override suspend fun removeApp(dataDir: String, packageName: String): Result<TrackedApp> =
        withContext(Dispatchers.IO) {
            VerDeckCodec.decodeEnvelope(nativeRemoveApp(dataDir, packageName), TrackedApp.serializer())
        }

    override suspend fun restoreApp(dataDir: String, trackedApp: TrackedApp): Result<TrackedApp> =
        withContext(Dispatchers.IO) {
            val appJson = VerDeckCodec.json.encodeToString(TrackedApp.serializer(), trackedApp)
            VerDeckCodec.decodeEnvelope(nativeRestoreApp(dataDir, appJson), TrackedApp.serializer())
        }

    override suspend fun togglePin(dataDir: String, packageName: String): Result<TrackedApp> =
        withContext(Dispatchers.IO) {
            VerDeckCodec.decodeEnvelope(nativeTogglePin(dataDir, packageName), TrackedApp.serializer())
        }

    override suspend fun moveApp(
        dataDir: String,
        packageName: String,
        moveUp: Boolean,
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        VerDeckCodec.decodeEnvelope(nativeMoveApp(dataDir, packageName, moveUp), Boolean.serializer())
    }

    override suspend fun detectUrlSource(rawUrl: String): Result<UpdateSource> =
        withContext(Dispatchers.Default) {
            VerDeckCodec.decodeEnvelope(nativeDetectUrlSource(rawUrl), UpdateSource.serializer())
        }

    override suspend fun checkUpdates(
        dataDir: String,
        installed: List<InstalledAppSnapshot>,
        optionalPackageName: String?,
        searchQuery: String,
        sortMode: SortMode,
    ): Result<UpdateCheckBatchResult> = withContext(Dispatchers.IO) {
        val installedJson = VerDeckCodec.json.encodeToString(
            ListSerializer(InstalledAppSnapshot.serializer()),
            installed,
        )
        VerDeckCodec.decodeEnvelope(
            nativeCheckUpdates(
                dataDir = dataDir,
                installedJson = installedJson,
                optionalPackageName = optionalPackageName,
                searchQuery = searchQuery,
                sortMode = sortMode.wireValue,
            ),
            UpdateCheckBatchResult.serializer(),
        )
    }

    override suspend fun exportBackup(dataDir: String): Result<String> =
        withContext(Dispatchers.IO) {
            VerDeckCodec.decodeEnvelope(nativeExportBackup(dataDir), String.serializer())
        }

    override suspend fun importBackup(
        dataDir: String,
        backupJson: String,
        replaceExisting: Boolean,
    ): Result<ImportSummary> = withContext(Dispatchers.IO) {
        VerDeckCodec.decodeEnvelope(
            nativeImportBackup(dataDir, backupJson, replaceExisting),
            ImportSummary.serializer(),
        )
    }
}
