use thiserror::Error;
use url::Url;

use crate::model::UpdateSource;

#[derive(Debug, Error, PartialEq, Eq)]
pub enum UrlError {
    #[error("网址格式无效，请检查是否包含合法域名")]
    InvalidFormat,
    #[error("仅支持 http 或 https 协议的更新网址")]
    UnsupportedScheme,
    #[error("网址缺少有效主机名")]
    MissingHost,
}

const GITHUB_RESERVED_OWNERS: &[&str] = &[
    "explore",
    "settings",
    "notifications",
    "topics",
    "trending",
    "collections",
    "events",
    "sponsors",
    "login",
    "signup",
    "join",
    "features",
    "pricing",
    "enterprise",
    "orgs",
    "users",
    "apps",
    "marketplace",
    "search",
    "about",
];

const GITLAB_RESERVED_PREFIXES: &[&str] = &[
    "explore",
    "dashboard",
    "admin",
    "users",
    "groups",
    "help",
    "search",
    "snippets",
    "projects",
    "-",
];

/// Normalize user-supplied update URLs.
/// Empty or whitespace-only returns `Ok("")` so users can track apps without a URL initially.
pub fn normalize_url(raw: &str) -> Result<String, UrlError> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Ok(String::new());
    }

    let candidate = if let Some(idx) = trimmed.find("://") {
        let scheme = &trimmed[..idx];
        if !scheme.eq_ignore_ascii_case("http") && !scheme.eq_ignore_ascii_case("https") {
            return Err(UrlError::UnsupportedScheme);
        }
        trimmed.to_string()
    } else if has_disallowed_colon_scheme(trimmed) {
        return Err(UrlError::UnsupportedScheme);
    } else {
        format!("https://{trimmed}")
    };

    let parsed = Url::parse(&candidate).map_err(|_| UrlError::InvalidFormat)?;
    match parsed.scheme() {
        "http" | "https" => {}
        _ => return Err(UrlError::UnsupportedScheme),
    }

    let host = parsed.host_str().ok_or(UrlError::MissingHost)?;
    if host.trim().is_empty() || (!host.contains('.') && !host.eq_ignore_ascii_case("localhost")) {
        return Err(UrlError::MissingHost);
    }

    Ok(parsed.to_string())
}

fn has_disallowed_colon_scheme(raw: &str) -> bool {
    if let Some(colon_idx) = raw.find(':') {
        let before = &raw[..colon_idx];
        // Allow host:port like "example.com:8080/app"
        let looks_like_scheme = !before.is_empty()
            && before
                .chars()
                .all(|c| c.is_ascii_alphanumeric() || matches!(c, '+' | '-' | '.'))
            && !before.contains('.');
        if looks_like_scheme {
            return !before.eq_ignore_ascii_case("http") && !before.eq_ignore_ascii_case("https");
        }
    }
    false
}

/// Detect whether a URL points to a GitHub or GitLab repository/releases page,
/// or a generic custom website.
pub fn detect_update_source(raw_or_normalized: &str) -> UpdateSource {
    let trimmed = raw_or_normalized.trim();
    if trimmed.is_empty() {
        return UpdateSource::None;
    }

    let Ok(normalized) = normalize_url(trimmed) else {
        return UpdateSource::CustomWeb;
    };
    if normalized.is_empty() {
        return UpdateSource::None;
    }

    let Ok(parsed) = Url::parse(&normalized) else {
        return UpdateSource::CustomWeb;
    };

    let Some(host) = parsed.host_str() else {
        return UpdateSource::CustomWeb;
    };
    let host_lower = host.to_ascii_lowercase();

    let segments: Vec<&str> = parsed
        .path_segments()
        .map(|s| s.filter(|seg| !seg.is_empty()).collect())
        .unwrap_or_default();

    if host_lower == "github.com" || host_lower == "www.github.com" {
        if segments.len() >= 2 {
            let owner = segments[0];
            let repo_raw = segments[1];
            let repo = repo_raw.strip_suffix(".git").unwrap_or(repo_raw);
            if !owner.is_empty()
                && !repo.is_empty()
                && !GITHUB_RESERVED_OWNERS.contains(&owner.to_ascii_lowercase().as_str())
                && is_valid_repo_component(owner)
                && is_valid_repo_component(repo)
            {
                return UpdateSource::GitHub {
                    owner: owner.to_string(),
                    repo: repo.to_string(),
                };
            }
        }
        return UpdateSource::CustomWeb;
    }

    if host_lower == "gitlab.com" || host_lower == "www.gitlab.com" {
        if segments.len() >= 2 {
            let first_lower = segments[0].to_ascii_lowercase();
            if !GITLAB_RESERVED_PREFIXES.contains(&first_lower.as_str()) {
                // Stop before "/-/" GitLab internal route separator
                let cut = segments.iter().position(|&s| s == "-").unwrap_or(segments.len());
                if cut >= 2 {
                    let mut project_parts: Vec<String> = segments[..cut]
                        .iter()
                        .map(|s| s.to_string())
                        .collect();
                    if let Some(last) = project_parts.last_mut() {
                        if let Some(stripped) = last.strip_suffix(".git") {
                            *last = stripped.to_string();
                        }
                    }
                    if project_parts.iter().all(|p| !p.is_empty() && is_valid_repo_component(p)) {
                        return UpdateSource::GitLab {
                            host: "gitlab.com".to_string(),
                            project_path: project_parts.join("/"),
                        };
                    }
                }
            }
        }
        return UpdateSource::CustomWeb;
    }

    UpdateSource::CustomWeb
}

fn is_valid_repo_component(part: &str) -> bool {
    part != "."
        && part != ".."
        && part
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '-' | '_' | '.'))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalizes_valid_and_missing_scheme_urls() {
        assert_eq!(normalize_url("   ").unwrap(), "");
        assert_eq!(
            normalize_url("github.com/MetaCubeX/ClashMetaForAndroid").unwrap(),
            "https://github.com/MetaCubeX/ClashMetaForAndroid"
        );
        assert_eq!(
            normalize_url("https://mihon.app/download/").unwrap(),
            "https://mihon.app/download/"
        );
        assert_eq!(
            normalize_url("http://192.168.1.2:8080/apk").unwrap(),
            "http://192.168.1.2:8080/apk"
        );
    }

    #[test]
    fn rejects_dangerous_schemes_and_invalid_hosts() {
        assert_eq!(
            normalize_url("javascript:alert(1)"),
            Err(UrlError::UnsupportedScheme)
        );
        assert_eq!(
            normalize_url("file:///etc/passwd"),
            Err(UrlError::UnsupportedScheme)
        );
        assert_eq!(
            normalize_url("intent://scan/#Intent"),
            Err(UrlError::UnsupportedScheme)
        );
        assert_eq!(normalize_url("not-a-host"), Err(UrlError::MissingHost));
    }

    #[test]
    fn detects_github_sources() {
        assert_eq!(
            detect_update_source("https://github.com/mihonapp/mihon"),
            UpdateSource::GitHub {
                owner: "mihonapp".into(),
                repo: "mihon".into(),
            }
        );
        assert_eq!(
            detect_update_source("github.com/localsend/localsend/releases/latest"),
            UpdateSource::GitHub {
                owner: "localsend".into(),
                repo: "localsend".into(),
            }
        );
        assert_eq!(
            detect_update_source("https://github.com/owner/repo.git"),
            UpdateSource::GitHub {
                owner: "owner".into(),
                repo: "repo".into(),
            }
        );
        assert_eq!(
            detect_update_source("https://github.com/explore/topics"),
            UpdateSource::CustomWeb
        );
    }

    #[test]
    fn detects_gitlab_and_custom_sources() {
        assert_eq!(
            detect_update_source("https://gitlab.com/AuroraOSS/AuroraStore/-/releases"),
            UpdateSource::GitLab {
                host: "gitlab.com".into(),
                project_path: "AuroraOSS/AuroraStore".into(),
            }
        );
        assert_eq!(
            detect_update_source("https://gitlab.com/group/sub/tool.git"),
            UpdateSource::GitLab {
                host: "gitlab.com".into(),
                project_path: "group/sub/tool".into(),
            }
        );
        assert_eq!(
            detect_update_source("https://localsend.org/download"),
            UpdateSource::CustomWeb
        );
        assert_eq!(detect_update_source(""), UpdateSource::None);
    }
}
