#![windows_subsystem = "windows"]

mod actions;
mod adb;
mod audio;
mod battery;
mod bt;
mod claude;
mod cmds;
mod crypto;
mod devices;
mod discovery;
mod events;
mod firewall;
mod games;
mod gpu;
mod hid;
mod httpapi;
mod hwinfo;
mod i18n;
mod icon;
mod iconx;
mod input;
mod layout;
mod metrics;
mod net;
mod pawnio;
mod popup;
mod procs;
mod qrwin;
mod server;
mod sessions;
mod settings;
mod sources;
mod state;
mod tray;
mod update;
mod util;
mod wol;

use windows_sys::Win32::Foundation::{GetLastError, ERROR_ALREADY_EXISTS};
use windows_sys::Win32::System::Threading::CreateMutexW;
use windows_sys::Win32::UI::HiDpi::{SetProcessDpiAwarenessContext, DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2};

fn main() {
    // Diagnostics: `PocketDeck.exe --probe out.json` writes what this PC offers and exits.
    let args: Vec<String> = std::env::args().collect();
    if let Some(i) = args.iter().position(|a| a == "--probe") {
        let out = args.get(i + 1).cloned().unwrap_or_else(|| "probe.json".into());
        let _ = std::fs::write(out, probe().to_string());
        return;
    }
    // Elevated CPU-temperature helper started by Task Scheduler (see metrics.rs).
    if std::env::args().any(|a| a == metrics::HELPER_ARG) {
        let name = util::w(r"Local\PocketDeckAgent.TempHelper");
        unsafe {
            let _m = CreateMutexW(std::ptr::null(), 1, name.as_ptr());
            if GetLastError() == ERROR_ALREADY_EXISTS {
                return;
            }
        }
        metrics::helper_main();
        return;
    }
    unsafe {
        // One copy only. The handle is intentionally leaked: it lives as long as the process.
        let name = util::w(r"Local\PocketDeckAgent.SingleInstance");
        let _mutex = CreateMutexW(std::ptr::null(), 1, name.as_ptr());
        if GetLastError() == ERROR_ALREADY_EXISTS {
            return;
        }
        SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    }
    state::init();
    devices::load();
    layout::load();
    tray::run();
}

fn probe() -> serde_json::Value {
    use serde_json::json;
    let bt: Vec<_> = bt::devices()
        .iter()
        .map(|d| json!({"addr": d.addr, "name": d.name, "le": d.le, "connected": d.connected, "kind": d.kind, "battery": d.battery}))
        .collect();
    let (readings, ran) = sources::poll(true);
    let readings: Vec<_> = readings.iter().map(|r| json!({"id": r.id, "name": r.name, "kind": r.kind, "value": r.value})).collect();
    let gpu = gpu::GpuMonitor::open().map(|mut g| {
        let _ = g.read();
        std::thread::sleep(std::time::Duration::from_millis(1000));
        serde_json::to_value(g.read()).unwrap_or_default()
    });
    let pawn = match pawnio::Pawn::open() {
        Ok(p) => json!({"status": "ok", "temp": p.cpu_temp()}),
        Err(s) => json!({"status": s.code()}),
    };
    json!({
        "pc": std::env::var("COMPUTERNAME").unwrap_or_default(),
        "cpu": format!("{:?}", pawnio::cpu_kind()),
        "pawnio_installed": pawnio::installed(),
        "pawnio": pawn,
        "hwinfo_temp": hwinfo::cpu_temp(),
        "gpu": gpu,
        "bluetooth": bt,
        "sources_ran": ran,
        "readings": readings,
        "detect": sources::detect(),
    })
}
