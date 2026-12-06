//! WebSocket server, protocol v2. Listens on 127.0.0.1:47800 (USB via `adb reverse`) and, once
//! Wi-Fi access is enabled (Private-profile firewall rule), on 0.0.0.0:47800.
//!
//! Every connection must authenticate before anything else is answered:
//!   server -> {"t":"hello","v":2,"pc","id","nonce"}
//!   client -> {"t":"auth","device","mac":HMAC(token, nonce)}            (paired phone)
//!          or {"t":"pair","key"|"code","name","cnonce"}                  (QR / 6-digit code)
//! Then: state push every 1.5 s, layout on change, and commands (run, media, volume, toggle,
//! layout.get/save, profile.set, games, apps, icon, icon.upload, refresh).

use crate::{actions, audio, battery, cmds, crypto, devices, events, games, httpapi, iconx, input, layout, net, procs, sessions, state};
use base64::Engine;
use serde_json::{json, Value};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::sync::atomic::Ordering;
use std::time::{Duration, Instant};
use tungstenite::handshake::server::{ErrorResponse, Request, Response};
use tungstenite::protocol::WebSocketConfig;
use tungstenite::{Error, Message, WebSocket};

pub const PORT: u16 = 47800;
const MAX_CLIENTS: usize = 6;
const PUSH_EVERY: Duration = Duration::from_millis(1500);
const AUTH_TIMEOUT: Duration = Duration::from_secs(20);
const B64: base64::engine::GeneralPurpose = base64::engine::general_purpose::STANDARD;

pub fn thread() {
    loop {
        let wifi = state::s().wifi.load(Ordering::Relaxed);
        let addr = if wifi { "0.0.0.0" } else { "127.0.0.1" };
        let Ok(l) = TcpListener::bind((addr, PORT)) else {
            std::thread::sleep(Duration::from_secs(5));
            continue;
        };
        l.set_nonblocking(true).ok();
        // Re-bind when Wi-Fi access is switched on/off.
        while state::s().wifi.load(Ordering::Relaxed) == wifi {
            match l.accept() {
                Ok((s, peer)) => {
                    s.set_nonblocking(false).ok();
                    if state::s().pending.load(Ordering::Relaxed) >= MAX_CLIENTS {
                        continue;
                    }
                    let _ = std::thread::Builder::new().name("ws-client".into()).stack_size(512 * 1024).spawn(move || {
                        // POST /api/notify from another machine (token checked there).
                        s.set_read_timeout(Some(Duration::from_secs(5))).ok();
                        let mut head = [0u8; 10];
                        if matches!(s.peek(&mut head), Ok(n) if n >= 10 && &head == b"POST /api/") {
                            httpapi::spawn(s, true);
                            return;
                        }
                        state::s().pending.fetch_add(1, Ordering::Relaxed);
                        let _ = client(s, peer);
                        state::s().pending.fetch_sub(1, Ordering::Relaxed);
                    });
                }
                Err(_) => std::thread::sleep(Duration::from_millis(250)),
            }
        }
    }
}

/// Counts as "phone connected" (metrics on) only after successful auth.
struct Authed;
impl Authed {
    fn new() -> Self {
        state::s().clients.fetch_add(1, Ordering::Relaxed);
        state::wake_workers();
        Authed
    }
}
impl Drop for Authed {
    fn drop(&mut self) {
        state::s().clients.fetch_sub(1, Ordering::Relaxed);
        state::wake_workers();
    }
}

type Ws = WebSocket<TcpStream>;

/// Push-to-talk of one phone: the mic is open only while the phone keeps saying "held"
/// (every 0.5 s). Release, silence for 1.5 s or a dropped connection mute it again.
#[derive(Default)]
struct Ptt {
    held: Option<Instant>,
}
impl Ptt {
    fn set(&mut self, on: bool) {
        if on {
            if self.held.is_none() {
                audio::set_mic_muted(false);
            }
            self.held = Some(Instant::now());
        } else if self.held.take().is_some() {
            audio::set_mic_muted(true);
        }
    }
    fn tick(&mut self) {
        if self.held.map_or(false, |t| t.elapsed() > Duration::from_millis(1500)) {
            self.set(false);
        }
    }
}
impl Drop for Ptt {
    fn drop(&mut self) {
        self.set(false);
    }
}

fn send(ws: &mut Ws, v: Value) -> Result<(), Error> {
    ws.send(Message::text(v.to_string()))
}

fn client(stream: TcpStream, peer: SocketAddr) -> Result<(), Error> {
    stream.set_nodelay(true).ok();
    stream.set_read_timeout(Some(Duration::from_secs(5))).ok();
    // Browsers always send Origin; refusing it keeps web pages away from this port.
    let check = |req: &Request, resp: Response| -> Result<Response, ErrorResponse> {
        if req.headers().contains_key("origin") {
            let mut r = ErrorResponse::new(Some("forbidden".into()));
            *r.status_mut() = tungstenite::http::StatusCode::FORBIDDEN;
            return Err(r);
        }
        Ok(resp)
    };
    let mut cfg = WebSocketConfig::default();
    cfg.max_message_size = Some(4 << 20);
    cfg.max_frame_size = Some(4 << 20);
    let mut ws = tungstenite::accept_hdr_with_config(stream, check, Some(cfg)).map_err(|_| Error::ConnectionClosed)?;
    ws.get_mut().set_read_timeout(Some(Duration::from_millis(250))).ok();

    let nonce = crypto::random(16);
    send(&mut ws, json!({
        "t": "hello", "v": 2,
        "pc": layout::pc_name(),
        "id": devices::agent_id(),
        "nonce": crypto::hex(&nonce),
        "usb": peer.ip().is_loopback(),
    }))?;

    // ---- authentication
    let started = Instant::now();
    let mut failures = 0;
    let (device_id, device_name) = loop {
        if started.elapsed() > AUTH_TIMEOUT || failures >= 3 {
            return Ok(());
        }
        let text = match ws.read() {
            Ok(Message::Text(t)) => t,
            Ok(Message::Close(_)) => return Ok(()),
            Ok(_) => continue,
            Err(Error::Io(e)) if would_block(&e) => continue,
            Err(e) => return Err(e),
        };
        let Ok(v) = serde_json::from_str::<Value>(&text) else { continue };
        let name = v["name"].as_str().unwrap_or(crate::tr!("Телефон", "Phone")).to_string();
        match v["t"].as_str() {
            Some("auth") => {
                let id = v["device"].as_str().unwrap_or("");
                match devices::verify(id, &nonce, v["mac"].as_str().unwrap_or("")) {
                    Some(n) => break (id.to_string(), n),
                    None => {
                        failures += 1;
                        send(&mut ws, json!({"t": "auth.failed"}))?;
                    }
                }
            }
            Some("pair") => {
                let cnonce = v["cnonce"].as_str().and_then(crypto::unhex).unwrap_or_default();
                if let Some(key) = v["key"].as_str() {
                    match devices::pair_with_key(key, &nonce, &cnonce, &name) {
                        Some(d) => {
                            send(&mut ws, json!({"t": "paired", "device": d.id}))?;
                            break (d.id, d.name);
                        }
                        None => {
                            failures += 1;
                            send(&mut ws, json!({"t": "pair.failed", "reason": crate::tr!("QR-код устарел, открой новый на ПК", "QR code expired, open a new one on the PC")}))?;
                        }
                    }
                } else if let Some(code) = v["code"].as_str() {
                    match devices::pair_with_code(code, &name) {
                        Ok((d, token)) => {
                            send(&mut ws, json!({"t": "paired", "device": d.id, "token": crypto::hex(&token)}))?;
                            break (d.id, d.name);
                        }
                        Err(reason) => {
                            failures += 1;
                            send(&mut ws, json!({"t": "pair.failed", "reason": reason}))?;
                        }
                    }
                }
            }
            _ => send(&mut ws, json!({"t": "error", "reason": "unauthorized"}))?,
        }
    };
    let _authed = Authed::new();
    send(&mut ws, json!({"t": "authed", "device": device_id, "name": device_name}))?;
    // Wake-on-LAN details: the phone keeps them to wake this PC from sleep / power-off.
    if let Some(mut w) = crate::wol::info() {
        w["t"] = json!("wol");
        send(&mut ws, w)?;
    }

    // ---- session
    let mut layout_rev = 0u64;
    let mut dev_ver = devices::VERSION.load(Ordering::Relaxed);
    let mut last_push = Instant::now() - PUSH_EVERY;
    let mut ev_seq = events::head();
    let mut ptt = Ptt::default();
    loop {
        match ws.read() {
            Ok(Message::Text(t)) => {
                if let Some(reply) = handle(&t, &device_name, &mut ptt) {
                    send(&mut ws, reply)?;
                }
            }
            Ok(Message::Close(_)) => return Ok(()),
            Ok(_) => {}
            Err(Error::Io(e)) if would_block(&e) => {}
            Err(e) => return Err(e),
        }
        // Revoked from the tray menu: drop the connection right away.
        let v = devices::VERSION.load(Ordering::Relaxed);
        if v != dev_ver {
            dev_ver = v;
            if !devices::exists(&device_id) {
                let _ = send(&mut ws, json!({"t": "revoked"}));
                let _ = ws.close(None);
                return Ok(());
            }
        }
        let rev = layout::REV.load(Ordering::Relaxed);
        if rev != layout_rev {
            layout_rev = rev;
            send(&mut ws, json!({"t": "layout", "layout": layout::get()}))?;
        }
        let (head, evs) = events::since(ev_seq);
        if head != ev_seq {
            ev_seq = head;
            for e in evs {
                send(&mut ws, e)?;
            }
        }
        ptt.tick();
        if last_push.elapsed() >= PUSH_EVERY {
            last_push = Instant::now();
            send(&mut ws, state_json())?;
        }
    }
}

fn would_block(e: &std::io::Error) -> bool {
    matches!(e.kind(), std::io::ErrorKind::WouldBlock | std::io::ErrorKind::TimedOut)
}

fn handle(text: &str, device: &str, ptt: &mut Ptt) -> Option<Value> {
    let v: Value = serde_json::from_str(text).ok()?;
    let s = |k: &str| v[k].as_str().unwrap_or("").to_string();
    match v["t"].as_str()? {
        "run" => actions::run_tile(&s("tile"), device),
        "media" => input::media(&s("a")),
        "volume" => {
            let val = v["value"].as_f64().unwrap_or(0.0) as f32;
            match s("target").as_str() {
                "master" => audio::set_master(val),
                app => audio::set_app(app, val),
            }
        }
        "toggle" => match s("what").as_str() {
            "mic" => audio::toggle_mic(),
            "mute" => audio::toggle_mute(),
            w if w.starts_with("app:") => audio::toggle_app_mute(&w[4..]),
            _ => {}
        },
        "layout.get" => return Some(json!({"t": "layout", "layout": layout::get()})),
        "layout.save" => {
            let base = v["rev"].as_u64().unwrap_or(0);
            return Some(match layout::save(v["layout"].clone(), base) {
                Ok(rev) => json!({"t": "layout.saved", "rev": rev}),
                Err(reason) => json!({"t": "layout.error", "reason": reason, "layout": layout::get()}),
            });
        }
        "profile.set" => {
            let mut l = layout::get();
            let base = l["rev"].as_u64().unwrap_or(0);
            l["activeProfile"] = json!(s("id"));
            let _ = layout::save(l, base);
        }
        "games" => return Some(json!({"t": "games", "items": games::scan().iter().map(|g| g.to_json()).collect::<Vec<_>>()})),
        "apps" => return Some(json!({"t": "apps", "items": games::apps()})),
        "icon" => {
            let r = v["ref"].clone();
            let key = s("req");
            let have = s("have");
            return Some(match iconx::get(&r) {
                Some(i) if !have.is_empty() && i.hash == have => json!({"t": "icon", "key": key, "hash": i.hash, "same": true}),
                Some(i) => json!({"t": "icon", "key": key, "hash": i.hash, "mime": i.mime, "data": B64.encode(&i.data)}),
                None => json!({"t": "icon", "key": key, "missing": true}),
            });
        }
        "icon.upload" => {
            let data = B64.decode(s("data")).ok()?;
            return Some(match iconx::store(&data) {
                Some(hash) => json!({"t": "icon.stored", "req": s("req"), "ref": {"kind": "stored", "hash": hash}}),
                None => json!({"t": "icon.stored", "req": s("req"), "error": crate::tr!("неподдерживаемая картинка", "unsupported image")}),
            });
        }
        "screenshot" => {
            let path = actions::screenshot();
            return Some(json!({"t": "screenshot", "path": path}));
        }
        "refresh" => state::request_battery_poll(),
        "ptt" => ptt.set(v["on"].as_bool().unwrap_or(false)),
        "type.text" => {
            let text = s("text");
            if !text.is_empty() {
                let _ = std::thread::Builder::new().name("type".into()).stack_size(128 * 1024).spawn(move || input::type_text(&text));
            }
        }
        "procs" => return Some(procs::top()),
        "proc.kill" => return Some(procs::kill(&s("id"))),
        "claude.decide" => {
            let ok = sessions::decide(&s("req"), v["allow"].as_bool().unwrap_or(false), v["confirmed"].as_bool().unwrap_or(false));
            return Some(json!({"t": "claude.decided", "req": s("req"), "ok": ok}));
        }
        _ => {}
    }
    None
}

pub fn state_json() -> Value {
    let dev = |d: &battery::DevState| json!({ "pct": d.pct, "chg": d.charging, "on": d.present, "age": d.age_secs(), "eta": d.eta_min() });
    let (bat, devs) = {
        let b = state::s().bat.lock().unwrap();
        let slot = |k: &str| b.slot(k).map_or(Value::Null, |d| dev(&d.state));
        let devs: Vec<Value> = b
            .devs
            .iter()
            .map(|d| {
                let mut v = dev(&d.state);
                v["id"] = json!(d.id);
                v["name"] = json!(d.name);
                v["kind"] = json!(d.kind);
                v
            })
            .collect();
        // "bat" keeps the old headset/mouse slots (null = no such device on this PC).
        (json!({ "headset": slot("headset"), "mouse": slot("mouse") }), devs)
    };
    let pc = state::s().pc.lock().unwrap().as_ref().map(|m| {
        json!({
            "cpu": (m.cpu as f64 * 10.0).round() / 10.0,
            "ram_used": m.ram_used,
            "ram_total": m.ram_total,
            "cpu_temp": m.cpu_temp.map(|t| t.round()),
            "gpu": m.gpu.as_ref().map(|g| json!({
                "name": g.name, "util": g.util, "temp": g.temp,
                "vram_used": g.vram_used, "vram_total": g.vram_total, "shared": g.shared,
            })),
        })
    });
    let claude = {
        let c = state::s().claude.lock().unwrap();
        let lim = |l: &Option<state::Limit>| l.as_ref().map(|l| json!({ "pct": l.pct, "reset": l.resets_at }));
        json!({ "five": lim(&c.five), "week": lim(&c.week), "err": c.error, "age": c.fetched.map(|t| t.elapsed().as_secs()) })
    };
    let fg = state::s().fg.lock().unwrap().clone();
    json!({
        "t": "state",
        "pcName": layout::pc_name(),
        "bat": bat,
        "devs": devs,
        "pc": pc,
        "claude": claude,
        "audio": state::s().audio.lock().unwrap().clone(),
        "fg": fg,
        "game": state::s().game.lock().unwrap().clone(),
        "profile": layout::active_profile(fg.as_deref()),
        "sessions": sessions::json(),
        "cmds": cmds::json(),
        "net": net::json(),
    })
}
