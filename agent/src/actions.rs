//! Executes tiles. Only tiles stored in layout.json can run (the phone sends a tile id).
//! A launch target that wasn't approved yet asks on the PC first ("Разрешить запуск …?");
//! "Да" adds it to the whitelist.

use crate::{audio, iconx, input, layout, util};
use serde_json::Value;
use std::sync::Mutex;
use std::time::Duration;
use windows_sys::Win32::UI::WindowsAndMessaging::*;

static PROMPT: Mutex<()> = Mutex::new(());

pub fn run_tile(id: &str, device: &str) {
    let Some(t) = layout::find_tile(id) else { return };
    let device = device.to_string();
    let _ = std::thread::Builder::new().name("action".into()).stack_size(256 * 1024).spawn(move || match t["type"].as_str() {
        Some("button") => run_action(&t["action"], &device, 0),
        Some("toggle") => match t["toggle"].as_str() {
            Some("mic") => audio::toggle_mic(),
            Some("mute") => audio::toggle_mute(),
            _ => {}
        },
        _ => {}
    });
}

fn confirm(target: &str, args: &str, device: &str) -> bool {
    let _g = PROMPT.lock().unwrap();
    if layout::is_allowed(target) {
        return true;
    }
    let text = crate::tr!(
        format!(
            "Телефон «{device}» хочет запустить:\n\n{target} {args}\n\nРазрешить? После «Да» этот путь запоминается и больше не спрашивается."
        ),
        format!(
            "Phone \"{device}\" wants to run:\n\n{target} {args}\n\nAllow? After \"Yes\" this path is remembered and you won't be asked again."
        )
    );
    let r = unsafe {
        MessageBoxW(
            std::ptr::null_mut(),
            util::w(&text).as_ptr(),
            util::w(crate::tr!("PocketDeck — разрешить запуск?", "PocketDeck — allow launch?")).as_ptr(),
            MB_YESNO | MB_ICONQUESTION | MB_TOPMOST | MB_SETFOREGROUND | MB_DEFBUTTON2,
        )
    };
    if r == IDYES {
        layout::allow(target);
        true
    } else {
        false
    }
}

fn run_action(a: &Value, device: &str, depth: u32) {
    let s = |k: &str| a[k].as_str().unwrap_or("").to_string();
    match a["kind"].as_str() {
        Some("launch") => {
            let (target, args) = (s("target"), s("args"));
            if !target.is_empty() && (layout::is_allowed(&target) || confirm(&target, &args, device)) {
                input::launch(&target, &args);
            }
        }
        Some("hotkey") => input::hotkey(&s("keys")),
        Some("media") => input::media(&s("action")),
        Some("macro") if depth == 0 => {
            for step in a["steps"].as_array().into_iter().flatten().take(50) {
                if step["kind"] == "wait" {
                    std::thread::sleep(Duration::from_millis(step["ms"].as_u64().unwrap_or(0).min(30_000)));
                } else {
                    run_action(step, device, depth + 1);
                }
            }
        }
        Some("power") => power(&s("what")),
        Some("screenshot") => {
            screenshot();
        }
        _ => {}
    }
}

/// The phone asks for confirmation before sending these.
fn power(what: &str) {
    use std::os::windows::process::CommandExt;
    match what {
        "lock" => unsafe {
            windows_sys::Win32::System::Shutdown::LockWorkStation();
        },
        "sleep" => unsafe {
            windows_sys::Win32::System::Power::SetSuspendState(0, 0, 0);
        },
        "shutdown" => {
            let _ = std::process::Command::new("shutdown").args(["/s", "/t", "0"]).creation_flags(0x0800_0000).spawn();
        }
        _ => {}
    }
}

/// Whole virtual screen -> Pictures\Screenshots\Screenshot_<time>.png. Returns the file path.
pub fn screenshot() -> Option<String> {
    use windows_sys::Win32::Graphics::Gdi::*;
    unsafe {
        let (x, y) = (GetSystemMetrics(SM_XVIRTUALSCREEN), GetSystemMetrics(SM_YVIRTUALSCREEN));
        let (w, h) = (GetSystemMetrics(SM_CXVIRTUALSCREEN), GetSystemMetrics(SM_CYVIRTUALSCREEN));
        let screen = GetDC(std::ptr::null_mut());
        let mem = CreateCompatibleDC(screen);
        let bmp = CreateCompatibleBitmap(screen, w, h);
        let old = SelectObject(mem, bmp);
        BitBlt(mem, 0, 0, w, h, screen, x, y, SRCCOPY | CAPTUREBLT);
        SelectObject(mem, old);
        let mut bmi: BITMAPINFO = std::mem::zeroed();
        bmi.bmiHeader.biSize = std::mem::size_of::<BITMAPINFOHEADER>() as u32;
        bmi.bmiHeader.biWidth = w;
        bmi.bmiHeader.biHeight = -h;
        bmi.bmiHeader.biPlanes = 1;
        bmi.bmiHeader.biBitCount = 32;
        let mut px = vec![0u8; (w * h * 4) as usize];
        GetDIBits(mem, bmp, 0, h as u32, px.as_mut_ptr() as _, &mut bmi, DIB_RGB_COLORS);
        DeleteObject(bmp);
        DeleteDC(mem);
        ReleaseDC(std::ptr::null_mut(), screen);
        let rgb: Vec<u8> = px.chunks(4).flat_map(|p| [p[2], p[1], p[0]]).collect();
        let png = iconx::encode(w as u32, h as u32, &rgb, png::ColorType::Rgb)?;
        let dir = pictures_dir().join("Screenshots");
        let _ = std::fs::create_dir_all(&dir);
        let name = format!("Screenshot_{}.png", util::local_timestamp().replace([':', ' '], "-"));
        let path = dir.join(name);
        std::fs::write(&path, png).ok()?;
        Some(path.display().to_string())
    }
}

fn pictures_dir() -> std::path::PathBuf {
    use windows::Win32::UI::Shell::{FOLDERID_Pictures, SHGetKnownFolderPath, KF_FLAG_DEFAULT};
    unsafe {
        if let Ok(p) = SHGetKnownFolderPath(&FOLDERID_Pictures, KF_FLAG_DEFAULT, None) {
            let s = p.to_string().unwrap_or_default();
            windows::Win32::System::Com::CoTaskMemFree(Some(p.0 as _));
            if !s.is_empty() {
                return s.into();
            }
        }
    }
    std::path::PathBuf::from(std::env::var("USERPROFILE").unwrap_or_default()).join("Pictures")
}
