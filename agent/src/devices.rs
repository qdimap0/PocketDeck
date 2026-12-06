//! Paired phones and pairing sessions.
//!
//! Auth is challenge-response: the agent sends a random nonce, the phone answers with
//! HMAC-SHA256(token, nonce), so the token never travels over Wi-Fi after pairing.
//! QR pairing derives the token on both sides from the one-time key (never transmitted);
//! code pairing (6 digits typed by hand) sends the token once.
//! Tokens are stored DPAPI-encrypted in %LOCALAPPDATA%\PocketDeck\devices.bin, ACL = current user.

use crate::{crypto, util};
use serde::{Deserialize, Serialize};
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};

const PAIR_TTL: Duration = Duration::from_secs(300);
const MAX_CODE_ATTEMPTS: u32 = 5;

#[derive(Serialize, Deserialize, Clone)]
pub struct Device {
    pub id: String,
    pub name: String,
    token: String,
    pub paired_at: String,
}

pub struct PairSession {
    pub key: Vec<u8>,
    pub code: String,
    pub expires: Instant,
    attempts: u32,
    pub paired_name: Option<String>,
}

static DEVICES: Mutex<Vec<Device>> = Mutex::new(Vec::new());
static SESSION: Mutex<Option<PairSession>> = Mutex::new(None);
/// Bumped on every revoke: open connections re-check that their device still exists.
pub static VERSION: AtomicU64 = AtomicU64::new(0);

pub fn data_dir() -> PathBuf {
    let base = std::env::var("LOCALAPPDATA").map(PathBuf::from).unwrap_or_else(|_| util::exe_dir());
    let d = base.join("PocketDeck");
    // Versions before the rename kept everything in %LOCALAPPDATA%\BatteryWidget: move it once.
    let old = base.join("BatteryWidget");
    if !d.exists() && old.is_dir() {
        let _ = std::fs::rename(&old, &d);
    }
    let _ = std::fs::create_dir_all(&d);
    d
}

/// Removes inherited permissions: only the current user may read/write the file.
pub fn restrict_to_user(path: &std::path::Path) {
    use std::os::windows::process::CommandExt;
    let user = std::env::var("USERNAME").unwrap_or_default();
    if user.is_empty() {
        return;
    }
    let _ = std::process::Command::new("icacls")
        .arg(path)
        .args(["/inheritance:r", "/grant:r", &format!("{user}:F"), "/q"])
        .creation_flags(0x0800_0000)
        .status();
}

fn file() -> PathBuf {
    data_dir().join("devices.bin")
}

pub fn load() {
    let list = std::fs::read(file())
        .ok()
        .and_then(|b| crypto::unprotect(&b))
        .and_then(|b| serde_json::from_slice::<Vec<Device>>(&b).ok())
        .unwrap_or_default();
    *DEVICES.lock().unwrap() = list;
}

fn save(list: &[Device]) {
    let Ok(json) = serde_json::to_vec(list) else { return };
    let Some(enc) = crypto::protect(&json) else { return };
    let path = file();
    let existed = path.exists();
    if std::fs::write(&path, enc).is_ok() && !existed {
        restrict_to_user(&path);
    }
}

pub fn list() -> Vec<(String, String)> {
    DEVICES.lock().unwrap().iter().map(|d| (d.id.clone(), d.name.clone())).collect()
}

pub fn exists(id: &str) -> bool {
    DEVICES.lock().unwrap().iter().any(|d| d.id == id)
}

pub fn revoke(id: &str) {
    let mut l = DEVICES.lock().unwrap();
    l.retain(|d| d.id != id);
    save(&l);
    VERSION.fetch_add(1, Ordering::Relaxed);
}

/// Stable random id of this PC (lets the phone recognise it on any address).
pub fn agent_id() -> String {
    let p = data_dir().join("agent.id");
    if let Ok(s) = std::fs::read_to_string(&p) {
        if s.trim().len() == 16 {
            return s.trim().to_string();
        }
    }
    let id = crypto::hex(&crypto::random(8));
    let _ = std::fs::write(&p, &id);
    id
}

pub fn verify(id: &str, nonce: &[u8], mac_hex: &str) -> Option<String> {
    let mac = crypto::unhex(mac_hex)?;
    let l = DEVICES.lock().unwrap();
    let d = l.iter().find(|d| d.id == id)?;
    let token = crypto::unhex(&d.token)?;
    crypto::ct_eq(&crypto::hmac(&token, nonce), &mac).then(|| d.name.clone())
}

fn add(name: &str, token: &[u8]) -> Device {
    let d = Device {
        id: crypto::hex(&crypto::random(8)),
        name: name.chars().take(40).collect::<String>().trim().to_string(),
        token: crypto::hex(token),
        paired_at: util::local_timestamp(),
    };
    let mut l = DEVICES.lock().unwrap();
    l.push(d.clone());
    save(&l);
    d
}

/// New one-time pairing (QR key + 6-digit code), valid 5 minutes.
pub fn start_pairing() -> (String, String) {
    let key = crypto::random(16);
    let n = u32::from_le_bytes(crypto::random(4).try_into().unwrap()) % 1_000_000;
    let code = format!("{n:06}");
    let hex = crypto::hex(&key);
    *SESSION.lock().unwrap() = Some(PairSession { key, code: code.clone(), expires: Instant::now() + PAIR_TTL, attempts: 0, paired_name: None });
    (hex, code)
}

pub fn cancel_pairing() {
    *SESSION.lock().unwrap() = None;
}

/// (seconds left, name of the phone that just paired) for the pairing window.
pub fn session_status() -> Option<(u64, Option<String>)> {
    let s = SESSION.lock().unwrap();
    s.as_ref().map(|s| (s.expires.saturating_duration_since(Instant::now()).as_secs(), s.paired_name.clone()))
}

/// QR path: token = HMAC(key, nonce || cnonce), computed on both sides.
pub fn pair_with_key(key_hex: &str, nonce: &[u8], cnonce: &[u8], name: &str) -> Option<Device> {
    let key = crypto::unhex(key_hex)?;
    let mut guard = SESSION.lock().unwrap();
    let s = guard.as_mut()?;
    if Instant::now() > s.expires || s.paired_name.is_some() || !crypto::ct_eq(&s.key, &key) {
        return None;
    }
    let mut msg = nonce.to_vec();
    msg.extend_from_slice(cnonce);
    let token = crypto::hmac(&key, &msg);
    s.paired_name = Some(name.to_string());
    drop(guard);
    Some(add(name, &token))
}

/// Code path: returns the new device and its token (sent once to the phone).
pub fn pair_with_code(code: &str, name: &str) -> Result<(Device, Vec<u8>), &'static str> {
    let mut guard = SESSION.lock().unwrap();
    let Some(s) = guard.as_mut() else { return Err(crate::tr!("сопряжение не запущено на ПК", "pairing isn't started on the PC")) };
    if Instant::now() > s.expires || s.paired_name.is_some() {
        return Err(crate::tr!("код устарел", "code expired"));
    }
    s.attempts += 1;
    if s.attempts > MAX_CODE_ATTEMPTS {
        *guard = None;
        return Err(crate::tr!("слишком много попыток", "too many attempts"));
    }
    if !crypto::ct_eq(s.code.as_bytes(), code.trim().as_bytes()) {
        return Err(crate::tr!("неверный код", "wrong code"));
    }
    s.paired_name = Some(name.to_string());
    drop(guard);
    let token = crypto::random(32);
    Ok((add(name, &token), token))
}
