//! Real icons for tiles, as PNG: any exe / shortcut / folder / shell item via
//! IShellItemImageFactory (256 px), SHGetFileInfo as a fallback, icon resources from DLLs
//! (imageres.dll), image files as-is (Steam covers), and images uploaded from the phone.
//! Shell calls run on one STA worker thread.

use crate::{crypto, util};
use serde_json::Value;
use std::sync::mpsc::{channel, Sender};
use std::sync::{Mutex, OnceLock};
use std::time::Duration;
use windows::core::HSTRING;
use windows::Win32::Foundation::SIZE;
use windows::Win32::Graphics::Gdi::HBITMAP as WHBITMAP;
use windows::Win32::System::Com::{CoInitializeEx, COINIT_APARTMENTTHREADED};
use windows::Win32::UI::Shell::{IShellItemImageFactory, SHCreateItemFromParsingName, SIIGBF_BIGGERSIZEOK, SIIGBF_ICONONLY};
use windows_sys::Win32::Graphics::Gdi::*;
use windows_sys::Win32::UI::Shell::{SHGetFileInfoW, SHFILEINFOW, SHGFI_ICON, SHGFI_LARGEICON};
use windows_sys::Win32::UI::WindowsAndMessaging::*;

pub struct Icon {
    pub hash: String,
    pub mime: &'static str,
    pub data: Vec<u8>,
}

type Job = (Value, Sender<Option<Icon>>);
static WORKER: OnceLock<Mutex<Sender<Job>>> = OnceLock::new();

pub fn stored_dir() -> std::path::PathBuf {
    let d = util::exe_dir().join("icons");
    let _ = std::fs::create_dir_all(&d);
    d
}

pub fn get(r: &Value) -> Option<Icon> {
    let tx = WORKER
        .get_or_init(|| {
            let (tx, rx) = channel::<Job>();
            std::thread::Builder::new()
                .name("icons".into())
                .stack_size(512 * 1024)
                .spawn(move || {
                    unsafe {
                        let _ = CoInitializeEx(None, COINIT_APARTMENTTHREADED);
                    }
                    for (r, reply) in rx {
                        let _ = reply.send(render(&r));
                    }
                })
                .expect("icons thread");
            Mutex::new(tx)
        })
        .lock()
        .unwrap()
        .clone();
    let (rtx, rrx) = channel();
    tx.send((r.clone(), rtx)).ok()?;
    rrx.recv_timeout(Duration::from_secs(8)).ok().flatten()
}

fn icon(data: Vec<u8>, mime: &'static str) -> Icon {
    Icon { hash: crypto::hex(&crypto::sha256(&data)[..12]), mime, data }
}

fn render(r: &Value) -> Option<Icon> {
    let path = r["path"].as_str().unwrap_or("");
    match r["kind"].as_str()? {
        "file" => {
            let low = path.to_lowercase();
            let mime = if low.ends_with(".png") { "image/png" } else if low.ends_with(".jpg") || low.ends_with(".jpeg") { "image/jpeg" } else { return None };
            let data = std::fs::read(path).ok().filter(|d| d.len() < 3 * 1024 * 1024)?;
            Some(icon(data, mime))
        }
        "stored" => {
            let h = r["hash"].as_str()?;
            if !h.chars().all(|c| c.is_ascii_hexdigit()) {
                return None;
            }
            let p = stored_dir().join(format!("{h}.png"));
            Some(icon(std::fs::read(p).ok()?, "image/png"))
        }
        "res" => {
            let id = r["id"].as_i64()? as i32;
            let png = res_icon(path, id)?;
            Some(icon(png, "image/png"))
        }
        "path" => shell_png(path).or_else(|| fileinfo_png(path)).map(|p| icon(p, "image/png")),
        _ => None,
    }
}

/// Saves an image uploaded from the phone (PNG/JPEG) and returns its hash.
pub fn store(data: &[u8]) -> Option<String> {
    let is_png = data.starts_with(&[0x89, b'P', b'N', b'G']);
    let is_jpg = data.starts_with(&[0xFF, 0xD8]);
    if !(is_png || is_jpg) || data.len() > 2 * 1024 * 1024 {
        return None;
    }
    let hash = crypto::hex(&crypto::sha256(data)[..12]);
    // Stored with .png name regardless of type; the phone sniffs the format when decoding.
    std::fs::write(stored_dir().join(format!("{hash}.png")), data).ok()?;
    Some(hash)
}

fn shell_png(path: &str) -> Option<Vec<u8>> {
    unsafe {
        let f: IShellItemImageFactory = SHCreateItemFromParsingName(&HSTRING::from(path), None).ok()?;
        let hbm: WHBITMAP = f.GetImage(SIZE { cx: 256, cy: 256 }, SIIGBF_ICONONLY | SIIGBF_BIGGERSIZEOK).ok()?;
        let png = bitmap_png(hbm.0 as HBITMAP);
        DeleteObject(hbm.0 as HGDIOBJ);
        png
    }
}

fn fileinfo_png(path: &str) -> Option<Vec<u8>> {
    unsafe {
        let mut sfi: SHFILEINFOW = std::mem::zeroed();
        let w = util::w(path);
        if SHGetFileInfoW(w.as_ptr(), 0, &mut sfi, std::mem::size_of::<SHFILEINFOW>() as u32, SHGFI_ICON | SHGFI_LARGEICON) == 0 || sfi.hIcon.is_null() {
            return None;
        }
        let png = hicon_png(sfi.hIcon);
        DestroyIcon(sfi.hIcon);
        png
    }
}

fn res_icon(path: &str, id: i32) -> Option<Vec<u8>> {
    unsafe {
        let mut h: HICON = std::ptr::null_mut();
        let mut got_id = 0u32;
        let w = util::w(path);
        let n = PrivateExtractIconsW(w.as_ptr(), -id, 256, 256, &mut h, &mut got_id, 1, 0);
        if n == 0 || n == u32::MAX || h.is_null() {
            return None;
        }
        let png = hicon_png(h);
        DestroyIcon(h);
        png
    }
}

unsafe fn hicon_png(h: HICON) -> Option<Vec<u8>> {
    let mut ii: ICONINFO = std::mem::zeroed();
    if GetIconInfo(h, &mut ii) == 0 {
        return None;
    }
    let png = if ii.hbmColor.is_null() { None } else { bitmap_png(ii.hbmColor) };
    if !ii.hbmColor.is_null() {
        DeleteObject(ii.hbmColor);
    }
    if !ii.hbmMask.is_null() {
        DeleteObject(ii.hbmMask);
    }
    png
}

/// 32-bit HBITMAP -> straight-alpha RGBA PNG.
unsafe fn bitmap_png(hbm: HBITMAP) -> Option<Vec<u8>> {
    let mut bm: BITMAP = std::mem::zeroed();
    if GetObjectW(hbm, std::mem::size_of::<BITMAP>() as i32, &mut bm as *mut _ as _) == 0 {
        return None;
    }
    let (w, h) = (bm.bmWidth, bm.bmHeight.abs());
    if w <= 0 || h <= 0 || w > 1024 || h > 1024 {
        return None;
    }
    let mut bmi: BITMAPINFO = std::mem::zeroed();
    bmi.bmiHeader.biSize = std::mem::size_of::<BITMAPINFOHEADER>() as u32;
    bmi.bmiHeader.biWidth = w;
    bmi.bmiHeader.biHeight = -h;
    bmi.bmiHeader.biPlanes = 1;
    bmi.bmiHeader.biBitCount = 32;
    let mut px = vec![0u8; (w * h * 4) as usize];
    let dc = CreateCompatibleDC(std::ptr::null_mut());
    let lines = GetDIBits(dc, hbm, 0, h as u32, px.as_mut_ptr() as _, &mut bmi, DIB_RGB_COLORS);
    DeleteDC(dc);
    if lines == 0 {
        return None;
    }
    let has_alpha = px.chunks(4).any(|p| p[3] != 0);
    for p in px.chunks_mut(4) {
        p.swap(0, 2); // BGRA -> RGBA
        if !has_alpha {
            p[3] = 255;
        } else if p[3] > 0 && p[3] < 255 {
            // premultiplied -> straight
            for c in 0..3 {
                p[c] = ((p[c] as u32 * 255 + p[3] as u32 / 2) / p[3] as u32).min(255) as u8;
            }
        }
    }
    encode_png(w as u32, h as u32, &px)
}

pub fn encode_png(w: u32, h: u32, rgba: &[u8]) -> Option<Vec<u8>> {
    encode(w, h, rgba, png::ColorType::Rgba)
}

pub fn encode(w: u32, h: u32, data: &[u8], color: png::ColorType) -> Option<Vec<u8>> {
    let mut out = Vec::new();
    {
        let mut e = png::Encoder::new(&mut out, w, h);
        e.set_color(color);
        e.set_depth(png::BitDepth::Eight);
        e.set_compression(png::Compression::Fast);
        let mut wr = e.write_header().ok()?;
        wr.write_image_data(data).ok()?;
    }
    Some(out)
}
