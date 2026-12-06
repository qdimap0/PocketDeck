//! Claude Code sessions on the phone, fed by Claude Code hooks (POST 127.0.0.1:47803/api/hook,
//! sent by ~/.claude/hooks/desk-hook.ps1 which stays silent when this agent isn't running).
//!
//! Status per session: "working" (UserPromptSubmit, permission granted), "waiting" (Notification /
//! PermissionRequest: needs you), "done" (Stop, SessionStart). SessionEnd removes it.
//!
//! PermissionRequest: with approvals on and a phone connected, the request waits here until the
//! phone answers Allow / Deny or `approve_timeout` runs out. On timeout the hook returns no
//! decision and Claude Code shows its usual prompt on the PC, exactly as without the panel.

use crate::{events, settings, state};
use serde_json::{json, Value};
use std::sync::{Condvar, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

struct Session {
    id: String,
    project: String,
    status: &'static str,
    message: String,
    updated: u64,
    seen: Instant,
}

struct Pending {
    id: String,
    session: String,
    project: String,
    tool: String,
    summary: String,
    danger: bool,
    created: u64,
    decision: Option<bool>,
}

static SESS: Mutex<Vec<Session>> = Mutex::new(Vec::new());
static PEND: Mutex<Vec<Pending>> = Mutex::new(Vec::new());
static CV: Condvar = Condvar::new();
const MAX_SESSIONS: usize = 30;
const FORGET_AFTER: Duration = Duration::from_secs(12 * 3600);

fn now() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0)
}

fn project_of(cwd: &str) -> String {
    cwd.trim_end_matches(['\\', '/']).rsplit(['\\', '/']).next().unwrap_or("").to_string()
}

fn set(id: &str, cwd: &str, status: &'static str, message: &str) -> Option<String> {
    if id.is_empty() {
        return None;
    }
    let mut l = SESS.lock().unwrap();
    l.retain(|s| s.seen.elapsed() < FORGET_AFTER);
    let i = match l.iter().position(|s| s.id == id) {
        Some(i) => i,
        None => {
            if l.len() >= MAX_SESSIONS {
                l.remove(0);
            }
            l.push(Session { id: id.into(), project: String::new(), status, message: String::new(), updated: 0, seen: Instant::now() });
            l.len() - 1
        }
    };
    let s = &mut l[i];
    if !cwd.is_empty() {
        s.project = project_of(cwd);
    }
    s.status = status;
    s.message = message.chars().take(300).collect();
    s.updated = now();
    s.seen = Instant::now();
    Some(s.project.clone())
}

fn remove(id: &str) {
    SESS.lock().unwrap().retain(|s| s.id != id);
}

/// Commands that get a second confirmation on the phone.
pub fn dangerous(tool: &str, input: &Value) -> bool {
    let text = match tool {
        "Bash" | "PowerShell" => input["command"].as_str().unwrap_or("").to_lowercase(),
        _ => return false,
    };
    const PATTERNS: [&str; 24] = [
        "rm -rf", "rm -fr", "rm -r ", "rm -r\t", "remove-item", "rmdir /s", "rd /s", "del /s", "del /f", "format ",
        "git push --force", "git push -f", "git reset --hard", "git clean -f", "git branch -d", "drop table", "drop database",
        "shutdown", "mkfs", "dd if=", "diskpart", "reg delete", "stop-computer", "restart-computer",
    ];
    PATTERNS.iter().any(|p| text.contains(p)) || (text.contains("curl") || text.contains("iwr") || text.contains("invoke-webrequest")) && (text.contains("| sh") || text.contains("| bash") || text.contains("iex"))
}

/// Short human text for the prompt on the phone.
fn summary(tool: &str, input: &Value) -> String {
    let s = |k: &str| input[k].as_str().unwrap_or("").to_string();
    let text = match tool {
        "Bash" | "PowerShell" => s("command"),
        "Write" | "Edit" | "MultiEdit" | "Read" | "NotebookEdit" => s("file_path"),
        "WebFetch" => s("url"),
        "WebSearch" => s("query"),
        _ => {
            let t = input.to_string();
            if t == "{}" || t == "null" { String::new() } else { t }
        }
    };
    text.chars().take(600).collect()
}

/// Hook body in, hook response body out ("{}" = no opinion, Claude Code continues as usual).
pub fn on_hook(v: &Value) -> Value {
    let cfg = settings::get();
    if !cfg.claude_sessions {
        return json!({});
    }
    let ev = v["hook_event_name"].as_str().unwrap_or("");
    let id = v["session_id"].as_str().unwrap_or("");
    let cwd = v["cwd"].as_str().unwrap_or("");
    match ev {
        "SessionStart" => {
            set(id, cwd, "done", "");
        }
        "UserPromptSubmit" => {
            set(id, cwd, "working", "");
        }
        "Stop" => {
            let msg: String = v["last_assistant_message"].as_str().unwrap_or("").chars().take(200).collect();
            if let Some(p) = set(id, cwd, "done", &msg) {
                events::push(json!({"t": "claude.event", "kind": "done", "session": id, "project": p, "message": msg}));
            }
        }
        "Notification" => {
            let kind = v["notification_type"].as_str().unwrap_or("");
            let msg = v["message"].as_str().unwrap_or("");
            let cur = SESS.lock().unwrap().iter().find(|s| s.id == id).map(|s| s.status);
            // idle_prompt arrives a minute after Stop: already reported as "done".
            if kind == "idle_prompt" && cur == Some("done") {
                return json!({});
            }
            // Permission prompts that the phone is handling right now are not news.
            if kind == "permission_prompt" && PEND.lock().unwrap().iter().any(|p| p.session == id) {
                return json!({});
            }
            if let Some(p) = set(id, cwd, "waiting", msg) {
                events::push(json!({"t": "claude.event", "kind": "waiting", "session": id, "project": p, "message": msg}));
            }
        }
        "SessionEnd" => remove(id),
        "PermissionRequest" => return permission(v, id, cwd, &cfg),
        "PostToolUse" => {
            set(id, cwd, "working", "");
        }
        _ => {}
    }
    json!({})
}

fn permission(v: &Value, session: &str, cwd: &str, cfg: &settings::Settings) -> Value {
    let tool = v["tool_name"].as_str().unwrap_or("").to_string();
    let input = &v["tool_input"];
    let project = set(session, cwd, "waiting", &crate::tr!(format!("Разрешение: {tool}"), format!("Permission: {tool}"))).unwrap_or_default();
    // At the PC (recent keyboard/mouse input) or no phone: answer at once, Claude Code shows its own prompt.
    if !cfg.claude_approve || state::clients() == 0 || (!cfg.approve_always && idle_secs() < cfg.approve_away_secs) {
        return json!({});
    }
    let req = crate::crypto::hex(&crate::crypto::random(6));
    let p = Pending {
        id: req.clone(),
        session: session.into(),
        project: project.clone(),
        tool: tool.clone(),
        summary: summary(&tool, input),
        danger: dangerous(&tool, input),
        created: now(),
        decision: None,
    };
    events::push(json!({"t": "claude.perm", "req": pending_json(&p), "timeout": cfg.approve_timeout}));
    PEND.lock().unwrap().push(p);

    let deadline = Instant::now() + Duration::from_secs(cfg.approve_timeout);
    let mut g = PEND.lock().unwrap();
    let decision = loop {
        if let Some(d) = g.iter().find(|p| p.id == req).and_then(|p| p.decision) {
            break Some(d);
        }
        let left = deadline.saturating_duration_since(Instant::now());
        if left.is_zero() {
            break None;
        }
        g = CV.wait_timeout(g, left).unwrap().0;
    };
    g.retain(|p| p.id != req);
    drop(g);
    events::push(json!({"t": "claude.perm.gone", "req": req, "decision": decision}));
    match decision {
        Some(true) => {
            set(session, cwd, "working", "");
            json!({"hookSpecificOutput": {"hookEventName": "PermissionRequest", "decision": {"behavior": "allow"}}})
        }
        Some(false) => {
            set(session, cwd, "working", "");
            json!({"hookSpecificOutput": {"hookEventName": "PermissionRequest", "decision": {"behavior": "deny", "message": crate::tr!("Отклонено с телефона", "Denied from phone")}}})
        }
        None => json!({}), // the PC decides, as without the panel
    }
}

fn pending_json(p: &Pending) -> Value {
    json!({"id": p.id, "session": p.session, "project": p.project, "tool": p.tool, "summary": p.summary, "danger": p.danger, "created": p.created})
}

/// Phone answer. Dangerous requests need `confirmed` (the second tap).
pub fn decide(req: &str, allow: bool, confirmed: bool) -> bool {
    let mut g = PEND.lock().unwrap();
    let Some(p) = g.iter_mut().find(|p| p.id == req) else { return false };
    if allow && p.danger && !confirmed {
        return false;
    }
    p.decision = Some(allow);
    CV.notify_all();
    true
}

/// For the state push: null when the feature is off.
pub fn json() -> Value {
    let cfg = settings::get();
    if !cfg.claude_sessions {
        return Value::Null;
    }
    let mut list: Vec<Value> = SESS
        .lock()
        .unwrap()
        .iter()
        .filter(|s| s.seen.elapsed() < FORGET_AFTER)
        .map(|s| json!({"id": s.id, "project": s.project, "status": s.status, "message": s.message, "updated": s.updated}))
        .collect();
    list.sort_by(|a, b| b["updated"].as_u64().cmp(&a["updated"].as_u64()));
    let pending: Vec<Value> = PEND.lock().unwrap().iter().map(pending_json).collect();
    json!({"approve": cfg.claude_approve, "timeout": cfg.approve_timeout, "always": cfg.approve_always, "away_secs": cfg.approve_away_secs, "idle": idle_secs(), "list": list, "pending": pending})
}


/// Seconds since the last keyboard or mouse input in this Windows session.
pub fn idle_secs() -> u64 {
    use windows_sys::Win32::System::SystemInformation::GetTickCount;
    use windows_sys::Win32::UI::Input::KeyboardAndMouse::{GetLastInputInfo, LASTINPUTINFO};
    unsafe {
        let mut li = LASTINPUTINFO { cbSize: std::mem::size_of::<LASTINPUTINFO>() as u32, dwTime: 0 };
        if GetLastInputInfo(&mut li) == 0 {
            return 0;
        }
        (GetTickCount().wrapping_sub(li.dwTime) / 1000) as u64
    }
}
