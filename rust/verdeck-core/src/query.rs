use std::cmp::Ordering;
use std::collections::HashMap;

use crate::model::{
    InstalledAppSnapshot, MergedAppItem, SortMode, TrackedApp, VersionStatus,
};
use crate::url_source::detect_update_source;
use crate::version::{compare_versions, VersionComparison};

pub fn build_shelf_items(
    tracked: &[TrackedApp],
    installed: &[InstalledAppSnapshot],
    search_query: &str,
    sort_mode: SortMode,
) -> Vec<MergedAppItem> {
    let installed_map: HashMap<&str, &InstalledAppSnapshot> = installed
        .iter()
        .map(|s| (s.package_name.as_str(), s))
        .collect();

    let query_lower = search_query.trim().to_ascii_lowercase();

    let mut items: Vec<MergedAppItem> = tracked
        .iter()
        .filter_map(|t| {
            let snap_opt = installed_map.get(t.package_name.as_str()).copied();
            let app_name = snap_opt
                .map(|s| s.app_name.trim())
                .filter(|s| !s.is_empty())
                .unwrap_or(t.package_name.as_str())
                .to_string();

            let display_name = if !t.custom_label.trim().is_empty() {
                t.custom_label.trim().to_string()
            } else {
                app_name.clone()
            };

            let update_source = detect_update_source(&t.custom_url);

            let (is_installed, installed_version, installed_version_code, can_launch, is_system_app) =
                match snap_opt {
                    Some(s) => (
                        true,
                        s.version_name.trim().to_string(),
                        Some(s.version_code),
                        s.can_launch,
                        s.is_system_app,
                    ),
                    None => (false, String::new(), None, false, false),
                };

            let version_status = if !is_installed {
                VersionStatus::NotInstalled
            } else if let Some(remote_ver) = t.last_remote_version.as_deref() {
                match compare_versions(&installed_version, remote_ver) {
                    VersionComparison::Older => VersionStatus::UpdateAvailable,
                    VersionComparison::Equal | VersionComparison::Newer => VersionStatus::UpToDate,
                    VersionComparison::Incomparable => {
                        if update_source.supports_auto_check() {
                            VersionStatus::Unknown
                        } else {
                            VersionStatus::ManualOnly
                        }
                    }
                }
            } else if update_source.supports_auto_check() {
                VersionStatus::Unknown
            } else {
                VersionStatus::ManualOnly
            };

            let action_url = if version_status == VersionStatus::UpdateAvailable {
                t.last_remote_url
                    .as_deref()
                    .filter(|u| !u.trim().is_empty())
                    .unwrap_or(&t.custom_url)
                    .to_string()
            } else {
                t.custom_url.clone()
            };

            if !query_lower.is_empty() {
                let matches = display_name.to_ascii_lowercase().contains(&query_lower)
                    || app_name.to_ascii_lowercase().contains(&query_lower)
                    || t.package_name.to_ascii_lowercase().contains(&query_lower)
                    || t.note.to_ascii_lowercase().contains(&query_lower);
                if !matches {
                    return None;
                }
            }

            Some(MergedAppItem {
                package_name: t.package_name.clone(),
                display_name,
                app_name,
                installed_version,
                installed_version_code,
                is_installed,
                can_launch,
                is_system_app,
                custom_url: t.custom_url.clone(),
                custom_label: t.custom_label.clone(),
                note: t.note.clone(),
                pinned: t.pinned,
                sort_order: t.sort_order,
                update_source,
                version_status,
                latest_version: t.last_remote_version.clone(),
                action_url,
                last_checked_at_epoch_ms: t.last_checked_at_epoch_ms,
                last_check_error: t.last_check_error.clone(),
                added_at_epoch_ms: t.added_at_epoch_ms,
                tracked: t.clone(),
            })
        })
        .collect();

    items.sort_by(|a, b| compare_items(a, b, sort_mode));
    items
}

fn compare_items(a: &MergedAppItem, b: &MergedAppItem, sort_mode: SortMode) -> Ordering {
    // Pinned items always remain on top across all sort modes
    b.pinned.cmp(&a.pinned).then_with(|| match sort_mode {
        SortMode::Manual => a
            .sort_order
            .cmp(&b.sort_order)
            .then_with(|| a.added_at_epoch_ms.cmp(&b.added_at_epoch_ms))
            .then_with(|| a.package_name.cmp(&b.package_name)),
        SortMode::UpdatesFirst => status_priority(a.version_status)
            .cmp(&status_priority(b.version_status))
            .then_with(|| a.sort_order.cmp(&b.sort_order))
            .then_with(|| {
                a.display_name
                    .to_ascii_lowercase()
                    .cmp(&b.display_name.to_ascii_lowercase())
            }),
        SortMode::NameAsc => a
            .display_name
            .to_ascii_lowercase()
            .cmp(&b.display_name.to_ascii_lowercase())
            .then_with(|| a.package_name.cmp(&b.package_name)),
    })
}

fn status_priority(status: VersionStatus) -> u8 {
    match status {
        VersionStatus::UpdateAvailable => 0,
        VersionStatus::Unknown => 1,
        VersionStatus::ManualOnly => 2,
        VersionStatus::UpToDate => 3,
        VersionStatus::NotInstalled => 4,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_tracked(pkg: &str, url: &str, remote: Option<&str>, pinned: bool, order: i64) -> TrackedApp {
        TrackedApp {
            package_name: pkg.into(),
            custom_url: url.into(),
            custom_label: "".into(),
            note: "".into(),
            pinned,
            sort_order: order,
            last_remote_version: remote.map(str::to_string),
            last_remote_url: remote.map(|v| format!("{url}/releases/tag/{v}")),
            last_checked_at_epoch_ms: None,
            last_check_error: None,
            added_at_epoch_ms: 1000,
        }
    }

    fn sample_installed(pkg: &str, name: &str, ver: &str) -> InstalledAppSnapshot {
        InstalledAppSnapshot {
            package_name: pkg.into(),
            app_name: name.into(),
            version_name: ver.into(),
            version_code: 100,
            is_system_app: false,
            can_launch: true,
        }
    }

    #[test]
    fn computes_statuses_and_sorts_deterministically() {
        let tracked = vec![
            sample_tracked("a.manual", "https://example.com", None, false, 0),
            sample_tracked("b.update", "https://github.com/o/r", Some("v2.0.0"), false, 1),
            sample_tracked("c.pinned", "https://github.com/o/p", Some("v1.0.0"), true, 0),
            sample_tracked("d.gone", "https://github.com/o/g", Some("v1.0.0"), false, 2),
        ];
        let installed = vec![
            sample_installed("a.manual", "ManualTool", "1.0.0"),
            sample_installed("b.update", "UpdatableApp", "1.5.0"),
            sample_installed("c.pinned", "PinnedApp", "1.0.0"),
        ];

        let manual = build_shelf_items(&tracked, &installed, "", SortMode::Manual);
        assert_eq!(manual[0].package_name, "c.pinned");
        assert_eq!(manual[0].version_status, VersionStatus::UpToDate);
        assert_eq!(manual[2].version_status, VersionStatus::UpdateAvailable);
        assert_eq!(
            manual[2].action_url,
            "https://github.com/o/r/releases/tag/v2.0.0"
        );
        assert_eq!(manual[3].version_status, VersionStatus::NotInstalled);

        let updates_first = build_shelf_items(&tracked, &installed, "", SortMode::UpdatesFirst);
        assert_eq!(updates_first[0].package_name, "c.pinned");
        assert_eq!(updates_first[1].package_name, "b.update");

        let searched = build_shelf_items(&tracked, &installed, "updatable", SortMode::Manual);
        assert_eq!(searched.len(), 1);
        assert_eq!(searched[0].package_name, "b.update");
    }
}
