//! layout.json next to the exe is the single source of truth for profiles, pages and tiles.
//! The phone downloads it, edits it and uploads it back; the agent validates and stores it.
//!
//! Shape (all ids are strings):
//! { "version":1, "rev":N, "pcName":"Работа", "activeProfile":"work", "autoSwitch":false,
//!   "profiles":[{ "id","name","match":["game.exe"],
//!     "pages":[{ "id","name","cols":5,"rows":3,
//!       "tiles":[{ "id","x","y","w","h","type":"button|info|toggle|volume","title","showLabel",
//!                  "icon":{"kind":"path|file|res|stored|builtin",...}|null,
//!                  "style":{"glass":true,"color":"#RRGGBB"|null},
//!                  "action":{...}, "info":"cpu", "toggle":"mic", "volume":{"target":"master|apps"},
//!                  "device":"bt:0123456789AB" (info "battery") }]}]}]}
//! Info kinds: lyrics clock claude cpu gpu ram headset mouse battery.
//! Actions: {"kind":"launch","target","args"} {"kind":"hotkey","keys"} {"kind":"media","action"}
//!          {"kind":"macro","steps":[action | {"kind":"wait","ms"}]} {"kind":"power","what":"lock|sleep|shutdown"}
//!          {"kind":"screenshot"}

use crate::{crypto, devices, games, gpu, sources, util};
use serde_json::{json, Value};
use std::collections::BTreeSet;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Mutex;
use std::time::SystemTime;

static LAYOUT: Mutex<Option<Value>> = Mutex::new(None);
pub static REV: AtomicU64 = AtomicU64::new(0);
static ALLOWED: Mutex<Option<BTreeSet<String>>> = Mutex::new(None);
/// layout.json modification time we last read or wrote (to pick up hand edits).
static MTIME: Mutex<Option<SystemTime>> = Mutex::new(None);
const MAX_BYTES: usize = 1024 * 1024;

pub const TASKMGR: &str = "C:\\Windows\\System32\\Taskmgr.exe";
/// Windows 11 "Desktop" icon (imageres.dll resource 183).
pub fn desktop_icon() -> Value {
    json!({"kind": "res", "path": "C:\\Windows\\System32\\imageres.dll", "id": 183})
}

/// Battery info tile: the HID devices keep their old kinds, anything else is "battery" + id.
fn battery_info(id: &str, name: &str) -> Value {
    match id {
        sources::HYPERX => json!({"type": "info", "info": "headset", "title": crate::tr!("Наушники", "Headset")}),
        sources::ATTACK_SHARK => json!({"type": "info", "info": "mouse", "title": crate::tr!("Мышь", "Mouse")}),
        _ => json!({"type": "info", "info": "battery", "device": id, "title": name}),
    }
}

pub fn default_pc_name() -> String {
    std::env::var("COMPUTERNAME").unwrap_or_else(|_| crate::tr!("ПК", "PC").into())
}

/// Name shown on the phone and in the tray ("pcName" in layout.json; default: computer name).
pub fn pc_name() -> String {
    LAYOUT.lock().unwrap().as_ref().and_then(|v| v["pcName"].as_str().map(str::trim).filter(|s| !s.is_empty()).map(str::to_string)).unwrap_or_else(default_pc_name)
}

pub fn set_pc_name(name: &str) {
    let name = name.trim().chars().take(40).collect::<String>();
    let mut l = get();
    if l.is_null() || name.is_empty() {
        return;
    }
    let base = l["rev"].as_u64().unwrap_or(0);
    l["pcName"] = json!(name);
    let _ = save(l, base);
}

/// Re-reads layout.json if it was edited by hand (e.g. to type a custom PC name).
pub fn reload_if_changed() {
    let m = std::fs::metadata(path()).and_then(|m| m.modified()).ok();
    if m.is_some() && m != *MTIME.lock().unwrap() {
        let Some(v) = std::fs::read_to_string(path()).ok().and_then(|t| serde_json::from_str::<Value>(&t).ok()).filter(valid) else {
            *MTIME.lock().unwrap() = m; // broken edit: keep what we have
            return;
        };
        let rev = REV.load(Ordering::Relaxed).max(v["rev"].as_u64().unwrap_or(0)) + 1;
        let mut v = v;
        v["rev"] = json!(rev);
        *LAYOUT.lock().unwrap() = Some(v);
        REV.store(rev, Ordering::Relaxed);
        *MTIME.lock().unwrap() = m;
    }
}

fn path() -> std::path::PathBuf {
    util::exe_dir().join("layout.json")
}

pub fn new_id(prefix: &str) -> String {
    format!("{prefix}{}", crypto::hex(&crypto::random(4)))
}

fn tile(x: i64, y: i64, w: i64, h: i64, mut body: Value) -> Value {
    let o = body.as_object_mut().unwrap();
    o.insert("id".into(), json!(new_id("t")));
    for (k, v) in [("x", x), ("y", y), ("w", w), ("h", h)] {
        o.insert(k.into(), json!(v));
    }
    o.entry("showLabel").or_insert(json!(true));
    o.entry("style").or_insert(json!({"glass": true, "color": null}));
    o.entry("icon").or_insert(Value::Null);
    body
}

fn info(x: i64, y: i64, w: i64, h: i64, kind: &str, title: &str) -> Value {
    tile(x, y, w, h, json!({"type": "info", "info": kind, "title": title}))
}

fn button(x: i64, y: i64, title: &str, action: Value, icon: Value) -> Value {
    tile(x, y, 1, 1, json!({"type": "button", "title": title, "action": action, "icon": icon}))
}

fn media(x: i64, y: i64, action: &str, title: &str, builtin: &str) -> Value {
    tile(x, y, 1, 1, json!({"type": "button", "title": title, "showLabel": false,
        "action": {"kind": "media", "action": action}, "icon": {"kind": "builtin", "name": builtin}}))
}

fn page(name: &str, cols: i64, rows: i64, tiles: Vec<Value>) -> Value {
    json!({"id": new_id("p"), "name": name, "cols": cols, "rows": rows, "tiles": tiles})
}

fn taskmgr(x: i64, y: i64) -> Value {
    button(x, y, crate::tr!("Диспетчер", "Task Manager"), json!({"kind": "hotkey", "keys": "ctrl+shift+esc"}), json!({"kind": "path", "path": TASKMGR}))
}

fn desktop(x: i64, y: i64) -> Value {
    button(x, y, crate::tr!("Рабочий стол", "Desktop"), json!({"kind": "hotkey", "keys": "win+d"}), desktop_icon())
}

/// Old buttons.toml (if any) becomes tiles; its actions were written by the user on the PC,
/// so their launch targets are pre-approved.
fn migrated_buttons() -> Vec<Value> {
    #[derive(serde::Deserialize)]
    struct B {
        name: String,
        hotkey: Option<String>,
        launch: Option<String>,
        #[serde(default)]
        args: String,
        media: Option<String>,
    }
    #[derive(serde::Deserialize)]
    struct F {
        #[serde(default)]
        button: Vec<B>,
    }
    let Ok(text) = std::fs::read_to_string(util::exe_dir().join("buttons.toml")) else { return vec![] };
    let Ok(f) = toml::from_str::<F>(&text) else { return vec![] };
    f.button
        .into_iter()
        .enumerate()
        .filter_map(|(i, b)| {
            let (x, y) = ((i % 4) as i64, (i / 4) as i64);
            let (action, icon) = if let Some(k) = b.hotkey {
                let icon = match k.as_str() {
                    "ctrl+shift+esc" => json!({"kind": "path", "path": TASKMGR}),
                    "win+d" => desktop_icon(),
                    _ => Value::Null,
                };
                (json!({"kind": "hotkey", "keys": k}), icon)
            } else if let Some(l) = b.launch {
                allow(&l);
                (json!({"kind": "launch", "target": l, "args": b.args}), json!({"kind": "path", "path": l}))
            } else if let Some(m) = b.media {
                (json!({"kind": "media", "action": m}), Value::Null)
            } else {
                return None;
            };
            Some(button(x, y, &b.name, action, icon))
        })
        .collect()
}

fn default_layout() -> Value {
    let mut buttons = migrated_buttons();
    if buttons.is_empty() {
        buttons = vec![taskmgr(0, 0), desktop(1, 0)];
    }
    let bx = buttons.len() as i64;
    buttons.push(tile(bx % 4, bx / 4, 1, 1, json!({"type": "toggle", "toggle": "mic", "title": crate::tr!("Микрофон", "Mic")})));
    buttons.push(tile((bx + 1) % 4, (bx + 1) / 4, 1, 1, json!({"type": "toggle", "toggle": "mute", "title": crate::tr!("Звук", "Sound")})));
    buttons.push(tile(0, 2, 2, 1, json!({"type": "volume", "volume": {"target": "master"}, "title": crate::tr!("Громкость", "Volume")})));
    buttons.push(info(2, 2, 2, 1, "clock", crate::tr!("Часы", "Clock")));

    // Info tiles for what this PC actually has: found battery devices, GPU only if there is one.
    let mut dev_tiles: Vec<(String, Value)> = sources::detect()
        .into_iter()
        .map(|(id, name, _)| (name.clone(), battery_info(&id, &name)))
        .collect();
    dev_tiles.truncate(3);
    let has_gpu = gpu::GpuMonitor::open().is_some();
    let hw = |with_claude: bool| -> Vec<Value> {
        let mut v: Vec<Value> = dev_tiles.iter().map(|(_, t)| t.clone()).collect();
        if with_claude {
            v.push(json!({"type": "info", "info": "claude", "title": "Claude"}));
        }
        v.push(json!({"type": "info", "info": "cpu", "title": "CPU"}));
        if has_gpu {
            v.push(json!({"type": "info", "info": "gpu", "title": "GPU"}));
        }
        v.push(json!({"type": "info", "info": "ram", "title": "RAM"}));
        v
    };

    let mut work_tiles = vec![info(0, 0, 2, 2, "lyrics", crate::tr!("Лирика", "Lyrics"))];
    for (i, body) in hw(true).into_iter().take(6).enumerate() {
        work_tiles.push(tile(2 + (i % 3) as i64, (i / 3) as i64, 1, 1, body));
    }
    work_tiles.extend([
        media(0, 2, "prev", crate::tr!("Назад", "Previous"), "prev"),
        media(1, 2, "playpause", crate::tr!("Пауза", "Pause"), "playpause"),
        media(2, 2, "next", crate::tr!("Вперёд", "Next"), "next"),
        taskmgr(3, 2),
        desktop(4, 2),
    ]);
    let work = page(crate::tr!("Главная", "Home"), 5, 3, work_tiles);

    // Games profile: hardware tiles + the first installed games.
    let mut game_tiles: Vec<Value> = hw(false).into_iter().take(5).enumerate().map(|(i, b)| tile(i as i64, 0, 1, 1, b)).collect();
    for (i, g) in games::scan().into_iter().take(5).enumerate() {
        allow(&g.launch);
        game_tiles.push(tile(i as i64, 1, 1, 2, json!({"type": "button", "title": g.name,
            "action": {"kind": "launch", "target": g.launch, "args": ""}, "icon": g.icon})));
    }

    let music = page(
        crate::tr!("Музыка", "Music"),
        5,
        3,
        vec![
            info(0, 0, 3, 3, "lyrics", crate::tr!("Лирика", "Lyrics")),
            media(3, 0, "prev", crate::tr!("Назад", "Previous"), "prev"),
            media(4, 0, "next", crate::tr!("Вперёд", "Next"), "next"),
            media(3, 1, "playpause", crate::tr!("Пауза", "Pause"), "playpause"),
            tile(4, 1, 1, 1, json!({"type": "toggle", "toggle": "mute", "title": crate::tr!("Звук", "Sound")})),
            tile(3, 2, 2, 1, json!({"type": "volume", "volume": {"target": "master"}, "title": crate::tr!("Громкость", "Volume")})),
        ],
    );

    json!({
        "version": 1,
        "rev": 1,
        "pcName": default_pc_name(),
        "activeProfile": "work",
        "autoSwitch": false,
        "profiles": [
            {"id": "work", "name": crate::tr!("Работа", "Work"), "match": [], "pages": [work, page(crate::tr!("Кнопки", "Buttons"), 4, 3, buttons)]},
            {"id": "games", "name": crate::tr!("Игры", "Games"), "match": [], "pages": [page(crate::tr!("Игры", "Games"), 5, 3, game_tiles)]},
            {"id": "music", "name": crate::tr!("Музыка", "Music"), "match": ["spotify.exe"], "pages": [music]},
        ]
    })
}

pub fn load() {
    let v = std::fs::read_to_string(path())
        .ok()
        .and_then(|t| serde_json::from_str::<Value>(&t).ok())
        .filter(valid);
    let mut v = match v {
        Some(v) => v,
        None => {
            let d = default_layout();
            write(&d);
            d
        }
    };
    if fill_game_icons(&mut v) {
        let rev = v["rev"].as_u64().unwrap_or(1) + 1;
        v["rev"] = rev.into();
        write(&v);
    }
    REV.store(v["rev"].as_u64().unwrap_or(1), Ordering::Relaxed);
    *MTIME.lock().unwrap() = std::fs::metadata(path()).and_then(|m| m.modified()).ok();
    *LAYOUT.lock().unwrap() = Some(v);
}

/// Game tiles added while their cover couldn't be found (older agent, Steam cache not ready yet)
/// keep `"icon": null` for good: give them the library's cover or exe icon now. True if any changed.
fn fill_game_icons(v: &mut Value) -> bool {
    fn needs(t: &Value) -> bool {
        t["icon"].is_null() && t["action"]["kind"] == "launch" && t["action"]["target"].as_str().map_or(false, |s| s.contains("://"))
    }
    fn any(tiles: &Value) -> bool {
        tiles.as_array().map_or(false, |a| a.iter().any(|t| needs(t) || any(&t["items"])))
    }
    fn fill(tiles: &mut Value, games: &[crate::games::Game]) -> bool {
        let mut changed = false;
        for t in tiles.as_array_mut().into_iter().flatten() {
            if needs(t) {
                let target = t["action"]["target"].as_str().unwrap_or("").to_string();
                if let Some(g) = games.iter().find(|g| g.launch == target && !g.icon.is_null()) {
                    t["icon"] = g.icon.clone();
                    changed = true;
                }
            }
            changed |= fill(&mut t["items"], games);
        }
        changed
    }
    let pages = |v: &Value| -> bool {
        v["profiles"].as_array().into_iter().flatten().any(|p| p["pages"].as_array().into_iter().flatten().any(|pg| any(&pg["tiles"])))
    };
    if !pages(v) {
        return false; // no file system scan when nothing is missing
    }
    let games = crate::games::scan();
    let mut changed = false;
    for p in v["profiles"].as_array_mut().into_iter().flatten() {
        for pg in p["pages"].as_array_mut().into_iter().flatten() {
            changed |= fill(&mut pg["tiles"], &games);
        }
    }
    changed
}

fn write(v: &Value) {
    if let Ok(s) = serde_json::to_string_pretty(v) {
        let tmp = path().with_extension("json.tmp");
        if std::fs::write(&tmp, s).is_ok() {
            let _ = std::fs::rename(&tmp, path());
            *MTIME.lock().unwrap() = std::fs::metadata(path()).and_then(|m| m.modified()).ok();
        }
    }
}

fn valid(v: &Value) -> bool {
    let Some(profiles) = v["profiles"].as_array() else { return false };
    !profiles.is_empty()
        && profiles.iter().all(|p| {
            p["id"].is_string()
                && p["pages"].as_array().map_or(false, |pages| {
                    pages.iter().all(|pg| {
                        let (c, r) = (pg["cols"].as_i64().unwrap_or(0), pg["rows"].as_i64().unwrap_or(0));
                        (1..=8).contains(&c) && (1..=6).contains(&r) && pg["tiles"].is_array()
                    })
                })
        })
}

pub fn get() -> Value {
    LAYOUT.lock().unwrap().clone().unwrap_or(Value::Null)
}

/// Phone upload. Ok(new rev) or Err(reason). `base_rev` must match (no lost updates).
pub fn save(mut v: Value, base_rev: u64) -> Result<u64, &'static str> {
    if serde_json::to_vec(&v).map(|b| b.len()).unwrap_or(usize::MAX) > MAX_BYTES {
        return Err(crate::tr!("слишком большой layout", "layout too large"));
    }
    if !valid(&v) {
        return Err(crate::tr!("неверная структура layout", "invalid layout structure"));
    }
    let cur = REV.load(Ordering::Relaxed);
    if base_rev != cur {
        return Err("conflict");
    }
    let rev = cur + 1;
    v["rev"] = json!(rev);
    // Older phone apps don't know "pcName": keep the PC's name.
    if !v["pcName"].is_string() {
        if let Some(n) = LAYOUT.lock().unwrap().as_ref().and_then(|l| l["pcName"].as_str().map(str::to_string)) {
            v["pcName"] = json!(n);
        }
    }
    v["version"] = json!(1);
    // Commands are PC-only: whatever the phone sent, keep the PC's list.
    match LAYOUT.lock().unwrap().as_ref().map(|l| l["commands"].clone()) {
        Some(c) if !c.is_null() => v["commands"] = c,
        _ => {
            if let Some(o) = v.as_object_mut() {
                o.remove("commands");
            }
        }
    }
    write(&v);
    *LAYOUT.lock().unwrap() = Some(v);
    REV.store(rev, Ordering::Relaxed);
    Ok(rev)
}

/// (id, PowerShell text, every seconds) from "commands" in layout.json.
pub fn commands() -> Vec<(String, String, u64)> {
    let l = LAYOUT.lock().unwrap();
    let Some(a) = l.as_ref().and_then(|v| v["commands"].as_array().cloned()) else { return vec![] };
    a.iter()
        .filter_map(|c| Some((c["id"].as_str()?.to_string(), c["cmd"].as_str()?.to_string(), c["every"].as_u64().unwrap_or(30))))
        .collect()
}

fn walk_tiles(t: &Value, f: &mut dyn FnMut(&Value)) {
    f(t);
    for c in t["items"].as_array().into_iter().flatten() {
        f(c);
    }
}

/// Command ids used by tiles (incl. Smart Stack items) of the active profile.
pub fn used_commands() -> BTreeSet<String> {
    let active = active_profile(crate::state::s().fg.lock().unwrap().as_deref());
    let l = LAYOUT.lock().unwrap();
    let mut out = BTreeSet::new();
    let Some(v) = l.as_ref() else { return out };
    for p in v["profiles"].as_array().into_iter().flatten() {
        if p["id"].as_str() != Some(active.as_str()) {
            continue;
        }
        for pg in p["pages"].as_array().into_iter().flatten() {
            for t in pg["tiles"].as_array().into_iter().flatten() {
                walk_tiles(t, &mut |x| {
                    if x["info"] == "command" {
                        if let Some(id) = x["command"].as_str() {
                            out.insert(id.to_string());
                        }
                    }
                });
            }
        }
    }
    out
}

pub fn find_tile(id: &str) -> Option<Value> {
    let l = LAYOUT.lock().unwrap();
    let v = l.as_ref()?;
    for p in v["profiles"].as_array()? {
        for pg in p["pages"].as_array()? {
            for t in pg["tiles"].as_array()? {
                if t["id"].as_str() == Some(id) {
                    return Some(t.clone());
                }
                for c in t["items"].as_array().into_iter().flatten() {
                    if c["id"].as_str() == Some(id) {
                        return Some(c.clone());
                    }
                }
            }
        }
    }
    None
}

/// Profile chosen by the foreground app when autoSwitch is on, else the saved active one.
pub fn active_profile(fg_exe: Option<&str>) -> String {
    let l = LAYOUT.lock().unwrap();
    let Some(v) = l.as_ref() else { return String::new() };
    let saved = v["activeProfile"].as_str().unwrap_or("").to_string();
    if v["autoSwitch"].as_bool() != Some(true) {
        return saved;
    }
    if let (Some(exe), Some(profiles)) = (fg_exe, v["profiles"].as_array()) {
        for p in profiles {
            let hit = p["match"].as_array().map_or(false, |m| m.iter().any(|x| x.as_str().map_or(false, |s| s.eq_ignore_ascii_case(exe))));
            if hit {
                return p["id"].as_str().unwrap_or("").to_string();
            }
        }
    }
    saved
}

// ------------------------------------------------------------------ launch whitelist

fn allowed_path() -> std::path::PathBuf {
    devices::data_dir().join("allowed.json")
}

fn with_allowed<R>(f: impl FnOnce(&mut BTreeSet<String>) -> R) -> R {
    let mut g = ALLOWED.lock().unwrap();
    if g.is_none() {
        let set = std::fs::read_to_string(allowed_path())
            .ok()
            .and_then(|t| serde_json::from_str::<BTreeSet<String>>(&t).ok())
            .unwrap_or_default();
        *g = Some(set);
    }
    f(g.as_mut().unwrap())
}

pub fn is_allowed(target: &str) -> bool {
    with_allowed(|s| s.contains(&target.to_lowercase()))
}

pub fn allow(target: &str) {
    with_allowed(|s| {
        if s.insert(target.to_lowercase()) {
            if let Ok(t) = serde_json::to_string_pretty(&*s) {
                let _ = std::fs::write(allowed_path(), t);
            }
        }
    });
}

