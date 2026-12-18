use std::collections::{HashMap, HashSet};
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock};
use std::time::{SystemTime, UNIX_EPOCH};

use thiserror::Error;

use crate::model::{
    AppUpsertRequest, BackupDocument, ImportSummary, TrackedApp, UpdateCheckItemResult,
};
use crate::url_source::{normalize_url, UrlError};

const STORE_FILE_NAME: &str = "tracked_apps.json";
const STORE_TMP_NAME: &str = "tracked_apps.json.tmp";
const BACKUP_SCHEMA_VERSION: u32 = 1;

#[derive(Debug, Error)]
pub enum StoreError {
    #[error("无效的存储目录")]
    InvalidDataDir,
    #[error("包名不能为空")]
    EmptyPackageName,
    #[error("{0}")]
    InvalidUrl(#[from] UrlError),
    #[error("未找到应用：{0}")]
    AppNotFound(String),
    #[error("备份格式无效或版本不受支持：{0}")]
    InvalidBackup(String),
    #[error("读写数据失败：{0}")]
    Io(#[from] std::io::Error),
    #[error("JSON 解析失败：{0}")]
    Json(#[from] serde_json::Error),
}

static STORE_LOCK: OnceLock<Mutex<()>> = OnceLock::new();

fn lock_store() -> std::sync::MutexGuard<'static, ()> {
    let mutex = STORE_LOCK.get_or_init(|| Mutex::new(()));
    // Recover from poisoning instead of panicking across FFI
    mutex.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

pub fn now_epoch_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| i64::try_from(d.as_millis()).unwrap_or(i64::MAX))
        .unwrap_or(0)
}

fn store_paths(data_dir: &str) -> Result<(PathBuf, PathBuf, PathBuf), StoreError> {
    let trimmed = data_dir.trim();
    if trimmed.is_empty() {
        return Err(StoreError::InvalidDataDir);
    }
    let dir = PathBuf::from(trimmed);
    let main_path = dir.join(STORE_FILE_NAME);
    let tmp_path = dir.join(STORE_TMP_NAME);
    Ok((dir, main_path, tmp_path))
}

fn read_locked(main_path: &Path) -> Result<Vec<TrackedApp>, StoreError> {
    if !main_path.exists() {
        return Ok(Vec::new());
    }
    let raw = fs::read_to_string(main_path)?;
    if raw.trim().is_empty() {
        return Ok(Vec::new());
    }
    match serde_json::from_str::<Vec<TrackedApp>>(&raw) {
        Ok(list) => Ok(list),
        Err(err) => {
            // Quarantine corrupt file so subsequent operations can recover cleanly
            let corrupt_name = format!("{STORE_FILE_NAME}.corrupt.{}", now_epoch_ms());
            if let Some(parent) = main_path.parent() {
                let _ = fs::rename(main_path, parent.join(corrupt_name));
            }
            Err(StoreError::Json(err))
        }
    }
}

fn write_locked(dir: &Path, main_path: &Path, tmp_path: &Path, apps: &[TrackedApp]) -> Result<(), StoreError> {
    fs::create_dir_all(dir)?;
    let bytes = serde_json::to_vec_pretty(apps)?;
    {
        let mut file = File::create(tmp_path)?;
        file.write_all(&bytes)?;
        file.sync_all()?;
    }
    fs::rename(tmp_path, main_path)?;
    Ok(())
}

pub fn load_all(data_dir: &str) -> Result<Vec<TrackedApp>, StoreError> {
    let _guard = lock_store();
    let (_, main_path, _) = store_paths(data_dir)?;
    read_locked(&main_path)
}

pub fn upsert_app(data_dir: &str, request: AppUpsertRequest) -> Result<TrackedApp, StoreError> {
    let pkg = request.package_name.trim().to_string();
    if pkg.is_empty() {
        return Err(StoreError::EmptyPackageName);
    }
    let normalized_url = normalize_url(&request.custom_url)?;
    let custom_label = request.custom_label.trim().to_string();
    let note = request.note.trim().to_string();
    let now = now_epoch_ms();

    let _guard = lock_store();
    let (dir, main_path, tmp_path) = store_paths(data_dir)?;
    let mut apps = read_locked(&main_path)?;

    let saved = if let Some(existing_idx) = apps.iter().position(|a| a.package_name == pkg) {
        let new_order = if apps[existing_idx].pinned != request.pinned {
            apps.iter()
                .enumerate()
                .filter(|(i, a)| *i != existing_idx && a.pinned == request.pinned)
                .map(|(_, a)| a.sort_order)
                .max()
                .map(|m| m.saturating_add(1))
                .unwrap_or(0)
        } else {
            apps[existing_idx].sort_order
        };
        let existing = &mut apps[existing_idx];
        let url_changed = existing.custom_url != normalized_url;
        existing.custom_url = normalized_url;
        existing.custom_label = custom_label;
        existing.note = note;
        existing.pinned = request.pinned;
        existing.sort_order = new_order;
        if url_changed {
            existing.last_remote_version = None;
            existing.last_remote_url = None;
            existing.last_checked_at_epoch_ms = None;
            existing.last_check_error = None;
        }
        existing.clone()
    } else {
        let next_order = apps
            .iter()
            .filter(|a| a.pinned == request.pinned)
            .map(|a| a.sort_order)
            .max()
            .map(|m| m.saturating_add(1))
            .unwrap_or(0);
        let item = TrackedApp {
            package_name: pkg,
            custom_url: normalized_url,
            custom_label,
            note,
            pinned: request.pinned,
            sort_order: next_order,
            last_remote_version: None,
            last_remote_url: None,
            last_checked_at_epoch_ms: None,
            last_check_error: None,
            added_at_epoch_ms: now,
        };
        apps.push(item.clone());
        item
    };

    write_locked(&dir, &main_path, &tmp_path, &apps)?;
    Ok(saved)
}

pub fn remove_app(data_dir: &str, package_name: &str) -> Result<TrackedApp, StoreError> {
    let pkg = package_name.trim();
    if pkg.is_empty() {
        return Err(StoreError::EmptyPackageName);
    }

    let _guard = lock_store();
    let (dir, main_path, tmp_path) = store_paths(data_dir)?;
    let mut apps = read_locked(&main_path)?;

    let Some(pos) = apps.iter().position(|a| a.package_name == pkg) else {
        return Err(StoreError::AppNotFound(pkg.to_string()));
    };
    let removed = apps.remove(pos);
    write_locked(&dir, &main_path, &tmp_path, &apps)?;
    Ok(removed)
}

pub fn restore_app(data_dir: &str, mut app: TrackedApp) -> Result<TrackedApp, StoreError> {
    app.package_name = app.package_name.trim().to_string();
    if app.package_name.is_empty() {
        return Err(StoreError::EmptyPackageName);
    }
    app.custom_url = normalize_url(&app.custom_url)?;
    app.custom_label = app.custom_label.trim().to_string();
    app.note = app.note.trim().to_string();

    let _guard = lock_store();
    let (dir, main_path, tmp_path) = store_paths(data_dir)?;
    let mut apps = read_locked(&main_path)?;

    if let Some(existing) = apps.iter_mut().find(|a| a.package_name == app.package_name) {
        *existing = app.clone();
    } else {
        apps.push(app.clone());
    }

    write_locked(&dir, &main_path, &tmp_path, &apps)?;
    Ok(app)
}

pub fn toggle_pin(data_dir: &str, package_name: &str) -> Result<TrackedApp, StoreError> {
    let pkg = package_name.trim();
    if pkg.is_empty() {
        return Err(StoreError::EmptyPackageName);
    }

    let _guard = lock_store();
    let (dir, main_path, tmp_path) = store_paths(data_dir)?;
    let mut apps = read_locked(&main_path)?;

    let Some(target_idx) = apps.iter().position(|a| a.package_name == pkg) else {
        return Err(StoreError::AppNotFound(pkg.to_string()));
    };

    let new_pinned = !apps[target_idx].pinned;
    let next_order = apps
        .iter()
        .enumerate()
        .filter(|(i, a)| *i != target_idx && a.pinned == new_pinned)
        .map(|(_, a)| a.sort_order)
        .max()
        .map(|m| m.saturating_add(1))
        .unwrap_or(0);

    apps[target_idx].pinned = new_pinned;
    apps[target_idx].sort_order = next_order;
    let updated = apps[target_idx].clone();

    write_locked(&dir, &main_path, &tmp_path, &apps)?;
    Ok(updated)
}

pub fn move_app(data_dir: &str, package_name: &str, move_up: bool) -> Result<bool, StoreError> {
    let pkg = package_name.trim();
    if pkg.is_empty() {
        return Err(StoreError::EmptyPackageName);
    }

    let _guard = lock_store();
    let (dir, main_path, tmp_path) = store_paths(data_dir)?;
    let mut apps = read_locked(&main_path)?;

    let Some(target_idx) = apps.iter().position(|a| a.package_name == pkg) else {
        return Err(StoreError::AppNotFound(pkg.to_string()));
    };
    let target_pinned = apps[target_idx].pinned;

    // Collect indices belonging to the same pin group in deterministic manual order
    let mut group_indices: Vec<usize> = apps
        .iter()
        .enumerate()
        .filter(|(_, a)| a.pinned == target_pinned)
        .map(|(i, _)| i)
        .collect();

    group_indices.sort_by(|&a, &b| {
        apps[a]
            .sort_order
            .cmp(&apps[b].sort_order)
            .then_with(|| apps[a].added_at_epoch_ms.cmp(&apps[b].added_at_epoch_ms))
            .then_with(|| apps[a].package_name.cmp(&apps[b].package_name))
    });

    // Normalize sort_order sequentially within this pin group
    for (order, &idx) in group_indices.iter().enumerate() {
        apps[idx].sort_order = order as i64;
    }

    let Some(group_pos) = group_indices.iter().position(|&idx| idx == target_idx) else {
        return Ok(false);
    };

    let swap_pos = if move_up {
        if group_pos == 0 {
            return Ok(false);
        }
        group_pos - 1
    } else {
        if group_pos + 1 >= group_indices.len() {
            return Ok(false);
        }
        group_pos + 1
    };

    let idx_a = group_indices[group_pos];
    let idx_b = group_indices[swap_pos];
    let order_a = apps[idx_a].sort_order;
    apps[idx_a].sort_order = apps[idx_b].sort_order;
    apps[idx_b].sort_order = order_a;

    write_locked(&dir, &main_path, &tmp_path, &apps)?;
    Ok(true)
}

/// Persist network check outcomes only for apps whose `custom_url` still matches what was checked.
pub fn apply_check_results(
    data_dir: &str,
    checked_urls: &HashMap<String, String>,
    results: &[UpdateCheckItemResult],
    checked_at_ms: i64,
) -> Result<Vec<TrackedApp>, StoreError> {
    let _guard = lock_store();
    let (dir, main_path, tmp_path) = store_paths(data_dir)?;
    let mut apps = read_locked(&main_path)?;

    let by_pkg: HashMap<&str, &UpdateCheckItemResult> = results
        .iter()
        .map(|r| (r.package_name.as_str(), r))
        .collect();

    for app in &mut apps {
        let Some(res) = by_pkg.get(app.package_name.as_str()) else {
            continue;
        };
        let Some(expected_url) = checked_urls.get(&app.package_name) else {
            continue;
        };
        if &app.custom_url != expected_url {
            // User modified the URL while network check was in flight; do not clobber
            continue;
        }

        app.last_checked_at_epoch_ms = Some(checked_at_ms);
        if res.success {
            app.last_remote_version = res.latest_version.clone();
            app.last_remote_url = res.release_url.clone();
            app.last_check_error = None;
        } else {
            app.last_check_error = res.error.clone();
        }
    }

    write_locked(&dir, &main_path, &tmp_path, &apps)?;
    Ok(apps)
}

pub fn export_backup_json(data_dir: &str) -> Result<String, StoreError> {
    let apps = load_all(data_dir)?;
    let doc = BackupDocument {
        schema_version: BACKUP_SCHEMA_VERSION,
        exported_at_epoch_ms: now_epoch_ms(),
        apps,
    };
    Ok(serde_json::to_string_pretty(&doc)?)
}

pub fn import_backup_json(
    data_dir: &str,
    backup_json: &str,
    replace_existing: bool,
) -> Result<ImportSummary, StoreError> {
    let doc: BackupDocument = serde_json::from_str(backup_json)
        .map_err(|e| StoreError::InvalidBackup(e.to_string()))?;
    if doc.schema_version == 0 || doc.schema_version > BACKUP_SCHEMA_VERSION {
        return Err(StoreError::InvalidBackup(format!(
            "不支持的备份版本 schemaVersion={}",
            doc.schema_version
        )));
    }

    let total_in_backup = doc.apps.len();
    let mut sanitized: Vec<TrackedApp> = Vec::with_capacity(doc.apps.len());
    let mut seen_pkgs = HashSet::new();
    let mut skipped_count = 0usize;

    for mut app in doc.apps {
        app.package_name = app.package_name.trim().to_string();
        if app.package_name.is_empty() || !seen_pkgs.insert(app.package_name.clone()) {
            skipped_count += 1;
            continue;
        }
        match normalize_url(&app.custom_url) {
            Ok(norm) => app.custom_url = norm,
            Err(_) => {
                skipped_count += 1;
                continue;
            }
        }
        app.custom_label = app.custom_label.trim().to_string();
        app.note = app.note.trim().to_string();
        if app.added_at_epoch_ms <= 0 {
            app.added_at_epoch_ms = now_epoch_ms();
        }
        sanitized.push(app);
    }

    let _guard = lock_store();
    let (dir, main_path, tmp_path) = store_paths(data_dir)?;
    let mut current = if replace_existing {
        Vec::new()
    } else {
        read_locked(&main_path)?
    };

    let mut added_count = 0usize;
    let mut updated_count = 0usize;

    for incoming in sanitized {
        if let Some(existing) = current
            .iter_mut()
            .find(|a| a.package_name == incoming.package_name)
        {
            let url_changed = existing.custom_url != incoming.custom_url;
            existing.custom_url = incoming.custom_url;
            existing.custom_label = incoming.custom_label;
            existing.note = incoming.note;
            existing.pinned = incoming.pinned;
            if url_changed {
                existing.last_remote_version = None;
                existing.last_remote_url = None;
                existing.last_checked_at_epoch_ms = None;
                existing.last_check_error = None;
            }
            updated_count += 1;
        } else {
            current.push(incoming);
            added_count += 1;
        }
    }

    write_locked(&dir, &main_path, &tmp_path, &current)?;
    Ok(ImportSummary {
        total_in_backup,
        added_count,
        updated_count,
        skipped_count,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_dir(name: &str) -> String {
        let dir = std::env::temp_dir().join(format!(
            "verdeck_store_test_{}_{}_{}",
            name,
            std::process::id(),
            now_epoch_ms()
        ));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        dir.to_string_lossy().into_owned()
    }

    #[test]
    fn crud_pin_move_and_restore_roundtrip() {
        let dir = temp_dir("crud");
        assert!(load_all(&dir).unwrap().is_empty());

        let a1 = upsert_app(
            &dir,
            AppUpsertRequest {
                package_name: "app.one".into(),
                custom_url: "github.com/a/one".into(),
                custom_label: "".into(),
                note: "first".into(),
                pinned: false,
            },
        )
        .unwrap();
        assert_eq!(a1.custom_url, "https://github.com/a/one");

        upsert_app(
            &dir,
            AppUpsertRequest {
                package_name: "app.two".into(),
                custom_url: "https://example.com".into(),
                custom_label: "Two".into(),
                note: "".into(),
                pinned: false,
            },
        )
        .unwrap();

        assert!(move_app(&dir, "app.two", true).unwrap());
        let list = load_all(&dir).unwrap();
        let two = list.iter().find(|a| a.package_name == "app.two").unwrap();
        let one = list.iter().find(|a| a.package_name == "app.one").unwrap();
        assert!(two.sort_order < one.sort_order);

        let pinned = toggle_pin(&dir, "app.one").unwrap();
        assert!(pinned.pinned);

        let removed = remove_app(&dir, "app.one").unwrap();
        assert_eq!(load_all(&dir).unwrap().len(), 1);

        restore_app(&dir, removed).unwrap();
        assert_eq!(load_all(&dir).unwrap().len(), 2);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn export_and_import_backup_handles_merge_and_replace() {
        let dir1 = temp_dir("backup1");
        let dir2 = temp_dir("backup2");

        upsert_app(
            &dir1,
            AppUpsertRequest {
                package_name: "org.mihon".into(),
                custom_url: "https://github.com/mihonapp/mihon".into(),
                custom_label: "Mihon".into(),
                note: "漫画".into(),
                pinned: true,
            },
        )
        .unwrap();

        let exported = export_backup_json(&dir1).unwrap();

        upsert_app(
            &dir2,
            AppUpsertRequest {
                package_name: "org.existing".into(),
                custom_url: "https://example.org".into(),
                custom_label: "".into(),
                note: "".into(),
                pinned: false,
            },
        )
        .unwrap();

        let summary_merge = import_backup_json(&dir2, &exported, false).unwrap();
        assert_eq!(summary_merge.added_count, 1);
        assert_eq!(load_all(&dir2).unwrap().len(), 2);

        let summary_replace = import_backup_json(&dir2, &exported, true).unwrap();
        assert_eq!(summary_replace.added_count, 1);
        assert_eq!(load_all(&dir2).unwrap().len(), 1);

        let _ = fs::remove_dir_all(&dir1);
        let _ = fs::remove_dir_all(&dir2);
    }

    #[test]
    fn changing_url_clears_cached_remote_version() {
        let dir = temp_dir("url_reset");
        upsert_app(
            &dir,
            AppUpsertRequest {
                package_name: "org.tool".into(),
                custom_url: "https://github.com/a/b".into(),
                custom_label: "".into(),
                note: "".into(),
                pinned: false,
            },
        )
        .unwrap();

        let mut urls = HashMap::new();
        urls.insert("org.tool".into(), "https://github.com/a/b".into());
        apply_check_results(
            &dir,
            &urls,
            &[UpdateCheckItemResult {
                package_name: "org.tool".into(),
                success: true,
                latest_version: Some("v2.0.0".into()),
                release_url: Some("https://github.com/a/b/releases/tag/v2.0.0".into()),
                error: None,
            }],
            123456,
        )
        .unwrap();

        let updated = upsert_app(
            &dir,
            AppUpsertRequest {
                package_name: "org.tool".into(),
                custom_url: "https://example.com/dl".into(),
                custom_label: "".into(),
                note: "".into(),
                pinned: false,
            },
        )
        .unwrap();
        assert!(updated.last_remote_version.is_none());
        assert!(updated.last_remote_url.is_none());

        let _ = fs::remove_dir_all(&dir);
    }
}
