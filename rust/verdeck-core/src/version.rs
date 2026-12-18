use std::cmp::Ordering;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum VersionComparison {
    Older,
    Equal,
    Newer,
    Incomparable,
}

#[derive(Debug, Clone, PartialEq, Eq)]
enum PreReleaseKind {
    Dev,
    Nightly,
    Canary,
    Alpha,
    Beta,
    Pre,
    Rc,
    Other(String),
}

impl PreReleaseKind {
    fn rank(&self) -> u8 {
        match self {
            PreReleaseKind::Dev => 0,
            PreReleaseKind::Nightly => 1,
            PreReleaseKind::Canary => 2,
            PreReleaseKind::Alpha => 3,
            PreReleaseKind::Beta => 4,
            PreReleaseKind::Pre => 5,
            PreReleaseKind::Rc => 6,
            PreReleaseKind::Other(_) => 7,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
enum SuffixToken {
    Num(u64),
    Tag(PreReleaseKind),
}

#[derive(Debug, Clone, PartialEq, Eq)]
enum PostToken {
    Num(u64),
    Text(String),
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedVersion {
    core: Vec<u64>,
    pre: Vec<SuffixToken>,
    post: Vec<PostToken>,
}

const IGNORED_FLAVORS: &[&str] = &[
    "arm64",
    "arm64_v8a",
    "v8a",
    "armeabi",
    "armeabi_v7a",
    "v7a",
    "x86",
    "x86_64",
    "x64",
    "universal",
    "foss",
    "fdroid",
    "f_droid",
    "github",
    "gitlab",
    "release",
    "stable",
    "android",
    "apk",
    "signed",
    "play",
    "google",
    "libre",
    "full",
    "lite",
    "noarch",
];

/// Strip common release prefixes (`v`, `ver`, `version`, `release-`, `rel-`, `r<digit>`),
/// build metadata (`+...`), and trailing parenthesized build numbers (` (123)`).
pub fn normalize_version_tag(raw: &str) -> String {
    let mut s = raw.trim();

    // Remove trailing parenthesized build numbers / tags such as "1.2.3 (45)"
    if let Some(idx) = s.rfind('(') {
        if s.ends_with(')') && idx > 0 {
            s = s[..idx].trim();
        }
    }

    // Strip +build metadata
    if let Some(idx) = s.find('+') {
        s = s[..idx].trim();
    }

    // Strip common leading prefixes repeatedly (e.g. "release-v1.2.3")
    loop {
        let lower = s.to_ascii_lowercase();
        let next = if lower.starts_with("version") || lower.starts_with("release") {
            s[7..].trim_start_matches(['.', '-', '_', ':', ' '])
        } else if (lower.starts_with("ver") || lower.starts_with("rel"))
            && s.get(3..4)
                .is_some_and(|c| !c.chars().all(|ch| ch.is_ascii_alphabetic()))
        {
            s[3..].trim_start_matches(['.', '-', '_', ':', ' '])
        } else if (lower.starts_with('v') || lower.starts_with('r'))
            && s.as_bytes().get(1).is_some_and(u8::is_ascii_digit)
        {
            &s[1..]
        } else {
            break;
        };

        if next.is_empty() || next == s {
            break;
        }
        s = next;
    }

    s.trim().to_string()
}

pub fn parse_version(raw: &str) -> Option<ParsedVersion> {
    let normalized = normalize_version_tag(raw);
    if normalized.is_empty() {
        return None;
    }

    // Split on first '-' or '_' if any, keeping numeric core on the left when valid
    let (left, right_opt) = match normalized.find(['-', '_']) {
        Some(idx) => {
            let l = &normalized[..idx];
            let r = &normalized[idx + 1..];
            (l, Some(r))
        }
        None => (normalized.as_str(), None),
    };

    let mut core = Vec::new();
    let mut inline_suffix_parts = Vec::new();

    // Parse dot-separated tokens on the left side.
    // Handle compact suffixes like "1.2.3beta1" or "1.2.3a" on the last segment.
    let left_segments: Vec<&str> = left.split('.').filter(|seg| !seg.is_empty()).collect();
    if left_segments.is_empty() {
        return None;
    }

    for (idx, seg) in left_segments.iter().enumerate() {
        if let Ok(num) = seg.parse::<u64>() {
            core.push(num);
        } else if idx + 1 == left_segments.len() {
            // Try splitting leading digits from trailing alpha, e.g. "3rc1" -> 3, "rc1"
            let digit_end = seg.find(|c: char| !c.is_ascii_digit()).unwrap_or(0);
            if digit_end > 0 {
                if let Ok(num) = seg[..digit_end].parse::<u64>() {
                    core.push(num);
                    inline_suffix_parts.push(&seg[digit_end..]);
                } else {
                    return None;
                }
            } else if core.is_empty() {
                return None;
            } else {
                inline_suffix_parts.push(seg);
            }
        } else {
            // Non-numeric token inside core, e.g. "2026-04-12" already split on '-',
            // or something weird like "1.a.2"
            return None;
        }
    }

    if core.is_empty() {
        return None;
    }

    let mut suffix_raw_tokens: Vec<String> = Vec::new();
    for part in inline_suffix_parts {
        if !is_ignored_flavor(part) {
            split_alnum_tokens(part, &mut suffix_raw_tokens);
        }
    }

    let mut pre_tokens = Vec::new();
    let mut post_tokens = Vec::new();

    if let Some(right) = right_opt {
        // Check if right is purely CalVer date pieces when left looks like a year (e.g. "2026-04-12")
        let right_dash_parts: Vec<&str> = right
            .split(['.', '-', '_'])
            .filter(|s| !s.is_empty())
            .collect();
        if core.len() == 1
            && core[0] >= 2000
            && !right_dash_parts.is_empty()
            && right_dash_parts.iter().all(|p| p.chars().all(|c| c.is_ascii_digit()))
        {
            for p in right_dash_parts {
                if let Ok(n) = p.parse::<u64>() {
                    core.push(n);
                }
            }
        } else {
            for dot_or_dash in right.split(['.', '-']).filter(|s| !s.is_empty()) {
                if is_ignored_flavor(dot_or_dash) {
                    continue;
                }
                for sub in dot_or_dash.split('_').filter(|s| !s.is_empty()) {
                    if !is_ignored_flavor(sub) {
                        split_alnum_tokens(sub, &mut suffix_raw_tokens);
                    }
                }
            }
        }
    }

    classify_suffix_tokens(&suffix_raw_tokens, &mut pre_tokens, &mut post_tokens);

    Some(ParsedVersion {
        core,
        pre: pre_tokens,
        post: post_tokens,
    })
}

fn is_ignored_flavor(token: &str) -> bool {
    IGNORED_FLAVORS.contains(&token.to_ascii_lowercase().as_str())
}

fn split_alnum_tokens(input: &str, out: &mut Vec<String>) {
    let mut current = String::new();
    let mut current_is_digit: Option<bool> = None;

    for ch in input.chars() {
        if !ch.is_ascii_alphanumeric() {
            if !current.is_empty() {
                out.push(std::mem::take(&mut current));
                current_is_digit = None;
            }
            continue;
        }
        let is_digit = ch.is_ascii_digit();
        match current_is_digit {
            Some(prev) if prev != is_digit => {
                out.push(std::mem::take(&mut current));
                current.push(ch);
                current_is_digit = Some(is_digit);
            }
            _ => {
                current.push(ch);
                current_is_digit = Some(is_digit);
            }
        }
    }
    if !current.is_empty() {
        out.push(current);
    }
}

fn classify_prerelease_word(lower: &str) -> Option<PreReleaseKind> {
    match lower {
        "dev" | "snapshot" => Some(PreReleaseKind::Dev),
        "nightly" => Some(PreReleaseKind::Nightly),
        "canary" | "exp" | "experimental" => Some(PreReleaseKind::Canary),
        "alpha" | "a" => Some(PreReleaseKind::Alpha),
        "beta" | "b" => Some(PreReleaseKind::Beta),
        "pre" | "preview" | "ea" | "m" => Some(PreReleaseKind::Pre),
        "rc" => Some(PreReleaseKind::Rc),
        _ => None,
    }
}

fn classify_suffix_tokens(
    raw: &[String],
    pre: &mut Vec<SuffixToken>,
    post: &mut Vec<PostToken>,
) {
    // Filter out known build/flavor/ABI markers first (e.g., "arm64", "v8a", "foss", "fdroid")
    let filtered: Vec<&str> = raw
        .iter()
        .map(String::as_str)
        .filter(|tok| !IGNORED_FLAVORS.contains(&tok.to_ascii_lowercase().as_str()))
        .collect();

    if filtered.is_empty() {
        return;
    }

    // If any token is a prerelease marker (or starts with one), treat the suffix chain as prerelease
    let has_prerelease = filtered
        .iter()
        .any(|t| classify_prerelease_word(&t.to_ascii_lowercase()).is_some());

    if has_prerelease {
        for tok in filtered {
            if let Ok(n) = tok.parse::<u64>() {
                pre.push(SuffixToken::Num(n));
            } else {
                let lower = tok.to_ascii_lowercase();
                let kind = classify_prerelease_word(&lower).unwrap_or(PreReleaseKind::Other(lower));
                pre.push(SuffixToken::Tag(kind));
            }
        }
    } else {
        for tok in filtered {
            if let Ok(n) = tok.parse::<u64>() {
                post.push(PostToken::Num(n));
            } else {
                post.push(PostToken::Text(tok.to_ascii_lowercase()));
            }
        }
    }
}

impl Ord for ParsedVersion {
    fn cmp(&self, other: &Self) -> Ordering {
        let max_len = self.core.len().max(other.core.len());
        for i in 0..max_len {
            let a = self.core.get(i).copied().unwrap_or(0);
            let b = other.core.get(i).copied().unwrap_or(0);
            match a.cmp(&b) {
                Ordering::Equal => continue,
                non_eq => return non_eq,
            }
        }

        // Core is numerically equal; compare pre-release (absence of pre-release > presence)
        match (self.pre.is_empty(), other.pre.is_empty()) {
            (true, false) => return Ordering::Greater,
            (false, true) => return Ordering::Less,
            (false, false) => {
                let ord = compare_pre_tokens(&self.pre, &other.pre);
                if ord != Ordering::Equal {
                    return ord;
                }
            }
            (true, true) => {}
        }

        // Compare post-release markers (presence > absence, e.g. 1.2.3-hotfix1 > 1.2.3)
        match (self.post.is_empty(), other.post.is_empty()) {
            (false, true) => Ordering::Greater,
            (true, false) => Ordering::Less,
            (true, true) => Ordering::Equal,
            (false, false) => compare_post_tokens(&self.post, &other.post),
        }
    }
}

impl PartialOrd for ParsedVersion {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

fn compare_pre_tokens(a: &[SuffixToken], b: &[SuffixToken]) -> Ordering {
    let min_len = a.len().min(b.len());
    for i in 0..min_len {
        let ord = match (&a[i], &b[i]) {
            (SuffixToken::Num(x), SuffixToken::Num(y)) => x.cmp(y),
            (SuffixToken::Tag(x), SuffixToken::Tag(y)) => match x.rank().cmp(&y.rank()) {
                Ordering::Equal => match (x, y) {
                    (PreReleaseKind::Other(sx), PreReleaseKind::Other(sy)) => sx.cmp(sy),
                    _ => Ordering::Equal,
                },
                non_eq => non_eq,
            },
            (SuffixToken::Num(_), SuffixToken::Tag(_)) => Ordering::Less,
            (SuffixToken::Tag(_), SuffixToken::Num(_)) => Ordering::Greater,
        };
        if ord != Ordering::Equal {
            return ord;
        }
    }
    a.len().cmp(&b.len())
}

fn compare_post_tokens(a: &[PostToken], b: &[PostToken]) -> Ordering {
    let min_len = a.len().min(b.len());
    for i in 0..min_len {
        let ord = match (&a[i], &b[i]) {
            (PostToken::Num(x), PostToken::Num(y)) => x.cmp(y),
            (PostToken::Text(x), PostToken::Text(y)) => x.cmp(y),
            (PostToken::Num(_), PostToken::Text(_)) => Ordering::Greater,
            (PostToken::Text(_), PostToken::Num(_)) => Ordering::Less,
        };
        if ord != Ordering::Equal {
            return ord;
        }
    }
    a.len().cmp(&b.len())
}

/// Compare `installed` against `remote`.
/// Returns `VersionComparison::Older` when `installed < remote` (i.e. an update is available).
pub fn compare_versions(installed: &str, remote: &str) -> VersionComparison {
    let inst_norm = normalize_version_tag(installed);
    let rem_norm = normalize_version_tag(remote);

    if inst_norm.is_empty() || rem_norm.is_empty() {
        return VersionComparison::Incomparable;
    }

    if inst_norm.eq_ignore_ascii_case(&rem_norm) {
        return VersionComparison::Equal;
    }

    match (parse_version(installed), parse_version(remote)) {
        (Some(a), Some(b)) => match a.cmp(&b) {
            Ordering::Less => VersionComparison::Older,
            Ordering::Equal => VersionComparison::Equal,
            Ordering::Greater => VersionComparison::Newer,
        },
        _ => VersionComparison::Incomparable,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalizes_prefixes_and_build_metadata() {
        assert_eq!(normalize_version_tag("v2.11.4"), "2.11.4");
        assert_eq!(normalize_version_tag("V0.18.0"), "0.18.0");
        assert_eq!(normalize_version_tag("release-1.5.2"), "1.5.2");
        assert_eq!(normalize_version_tag("ver 3.0.1"), "3.0.1");
        assert_eq!(normalize_version_tag("r1234"), "1234");
        assert_eq!(normalize_version_tag("1.16.1 (161)"), "1.16.1");
        assert_eq!(normalize_version_tag("2.4.0+20260401"), "2.4.0");
    }

    #[test]
    fn compares_semver_and_prefixes() {
        assert_eq!(compare_versions("2.11.4", "v2.12.0"), VersionComparison::Older);
        assert_eq!(compare_versions("v2.11.4", "2.11.4"), VersionComparison::Equal);
        assert_eq!(compare_versions("2.12.0", "v2.11.9"), VersionComparison::Newer);
        assert_eq!(compare_versions("1.9.0", "1.10.0"), VersionComparison::Older);
        assert_eq!(compare_versions("1.2", "1.2.0"), VersionComparison::Equal);
        assert_eq!(compare_versions("1.2.0", "1.2.0.1"), VersionComparison::Older);
        assert_eq!(compare_versions("0.18.0", "v0.18.0"), VersionComparison::Equal);
    }

    #[test]
    fn compares_calver_and_leading_zeros() {
        assert_eq!(compare_versions("2026.04.05", "2026.4.5"), VersionComparison::Equal);
        assert_eq!(compare_versions("2026.04.5", "2026.04.12"), VersionComparison::Older);
        assert_eq!(compare_versions("2026-04-05", "2026.04.12"), VersionComparison::Older);
        assert_eq!(compare_versions("2026.10.1", "2026.9.30"), VersionComparison::Newer);
    }

    #[test]
    fn compares_prereleases_accurately() {
        assert_eq!(compare_versions("1.2.3-alpha.1", "1.2.3-alpha.2"), VersionComparison::Older);
        assert_eq!(compare_versions("1.2.3-alpha.9", "1.2.3-beta.1"), VersionComparison::Older);
        assert_eq!(compare_versions("1.2.3-beta.2", "1.2.3-rc.1"), VersionComparison::Older);
        assert_eq!(compare_versions("1.2.3-rc.1", "1.2.3"), VersionComparison::Older);
        assert_eq!(compare_versions("1.2.3", "1.2.3-rc.1"), VersionComparison::Newer);
        assert_eq!(compare_versions("1.2.3beta1", "1.2.3beta2"), VersionComparison::Older);
        assert_eq!(compare_versions("1.2.3a", "1.2.3b"), VersionComparison::Older);
        assert_eq!(compare_versions("1.2.3-dev.10", "1.2.3-nightly.1"), VersionComparison::Older);
        assert_eq!(compare_versions("1.2.3-nightly.1", "1.2.3-canary.1"), VersionComparison::Older);
    }

    #[test]
    fn handles_flavors_build_codes_and_post_tags() {
        assert_eq!(compare_versions("1.16.1 (45)", "v1.16.1"), VersionComparison::Equal);
        assert_eq!(compare_versions("1.16.1-foss", "v1.16.1"), VersionComparison::Equal);
        assert_eq!(compare_versions("2.11.4-arm64-v8a", "v2.11.4"), VersionComparison::Equal);
        assert_eq!(compare_versions("2.11.4-x86_64", "v2.11.4"), VersionComparison::Equal);
        assert_eq!(compare_versions("1.2.3-arm64-beta.1", "1.2.3"), VersionComparison::Older);
        assert_eq!(compare_versions("1.2.3-r1", "1.2.3-r2"), VersionComparison::Older);
        assert_eq!(compare_versions("1.2.3+build1", "1.2.3+build99"), VersionComparison::Equal);
        assert_eq!(compare_versions("1.2.3", "1.2.3-hotfix.1"), VersionComparison::Older);
        assert_eq!(compare_versions("1.2.3-hotfix.1", "1.2.3-hotfix.2"), VersionComparison::Older);
    }

    #[test]
    fn handles_revision_numbers_and_incomparable_strings() {
        assert_eq!(compare_versions("r1234", "r1235"), VersionComparison::Older);
        assert_eq!(compare_versions("1234", "r1234"), VersionComparison::Equal);
        assert_eq!(compare_versions("20260401", "20260410"), VersionComparison::Older);
        assert_eq!(compare_versions("", "1.0.0"), VersionComparison::Incomparable);
        assert_eq!(compare_versions("nightly", "v1.0.0"), VersionComparison::Incomparable);
        assert_eq!(compare_versions("rolling", "rolling"), VersionComparison::Equal);
    }
}
