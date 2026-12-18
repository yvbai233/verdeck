use std::collections::HashMap;
use std::sync::{Arc, OnceLock};
use std::time::Duration;

use reqwest::header::{ACCEPT, LOCATION};
use reqwest::{Client, StatusCode};
use serde::Deserialize;
use tokio::runtime::{Builder as RuntimeBuilder, Runtime};
use tokio::sync::Semaphore;

use crate::model::{
    InstalledAppSnapshot, SortMode, TrackedApp, UpdateCheckBatchResult, UpdateCheckItemResult,
    UpdateSource, VersionStatus,
};
use crate::query::build_shelf_items;
use crate::store::{apply_check_results, load_all, now_epoch_ms};
use crate::url_source::detect_update_source;

const MAX_CONCURRENT_CHECKS: usize = 6;
const REQUEST_TIMEOUT_SECS: u64 = 10;
const USER_AGENT: &str = "VerDeck-Android/1.0";

struct NetClients {
    no_redirect: Client,
    standard: Client,
}

static RUNTIME: OnceLock<Result<Runtime, String>> = OnceLock::new();
static CLIENTS: OnceLock<Result<NetClients, String>> = OnceLock::new();

fn runtime() -> Result<&'static Runtime, String> {
    let res = RUNTIME.get_or_init(|| {
        RuntimeBuilder::new_multi_thread()
            .worker_threads(2)
            .thread_name("verdeck-net")
            .enable_all()
            .build()
            .map_err(|e| format!("网络运行时初始化失败：{e}"))
    });
    res.as_ref().map_err(Clone::clone)
}

fn clients() -> Result<&'static NetClients, String> {
    let res = CLIENTS.get_or_init(|| {
        let timeout = Duration::from_secs(REQUEST_TIMEOUT_SECS);
        let no_redirect = Client::builder()
            .redirect(reqwest::redirect::Policy::none())
            .timeout(timeout)
            .user_agent(USER_AGENT)
            .build()
            .map_err(|e| format!("HTTP 客户端初始化失败：{e}"))?;

        let standard = Client::builder()
            .timeout(timeout)
            .user_agent(USER_AGENT)
            .build()
            .map_err(|e| format!("HTTP 客户端初始化失败：{e}"))?;

        Ok(NetClients {
            no_redirect,
            standard,
        })
    });
    res.as_ref().map_err(Clone::clone)
}

#[derive(Debug, Deserialize)]
struct GitHubReleaseDto {
    tag_name: Option<String>,
    html_url: Option<String>,
}

#[derive(Debug, Deserialize)]
struct GitHubTagDto {
    name: Option<String>,
}

#[derive(Debug, Deserialize)]
struct GitLabLinksDto {
    #[serde(rename = "self")]
    self_url: Option<String>,
}

#[derive(Debug, Deserialize)]
struct GitLabReleaseDto {
    tag_name: Option<String>,
    #[serde(rename = "_links")]
    links: Option<GitLabLinksDto>,
}

#[derive(Debug, Deserialize)]
struct GitLabTagDto {
    name: Option<String>,
}

pub fn check_updates_and_build_shelf(
    data_dir: &str,
    installed: &[InstalledAppSnapshot],
    optional_package_name: Option<&str>,
    search_query: &str,
    sort_mode: SortMode,
) -> Result<UpdateCheckBatchResult, String> {
    let tracked = load_all(data_dir).map_err(|e| e.to_string())?;

    let target_pkg = optional_package_name
        .map(str::trim)
        .filter(|s| !s.is_empty());

    let mut targets: Vec<(TrackedApp, UpdateSource)> = Vec::new();
    let mut checked_urls = HashMap::new();

    for app in &tracked {
        if let Some(pkg) = target_pkg {
            if app.package_name != pkg {
                continue;
            }
        }
        let source = detect_update_source(&app.custom_url);
        if source.supports_auto_check() {
            checked_urls.insert(app.package_name.clone(), app.custom_url.clone());
            targets.push((app.clone(), source));
        }
    }

    let results = if targets.is_empty() {
        Vec::new()
    } else {
        let rt = runtime()?;
        let net = clients()?;
        rt.block_on(run_concurrent_checks(net, targets))
    };

    let checked_at = now_epoch_ms();
    let updated_tracked = if results.is_empty() {
        tracked
    } else {
        apply_check_results(data_dir, &checked_urls, &results, checked_at)
            .map_err(|e| e.to_string())?
    };

    let items = build_shelf_items(&updated_tracked, installed, search_query, sort_mode);

    let success_count = results.iter().filter(|r| r.success).count();
    let failure_count = results.len().saturating_sub(success_count);
    let checked_pkg_set: std::collections::HashSet<&str> =
        results.iter().map(|r| r.package_name.as_str()).collect();
    let updated_count = items
        .iter()
        .filter(|item| {
            checked_pkg_set.contains(item.package_name.as_str())
                && item.version_status == VersionStatus::UpdateAvailable
        })
        .count();

    Ok(UpdateCheckBatchResult {
        checked_count: results.len(),
        success_count,
        failure_count,
        updated_count,
        results,
        items,
    })
}

async fn run_concurrent_checks(
    net: &'static NetClients,
    targets: Vec<(TrackedApp, UpdateSource)>,
) -> Vec<UpdateCheckItemResult> {
    let semaphore = Arc::new(Semaphore::new(MAX_CONCURRENT_CHECKS));
    let mut handles = Vec::with_capacity(targets.len());

    for (app, source) in targets {
        let sem = Arc::clone(&semaphore);
        let handle = tokio::spawn(async move {
            let Ok(_permit) = sem.acquire_owned().await else {
                return UpdateCheckItemResult {
                    package_name: app.package_name,
                    success: false,
                    latest_version: None,
                    release_url: None,
                    error: Some("并发队列已取消".into()),
                };
            };
            check_single_app(net, app, source).await
        });
        handles.push(handle);
    }

    let mut out = Vec::with_capacity(handles.len());
    for handle in handles {
        match handle.await {
            Ok(item) => out.push(item),
            Err(_) => out.push(UpdateCheckItemResult {
                package_name: String::new(),
                success: false,
                latest_version: None,
                release_url: None,
                error: Some("检测任务异常中断".into()),
            }),
        }
    }
    out
}

async fn check_single_app(
    net: &NetClients,
    app: TrackedApp,
    source: UpdateSource,
) -> UpdateCheckItemResult {
    let res = match source {
        UpdateSource::GitHub { owner, repo } => check_github_latest(net, &owner, &repo).await,
        UpdateSource::GitLab { host, project_path } => {
            check_gitlab_latest(net, &host, &project_path).await
        }
        UpdateSource::CustomWeb | UpdateSource::None => {
            Err("该链接为普通网页，不支持自动提取版本号".to_string())
        }
    };

    match res {
        Ok((tag, release_url)) => UpdateCheckItemResult {
            package_name: app.package_name,
            success: true,
            latest_version: Some(tag),
            release_url: Some(release_url),
            error: None,
        },
        Err(err) => UpdateCheckItemResult {
            package_name: app.package_name,
            success: false,
            latest_version: None,
            release_url: None,
            error: Some(err),
        },
    }
}

async fn check_github_latest(
    net: &NetClients,
    owner: &str,
    repo: &str,
) -> Result<(String, String), String> {
    // Fast path: 302 redirect from /releases/latest avoids GitHub API rate limits entirely
    let latest_web_url = format!("https://github.com/{owner}/{repo}/releases/latest");
    if let Ok(resp) = net.no_redirect.get(&latest_web_url).send().await {
        if resp.status().is_redirection() {
            if let Some(loc) = resp.headers().get(LOCATION).and_then(|v| v.to_str().ok()) {
                if let Some(tag) = extract_github_tag_from_location(loc) {
                    let resolved = resolve_github_location_url(owner, repo, loc, &tag);
                    return Ok((tag, resolved));
                }
            }
        }
    }

    // Fallback to GitHub REST API (handles pre-release-only repos and non-redirect cases)
    let api_latest = format!("https://api.github.com/repos/{owner}/{repo}/releases/latest");
    let resp = net
        .standard
        .get(&api_latest)
        .header(ACCEPT, "application/vnd.github+json")
        .send()
        .await
        .map_err(format_reqwest_error)?;

    if resp.status().is_success() {
        let dto: GitHubReleaseDto = resp
            .json()
            .await
            .map_err(|_| "GitHub 返回数据解析失败".to_string())?;
        if let Some(tag) = dto.tag_name.filter(|s| !s.trim().is_empty()) {
            let url = dto
                .html_url
                .filter(|u| !u.trim().is_empty())
                .unwrap_or_else(|| format!("https://github.com/{owner}/{repo}/releases/tag/{tag}"));
            return Ok((tag, url));
        }
    } else if resp.status() == StatusCode::FORBIDDEN || resp.status() == StatusCode::TOO_MANY_REQUESTS
    {
        return Err("GitHub 请求频率受限，请稍后再试".to_string());
    } else if resp.status() != StatusCode::NOT_FOUND {
        return Err(format!("GitHub 返回状态 {}", resp.status().as_u16()));
    }

    // Try /releases?per_page=1 (repos with only pre-releases)
    let api_releases = format!("https://api.github.com/repos/{owner}/{repo}/releases?per_page=1");
    let rel_resp = net
        .standard
        .get(&api_releases)
        .header(ACCEPT, "application/vnd.github+json")
        .send()
        .await
        .map_err(format_reqwest_error)?;

    if rel_resp.status().is_success() {
        let list: Vec<GitHubReleaseDto> = rel_resp
            .json()
            .await
            .map_err(|_| "GitHub Releases 解析失败".to_string())?;
        if let Some(first) = list.into_iter().next() {
            if let Some(tag) = first.tag_name.filter(|s| !s.trim().is_empty()) {
                let url = first
                    .html_url
                    .filter(|u| !u.trim().is_empty())
                    .unwrap_or_else(|| {
                        format!("https://github.com/{owner}/{repo}/releases/tag/{tag}")
                    });
                return Ok((tag, url));
            }
        }
    } else if rel_resp.status() == StatusCode::FORBIDDEN
        || rel_resp.status() == StatusCode::TOO_MANY_REQUESTS
    {
        return Err("GitHub 请求频率受限，请稍后再试".to_string());
    } else if rel_resp.status() == StatusCode::NOT_FOUND {
        return Err("未找到该 GitHub 仓库".to_string());
    }

    // Final fallback: /tags?per_page=1
    let api_tags = format!("https://api.github.com/repos/{owner}/{repo}/tags?per_page=1");
    let tag_resp = net
        .standard
        .get(&api_tags)
        .header(ACCEPT, "application/vnd.github+json")
        .send()
        .await
        .map_err(format_reqwest_error)?;

    if tag_resp.status().is_success() {
        let tags: Vec<GitHubTagDto> = tag_resp
            .json()
            .await
            .map_err(|_| "GitHub Tags 解析失败".to_string())?;
        if let Some(tag) = tags
            .into_iter()
            .next()
            .and_then(|t| t.name)
            .filter(|s| !s.trim().is_empty())
        {
            let url = format!("https://github.com/{owner}/{repo}/releases/tag/{tag}");
            return Ok((tag, url));
        }
        return Err("该 GitHub 仓库暂无 Release 或 Tag".to_string());
    } else if tag_resp.status() == StatusCode::NOT_FOUND {
        return Err("未找到该 GitHub 仓库".to_string());
    } else if tag_resp.status() == StatusCode::FORBIDDEN
        || tag_resp.status() == StatusCode::TOO_MANY_REQUESTS
    {
        return Err("GitHub 请求频率受限，请稍后再试".to_string());
    }

    Err(format!("GitHub 返回状态 {}", tag_resp.status().as_u16()))
}

async fn check_gitlab_latest(
    net: &NetClients,
    host: &str,
    project_path: &str,
) -> Result<(String, String), String> {
    let encoded = percent_encode_component(project_path);
    let api_url = format!("https://{host}/api/v4/projects/{encoded}/releases?per_page=1");

    let resp = net
        .standard
        .get(&api_url)
        .send()
        .await
        .map_err(format_reqwest_error)?;

    if resp.status().is_success() {
        let releases: Vec<GitLabReleaseDto> = resp
            .json()
            .await
            .map_err(|_| "GitLab 返回数据解析失败".to_string())?;
        if let Some(first) = releases.into_iter().next() {
            if let Some(tag) = first.tag_name.filter(|s| !s.trim().is_empty()) {
                let url = first
                    .links
                    .and_then(|l| l.self_url)
                    .filter(|u| !u.trim().is_empty())
                    .unwrap_or_else(|| format!("https://{host}/{project_path}/-/releases/{tag}"));
                return Ok((tag, url));
            }
        }
    } else if resp.status() == StatusCode::NOT_FOUND {
        return Err("未找到该 GitLab 项目".to_string());
    } else if resp.status() == StatusCode::TOO_MANY_REQUESTS {
        return Err("GitLab 请求频率受限，请稍后再试".to_string());
    } else {
        return Err(format!("GitLab 返回状态 {}", resp.status().as_u16()));
    }

    // Fallback to GitLab repository tags
    let tags_url = format!("https://{host}/api/v4/projects/{encoded}/repository/tags?per_page=1");
    let tag_resp = net
        .standard
        .get(&tags_url)
        .send()
        .await
        .map_err(format_reqwest_error)?;

    if tag_resp.status().is_success() {
        let tags: Vec<GitLabTagDto> = tag_resp
            .json()
            .await
            .map_err(|_| "GitLab Tags 解析失败".to_string())?;
        if let Some(tag) = tags
            .into_iter()
            .next()
            .and_then(|t| t.name)
            .filter(|s| !s.trim().is_empty())
        {
            let url = format!("https://{host}/{project_path}/-/releases/{tag}");
            return Ok((tag, url));
        }
        return Err("该 GitLab 项目暂无发布版本".to_string());
    }

    Err(format!("GitLab 返回状态 {}", tag_resp.status().as_u16()))
}

pub fn extract_github_tag_from_location(location: &str) -> Option<String> {
    let trimmed = location.trim();
    let marker = "/releases/tag/";
    let idx = trimmed.find(marker)?;
    let after = &trimmed[idx + marker.len()..];
    let clean = after.split(['?', '#']).next().unwrap_or("").trim_end_matches('/');
    if clean.is_empty() {
        return None;
    }
    let decoded = percent_decode_path(clean);
    if decoded.trim().is_empty() {
        None
    } else {
        Some(decoded)
    }
}

fn resolve_github_location_url(owner: &str, repo: &str, loc: &str, tag: &str) -> String {
    let trimmed = loc.trim();
    if trimmed.starts_with("https://") || trimmed.starts_with("http://") {
        trimmed.to_string()
    } else if trimmed.starts_with('/') {
        format!("https://github.com{trimmed}")
    } else {
        format!("https://github.com/{owner}/{repo}/releases/tag/{tag}")
    }
}

pub fn percent_encode_component(input: &str) -> String {
    let mut out = String::with_capacity(input.len() * 2);
    for byte in input.bytes() {
        if byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_' | b'.' | b'~') {
            out.push(byte as char);
        } else {
            out.push('%');
            out.push(hex_upper(byte >> 4));
            out.push(hex_upper(byte & 0x0F));
        }
    }
    out
}

fn hex_upper(nibble: u8) -> char {
    match nibble {
        0..=9 => (b'0' + nibble) as char,
        10..=15 => (b'A' + (nibble - 10)) as char,
        _ => '0',
    }
}

pub fn percent_decode_path(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(hi), Some(lo)) = (hex_val(bytes[i + 1]), hex_val(bytes[i + 2])) {
                out.push((hi << 4) | lo);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn hex_val(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

fn format_reqwest_error(err: reqwest::Error) -> String {
    if err.is_timeout() {
        "请求超时，请检查网络或代理".to_string()
    } else if err.is_connect() {
        "无法连接服务器，请检查网络".to_string()
    } else {
        "网络请求失败".to_string()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn extracts_tag_from_github_redirect_location() {
        assert_eq!(
            extract_github_tag_from_location(
                "https://github.com/MetaCubeX/ClashMetaForAndroid/releases/tag/v2.11.5"
            ),
            Some("v2.11.5".to_string())
        );
        assert_eq!(
            extract_github_tag_from_location("/mihonapp/mihon/releases/tag/v0.18.0?ref=1"),
            Some("v0.18.0".to_string())
        );
        assert_eq!(
            extract_github_tag_from_location(
                "https://github.com/foo/bar/releases/tag/v1.0.0%2Bbuild.42"
            ),
            Some("v1.0.0+build.42".to_string())
        );
        assert_eq!(
            extract_github_tag_from_location("https://github.com/foo/bar/releases"),
            None
        );
    }

    #[test]
    fn encodes_gitlab_project_path_properly() {
        assert_eq!(
            percent_encode_component("AuroraOSS/AuroraStore"),
            "AuroraOSS%2FAuroraStore"
        );
        assert_eq!(
            percent_encode_component("group/sub-group/my_app.1"),
            "group%2Fsub-group%2Fmy_app.1"
        );
    }

    #[test]
    fn parses_github_and_gitlab_json_dtos() {
        let gh: GitHubReleaseDto =
            serde_json::from_str(r#"{"tag_name":"v1.2.3","html_url":"https://github.com/a/b/releases/tag/v1.2.3"}"#)
                .unwrap();
        assert_eq!(gh.tag_name.as_deref(), Some("v1.2.3"));

        let gl: Vec<GitLabReleaseDto> = serde_json::from_str(
            r#"[{"tag_name":"v4.6.2","_links":{"self":"https://gitlab.com/AuroraOSS/AuroraStore/-/releases/v4.6.2"}}]"#,
        )
        .unwrap();
        assert_eq!(gl[0].tag_name.as_deref(), Some("v4.6.2"));
        assert_eq!(
            gl[0].links.as_ref().and_then(|l| l.self_url.as_deref()),
            Some("https://gitlab.com/AuroraOSS/AuroraStore/-/releases/v4.6.2")
        );
    }
}
