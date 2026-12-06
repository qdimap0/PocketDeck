//! "Подключить телефон" window: QR code (addresses, port, one-time key, PC id) + 6-digit code,
//! Wi-Fi status and a button that enables Wi-Fi access (firewall rule, one UAC prompt).

use crate::{devices, firewall, server, state, util};
use qrcodegen::{QrCode, QrCodeEcc};
use std::ptr::{null, null_mut};
use std::sync::atomic::{AtomicIsize, Ordering};
use std::sync::Mutex;
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::Graphics::Gdi::*;
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::UI::HiDpi::GetDpiForWindow;
use windows_sys::Win32::UI::Shell::ShellExecuteW;
use windows_sys::Win32::UI::WindowsAndMessaging::*;

static WND: AtomicIsize = AtomicIsize::new(0);
static VIEW: Mutex<Option<View>> = Mutex::new(None);
const CLASS: &str = "PocketDeckPairWnd";
const ID_WIFI: usize = 101;
const ID_NEW: usize = 102;
const ID_NETSET: usize = 103;
const TIMER: usize = 1;

struct View {
    qr: QrCode,
    code: String,
    ips: Vec<String>,
}

fn build() -> View {
    let (key, code) = devices::start_pairing();
    let ips = if state::s().wifi.load(Ordering::Relaxed) { firewall::lan_ips() } else { vec![] };
    let pc = crate::layout::pc_name();
    let payload = format!(
        "cldesk://pair?v=2&h={}&p={}&k={}&id={}&n={}",
        ips.join(","),
        server::PORT,
        key,
        devices::agent_id(),
        pc
    );
    let qr = QrCode::encode_text(&payload, QrCodeEcc::Medium).expect("qr");
    View { qr, code, ips }
}

/// First run: the same window greets the user (set before `show`).
pub static WELCOME: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

pub fn show() {
    unsafe {
        let h = WND.load(Ordering::Relaxed) as HWND;
        if !h.is_null() {
            *VIEW.lock().unwrap() = Some(build());
            InvalidateRect(h, null(), 1);
            ShowWindow(h, SW_SHOWNORMAL);
            SetForegroundWindow(h);
            return;
        }
        let hinst = GetModuleHandleW(null());
        let cls = util::w(CLASS);
        let wc = WNDCLASSW {
            style: CS_HREDRAW | CS_VREDRAW,
            lpfnWndProc: Some(wndproc),
            cbClsExtra: 0,
            cbWndExtra: 0,
            hInstance: hinst,
            hIcon: LoadIconW(null_mut(), IDI_APPLICATION),
            hCursor: LoadCursorW(null_mut(), IDC_ARROW),
            hbrBackground: GetStockObject(WHITE_BRUSH) as HBRUSH,
            lpszMenuName: null(),
            lpszClassName: cls.as_ptr(),
        };
        RegisterClassW(&wc);
        *VIEW.lock().unwrap() = Some(build());
        let title = util::w(crate::tr!("Подключить телефон — PocketDeck", "Connect phone — PocketDeck"));
        let h = CreateWindowExW(
            WS_EX_TOPMOST,
            cls.as_ptr(),
            title.as_ptr(),
            WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX,
            CW_USEDEFAULT,
            CW_USEDEFAULT,
            100,
            100,
            null_mut(),
            null_mut(),
            hinst,
            null(),
        );
        WND.store(h as isize, Ordering::Relaxed);
        let dpi = GetDpiForWindow(h).max(96) as i32;
        let s = |v: i32| v * dpi / 96;
        let mut rc = RECT { left: 0, top: 0, right: s(720), bottom: s(470) };
        AdjustWindowRectEx(&mut rc, WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU, 0, WS_EX_TOPMOST);
        let (w, hh) = (rc.right - rc.left, rc.bottom - rc.top);
        let (sw, sh) = (GetSystemMetrics(SM_CXSCREEN), GetSystemMetrics(SM_CYSCREEN));
        SetWindowPos(h, null_mut(), (sw - w) / 2, (sh - hh) / 2, w, hh, SWP_NOZORDER);
        let font = CreateFontW(-s(14), 0, 0, 0, 400, 0, 0, 0, DEFAULT_CHARSET as u32, 0, 0, CLEARTYPE_QUALITY as u32, 0, util::w("Segoe UI").as_ptr());
        let mk = |text: &str, id: usize, x: i32, y: i32, bw: i32| {
            let b = CreateWindowExW(0, util::w("BUTTON").as_ptr(), util::w(text).as_ptr(), WS_CHILD | WS_VISIBLE | BS_PUSHBUTTON as u32, s(x), s(y), s(bw), s(34), h, id as HMENU, hinst, null());
            SendMessageW(b, WM_SETFONT, font as usize, 1);
        };
        mk(crate::tr!("Разрешить подключение по Wi-Fi", "Allow Wi-Fi connection"), ID_WIFI, 400, 330, 300);
        mk(crate::tr!("Параметры сети…", "Network settings…"), ID_NETSET, 400, 372, 145);
        mk(crate::tr!("Новый код", "New code"), ID_NEW, 555, 372, 145);
        SetTimer(h, TIMER, 1000, None);
        ShowWindow(h, SW_SHOWNORMAL);
        SetForegroundWindow(h);
    }
}

unsafe fn text(hdc: HDC, s: &str, x: i32, y: i32, w: i32, h: i32, size: i32, weight: i32, color: u32, dpi: i32) {
    let font = CreateFontW(-size * dpi / 96, 0, 0, 0, weight, 0, 0, 0, DEFAULT_CHARSET as u32, 0, 0, CLEARTYPE_QUALITY as u32, 0, util::w("Segoe UI").as_ptr());
    let old = SelectObject(hdc, font);
    SetTextColor(hdc, color);
    SetBkMode(hdc, TRANSPARENT as i32);
    let mut r = RECT { left: x, top: y, right: x + w, bottom: y + h };
    let t: Vec<u16> = s.encode_utf16().collect();
    DrawTextW(hdc, t.as_ptr(), t.len() as i32, &mut r, DT_WORDBREAK | DT_NOPREFIX);
    SelectObject(hdc, old);
    DeleteObject(font);
}

unsafe fn paint(h: HWND) {
    let mut ps: PAINTSTRUCT = std::mem::zeroed();
    let hdc = BeginPaint(h, &mut ps);
    let dpi = GetDpiForWindow(h).max(96) as i32;
    let s = |v: i32| v * dpi / 96;
    let view = VIEW.lock().unwrap();
    if let Some(v) = view.as_ref() {
        // QR, 4-module quiet zone.
        let n = v.qr.size();
        let area = s(330);
        let m = area / (n + 8);
        let ox = s(30) + (area - m * (n + 8)) / 2 + 4 * m;
        let oy = s(30) + (area - m * (n + 8)) / 2 + 4 * m;
        let black = GetStockObject(BLACK_BRUSH) as HBRUSH;
        for y in 0..n {
            for x in 0..n {
                if v.qr.get_module(x, y) {
                    let r = RECT { left: ox + x * m, top: oy + y * m, right: ox + (x + 1) * m, bottom: oy + (y + 1) * m };
                    FillRect(hdc, &r, black);
                }
            }
        }
        let wifi = state::s().wifi.load(Ordering::Relaxed);
        if WELCOME.load(Ordering::Relaxed) {
            text(hdc, crate::tr!("Первый запуск: поставь на телефон приложение PocketDeck и сканируй QR", "First run: install the PocketDeck app on your phone and scan the QR"), s(400), s(4), s(300), s(24), 11, 400, 0x2E6BD8, dpi);
        }
        text(hdc, crate::tr!("Сканируй QR в PocketDeck", "Scan the QR in PocketDeck"), s(400), s(28), s(300), s(30), 16, 600, 0x202020, dpi);
        text(hdc, crate::tr!("или введи код вручную:", "or enter the code manually:"), s(400), s(58), s(300), s(24), 13, 400, 0x555555, dpi);
        let spaced = format!("{} {}", &v.code[..3], &v.code[3..]);
        text(hdc, &spaced, s(400), s(84), s(300), s(60), 40, 700, 0x101010, dpi);
        let (left, paired) = devices::session_status().unwrap_or((0, None));
        let is_paired = paired.is_some();
        let status = match paired {
            Some(name) => crate::tr!(format!("Подключено: {name}"), format!("Connected: {name}")),
            None if left == 0 => crate::tr!("Код устарел — нажми «Новый код»", "Code expired — press \"New code\"").into(),
            None => crate::tr!(format!("Код действует ещё {}:{:02}", left / 60, left % 60), format!("Code valid for {}:{:02}", left / 60, left % 60)),
        };
        text(hdc, &status, s(400), s(150), s(300), s(24), 13, 600, if is_paired { 0x2E8B2E } else { 0x555555 }, dpi);
        let addr = if wifi {
            if v.ips.is_empty() { crate::tr!("Wi-Fi: адрес ПК не найден", "Wi-Fi: PC address not found").to_string() } else { crate::tr!(format!("Wi-Fi: {}  порт {}", v.ips.join(", "), server::PORT), format!("Wi-Fi: {}  port {}", v.ips.join(", "), server::PORT)) }
        } else {
            crate::tr!("Wi-Fi выключен: сейчас только USB", "Wi-Fi off: USB only for now").to_string()
        };
        text(hdc, &addr, s(400), s(182), s(300), s(40), 12, 400, 0x333333, dpi);
        let nets = firewall::networks();
        let public: Vec<&str> = nets.iter().filter(|(_, p)| !p).map(|(n, _)| n.as_str()).collect();
        let hint = if !wifi {
            crate::tr!("Чтобы телефон подключался по Wi-Fi, нажми кнопку ниже: создастся правило брандмауэра только для частных сетей (один запрос прав администратора).", "To let the phone connect over Wi-Fi, press the button below: a firewall rule for private networks only will be created (one admin prompt).").to_string()
        } else if !public.is_empty() && nets.iter().all(|(_, p)| !p) {
            crate::tr!(format!("Сеть «{}» отмечена как общедоступная — по Wi-Fi телефон не достучится. Переключи её на «Частная» в параметрах сети.", public.join("», «")), format!("Network \"{}\" is marked as public — the phone can't reach the PC over Wi-Fi. Switch it to \"Private\" in network settings.", public.join("\", \"")))
        } else {
            crate::tr!("Телефон должен быть в той же сети, что и ПК.", "The phone must be on the same network as the PC.").to_string()
        };
        text(hdc, &hint, s(400), s(226), s(300), s(100), 12, 400, 0x7A4A00, dpi);
    }
    drop(view);
    EndPaint(h, &ps);
}

unsafe extern "system" fn wndproc(h: HWND, msg: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    match msg {
        WM_PAINT => {
            paint(h);
            0
        }
        WM_TIMER => {
            InvalidateRect(h, null(), 1);
            if let Some((_, Some(_))) = devices::session_status() {
                // Paired: keep "Подключено" visible a moment, then close.
                KillTimer(h, TIMER);
                SetTimer(h, 2, 2500, None);
            }
            if wp == 2 {
                DestroyWindow(h);
            }
            0
        }
        WM_COMMAND => {
            match wp & 0xFFFF {
                ID_WIFI => {
                    if state::s().wifi.load(Ordering::Relaxed) || firewall::create_rules() {
                        state::s().wifi.store(true, Ordering::Relaxed);
                        *VIEW.lock().unwrap() = Some(build());
                    }
                    InvalidateRect(h, null(), 1);
                }
                ID_NEW => {
                    *VIEW.lock().unwrap() = Some(build());
                    InvalidateRect(h, null(), 1);
                }
                ID_NETSET => {
                    ShellExecuteW(null_mut(), util::w("open").as_ptr(), util::w("ms-settings:network-status").as_ptr(), null(), null(), SW_SHOWNORMAL);
                }
                _ => {}
            }
            0
        }
        WM_DESTROY => {
            // The greeting belongs to the very first run only.
            WELCOME.store(false, Ordering::Relaxed);
            KillTimer(h, TIMER);
            WND.store(0, Ordering::Relaxed);
            // Keep a successful pairing; a pending one ends with the window.
            if !matches!(devices::session_status(), Some((_, Some(_)))) {
                devices::cancel_pairing();
            }
            *VIEW.lock().unwrap() = None;
            0
        }
        _ => DefWindowProcW(h, msg, wp, lp),
    }
}
