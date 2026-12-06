//! Top processes for the phone (grouped by exe name, like Task Manager's apps) and "Завершить".
//! Sampled only when the phone asks (a processes tile is on screen), never in the background.

use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::Mutex;
use std::time::Instant;
use windows_sys::Win32::Foundation::{CloseHandle, FILETIME};
use windows_sys::Win32::System::ProcessStatus::{K32EnumProcesses, K32GetProcessMemoryInfo, PROCESS_MEMORY_COUNTERS};
use windows_sys::Win32::System::Threading::*;

/// Never offered for killing: the system would crash or log off.
const PROTECTED: [&str; 14] = [
    "system", "registry", "smss.exe", "csrss.exe", "wininit.exe", "winlogon.exe", "services.exe", "lsass.exe",
    "svchost.exe", "dwm.exe", "fontdrvhost.exe", "memcompression", "lsaiso.exe", "pocketdeck.exe",
];

struct Sample {
    at: Instant,
    cpu: HashMap<u32, u64>,
}

static PREV: Mutex<Option<Sample>> = Mutex::new(None);

fn ft(f: FILETIME) -> u64 {
    ((f.dwHighDateTime as u64) << 32) | f.dwLowDateTime as u64
}

fn pids() -> Vec<u32> {
    let mut buf = vec![0u32; 4096];
    let mut needed = 0u32;
    unsafe {
        if K32EnumProcesses(buf.as_mut_ptr(), (buf.len() * 4) as u32, &mut needed) == 0 {
            return vec![];
        }
    }
    buf.truncate(needed as usize / 4);
    buf.retain(|&p| p > 4);
    buf
}

/// (exe name lowercase, total cpu time 100 ns, working set bytes)
fn info(pid: u32) -> Option<(String, u64, u64)> {
    unsafe {
        let h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid);
        if h.is_null() {
            return None;
        }
        let mut buf = [0u16; 520];
        let mut n = buf.len() as u32;
        let name = if QueryFullProcessImageNameW(h, 0, buf.as_mut_ptr(), &mut n) != 0 {
            String::from_utf16_lossy(&buf[..n as usize]).rsplit('\\').next().unwrap_or("").to_lowercase()
        } else {
            String::new()
        };
        let (mut c, mut e, mut k, mut u) = (std::mem::zeroed(), std::mem::zeroed(), std::mem::zeroed(), std::mem::zeroed());
        let cpu = if GetProcessTimes(h, &mut c, &mut e, &mut k, &mut u) != 0 { ft(k) + ft(u) } else { 0 };
        let mut m: PROCESS_MEMORY_COUNTERS = std::mem::zeroed();
        m.cb = std::mem::size_of::<PROCESS_MEMORY_COUNTERS>() as u32;
        let mem = if K32GetProcessMemoryInfo(h, &mut m, m.cb) != 0 { m.WorkingSetSize as u64 } else { 0 };
        CloseHandle(h);
        (!name.is_empty()).then_some((name, cpu, mem))
    }
}

fn pretty(exe: &str) -> String {
    let stem = exe.trim_end_matches(".exe");
    let mut c = stem.chars();
    c.next().map(|f| f.to_uppercase().collect::<String>() + c.as_str()).unwrap_or_default()
}

/// {"t":"procs","items":[{"id","name","cpu","mem","count","protected"}]} — top 8 by CPU, then memory.
pub fn top() -> Value {
    let ncpu = std::thread::available_parallelism().map(|n| n.get()).unwrap_or(1) as f64;
    let now = Instant::now();
    let mut cur = HashMap::new();
    let mut groups: HashMap<String, (f64, u64, u32)> = HashMap::new();
    let prev = PREV.lock().unwrap().take();
    for pid in pids() {
        let Some((name, cpu, mem)) = info(pid) else { continue };
        cur.insert(pid, cpu);
        let pct = match &prev {
            Some(p) => {
                let dt = now.duration_since(p.at).as_secs_f64() * 1e7 * ncpu;
                p.cpu.get(&pid).map_or(0.0, |&old| if dt > 0.0 { 100.0 * cpu.saturating_sub(old) as f64 / dt } else { 0.0 })
            }
            None => 0.0,
        };
        let g = groups.entry(name).or_insert((0.0, 0, 0));
        g.0 += pct;
        g.1 += mem;
        g.2 += 1;
    }
    *PREV.lock().unwrap() = Some(Sample { at: now, cpu: cur });
    let mut v: Vec<(String, (f64, u64, u32))> = groups.into_iter().collect();
    v.sort_by(|a, b| b.1 .0.partial_cmp(&a.1 .0).unwrap_or(std::cmp::Ordering::Equal).then(b.1 .1.cmp(&a.1 .1)));
    let items: Vec<Value> = v
        .into_iter()
        .take(8)
        .map(|(id, (cpu, mem, count))| {
            json!({"id": id, "name": pretty(&id), "cpu": (cpu.min(100.0) * 10.0).round() / 10.0, "mem": mem, "count": count,
                   "protected": PROTECTED.contains(&id.as_str())})
        })
        .collect();
    json!({"t": "procs", "items": items})
}

/// Ends every process with this exe name. The phone asked for confirmation before sending.
pub fn kill(exe: &str) -> Value {
    let exe = exe.to_lowercase();
    if exe.is_empty() || PROTECTED.contains(&exe.as_str()) {
        return json!({"t": "proc.killed", "id": exe, "ok": false, "reason": crate::tr!("системный процесс", "system process")});
    }
    let mut killed = 0;
    let mut failed = 0;
    for pid in pids() {
        if info(pid).map_or(true, |(n, _, _)| n != exe) {
            continue;
        }
        unsafe {
            let h = OpenProcess(PROCESS_TERMINATE, 0, pid);
            if !h.is_null() && TerminateProcess(h, 1) != 0 {
                killed += 1;
            } else {
                failed += 1;
            }
            if !h.is_null() {
                CloseHandle(h);
            }
        }
    }
    let reason = if killed == 0 && failed > 0 { crate::tr!("нет прав (процесс запущен от администратора?)", "access denied (running as administrator?)") } else if killed == 0 { crate::tr!("процесс уже завершился", "process already exited") } else { "" };
    json!({"t": "proc.killed", "id": exe, "ok": killed > 0, "killed": killed, "reason": reason})
}
