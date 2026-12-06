use crate::battery::Batteries;
use std::sync::atomic::{AtomicBool, AtomicIsize, AtomicUsize, Ordering};
use std::sync::{Condvar, Mutex, OnceLock};
use std::thread::Thread;
use std::time::Instant;

#[derive(Clone, Debug, Default, serde::Serialize, serde::Deserialize)]
pub struct Gpu {
    pub name: String,
    pub util: u32,
    /// None when the driver doesn't report it (typical for integrated GPUs).
    pub temp: Option<u32>,
    pub vram_used: u64,
    pub vram_total: u64,
    /// Integrated GPU: memory is shared system memory.
    #[serde(default)]
    pub shared: bool,
}

#[derive(Clone, Debug, Default, serde::Serialize, serde::Deserialize)]
pub struct PcMetrics {
    pub cpu: f32,
    pub ram_used: u64,
    pub ram_total: u64,
    pub gpu: Option<Gpu>,
    pub cpu_temp: Option<f32>,
    /// PawnIO status code (see pawnio::Status::code), for the tray menu.
    #[serde(default)]
    pub temp_status: String,
}

#[derive(Clone, Debug)]
pub struct Limit {
    pub pct: f64,
    /// ISO-8601 string exactly as the API returns it; the phone parses it.
    pub resets_at: Option<String>,
}

#[derive(Clone, Debug, Default)]
pub struct ClaudeInfo {
    pub five: Option<Limit>,
    pub week: Option<Limit>,
    pub error: Option<String>,
    pub fetched: Option<Instant>,
}

pub struct Shared {
    pub bat: Mutex<Batteries>,
    pub pc: Mutex<Option<PcMetrics>>,
    pub claude: Mutex<ClaudeInfo>,
    /// Core Audio snapshot (JSON), refreshed with the metrics.
    pub audio: Mutex<Option<serde_json::Value>>,
    /// Foreground app exe (for automatic profile switching).
    pub fg: Mutex<Option<String>>,
    /// Library game in the foreground (its name).
    pub game: Mutex<Option<String>>,
    /// Wi-Fi access enabled (firewall rule exists): listen on 0.0.0.0 + discovery.
    pub wifi: AtomicBool,
    pub clients: AtomicUsize,
    /// Open sockets incl. not yet authenticated (limits connection floods).
    pub pending: AtomicUsize,
    pub main_hwnd: AtomicIsize,
    /// Set to true + notify to make the battery thread poll right now.
    pub poll_now: (Mutex<bool>, Condvar),
    pub metrics_thread: OnceLock<Thread>,
    pub claude_thread: OnceLock<Thread>,
}

static SHARED: OnceLock<Shared> = OnceLock::new();

pub fn init() {
    let _ = SHARED.set(Shared {
        bat: Mutex::new(Batteries::default()),
        pc: Mutex::new(None),
        claude: Mutex::new(ClaudeInfo::default()),
        audio: Mutex::new(None),
        fg: Mutex::new(None),
        game: Mutex::new(None),
        wifi: AtomicBool::new(false),
        clients: AtomicUsize::new(0),
        pending: AtomicUsize::new(0),
        main_hwnd: AtomicIsize::new(0),
        poll_now: (Mutex::new(false), Condvar::new()),
        metrics_thread: OnceLock::new(),
        claude_thread: OnceLock::new(),
    });
}

pub fn s() -> &'static Shared {
    SHARED.get().expect("state::init")
}

pub fn clients() -> usize {
    s().clients.load(Ordering::Relaxed)
}

pub fn request_battery_poll() {
    let (m, cv) = &s().poll_now;
    *m.lock().unwrap() = true;
    cv.notify_one();
}

pub fn wake_workers() {
    if let Some(t) = s().metrics_thread.get() {
        t.unpark();
    }
    if let Some(t) = s().claude_thread.get() {
        t.unpark();
    }
}
