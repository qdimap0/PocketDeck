//! Local HTTP API on 127.0.0.1:47803 (never on the network, not forwarded by adb reverse):
//!   POST /api/hook    Claude Code hook events (see sessions.rs)
//!   POST /api/notify  {"title","text"} or plain text -> notification on the phone
//!   GET  /api/ping, GET /api/sessions (diagnostics)
//! Requests with an Origin header are refused: browsers always send one, so web pages can't use it.
//!
//! POST /api/notify also works from other machines on port 47800 (the phone port, open in the
//! Private-profile firewall rule once Wi-Fi access is on) with `Authorization: Bearer <api token>`
//! (tray menu → «Токен API»). There the token is required even from 127.0.0.1, because a USB phone
//! reaches that port through adb reverse as 127.0.0.1 too.

use crate::{events, sessions, settings, state};
use serde_json::{json, Value};
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::Duration;

pub const PORT: u16 = 47803;
const MAX_BODY: usize = 256 * 1024;
const MAX_CONN: usize = 16;
static OPEN: AtomicUsize = AtomicUsize::new(0);

pub fn thread() {
    let Ok(l) = TcpListener::bind(("127.0.0.1", PORT)) else { return };
    for s in l.incoming().flatten() {
        spawn(s, false);
    }
}

/// `remote`: arrived on the phone port (token required).
pub fn spawn(s: TcpStream, remote: bool) {
    if OPEN.load(Ordering::Relaxed) >= MAX_CONN {
        return;
    }
    OPEN.fetch_add(1, Ordering::Relaxed);
    let r = std::thread::Builder::new().name("http".into()).stack_size(256 * 1024).spawn(move || {
        let _ = serve(s, remote);
        OPEN.fetch_sub(1, Ordering::Relaxed);
    });
    if r.is_err() {
        OPEN.fetch_sub(1, Ordering::Relaxed);
    }
}

struct Req {
    method: String,
    path: String,
    headers: Vec<(String, String)>,
    body: Vec<u8>,
}

impl Req {
    fn header(&self, k: &str) -> Option<&str> {
        self.headers.iter().find(|(h, _)| h == k).map(|(_, v)| v.as_str())
    }
}

fn read_req(s: &TcpStream) -> Option<Req> {
    s.set_read_timeout(Some(Duration::from_secs(10))).ok();
    let mut r = BufReader::new(s);
    let mut line = String::new();
    r.read_line(&mut line).ok()?;
    let mut it = line.split_whitespace();
    let (method, path) = (it.next()?.to_string(), it.next()?.to_string());
    let mut headers = Vec::new();
    loop {
        let mut h = String::new();
        if r.read_line(&mut h).ok()? == 0 || headers.len() > 64 {
            return None;
        }
        let h = h.trim_end();
        if h.is_empty() {
            break;
        }
        if let Some((k, v)) = h.split_once(':') {
            headers.push((k.trim().to_lowercase(), v.trim().to_string()));
        }
    }
    let len: usize = headers.iter().find(|(k, _)| k == "content-length").and_then(|(_, v)| v.parse().ok()).unwrap_or(0);
    if len > MAX_BODY {
        return None;
    }
    let mut body = vec![0u8; len];
    r.read_exact(&mut body).ok()?;
    Some(Req { method, path, headers, body })
}

fn reply(mut s: &TcpStream, code: u16, body: &Value) -> std::io::Result<()> {
    let text = body.to_string();
    let reason = match code {
        200 => "OK",
        400 => "Bad Request",
        401 => "Unauthorized",
        403 => "Forbidden",
        404 => "Not Found",
        _ => "Error",
    };
    write!(s, "HTTP/1.1 {code} {reason}\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{text}", text.len())
}

fn serve(s: TcpStream, remote: bool) -> std::io::Result<()> {
    let Some(req) = read_req(&s) else { return reply(&s, 400, &json!({"error": "bad request"})) };
    if req.header("origin").is_some() {
        return reply(&s, 403, &json!({"error": "forbidden"}));
    }
    if remote {
        let tok = settings::get().api_token;
        let ok = req.header("authorization").and_then(|v| v.strip_prefix("Bearer ")).map_or(false, |t| crate::crypto::ct_eq(t.trim().as_bytes(), tok.as_bytes()));
        if !ok {
            return reply(&s, 401, &json!({"error": "token"}));
        }
        if req.path != "/api/notify" {
            return reply(&s, 404, &json!({"error": "not found"}));
        }
    }
    match (req.method.as_str(), req.path.split('?').next().unwrap_or("")) {
        ("GET", "/api/state") => reply(&s, 200, &crate::server::state_json()),
        ("GET", "/api/sessions") => reply(&s, 200, &sessions::json()),
        ("GET", "/api/ping") => reply(&s, 200, &json!({"ok": true, "phones": state::clients()})),
        ("POST", "/api/hook") => {
            let v: Value = serde_json::from_slice(&req.body).unwrap_or(Value::Null);
            if !v.is_object() {
                return reply(&s, 400, &json!({"error": "json"}));
            }
            // A blocking PermissionRequest can take up to approve_timeout: keep the socket open.
            s.set_write_timeout(Some(Duration::from_secs(10))).ok();
            reply(&s, 200, &sessions::on_hook(&v))
        }
        ("POST", "/api/notify") => {
            let (title, text) = match serde_json::from_slice::<Value>(&req.body) {
                Ok(v) if v.is_object() => (
                    v["title"].as_str().unwrap_or("").to_string(),
                    v["text"].as_str().or(v["message"].as_str()).or(v["body"].as_str()).unwrap_or("").to_string(),
                ),
                _ => (String::new(), String::from_utf8_lossy(&req.body).to_string()),
            };
            let title: String = title.trim().chars().take(100).collect();
            let text: String = text.trim().chars().take(1000).collect();
            if title.is_empty() && text.is_empty() {
                return reply(&s, 400, &json!({"error": "empty"}));
            }
            events::push(json!({"t": "notify", "title": title, "text": text}));
            reply(&s, 200, &json!({"ok": true, "phones": state::clients()}))
        }
        _ => reply(&s, 404, &json!({"error": "not found"})),
    }
}
