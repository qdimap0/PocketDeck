//! Keeps `adb reverse tcp:47800 tcp:47800` set up for a USB-connected phone.
//! Every 10 s it checks (without running adb) whether an ADB USB interface is present;
//! adb.exe is started only when a phone appears or the panel isn't connected.

use crate::{hid, server, settings, state};
use std::os::windows::process::CommandExt;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::time::{Duration, Instant};
use windows_sys::core::GUID;

/// Android USB driver interface class (ADB).
const ADB_GUID: GUID = GUID {
    data1: 0xF72F_E0D4,
    data2: 0xCBCB,
    data3: 0x407D,
    data4: [0x88, 0x14, 0x9E, 0xD6, 0x73, 0xD0, 0xDD, 0x6B],
};
const CREATE_NO_WINDOW: u32 = 0x0800_0000;
const RETRY_WITHOUT_CLIENT: Duration = Duration::from_secs(60);

/// Set by the tray window on WM_DEVICECHANGE: an ADB interface just appeared (cable plugged in).
static ARRIVED: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
static THREAD: std::sync::OnceLock<std::thread::Thread> = std::sync::OnceLock::new();

/// Called from the tray window: a device interface of the ADB class arrived. A quick unplug /
/// replug can happen between two 10-second checks, so the arrival itself re-arms the wake-up.
pub fn on_arrival() {
    ARRIVED.store(true, std::sync::atomic::Ordering::Relaxed);
    if let Some(t) = THREAD.get() {
        t.unpark();
    }
}

pub const CLASS: GUID = ADB_GUID;

pub fn thread() {
    let _ = THREAD.set(std::thread::current());
    let mut adb: Option<PathBuf> = None;
    let mut reversed_at: Option<Instant> = None;
    let mut woke = false;
    loop {
        if ARRIVED.swap(false, std::sync::atomic::Ordering::Relaxed) {
            // Fresh plug-in: wake the phone again and redo adb reverse right away.
            reversed_at = None;
            woke = false;
            std::thread::sleep(Duration::from_millis(1500)); // let adbd come up
        }
        if !hid::class_present(&ADB_GUID) {
            reversed_at = None;
            woke = false;
        } else if reversed_at.is_none() || (state::clients() == 0 && reversed_at.map_or(true, |t| t.elapsed() >= RETRY_WITHOUT_CLIENT)) {
            // Right when USB appears (even if the phone is on Wi-Fi: it then moves to USB),
            // and again from time to time while nobody is connected.
            if adb.is_none() {
                adb = find_adb();
            }
            if let Some(p) = &adb {
                let ok = reverse(p);
                // Just plugged in: wake the screen and bring the desk up (once per plug-in).
                if ok && !woke {
                    woke = true;
                    if settings::get().usb_wake {
                        wake_desk(p);
                    }
                }
                reversed_at = Some(if ok {
                    Instant::now()
                } else {
                    Instant::now() - RETRY_WITHOUT_CLIENT + Duration::from_secs(20)
                });
            }
        }
        std::thread::park_timeout(Duration::from_secs(10));
    }
}

fn run(adb: &Path, args: &[&str]) -> Option<String> {
    let out = Command::new(adb).args(args).creation_flags(CREATE_NO_WINDOW).output().ok()?;
    out.status.success().then(|| String::from_utf8_lossy(&out.stdout).to_string())
}

fn reverse(adb: &Path) -> bool {
    let Some(list) = run(adb, &["devices"]) else { return false };
    let port = format!("tcp:{}", server::PORT);
    let mut any = false;
    for line in list.lines().skip(1) {
        let mut it = line.split_whitespace();
        if let (Some(serial), Some("device")) = (it.next(), it.next()) {
            any |= run(adb, &["-s", serial, "reverse", &port, &port]).is_some();
        }
    }
    any
}

const DESK_ACTIVITY: &str = "io.github.qdimap0.pocketdeck/.desk.DeskActivity";

fn wake_desk(adb: &Path) {
    let Some(list) = run(adb, &["devices"]) else { return };
    for line in list.lines().skip(1) {
        let mut it = line.split_whitespace();
        if let (Some(serial), Some("device")) = (it.next(), it.next()) {
            let _ = run(adb, &["-s", serial, "shell", "input", "keyevent", "KEYCODE_WAKEUP"]);
            let _ = run(adb, &["-s", serial, "shell", "am", "start", "-n", DESK_ACTIVITY, "--ez", "usb", "true"]);
        }
    }
}

fn find_adb() -> Option<PathBuf> {
    let mut candidates = Vec::new();
    if let Ok(la) = std::env::var("LOCALAPPDATA") {
        candidates.push(Path::new(&la).join("Android\\Sdk\\platform-tools\\adb.exe"));
    }
    for var in ["ANDROID_HOME", "ANDROID_SDK_ROOT"] {
        if let Ok(d) = std::env::var(var) {
            candidates.push(Path::new(&d).join("platform-tools\\adb.exe"));
        }
    }
    if let Ok(path) = std::env::var("PATH") {
        candidates.extend(std::env::split_paths(&path).map(|p| p.join("adb.exe")));
    }
    candidates.into_iter().find(|p| p.is_file())
}
