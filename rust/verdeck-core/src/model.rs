use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct TrackedApp {
    pub package_name: String,
    #[serde(default)]
    pub custom_url: String,
    #[serde(default)]
    pub custom_label: String,
    #[serde(default)]
    pub note: String,
    #[serde(default)]
    pub pinned: bool,
    #[serde(default)]
    pub sort_order: i64,
    #[serde(default)]
    pub last_remote_version: Option<String>,
    #[serde(default)]
    pub last_remote_url: Option<String>,
    #[serde(default)]
    pub last_checked_at_epoch_ms: Option<i64>,
    #[serde(default)]
    pub last_check_error: Option<String>,
    #[serde(default)]
    pub added_at_epoch_ms: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct InstalledAppSnapshot {
    pub package_name: String,
    pub app_name: String,
    pub version_name: String,
    pub version_code: i64,
    pub is_system_app: bool,
    pub can_launch: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub enum UpdateSource {
    GitHub {
        owner: String,
        repo: String,
    },
    GitLab {
        host: String,
        #[serde(rename = "projectPath")]
        project_path: String,
    },
    CustomWeb,
    None,
}

impl UpdateSource {
    pub fn supports_auto_check(&self) -> bool {
        matches!(self, UpdateSource::GitHub { .. } | UpdateSource::GitLab { .. })
    }
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub enum VersionStatus {
    UpdateAvailable,
    UpToDate,
    ManualOnly,
    NotInstalled,
    Unknown,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct MergedAppItem {
    pub package_name: String,
    pub display_name: String,
    pub app_name: String,
    pub installed_version: String,
    pub installed_version_code: Option<i64>,
    pub is_installed: bool,
    pub can_launch: bool,
    pub is_system_app: bool,
    pub custom_url: String,
    pub custom_label: String,
    pub note: String,
    pub pinned: bool,
    pub sort_order: i64,
    pub update_source: UpdateSource,
    pub version_status: VersionStatus,
    pub latest_version: Option<String>,
    pub action_url: String,
    pub last_checked_at_epoch_ms: Option<i64>,
    pub last_check_error: Option<String>,
    pub added_at_epoch_ms: i64,
    pub tracked: TrackedApp,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(rename_all = "camelCase")]
pub enum SortMode {
    #[default]
    Manual,
    UpdatesFirst,
    NameAsc,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct AppUpsertRequest {
    pub package_name: String,
    #[serde(default)]
    pub custom_url: String,
    #[serde(default)]
    pub custom_label: String,
    #[serde(default)]
    pub note: String,
    #[serde(default)]
    pub pinned: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct UpdateCheckItemResult {
    pub package_name: String,
    pub success: bool,
    pub latest_version: Option<String>,
    pub release_url: Option<String>,
    pub error: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct UpdateCheckBatchResult {
    pub checked_count: usize,
    pub success_count: usize,
    pub failure_count: usize,
    pub updated_count: usize,
    pub results: Vec<UpdateCheckItemResult>,
    pub items: Vec<MergedAppItem>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct BackupDocument {
    pub schema_version: u32,
    pub exported_at_epoch_ms: i64,
    pub apps: Vec<TrackedApp>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct ImportSummary {
    pub total_in_backup: usize,
    pub added_count: usize,
    pub updated_count: usize,
    pub skipped_count: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct JniEnvelope<T> {
    pub ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub data: Option<T>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

impl<T> JniEnvelope<T> {
    pub fn ok(data: T) -> Self {
        Self {
            ok: true,
            data: Some(data),
            error: None,
        }
    }

    pub fn err(msg: impl Into<String>) -> Self {
        Self {
            ok: false,
            data: None,
            error: Some(msg.into()),
        }
    }
}
