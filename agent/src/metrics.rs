//! PC metrics, collected in the tray process only while a phone is connected:
//! CPU (GetSystemTimes), RAM (GlobalMemoryStatusEx), GPU (D3DKMT, see gpu.rs), audio state,
//! foreground app. None of these load extra DLLs (sysinfo cost ~7 MB, NVML ~19 MB).
//!
//! CPU temperature: PawnIO opened directly if the driver lets a normal user in; otherwise an
//! elevated helper (`PocketDeck.exe --temp-helper`, started by a Task Scheduler task created
//! once from the tray menu) streams it over 127.0.0.1:47802. The tray itself never runs elevated.
//! HWiNFO shared memory is the last fallback.

use crate::state::{self, PcMetrics};
use crate::{audio, crypto, devices, gpu, hwinfo, pawnio, util};
use std::io::{BufRead, BufReader, Write};
use std::net::{TcpListener, TcpStream};
use std::os::windows::process::CommandExt;
use std::sync::Mutex;
use std::time::{Duration, Instant};
use windows_sys::Win32::Foundation::FILETIME;
use windows_sys::Win32::System::SystemInformation::{GlobalMemoryStatusEx, MEMORYSTATUSEX};
use windows_sys::Win32::System::Threading::GetSystemTimes;

pub const HELPER_ARG: &str = "--temp-helper";
const HELPER_PORT: u16 = 47802;
const TASK: &str = "PocketDeck\\CPU temperature";
const KEEP_AFTER_DISCONNECT: Duration = Duration::from_secs(30);

/// Latest temperature from the elevated helper, with its arrival time.
static HELPER_TEMP: Mutex<Option<(f32, Instant)>> = Mutex::new(None);
/// Last PawnIO status and temperature, for the tray menu (kept after disconnect).
static LAST_TEMP: Mutex<(pawnio::Status, Option<f32>)> = Mutex::new((pawnio::Status::NotInstalled, None));

fn ft(f: FILETIME) -> u64 {
    ((f.dwHighDateTime as u64) << 32) | f.dwLowDateTime as u64
}

fn cpu_times() -> (u64, u64) {
    unsafe {
        let (mut i, mut k, mut u) = (std::mem::zeroed(), std::mem::zeroed(), std::mem::zeroed());
        GetSystemTimes(&mut i, &mut k, &mut u);
        (ft(i), ft(k) + ft(u)) // kernel time includes idle
    }
}

fn ram() -> (u64, u64) {
    unsafe {
        let mut m: MEMORYSTATUSEX = std::mem::zeroed();
        m.dwLength = std::mem::size_of::<MEMORYSTATUSEX>() as u32;
        GlobalMemoryStatusEx(&mut m);
        (m.ullTotalPhys - m.ullAvailPhys, m.ullTotalPhys)
    }
}

pub fn thread() {
    let mut gpu: Option<gpu::GpuMonitor> = None;
    let mut gpu_tried = false;
    let mut pawn: Option<pawnio::Pawn> = None;
    let mut pawn_status: Option<pawnio::Status> = None;
    let mut prev_cpu = cpu_times();
    let mut idle_since: Option<Instant> = None;
    loop {
        if state::clients() == 0 {
            let since = *idle_since.get_or_insert_with(Instant::now);
            if since.elapsed() >= KEEP_AFTER_DISCONNECT && (gpu.is_some() || pawn.is_some() || state::s().pc.lock().unwrap().is_some()) {
                gpu = None;
                gpu_tried = false;
                pawn = None;
                pawn_status = None;
                *state::s().pc.lock().unwrap() = None;
                *state::s().audio.lock().unwrap() = None;
                *state::s().game.lock().unwrap() = None;
                util::trim_working_set();
            }
            std::thread::park_timeout(Duration::from_secs(5));
            continue;
        }
        idle_since = None;

        let cur = cpu_times();
        let (di, dt) = (cur.0.saturating_sub(prev_cpu.0), cur.1.saturating_sub(prev_cpu.1));
        prev_cpu = cur;
        let cpu = if dt > 0 { (100.0 * (dt - di.min(dt)) as f64 / dt as f64) as f32 } else { 0.0 };
        let (ram_used, ram_total) = ram();

        if !gpu_tried {
            gpu = gpu::GpuMonitor::open();
            gpu_tried = true;
        }

        if pawn_status.is_none() {
            match pawnio::Pawn::open() {
                Ok(p) => {
                    pawn = Some(p);
                    pawn_status = Some(pawnio::Status::Ok);
                }
                Err(s) => pawn_status = Some(s),
            }
        }
        let helper = HELPER_TEMP.lock().unwrap().filter(|(_, t)| t.elapsed() < Duration::from_secs(5)).map(|(v, _)| v);
        let cpu_temp = pawn.as_ref().and_then(|p| p.cpu_temp()).or(helper).or_else(hwinfo::cpu_temp);
        let status = if helper.is_some() { pawnio::Status::Ok } else { pawn_status.unwrap_or(pawnio::Status::Error) };
        *LAST_TEMP.lock().unwrap() = (status, cpu_temp);

        let m = PcMetrics {
            cpu,
            ram_used,
            ram_total,
            gpu: gpu.as_mut().map(|g| g.read()),
            cpu_temp,
            temp_status: status.code().into(),
        };
        *state::s().pc.lock().unwrap() = Some(m);
        *state::s().audio.lock().unwrap() = Some(audio::snapshot());
        let fg = foreground_exe();
        *state::s().game.lock().unwrap() = fg.as_deref().and_then(crate::games::running_game);
        *state::s().fg.lock().unwrap() = fg.map(|p| p.rsplit('\\').next().unwrap_or("").to_lowercase());
        std::thread::park_timeout(Duration::from_millis(1500));
    }
}

fn foreground_exe() -> Option<String> {
    use windows_sys::Win32::Foundation::CloseHandle;
    use windows_sys::Win32::System::Threading::*;
    use windows_sys::Win32::UI::WindowsAndMessaging::{GetForegroundWindow, GetWindowThreadProcessId};
    unsafe {
        let mut pid = 0u32;
        GetWindowThreadProcessId(GetForegroundWindow(), &mut pid);
        let h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid);
        if h.is_null() {
            return None;
        }
        let mut buf = [0u16; 520];
        let mut n = buf.len() as u32;
        let ok = QueryFullProcessImageNameW(h, 0, buf.as_mut_ptr(), &mut n) != 0;
        CloseHandle(h);
        ok.then(|| String::from_utf16_lossy(&buf[..n as usize]))
    }
}

// ------------------------------------------------------------------ elevated temperature helper

fn helper_key() -> String {
    let p = devices::data_dir().join("helper.key");
    if let Ok(k) = std::fs::read_to_string(&p) {
        if k.trim().len() == 32 {
            return k.trim().to_string();
        }
    }
    let k = crypto::hex(&crypto::random(16));
    let _ = std::fs::write(&p, &k);
    devices::restrict_to_user(&p);
    k
}

/// Tray side: accepts the helper while a phone is connected and stores its readings.
pub fn helper_listener() {
    let Ok(l) = TcpListener::bind(("127.0.0.1", HELPER_PORT)) else { return };
    let key = helper_key();
    for s in l.incoming().flatten() {
        if state::clients() == 0 {
            continue; // nothing to measure: the helper retries in a few seconds
        }
        let key = key.clone();
        let _ = std::thread::Builder::new().name("temp-helper".into()).stack_size(128 * 1024).spawn(move || {
            s.set_read_timeout(Some(Duration::from_secs(5))).ok();
            let mut lines = BufReader::new(s).lines();
            if lines.next().and_then(|l| l.ok()).map_or(true, |l| l != format!("BWTEMP {key}")) {
                return;
            }
            let mut idle: Option<Instant> = None;
            for line in lines {
                let Ok(line) = line else { break };
                if let Ok(t) = line.trim().parse::<f32>() {
                    *HELPER_TEMP.lock().unwrap() = Some((t, Instant::now()));
                }
                if state::clients() == 0 {
                    if idle.get_or_insert_with(Instant::now).elapsed() > KEEP_AFTER_DISCONNECT {
                        break; // dropping the socket tells the helper to release PawnIO
                    }
                } else {
                    idle = None;
                }
            }
        });
    }
}

/// `PocketDeck.exe --temp-helper` (elevated, started by Task Scheduler at logon).
/// Idle it only retries a localhost connect every 5 s; PawnIO is open only while streaming.
pub fn helper_main() {
    let key = helper_key();
    loop {
        if let Ok(mut s) = TcpStream::connect(("127.0.0.1", HELPER_PORT)) {
            if writeln!(s, "BWTEMP {key}").is_ok() {
                if let Ok(p) = pawnio::Pawn::open() {
                    loop {
                        let t = p.cpu_temp().map(|t| format!("{t:.1}")).unwrap_or_else(|| "nan".into());
                        if writeln!(s, "{t}").is_err() {
                            break;
                        }
                        std::thread::sleep(Duration::from_millis(1500));
                    }
                }
            }
        }
        std::thread::sleep(Duration::from_secs(5));
    }
}

pub fn task_exists() -> bool {
    std::process::Command::new("schtasks")
        .args(["/Query", "/TN", TASK])
        .creation_flags(0x0800_0000)
        .output()
        .map(|o| o.status.success())
        .unwrap_or(false)
}

/// One UAC prompt: registers the logon task (highest privileges, no time limit) and starts it.
pub fn enable_temp_task() -> bool {
    let user = format!("{}\\{}", std::env::var("USERDOMAIN").unwrap_or_default(), std::env::var("USERNAME").unwrap_or_default());
    let exe = util::exe_path().display().to_string();
    let xml = format!(
        r#"<?xml version="1.0" encoding="UTF-16"?>
<Task version="1.2" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">
  <RegistrationInfo><Description>PocketDeck Agent: CPU temperature through PawnIO (helper only, the tray app stays unelevated).</Description></RegistrationInfo>
  <Triggers><LogonTrigger><Enabled>true</Enabled><UserId>{user}</UserId></LogonTrigger></Triggers>
  <Principals><Principal id="Author"><UserId>{user}</UserId><LogonType>InteractiveToken</LogonType><RunLevel>HighestAvailable</RunLevel></Principal></Principals>
  <Settings>
    <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>
    <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>
    <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>
    <ExecutionTimeLimit>PT0S</ExecutionTimeLimit>
    <Priority>7</Priority>
    <Hidden>true</Hidden>
  </Settings>
  <Actions Context="Author"><Exec><Command>{exe}</Command><Arguments>{HELPER_ARG}</Arguments></Exec></Actions>
</Task>"#
    );
    let path = devices::data_dir().join("temp-task.xml");
    let utf16: Vec<u8> = [0xFFu8, 0xFE].into_iter().chain(xml.encode_utf16().flat_map(|c| c.to_le_bytes())).collect();
    if std::fs::write(&path, utf16).is_err() {
        return false;
    }
    let args = format!("/c schtasks /Create /TN \"{TASK}\" /XML \"{}\" /F && schtasks /Run /TN \"{TASK}\"", path.display());
    util::run_elevated("cmd.exe", &args);
    task_exists()
}

pub fn disable_temp_task() {
    util::run_elevated("cmd.exe", &format!("/c schtasks /End /TN \"{TASK}\" & schtasks /Delete /TN \"{TASK}\" /F"));
}

/// Info line + whether to offer "Включить температуру CPU".
pub fn temp_menu() -> (String, bool) {
    if !pawnio::installed() {
        return (crate::tr!("Температура CPU: нужен PawnIO", "CPU temperature: PawnIO required").into(), false);
    }
    let (status, temp) = *LAST_TEMP.lock().unwrap();
    let task = task_exists();
    match (status, temp) {
        (pawnio::Status::Ok, Some(t)) => (crate::tr!(format!("Температура CPU: {} °C", t.round()), format!("CPU temperature: {} °C", t.round())), false),
        (pawnio::Status::Denied, _) if !task => (crate::tr!("Температура CPU: PawnIO требует прав администратора", "CPU temperature: PawnIO needs admin rights").into(), true),
        (pawnio::Status::Denied, _) => (crate::tr!("Температура CPU: ждём помощника…", "CPU temperature: waiting for helper…").into(), false),
        (pawnio::Status::Unsupported, _) => (crate::tr!("Температура CPU: процессор не поддерживается", "CPU temperature: CPU not supported").into(), false),
        (pawnio::Status::Error, _) => (crate::tr!("Температура CPU: ошибка PawnIO", "CPU temperature: PawnIO error").into(), !task),
        _ => (crate::tr!("Температура CPU: PawnIO установлен (замер при подключённом телефоне)", "CPU temperature: PawnIO installed (measured while phone is connected)").into(), !task),
    }
}
