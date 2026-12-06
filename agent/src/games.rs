//! Installed games: Steam (libraryfolders.vdf + appmanifest_*.acf), Epic (launcher manifests),
//! Ubisoft Connect (registry). Each comes with a launch URL and an icon reference.

use serde_json::{json, Value};
use std::path::{Path, PathBuf};
use windows_sys::Win32::System::Registry::*;

pub struct Game {
    pub id: String,
    pub name: String,
    pub source: &'static str,
    pub launch: String,
    pub icon: Value,
    /// Install folder (lowercase): a foreground exe inside it means this game is running.
    pub dir: Option<String>,
}

impl Game {
    pub fn to_json(&self) -> Value {
        json!({"id": self.id, "name": self.name, "source": self.source, "launch": self.launch, "icon": self.icon})
    }
}

/// Not games: redistributables, SDK samples.
const SKIP_STEAM: [&str; 3] = ["228980", "480", "1070560"];

pub fn scan() -> Vec<Game> {
    let mut v = steam();
    v.extend(epic());
    v.extend(ubisoft());
    v.sort_by(|a, b| a.name.to_lowercase().cmp(&b.name.to_lowercase()));
    v
}

fn reg_string(root: HKEY, path: &str, name: &str) -> Option<String> {
    use crate::util::w;
    unsafe {
        let mut buf = vec![0u16; 1024];
        let mut size = (buf.len() * 2) as u32;
        let st = RegGetValueW(root, w(path).as_ptr(), w(name).as_ptr(), RRF_RT_REG_SZ, std::ptr::null_mut(), buf.as_mut_ptr() as _, &mut size);
        if st != 0 {
            return None;
        }
        let n = (size as usize / 2).saturating_sub(1);
        Some(String::from_utf16_lossy(&buf[..n])).filter(|s| !s.is_empty())
    }
}

/// Very small VDF/ACF reader: all `"key" "value"` pairs in order.
fn vdf_pairs(text: &str) -> Vec<(String, String)> {
    let mut out = Vec::new();
    for line in text.lines() {
        let parts: Vec<&str> = line.split('"').collect();
        if parts.len() >= 5 {
            out.push((parts[1].to_lowercase(), parts[3].replace("\\\\", "\\")));
        }
    }
    out
}

fn steam() -> Vec<Game> {
    let Some(root) = reg_string(HKEY_CURRENT_USER, "Software\\Valve\\Steam", "SteamPath") else { return vec![] };
    let root = PathBuf::from(root.replace('/', "\\"));
    let mut libs = vec![root.clone()];
    if let Ok(t) = std::fs::read_to_string(root.join("steamapps\\libraryfolders.vdf")) {
        for (k, v) in vdf_pairs(&t) {
            if k == "path" {
                let p = PathBuf::from(v);
                if !libs.iter().any(|l| l.to_string_lossy().eq_ignore_ascii_case(&p.to_string_lossy())) {
                    libs.push(p);
                }
            }
        }
    }
    let cache = root.join("appcache\\librarycache");
    let mut out = Vec::new();
    for lib in libs {
        let Ok(rd) = std::fs::read_dir(lib.join("steamapps")) else { continue };
        for e in rd.flatten() {
            let name = e.file_name().to_string_lossy().to_string();
            if !(name.starts_with("appmanifest_") && name.ends_with(".acf")) {
                continue;
            }
            let Ok(t) = std::fs::read_to_string(e.path()) else { continue };
            let pairs = vdf_pairs(&t);
            let get = |k: &str| pairs.iter().find(|(kk, _)| kk == k).map(|(_, v)| v.clone());
            let (Some(appid), Some(title)) = (get("appid"), get("name")) else { continue };
            if SKIP_STEAM.contains(&appid.as_str()) {
                continue;
            }
            let install = get("installdir").map(|d| lib.join("steamapps").join("common").join(d));
            let dir = install.as_ref().map(|d| d.display().to_string().to_lowercase());
            let icon = steam_cover(&cache, &appid)
                .map(|p| json!({"kind": "file", "path": p}))
                .or_else(|| install.as_deref().and_then(biggest_exe).map(|p| json!({"kind": "path", "path": p.display().to_string()})))
                .unwrap_or(Value::Null);
            out.push(Game { id: format!("steam:{appid}"), name: title, source: "Steam", launch: format!("steam://rungameid/{appid}"), icon, dir });
        }
    }
    out
}

fn steam_cover(cache: &Path, appid: &str) -> Option<String> {
    let candidates = [
        cache.join(appid).join("library_600x900.jpg"),
        cache.join(format!("{appid}_library_600x900.jpg")),
        cache.join(appid).join("header.jpg"),
        cache.join(format!("{appid}_header.jpg")),
    ];
    if let Some(p) = candidates.iter().find(|p| p.is_file()) {
        return Some(p.display().to_string());
    }
    // Newer clients put covers one level deeper, under hashed folders and newer names:
    // librarycache/<appid>/<hash>/library_capsule.jpg (or library_600x900.jpg, library_header.jpg).
    let dirs: Vec<PathBuf> = std::fs::read_dir(cache.join(appid)).ok()?.flatten().map(|e| e.path()).filter(|p| p.is_dir()).collect();
    for name in ["library_600x900.jpg", "library_capsule.jpg", "library_header.jpg", "header.jpg"] {
        if let Some(p) = dirs.iter().map(|d| d.join(name)).find(|p| p.is_file()) {
            return Some(p.display().to_string());
        }
    }
    None
}

/// The biggest exe in a game folder: its icon is the game's icon when there's no cover.
fn biggest_exe(dir: &Path) -> Option<PathBuf> {
    std::fs::read_dir(dir)
        .ok()?
        .flatten()
        .filter(|e| e.path().extension().and_then(|x| x.to_str()).map_or(false, |x| x.eq_ignore_ascii_case("exe")))
        .max_by_key(|e| e.metadata().map(|m| m.len()).unwrap_or(0))
        .map(|e| e.path())
}

fn epic() -> Vec<Game> {
    let dir = Path::new("C:\\ProgramData\\Epic\\EpicGamesLauncher\\Data\\Manifests");
    let Ok(rd) = std::fs::read_dir(dir) else { return vec![] };
    let mut out = Vec::new();
    for e in rd.flatten() {
        if e.path().extension().and_then(|x| x.to_str()) != Some("item") {
            continue;
        }
        let Some(v) = std::fs::read_to_string(e.path()).ok().and_then(|t| serde_json::from_str::<Value>(&t).ok()) else { continue };
        let s = |k: &str| v[k].as_str().unwrap_or("").to_string();
        let (ns, item, app) = (s("CatalogNamespace"), s("CatalogItemId"), s("AppName"));
        if app.is_empty() || v["bIsApplication"].as_bool() == Some(false) {
            continue;
        }
        let exe = Path::new(&s("InstallLocation")).join(s("LaunchExecutable"));
        out.push(Game {
            id: format!("epic:{app}"),
            name: s("DisplayName"),
            source: "Epic",
            launch: format!("com.epicgames.launcher://apps/{ns}%3A{item}%3A{app}?action=launch&silent=true"),
            icon: json!({"kind": "path", "path": exe.display().to_string()}),
            dir: Some(s("InstallLocation").to_lowercase()).filter(|d| !d.is_empty()),
        });
    }
    out
}

fn ubisoft() -> Vec<Game> {
    let base = "SOFTWARE\\WOW6432Node\\Ubisoft\\Launcher\\Installs";
    let mut out = Vec::new();
    unsafe {
        let mut k: HKEY = std::ptr::null_mut();
        if RegOpenKeyExW(HKEY_LOCAL_MACHINE, crate::util::w(base).as_ptr(), 0, KEY_READ, &mut k) != 0 {
            return out;
        }
        let mut i = 0u32;
        loop {
            let mut name = [0u16; 64];
            let mut len = name.len() as u32;
            if RegEnumKeyExW(k, i, name.as_mut_ptr(), &mut len, std::ptr::null(), std::ptr::null_mut(), std::ptr::null_mut(), std::ptr::null_mut()) != 0 {
                break;
            }
            i += 1;
            let id = String::from_utf16_lossy(&name[..len as usize]);
            let Some(dir) = reg_string(HKEY_LOCAL_MACHINE, &format!("{base}\\{id}"), "InstallDir") else { continue };
            let dir = PathBuf::from(dir.replace('/', "\\"));
            let title = dir.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_else(|| format!("Ubisoft {id}"));
            // Icon: the biggest exe in the game folder.
            let exe = std::fs::read_dir(&dir)
                .ok()
                .into_iter()
                .flatten()
                .flatten()
                .filter(|e| e.path().extension().and_then(|x| x.to_str()).map_or(false, |x| x.eq_ignore_ascii_case("exe")))
                .max_by_key(|e| e.metadata().map(|m| m.len()).unwrap_or(0))
                .map(|e| e.path());
            out.push(Game {
                id: format!("ubisoft:{id}"),
                name: title,
                source: "Ubisoft",
                launch: format!("uplay://launch/{id}/0"),
                dir: Some(dir.display().to_string().to_lowercase()),
                icon: exe.map(|p| json!({"kind": "path", "path": p.display().to_string()})).unwrap_or(Value::Null),
            });
        }
        RegCloseKey(k);
    }
    out
}

/// Start-menu shortcuts, for "add an app" on the phone: [(name, .lnk path)].
pub fn apps() -> Vec<Value> {
    let mut roots = Vec::new();
    if let Ok(p) = std::env::var("ProgramData") {
        roots.push(PathBuf::from(p).join("Microsoft\\Windows\\Start Menu\\Programs"));
    }
    if let Ok(p) = std::env::var("APPDATA") {
        roots.push(PathBuf::from(p).join("Microsoft\\Windows\\Start Menu\\Programs"));
    }
    let mut out: Vec<(String, String)> = Vec::new();
    fn walk(dir: &Path, depth: u32, out: &mut Vec<(String, String)>) {
        let Ok(rd) = std::fs::read_dir(dir) else { return };
        for e in rd.flatten() {
            let p = e.path();
            if p.is_dir() {
                if depth < 3 && !p.file_name().map_or(false, |n| n.eq_ignore_ascii_case("Startup")) {
                    walk(&p, depth + 1, out);
                }
            } else if p.extension().and_then(|x| x.to_str()).map_or(false, |x| x.eq_ignore_ascii_case("lnk")) {
                let name = p.file_stem().unwrap_or_default().to_string_lossy().to_string();
                let low = name.to_lowercase();
                if low.contains("uninstall") || low.contains("удал") || low.contains("readme") {
                    continue;
                }
                if !out.iter().any(|(n, _)| n.eq_ignore_ascii_case(&name)) {
                    out.push((name, p.display().to_string()));
                }
            }
        }
    }
    for r in roots {
        walk(&r, 0, &mut out);
    }
    out.sort_by(|a, b| a.0.to_lowercase().cmp(&b.0.to_lowercase()));
    out.into_iter().map(|(n, p)| json!({"name": n, "target": p, "icon": {"kind": "path", "path": p}})).collect()
}

static DIRS: std::sync::Mutex<Option<(std::time::Instant, Vec<(String, String)>)>> = std::sync::Mutex::new(None);

/// Library game whose folder contains this exe path (cached for 10 minutes).
pub fn running_game(exe_path: &str) -> Option<String> {
    let p = exe_path.to_lowercase();
    let mut g = DIRS.lock().unwrap();
    if g.as_ref().map_or(true, |(t, _)| t.elapsed() > std::time::Duration::from_secs(600)) {
        let list = scan().into_iter().filter_map(|g| Some((g.dir?, g.name))).filter(|(d, _)| d.len() > 3).collect();
        *g = Some((std::time::Instant::now(), list));
    }
    g.as_ref()?.1.iter().find(|(d, _)| p.starts_with(&format!("{}\\", d.trim_end_matches('\\')))).map(|(_, n)| n.clone())
}
