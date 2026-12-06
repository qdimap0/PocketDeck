//! Acrylic flyout shown on a tray click. Uses the same accent policy
//! (SetWindowCompositionAttribute + ACCENT_ENABLE_ACRYLICBLURBEHIND) as translucent-taskbar mods,
//! so it blends with a Windhawk-translucent taskbar. Content is painted into a premultiplied
//! 32-bit DIB; transparent pixels show the blur.

use crate::battery::DevState;
use crate::icon::{level_color, premul};
use crate::{qrwin, state, util};
use std::ffi::c_void;
use std::ptr::{null, null_mut};
use std::sync::atomic::{AtomicIsize, AtomicU64, Ordering};
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::Graphics::Dwm::*;
use windows_sys::Win32::Graphics::Gdi::*;
use windows_sys::Win32::System::LibraryLoader::{GetModuleHandleW, GetProcAddress};
use windows_sys::Win32::System::SystemInformation::GetTickCount64;
use windows_sys::Win32::UI::Controls::*;
use windows_sys::Win32::UI::HiDpi::GetDpiForWindow;
use windows_sys::Win32::UI::Shell::*;
use windows_sys::Win32::UI::WindowsAndMessaging::*;

static POPUP: AtomicIsize = AtomicIsize::new(0);
static HIDDEN_AT: AtomicU64 = AtomicU64::new(0);
const CLASS: &str = "PocketDeckAgentPopup";
const W: i32 = 300;
/// Height in 96-dpi units: header + footer + one 44-px row per device (at least one row).
fn height() -> i32 {
    let n = state::s().bat.lock().unwrap().devs.len().clamp(1, 8) as i32;
    112 + 44 * n
}
/// "Подключить телефон" button, in 96-dpi units from the bottom-left (x, from bottom, w, h).
const BTN: (i32, i32, i32, i32) = (16, 52, 268, 32);

#[repr(C)]
struct AccentPolicy {
    state: u32,
    flags: u32,
    gradient: u32,
    anim: u32,
}
#[repr(C)]
struct CompAttr {
    attrib: u32,
    data: *mut c_void,
    size: usize,
}

pub fn register(hinst: HINSTANCE) {
    unsafe {
        let cls = util::w(CLASS);
        let wc = WNDCLASSW {
            style: CS_HREDRAW | CS_VREDRAW,
            lpfnWndProc: Some(wndproc),
            cbClsExtra: 0,
            cbWndExtra: 0,
            hInstance: hinst,
            hIcon: null_mut(),
            hCursor: LoadCursorW(null_mut(), IDC_ARROW),
            hbrBackground: null_mut(),
            lpszMenuName: null(),
            lpszClassName: cls.as_ptr(),
        };
        RegisterClassW(&wc);
    }
}

fn hwnd() -> HWND {
    POPUP.load(Ordering::Relaxed) as HWND
}

pub fn refresh() {
    let h = hwnd();
    if !h.is_null() && unsafe { IsWindowVisible(h) } != 0 {
        unsafe { InvalidateRect(h, null(), 0) };
    }
}

pub fn toggle(owner: HWND) {
    unsafe {
        let mut h = hwnd();
        if !h.is_null() && IsWindowVisible(h) != 0 {
            ShowWindow(h, SW_HIDE);
            return;
        }
        // The click that deactivated (and hid) the flyout must not reopen it.
        if GetTickCount64().saturating_sub(HIDDEN_AT.load(Ordering::Relaxed)) < 300 {
            return;
        }
        if h.is_null() {
            let cls = util::w(CLASS);
            h = CreateWindowExW(
                WS_EX_TOOLWINDOW | WS_EX_TOPMOST,
                cls.as_ptr(),
                cls.as_ptr(),
                WS_POPUP,
                0, 0, W, height(),
                null_mut(),
                null_mut(),
                GetModuleHandleW(null()),
                null(),
            );
            if h.is_null() {
                return;
            }
            POPUP.store(h as isize, Ordering::Relaxed);
            style(h);
        }
        place(h, owner);
        ShowWindow(h, SW_SHOW);
        SetForegroundWindow(h);
        InvalidateRect(h, null(), 0);
    }
}

unsafe fn style(h: HWND) {
    let dark: BOOL = 1;
    DwmSetWindowAttribute(h, DWMWA_USE_IMMERSIVE_DARK_MODE as u32, &dark as *const _ as _, 4);
    let corner: i32 = DWMWCP_ROUND;
    DwmSetWindowAttribute(h, DWMWA_WINDOW_CORNER_PREFERENCE as u32, &corner as *const _ as _, 4);
    let user32 = GetModuleHandleW(util::w("user32.dll").as_ptr());
    if let Some(f) = GetProcAddress(user32, b"SetWindowCompositionAttribute\0".as_ptr()) {
        let f: unsafe extern "system" fn(HWND, *mut CompAttr) -> BOOL = std::mem::transmute(f);
        // AABBGGRR: dark tint over the blur.
        let mut ap = AccentPolicy { state: 4, flags: 0, gradient: 0xA0181818, anim: 0 };
        let mut d = CompAttr { attrib: 19, data: &mut ap as *mut _ as _, size: std::mem::size_of::<AccentPolicy>() };
        f(h, &mut d);
    }
}

unsafe fn place(h: HWND, owner: HWND) {
    let dpi = GetDpiForWindow(h).max(96) as i32;
    let (w, hh) = (W * dpi / 96, height() * dpi / 96);
    let mut anchor = RECT { left: 0, top: 0, right: 0, bottom: 0 };
    let id = NOTIFYICONIDENTIFIER {
        cbSize: std::mem::size_of::<NOTIFYICONIDENTIFIER>() as u32,
        hWnd: owner,
        uID: 1,
        guidItem: std::mem::zeroed(),
    };
    if Shell_NotifyIconGetRect(&id, &mut anchor) != 0 {
        let mut p = POINT { x: 0, y: 0 };
        GetCursorPos(&mut p);
        anchor = RECT { left: p.x, top: p.y, right: p.x, bottom: p.y };
    }
    let mon = MonitorFromPoint(POINT { x: anchor.left, y: anchor.top }, MONITOR_DEFAULTTONEAREST);
    let mut mi: MONITORINFO = std::mem::zeroed();
    mi.cbSize = std::mem::size_of::<MONITORINFO>() as u32;
    GetMonitorInfoW(mon, &mut mi);
    let wa = mi.rcWork;
    let gap = 12 * dpi / 96;
    let mut x = (anchor.left + anchor.right) / 2 - w / 2;
    let mut y = if anchor.top > (wa.top + wa.bottom) / 2 { wa.bottom - hh - gap } else { wa.top + gap };
    x = x.clamp(wa.left + gap, wa.right - w - gap);
    y = y.clamp(wa.top + gap, wa.bottom - hh - gap);
    SetWindowPos(h, HWND_TOPMOST, x, y, w, hh, SWP_NOACTIVATE);
}

unsafe extern "system" fn wndproc(h: HWND, msg: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    match msg {
        WM_ACTIVATE => {
            if (wp & 0xFFFF) as u32 == WA_INACTIVE {
                ShowWindow(h, SW_HIDE);
                HIDDEN_AT.store(GetTickCount64(), Ordering::Relaxed);
            }
            0
        }
        WM_KEYDOWN if wp == 0x1B => {
            ShowWindow(h, SW_HIDE);
            0
        }
        WM_ERASEBKGND => 1,
        WM_LBUTTONUP => {
            let dpi = GetDpiForWindow(h).max(96) as i32;
            let s = |v: i32| v * dpi / 96;
            let mut rc: RECT = std::mem::zeroed();
            GetClientRect(h, &mut rc);
            let (x, y) = ((lp & 0xFFFF) as i16 as i32, ((lp >> 16) & 0xFFFF) as i16 as i32);
            let top = rc.bottom - s(BTN.1);
            if x >= s(BTN.0) && x <= s(BTN.0 + BTN.2) && y >= top && y <= top + s(BTN.3) {
                ShowWindow(h, SW_HIDE);
                qrwin::show();
            }
            0
        }
        WM_PAINT => {
            paint(h);
            0
        }
        WM_DPICHANGED => {
            InvalidateRect(h, null(), 0);
            0
        }
        _ => DefWindowProcW(h, msg, wp, lp),
    }
}

struct Canvas {
    px: *mut u32,
    w: i32,
    h: i32,
}
impl Canvas {
    fn fill(&self, x: i32, y: i32, w: i32, h: i32, c: u32) {
        for yy in y.max(0)..(y + h).min(self.h) {
            for xx in x.max(0)..(x + w).min(self.w) {
                unsafe { *self.px.add((yy * self.w + xx) as usize) = c };
            }
        }
    }
}

fn dev_value(d: &DevState) -> String {
    match d.pct {
        None => crate::tr!("нет связи", "no signal").into(),
        Some(p) => {
            let mut s = format!("{p}%");
            if d.charging {
                s.push_str(crate::tr!("  (заряжается)", "  (charging)"));
            }
            if !d.present {
                s.push_str(crate::tr!("  (спит)", "  (asleep)"));
            }
            if let Some(m) = d.eta_min() {
                s = format!("≈ {}  ·  {s}", crate::battery::eta_text(m));
            }
            s
        }
    }
}

unsafe fn paint(h: HWND) {
    let mut ps: PAINTSTRUCT = std::mem::zeroed();
    let hdc = BeginPaint(h, &mut ps);
    let mut rc: RECT = std::mem::zeroed();
    GetClientRect(h, &mut rc);
    let (w, hh) = (rc.right - rc.left, rc.bottom - rc.top);
    let dpi = GetDpiForWindow(h).max(96) as i32;
    let s = |v: i32| v * dpi / 96;

    let mem = CreateCompatibleDC(hdc);
    let mut bmi: BITMAPINFO = std::mem::zeroed();
    bmi.bmiHeader.biSize = std::mem::size_of::<BITMAPINFOHEADER>() as u32;
    bmi.bmiHeader.biWidth = w;
    bmi.bmiHeader.biHeight = -hh;
    bmi.bmiHeader.biPlanes = 1;
    bmi.bmiHeader.biBitCount = 32;
    let mut bits: *mut c_void = null_mut();
    let dib = CreateDIBSection(hdc, &bmi, DIB_RGB_COLORS, &mut bits, null_mut(), 0);
    let old_bmp = SelectObject(mem, dib);
    let cv = Canvas { px: bits as *mut u32, w, h: hh };
    cv.fill(0, 0, w, hh, premul(0xFF101014, 0x50));

    let (devs, phone, polled) = {
        let b = state::s().bat.lock().unwrap();
        let devs: Vec<(String, DevState)> = b.devs.iter().map(|d| (d.name.clone(), d.state.clone())).collect();
        (devs, state::clients() > 0, b.last_poll_hhmm.clone())
    };

    let theme = OpenThemeData(h, util::w("WINDOW").as_ptr());
    let face = util::w("Segoe UI Variable Text");
    let font = |px: i32, weight: i32| {
        CreateFontW(-s(px), 0, 0, 0, weight, 0, 0, 0, DEFAULT_CHARSET as u32, 0, 0, CLEARTYPE_QUALITY as u32, 0, face.as_ptr())
    };
    let f_title = font(14, 600);
    let f_text = font(13, 400);
    let f_small = font(11, 400);
    let text = |s_: &str, f: HFONT, color: u32, x: i32, y: i32, ww: i32, hh_: i32, right: bool| {
        let old = SelectObject(mem, f);
        let t: Vec<u16> = s_.encode_utf16().collect();
        let mut r = RECT { left: x, top: y, right: x + ww, bottom: y + hh_ };
        let mut o: DTTOPTS = std::mem::zeroed();
        o.dwSize = std::mem::size_of::<DTTOPTS>() as u32;
        o.dwFlags = DTT_COMPOSITED | DTT_TEXTCOLOR;
        o.crText = color; // 0x00BBGGRR
        let flags = DT_SINGLELINE | DT_VCENTER | DT_NOPREFIX | if right { DT_RIGHT } else { DT_LEFT };
        DrawThemeTextEx(theme, mem, 0, 0, t.as_ptr(), t.len() as i32, flags, &mut r, &o);
        SelectObject(mem, old);
    };

    let pad = s(16);
    let inner = w - 2 * pad;
    text(&crate::tr!(format!("Заряд устройств · {}", crate::layout::pc_name()), format!("Device battery · {}", crate::layout::pc_name())), f_title, 0xFFFFFF, pad, s(10), inner, s(22), false);

    let mut y = s(40);
    if devs.is_empty() {
        text(crate::tr!("Устройств с зарядом не найдено", "No battery devices found"), f_text, 0xA0A0A0, pad, y, inner, s(20), false);
    }
    for (name, d) in devs.iter() {
        text(name, f_text, 0xE6E6E6, pad, y, inner, s(20), false);
        text(&dev_value(d), f_text, 0xFFFFFF, pad, y, inner, s(20), true);
        let by = y + s(23);
        let bh = s(6);
        cv.fill(pad, by, inner, bh, premul(0xFFFFFFFF, 0x30));
        if let Some(p) = d.pct {
            let fw = (inner as f32 * p as f32 / 100.0).round() as i32;
            cv.fill(pad, by, fw.max(2), bh, premul(level_color(p, d.charging), if d.present { 0xFF } else { 0x90 }));
        }
        y += s(44);
    }
    let polled = if polled.is_empty() { "—".to_string() } else { polled };
    let footer = crate::tr!(
        format!("Обновлено {} · телефон {}", polled, if phone { "подключён" } else { "не подключён" }),
        format!("Updated {} · phone {}", polled, if phone { "connected" } else { "not connected" })
    );
    text(&footer, f_small, 0xA0A0A0, pad, hh - s(BTN.1) - s(26), inner, s(18), false);
    let (bx, by, bw, bh) = (s(BTN.0), hh - s(BTN.1), s(BTN.2), s(BTN.3));
    cv.fill(bx, by, bw, bh, premul(0xFFFFFFFF, 0x26));
    cv.fill(bx, by, bw, 1, premul(0xFFFFFFFF, 0x40));
    text(crate::tr!("Подключить телефон", "Connect phone"), f_text, 0xFFFFFF, bx + s(12), by, bw, bh, false);

    BitBlt(hdc, 0, 0, w, hh, mem, 0, 0, SRCCOPY);
    if theme != 0 {
        CloseThemeData(theme);
    }
    DeleteObject(f_title);
    DeleteObject(f_text);
    DeleteObject(f_small);
    SelectObject(mem, old_bmp);
    DeleteObject(dib);
    DeleteDC(mem);
    EndPaint(h, &ps);
}
