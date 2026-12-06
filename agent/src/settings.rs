//! PC-only settings (%LOCALAPPDATA%\PocketDeck\settings.json). The phone can't change these:
//! they decide what the phone is allowed to do (approve Claude Code permissions, call the API).

use crate::{crypto, devices};
use serde::{Deserialize, Serialize};
use std::sync::Mutex;

#[derive(Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    /// Claude Code sessions on the phone (hooks are accepted only when on). Off by default.
    pub claude_sessions: bool,
    /// Allow / Deny from the phone for permission prompts (needs claude_sessions).
    pub claude_approve: bool,
    /// Seconds to wait for the phone before Claude Code shows its own prompt on the PC.
    pub approve_timeout: u64,
    /// Send permission prompts to the phone only after this many seconds without keyboard/mouse input.
    pub approve_away_secs: u64,
    /// Send permission prompts to the phone even while someone is at the PC.
    pub approve_always: bool,
    /// Bearer token for POST /api/notify from other machines (port 47800, Wi-Fi access on).
    pub api_token: String,
    /// Wake the phone screen and open the desk when it is plugged in over USB.
    pub usb_wake: bool,
    /// Last update check (unix seconds) and the newest version seen.
    pub update_checked: u64,
    pub update_seen: String,
    pub update_check: bool,
    /// The first-run wizard was shown.
    pub welcomed: bool,
}

impl Default for Settings {
    fn default() -> Self {
        Settings {
            claude_sessions: false,
            claude_approve: true,
            approve_timeout: 45,
            approve_away_secs: 120,
            approve_always: false,
            api_token: String::new(),
            usb_wake: true,
            update_checked: 0,
            update_seen: String::new(),
            update_check: true,
            welcomed: false,
        }
    }
}

static S: Mutex<Option<Settings>> = Mutex::new(None);

fn path() -> std::path::PathBuf {
    devices::data_dir().join("settings.json")
}

pub fn get() -> Settings {
    let mut g = S.lock().unwrap();
    if g.is_none() {
        let mut s: Settings = std::fs::read_to_string(path()).ok().and_then(|t| serde_json::from_str(&t).ok()).unwrap_or_default();
        if s.api_token.len() != 32 {
            s.api_token = crypto::hex(&crypto::random(16));
            write(&s);
        }
        s.approve_timeout = s.approve_timeout.clamp(10, 300);
        *g = Some(s);
    }
    g.clone().unwrap()
}

fn write(s: &Settings) {
    let p = path();
    let existed = p.exists();
    if let Ok(t) = serde_json::to_string_pretty(s) {
        if std::fs::write(&p, t).is_ok() && !existed {
            devices::restrict_to_user(&p);
        }
    }
}

pub fn update(f: impl FnOnce(&mut Settings)) {
    let mut s = get();
    f(&mut s);
    write(&s);
    *S.lock().unwrap() = Some(s);
}
