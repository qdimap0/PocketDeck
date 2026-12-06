//! Update check: once a day asks GitHub Releases for the latest version of this app and, when it
//! is newer, shows a tray notification and a menu item that opens the release page. Nothing is
//! downloaded or installed. The repository comes from the build (`UPDATE_REPO`, set by CI to the
//! repository that built the exe); a local build without it never checks.

use crate::{settings, tr, tray};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

pub const REPO: Option<&str> = option_env!("UPDATE_REPO");
const DAY: u64 = 24 * 3600;

/// (version, release page) of a newer release, for the tray menu.
pub static AVAILABLE: Mutex<Option<(String, String)>> = Mutex::new(None);

fn now() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0)
}

/// "v1.2.3" / "1.2.3" -> [1, 2, 3]
fn parse(v: &str) -> Vec<u64> {
    v.trim().trim_start_matches(['v', 'V']).split(['.', '-', '+']).take(3).map(|p| p.parse().unwrap_or(0)).collect()
}

pub fn newer(remote: &str, local: &str) -> bool {
    parse(remote) > parse(local)
}

fn latest(repo: &str) -> Option<(String, String)> {
    let tls = native_tls::TlsConnector::new().ok()?;
    let agent = ureq::AgentBuilder::new().tls_connector(Arc::new(tls)).timeout(Duration::from_secs(20)).build();
    let body = agent
        .get(&format!("https://api.github.com/repos/{repo}/releases/latest"))
        .set("Accept", "application/vnd.github+json")
        .set("User-Agent", "pocketdeck-agent-update-check")
        .call()
        .ok()?
        .into_string()
        .ok()?;
    let v: serde_json::Value = serde_json::from_str(&body).ok()?;
    Some((v["tag_name"].as_str()?.to_string(), v["html_url"].as_str()?.to_string()))
}

pub fn thread() {
    let Some(repo) = REPO else { return };
    std::thread::sleep(Duration::from_secs(90));
    loop {
        let s = settings::get();
        if s.update_check && now().saturating_sub(s.update_checked) >= DAY {
            if let Some((tag, url)) = latest(repo) {
                settings::update(|s| s.update_checked = now());
                if newer(&tag, env!("CARGO_PKG_VERSION")) {
                    *AVAILABLE.lock().unwrap() = Some((tag.clone(), url));
                    if settings::get().update_seen != tag {
                        settings::update(|s| s.update_seen = tag.clone());
                        tray::balloon(
                            tr!("Доступно обновление", "Update available"),
                            &format!("{} {tag}. {}", tr!("Новая версия", "New version"), tr!("Открой меню в трее, чтобы перейти к загрузке.", "Open the tray menu to download it.")),
                        );
                    }
                }
            }
        }
        std::thread::sleep(Duration::from_secs(3600));
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn version_order() {
        assert!(super::newer("v1.0.1", "1.0.0"));
        assert!(super::newer("v1.10.0", "1.9.9"));
        assert!(!super::newer("v1.0.0", "1.0.0"));
        assert!(!super::newer("v0.9.0", "1.0.0"));
    }
}
