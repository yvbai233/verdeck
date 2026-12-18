@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.verdeck.app.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

@Serializable
data class TrackedApp(
    val packageName: String,
    val customUrl: String = "",
    val customLabel: String = "",
    val note: String = "",
    val pinned: Boolean = false,
    val sortOrder: Long = 0,
    val lastRemoteVersion: String? = null,
    val lastRemoteUrl: String? = null,
    val lastCheckedAtEpochMs: Long? = null,
    val lastCheckError: String? = null,
    val addedAtEpochMs: Long = 0,
)

@Serializable
data class InstalledAppSnapshot(
    val packageName: String,
    val appName: String,
    val versionName: String,
    val versionCode: Long,
    val isSystemApp: Boolean,
    val canLaunch: Boolean,
)

@Serializable
@JsonClassDiscriminator("kind")
sealed interface UpdateSource {
    @Serializable
    @SerialName("gitHub")
    data class GitHub(val owner: String, val repo: String) : UpdateSource

    @Serializable
    @SerialName("gitLab")
    data class GitLab(val host: String, val projectPath: String) : UpdateSource

    @Serializable
    @SerialName("customWeb")
    data object CustomWeb : UpdateSource

    @Serializable
    @SerialName("none")
    data object None : UpdateSource

    fun supportsAutoCheck(): Boolean = this is GitHub || this is GitLab
}

@Serializable
enum class VersionStatus {
    @SerialName("updateAvailable")
    UPDATE_AVAILABLE,

    @SerialName("upToDate")
    UP_TO_DATE,

    @SerialName("manualOnly")
    MANUAL_ONLY,

    @SerialName("notInstalled")
    NOT_INSTALLED,

    @SerialName("unknown")
    UNKNOWN,
}

@Serializable
enum class SortMode(val wireValue: String, val displayTitle: String) {
    @SerialName("manual")
    MANUAL("manual", "手动排序"),

    @SerialName("updatesFirst")
    UPDATES_FIRST("updatesFirst", "可更新优先"),

    @SerialName("nameAsc")
    NAME_ASC("nameAsc", "按名称"),
}

@Serializable
data class MergedAppItem(
    val packageName: String,
    val displayName: String,
    val appName: String,
    val installedVersion: String,
    val installedVersionCode: Long? = null,
    val isInstalled: Boolean,
    val canLaunch: Boolean,
    val isSystemApp: Boolean,
    val customUrl: String,
    val customLabel: String,
    val note: String,
    val pinned: Boolean,
    val sortOrder: Long,
    val updateSource: UpdateSource,
    val versionStatus: VersionStatus,
    val latestVersion: String? = null,
    val actionUrl: String,
    val lastCheckedAtEpochMs: Long? = null,
    val lastCheckError: String? = null,
    val addedAtEpochMs: Long,
    val tracked: TrackedApp,
)

@Serializable
data class AppUpsertRequest(
    val packageName: String,
    val customUrl: String,
    val customLabel: String,
    val note: String,
    val pinned: Boolean,
)

@Serializable
data class UpdateCheckItemResult(
    val packageName: String,
    val success: Boolean,
    val latestVersion: String? = null,
    val releaseUrl: String? = null,
    val error: String? = null,
)

@Serializable
data class UpdateCheckBatchResult(
    val checkedCount: Int,
    val successCount: Int,
    val failureCount: Int,
    val updatedCount: Int,
    val results: List<UpdateCheckItemResult>,
    val items: List<MergedAppItem>,
)

@Serializable
data class ImportSummary(
    val totalInBackup: Int,
    val addedCount: Int,
    val updatedCount: Int,
    val skippedCount: Int,
)

@Serializable
data class JniEnvelope<T>(
    val ok: Boolean,
    val data: T? = null,
    val error: String? = null,
)
