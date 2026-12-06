//! Command tiles: PowerShell output on a timer. Commands live only on the PC, in layout.json:
//!   "commands": [{"id": "disk", "title": "Диск C:", "cmd": "(Get-PSDrive C).Free / 1GB", "every": 60}]
//! The phone refers to them by id ({"type":"info","info":"command","command":"disk"}) and can't
//! send its own: layout uploads from the phone never change "commands" (see layout::save).
//! Only commands used by a tile of the active profile run, and only while a phone is connected.

use crate::{layout, state};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::io::Read;
use std::os::windows::process::CommandExt;
use std::process::{Command, Stdio};
use std::sync::Mutex;
use std::time::{Duration, Instant};

const MIN_EVERY: u64 = 5;
const TIMEOUT: Duration = Duration::from_secs(20);
const MAX_OUT: usize = 2000;

struct Out {
    text: String,
    ok: bool,
    at: Instant,
}

static OUT: Mutex<Option<HashMap<String, Out>>> = Mutex::new(None);

pub fn thread() {
    let mut last: HashMap<String, Instant> = HashMap::new();
    loop {
        if state::clients() == 0 {
            last.clear();
            *OUT.lock().unwrap() = None;
            std::thread::park_timeout(Duration::from_secs(5));
            continue;
        }
        let used = layout::used_commands();
        for (id, cmd, every) in layout::commands() {
            if !used.contains(&id) {
                continue;
            }
            let every = Duration::from_secs(every.max(MIN_EVERY));
            if last.get(&id).map_or(false, |t| t.elapsed() < every) {
                continue;
            }
            last.insert(id.clone(), Instant::now());
            let (text, ok) = run(&cmd);
            OUT.lock().unwrap().get_or_insert_with(HashMap::new).insert(id, Out { text, ok, at: Instant::now() });
        }
        std::thread::park_timeout(Duration::from_secs(1));
    }
}

fn run(cmd: &str) -> (String, bool) {
    let child = Command::new("powershell.exe")
        .args(["-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command"])
        .arg(format!("[Console]::OutputEncoding=[Text.Encoding]::UTF8; {cmd}"))
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .creation_flags(0x0800_0000)
        .spawn();
    let Ok(mut child) = child else { return (crate::tr!("не удалось запустить PowerShell", "failed to start PowerShell").into(), false) };
    let started = Instant::now();
    loop {
        match child.try_wait() {
            Ok(Some(st)) => {
                let mut out = String::new();
                let mut err = String::new();
                if let Some(mut o) = child.stdout.take() {
                    let _ = o.read_to_string(&mut out);
                }
                if let Some(mut e) = child.stderr.take() {
                    let _ = e.read_to_string(&mut err);
                }
                let text = if out.trim().is_empty() { err } else { out };
                let text: String = text.trim().chars().take(MAX_OUT).collect();
                return (text, st.success());
            }
            Ok(None) if started.elapsed() > TIMEOUT => {
                let _ = child.kill();
                return (crate::tr!("команда не уложилась в 20 с", "command timed out (20 s)").into(), false);
            }
            Ok(None) => std::thread::sleep(Duration::from_millis(100)),
            Err(_) => return (crate::tr!("ошибка", "error").into(), false),
        }
    }
}

/// {"id": {"out","ok","age"}} for the state push.
pub fn json() -> Value {
    let g = OUT.lock().unwrap();
    let Some(m) = g.as_ref() else { return json!({}) };
    let mut o = serde_json::Map::new();
    for (k, v) in m {
        o.insert(k.clone(), json!({"out": v.text, "ok": v.ok, "age": v.at.elapsed().as_secs()}));
    }
    Value::Object(o)
}
