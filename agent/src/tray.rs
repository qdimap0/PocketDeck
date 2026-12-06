use crate::{tr, update, adb, battery, claude, cmds, devices, discovery, firewall, httpapi, icon, layout, metrics, net, popup, qrwin, server, settings, state, util};
use std::ptr::{null, null_mut};
use std::sync::atomic::{AtomicIsize, AtomicU32, Ordering};
use std::time::Duration;
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::System::Registry::*;
use windows_sys::Win32::UI::Shell::*;
use windows_sys::Win32::UI::WindowsAndMessaging::*;

const WM_TRAY: u32 = WM_APP + 1;
pub const WM_BATTERY: u32 = WM_APP + 2;
const ID_REFRESH: usize = 1;
const ID_AUTOSTART: usize = 2;
const ID_LOG: usize = 3;
const ID_EXIT: usize = 4;
const ID_PAIR: usize = 5;
const ID_TEMP_ON: usize = 6;
const ID_TEMP_OFF: usize = 7;
const ID_WIFI: usize = 8;
const ID_CLAUDE: usize = 9;
const ID_APPROVE: usize = 10;
const ID_TOKEN: usize = 11;
const ID_USBWAKE: usize = 12;
const ID_UPDATE: usize = 13;
const ID_UPDATE_CHECK: usize = 14;
const ID_APPROVE_ALWAYS: usize = 15;
/// "Away after" presets: ID_AWAY + index in AWAY_MINUTES.
const ID_AWAY: usize = 40;
const AWAY_MINUTES: [u64; 4] = [1, 2, 5, 10];
/// "Имя ПК" presets: ID_NAME + index in name_presets(); ID_NAME_EDIT opens layout.json.
const ID_NAME: usize = 60;
const ID_NAME_EDIT: usize = 69;
/// "Отозвать" items: ID_REVOKE + index in devices::list().
const ID_REVOKE: usize = 100;
const LOW: u8 = 15;
const RUN_KEY: &str = "Software\\Microsoft\\Windows\\CurrentVersion\\Run";
const RUN_NAME: &str = "PocketDeck";
/// Autostart value of versions before the rename (replaced by RUN_NAME on start).
const OLD_RUN_NAME: &str = "BatteryWidget";

static TASKBAR_CREATED: AtomicU32 = AtomicU32::new(0);
static ICON: AtomicIsize = AtomicIsize::new(0);

pub fn run() {
    unsafe {
        let hinst = GetModuleHandleW(null());
        let cls = util::w("PocketDeckAgentWnd");
        let wc = WNDCLASSW {
            style: 0,
            lpfnWndProc: Some(wndproc),
            cbClsExtra: 0,
            cbWndExtra: 0,
            hInstance: hinst,
            hIcon: null_mut(),
            hCursor: null_mut(),
            hbrBackground: null_mut(),
            lpszMenuName: null(),
            lpszClassName: cls.as_ptr(),
        };
        RegisterClassW(&wc);
        let title = util::w("PocketDeck");
        let hwnd = CreateWindowExW(0, cls.as_ptr(), title.as_ptr(), WS_OVERLAPPED, 0, 0, 0, 0, null_mut(), null_mut(), hinst, null());
        state::s().main_hwnd.store(hwnd as isize, Ordering::Relaxed);
        TASKBAR_CREATED.store(RegisterWindowMessageW(util::w("TaskbarCreated").as_ptr()), Ordering::Relaxed);
        popup::register(hinst);
        add_icon(hwnd);
        register_usb_notifications(hwnd);

        spawn("battery", battery_thread);
        spawn("server", server::thread);
        let m = spawn("metrics", metrics::thread);
        let _ = state::s().metrics_thread.set(m);
        let c = spawn("claude", claude::thread);
        let _ = state::s().claude_thread.set(c);
        spawn("adb", adb::thread);
        spawn("http-api", httpapi::thread);
        spawn("commands", cmds::thread);
        spawn("net", net::thread);
        spawn("update", update::thread);
        migrate_autostart();
        // First run: the "connect a phone" window, with a greeting.
        if !settings::get().welcomed {
            settings::update(|s| s.welcomed = true);
            if devices::list().is_empty() {
                qrwin::WELCOME.store(true, Ordering::Relaxed);
                qrwin::show();
            }
        }
        spawn("discovery", discovery::thread);
        spawn("temp-helper-listener", metrics::helper_listener);
        // Wi-Fi access is on if the firewall rule exists (netsh takes ~0.1 s: off the UI thread).
        spawn("wifi-check", || state::s().wifi.store(firewall::rule_exists(), Ordering::Relaxed));

        let mut msg: MSG = std::mem::zeroed();
        while GetMessageW(&mut msg, null_mut(), 0, 0) > 0 {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }
}

fn spawn(name: &str, f: fn()) -> std::thread::Thread {
    std::thread::Builder::new()
        .name(name.into())
        .stack_size(256 * 1024)
        .spawn(f)
        .expect("thread")
        .thread()
        .clone()
}

fn battery_thread() {
    // Let the tray settle, then poll once a minute (or on demand).
    battery::seed_from_log();
    std::thread::sleep(Duration::from_millis(500));
    let mut force = true;
    loop {
        layout::reload_if_changed();
        battery::poll_once(force);
        let h = state::s().main_hwnd.load(Ordering::Relaxed) as HWND;
        unsafe { PostMessageW(h, WM_BATTERY, 0, 0) };
        let (m, cv) = &state::s().poll_now;
        let mut flag = m.lock().unwrap();
        if !*flag {
            flag = cv.wait_timeout(flag, Duration::from_secs(60)).unwrap().0;
        }
        force = *flag; // asked for ("Обновить", phone refresh): all sources, not only the due ones
        *flag = false;
    }
}

unsafe fn nid(hwnd: HWND) -> NOTIFYICONDATAW {
    let mut n: NOTIFYICONDATAW = std::mem::zeroed();
    n.cbSize = std::mem::size_of::<NOTIFYICONDATAW>() as u32;
    n.hWnd = hwnd;
    n.uID = 1;
    n
}

fn tooltip() -> String {
    let b = state::s().bat.lock().unwrap();
    let mut lines = vec![layout::pc_name()];
    for d in &b.devs {
        let s = &d.state;
        lines.push(match s.pct {
            None => tr!(format!("{}: нет связи", d.name), format!("{}: no signal", d.name)),
            Some(p) => format!("{}: {p}%{}{}", d.name, if s.charging { crate::tr!(" (заряжается)", " (charging)") } else { "" }, if s.present { "" } else { tr!(" (спит)", " (asleep)") }),
        });
    }
    if b.devs.is_empty() {
        lines.push(tr!("Устройств с зарядом нет", "No battery devices").into());
    }
    lines.join("
")
}

fn make_icon(b: &battery::Batteries) -> HICON {
    let v: Vec<&battery::DevState> = b.devs.iter().take(2).map(|d| &d.state).collect();
    icon::make(&v)
}

fn name_presets() -> Vec<String> {
    let mut v = vec![tr!("Дом", "Home").to_string(), tr!("Работа", "Work").to_string()];
    let host = layout::default_pc_name();
    if !v.contains(&host) {
        v.push(host);
    }
    // A name set in the other language stays selectable (and shown as checked).
    let pc = layout::pc_name();
    if !v.contains(&pc) {
        v.push(pc);
    }
    v
}

unsafe fn add_icon(hwnd: HWND) {
    let mut n = nid(hwnd);
    n.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP;
    n.uCallbackMessage = WM_TRAY;
    let ic = make_icon(&state::s().bat.lock().unwrap());
    n.hIcon = ic;
    util::copy_wstr(&mut n.szTip, &tooltip());
    Shell_NotifyIconW(NIM_ADD, &n);
    swap_icon(ic);
}

fn swap_icon(new: HICON) {
    let old = ICON.swap(new as isize, Ordering::Relaxed);
    if old != 0 {
        unsafe { DestroyIcon(old as HICON) };
    }
}

unsafe fn update_icon(hwnd: HWND) {
    let (ic, low) = {
        let mut guard = state::s().bat.lock().unwrap();
        let b = &mut *guard;
        let ic = make_icon(b);
        let mut low = Vec::new();
        for dev in b.devs.iter_mut() {
            let (name, d) = (dev.name.as_str(), &mut dev.state);
            match d.pct {
                Some(p) if d.present && !d.charging && p <= LOW => {
                    if !d.low_notified {
                        d.low_notified = true;
                        low.push(format!("{name}: {p}%"));
                    }
                }
                Some(p) if p >= LOW + 10 || d.charging => d.low_notified = false,
                _ => {}
            }
        }
        (ic, low)
    };
    let mut n = nid(hwnd);
    n.uFlags = NIF_ICON | NIF_TIP;
    n.hIcon = ic;
    util::copy_wstr(&mut n.szTip, &tooltip());
    if !low.is_empty() {
        n.uFlags |= NIF_INFO;
        util::copy_wstr(&mut n.szInfoTitle, tr!("Низкий заряд", "Low battery"));
        util::copy_wstr(&mut n.szInfo, &tr!(format!("{} — пора зарядить", low.join(", ")), format!("{} — time to charge", low.join(", "))));
        n.dwInfoFlags = NIIF_WARNING;
    }
    if Shell_NotifyIconW(NIM_MODIFY, &n) == 0 {
        Shell_NotifyIconW(NIM_ADD, &{
            n.uFlags |= NIF_MESSAGE;
            n.uCallbackMessage = WM_TRAY;
            n
        });
    }
    swap_icon(ic);
    popup::refresh();
}

unsafe fn show_menu(hwnd: HWND) {
    let m = CreatePopupMenu();
    let item = |id: usize, text: &str, flags: u32| {
        let t = util::w(text);
        AppendMenuW(m, MF_STRING | flags, id, t.as_ptr());
    };
    let pc = layout::pc_name();
    let names = CreatePopupMenu();
    for (i, n) in name_presets().iter().enumerate() {
        AppendMenuW(names, MF_STRING | if *n == pc { MF_CHECKED } else { 0 }, ID_NAME + i, util::w(n).as_ptr());
    }
    AppendMenuW(names, MF_SEPARATOR, 0, null());
    AppendMenuW(names, MF_STRING, ID_NAME_EDIT, util::w(tr!("Своё имя… (поле pcName в layout.json)", "Custom name… (pcName field in layout.json)")).as_ptr());
    AppendMenuW(m, MF_POPUP, names as usize, util::w(&tr!(format!("Имя ПК: «{pc}»"), format!("PC name: \"{pc}\""))).as_ptr());
    AppendMenuW(m, MF_SEPARATOR, 0, null());
    let (temp_line, offer_temp) = metrics::temp_menu();
    item(0, &temp_line, MF_GRAYED);
    if offer_temp {
        item(ID_TEMP_ON, tr!("Включить температуру CPU", "Enable CPU temperature"), 0);
    } else if metrics::task_exists() {
        item(ID_TEMP_OFF, tr!("Отключить температуру CPU (удалить задачу)", "Disable CPU temperature (remove task)"), 0);
    }
    AppendMenuW(m, MF_SEPARATOR, 0, null());
    item(ID_PAIR, tr!("Подключить телефон…", "Connect phone…"), 0);
    let devs = CreatePopupMenu();
    let list = devices::list();
    if list.is_empty() {
        AppendMenuW(devs, MF_STRING | MF_GRAYED, 0, util::w(tr!("нет устройств", "no devices")).as_ptr());
    }
    for (i, (_, name)) in list.iter().enumerate() {
        AppendMenuW(devs, MF_STRING, ID_REVOKE + i, util::w(&tr!(format!("Отозвать «{name}»"), format!("Revoke \"{name}\""))).as_ptr());
    }
    AppendMenuW(m, MF_POPUP, devs as usize, util::w(&tr!(format!("Сопряжённые устройства ({})", list.len()), format!("Paired devices ({})", list.len()))).as_ptr());
    if state::s().wifi.load(Ordering::Relaxed) {
        item(0, tr!("Wi-Fi: включён (только частные сети)", "Wi-Fi: on (private networks only)"), MF_GRAYED);
    } else {
        item(ID_WIFI, tr!("Разрешить подключение по Wi-Fi…", "Allow Wi-Fi connection…"), 0);
    }
    AppendMenuW(m, MF_SEPARATOR, 0, null());
    let cfg = settings::get();
    item(ID_CLAUDE, tr!("Сессии Claude Code на телефоне", "Claude Code sessions on phone"), if cfg.claude_sessions { MF_CHECKED } else { 0 });
    item(ID_APPROVE, &tr!(format!("Разрешения Claude с телефона (ждать {} с)", cfg.approve_timeout), format!("Claude permissions from phone (wait {} s)", cfg.approve_timeout)), if !cfg.claude_sessions { MF_GRAYED } else if cfg.claude_approve { MF_CHECKED } else { 0 });
    if cfg.claude_sessions && cfg.claude_approve {
        item(ID_APPROVE_ALWAYS, tr!("Разрешения на телефон всегда (даже когда я за ПК)", "Permissions to the phone always (even when I am at the PC)"), if cfg.approve_always { MF_CHECKED } else { 0 });
        let away = CreatePopupMenu();
        for (i, m) in AWAY_MINUTES.iter().enumerate() {
            let label = tr!(format!("{m} мин"), format!("{m} min"));
            AppendMenuW(away, MF_STRING | if cfg.approve_away_secs == m * 60 { MF_CHECKED } else { 0 } | if cfg.approve_always { MF_GRAYED } else { 0 }, ID_AWAY + i, util::w(&label).as_ptr());
        }
        let title = tr!(format!("На телефон, если я отошёл: {} мин без ввода", cfg.approve_away_secs / 60), format!("To the phone when I am away: {} min without input", cfg.approve_away_secs / 60));
        AppendMenuW(m, MF_POPUP, away as usize, util::w(&title).as_ptr());
    }
    item(ID_USBWAKE, tr!("Будить телефон при подключении USB", "Wake phone on USB connect"), if cfg.usb_wake { MF_CHECKED } else { 0 });
    item(ID_TOKEN, tr!("Скопировать токен API (/api/notify)", "Copy API token (/api/notify)"), 0);
    if update::REPO.is_some() {
        item(ID_UPDATE_CHECK, tr!("Проверять обновления", "Check for updates"), if cfg.update_check { MF_CHECKED } else { 0 });
    }
    if let Some((tag, _)) = update::AVAILABLE.lock().unwrap().clone() {
        item(ID_UPDATE, &format!("{} {tag}…", tr!("Скачать обновление", "Download update")), 0);
    }
    AppendMenuW(m, MF_SEPARATOR, 0, null());
    item(ID_REFRESH, tr!("Обновить", "Refresh"), 0);
    item(ID_AUTOSTART, tr!("Автозапуск", "Start with Windows"), if autostart_enabled() { MF_CHECKED } else { 0 });
    item(ID_LOG, tr!("Лог", "Log"), 0);
    AppendMenuW(m, MF_SEPARATOR, 0, null());
    item(ID_EXIT, tr!("Выход", "Exit"), 0);
    let mut p = POINT { x: 0, y: 0 };
    GetCursorPos(&mut p);
    SetForegroundWindow(hwnd);
    TrackPopupMenu(m, TPM_RIGHTBUTTON | TPM_BOTTOMALIGN, p.x, p.y, 0, hwnd, null());
    PostMessageW(hwnd, WM_NULL, 0, 0);
    DestroyMenu(m);
}

unsafe extern "system" fn wndproc(hwnd: HWND, msg: u32, wp: WPARAM, lp: LPARAM) -> LRESULT {
    if msg != 0 && msg == TASKBAR_CREATED.load(Ordering::Relaxed) {
        add_icon(hwnd); // Explorer restarted
        return 0;
    }
    match msg {
        WM_TRAY => {
            match (lp as u32) & 0xFFFF {
                WM_LBUTTONUP | NIN_BALLOONUSERCLICK => popup::toggle(hwnd),
                WM_RBUTTONUP => show_menu(hwnd),
                _ => {}
            }
            0
        }
        WM_BATTERY => {
            update_icon(hwnd);
            0
        }
        WM_COMMAND => {
            match wp & 0xFFFF {
                ID_REFRESH => state::request_battery_poll(),
                ID_PAIR => {
                    qrwin::WELCOME.store(false, Ordering::Relaxed);
                    qrwin::show()
                }
                ID_CLAUDE => settings::update(|s| s.claude_sessions = !s.claude_sessions),
                ID_APPROVE => settings::update(|s| s.claude_approve = !s.claude_approve),
                ID_APPROVE_ALWAYS => settings::update(|s| s.approve_always = !s.approve_always),
                id if (ID_AWAY..ID_AWAY + AWAY_MINUTES.len()).contains(&id) => settings::update(|s| s.approve_away_secs = AWAY_MINUTES[id - ID_AWAY] * 60),
                ID_USBWAKE => settings::update(|s| s.usb_wake = !s.usb_wake),
                ID_UPDATE_CHECK => settings::update(|s| s.update_check = !s.update_check),
                ID_UPDATE => {
                    if let Some((_, url)) = update::AVAILABLE.lock().unwrap().clone() {
                        ShellExecuteW(null_mut(), util::w("open").as_ptr(), util::w(&url).as_ptr(), null(), null(), SW_SHOWNORMAL);
                    }
                }
                ID_TOKEN => {
                    util::copy_to_clipboard(&settings::get().api_token);
                }
                ID_WIFI => {
                    // UAC + netsh off the UI thread.
                    std::thread::spawn(|| {
                        if firewall::create_rules() {
                            state::s().wifi.store(true, Ordering::Relaxed);
                        }
                    });
                }
                ID_TEMP_ON => {
                    std::thread::spawn(|| {
                        metrics::enable_temp_task();
                    });
                }
                ID_TEMP_OFF => {
                    std::thread::spawn(metrics::disable_temp_task);
                }
                id if id >= ID_REVOKE && id < ID_REVOKE + 50 => {
                    if let Some((dev, name)) = devices::list().get(id - ID_REVOKE).cloned() {
                        let text = util::w(&tr!(format!("Отозвать доступ телефона «{name}»? Он сразу отключится и должен будет подключиться заново по QR-коду."), format!("Revoke access for phone \"{name}\"? It will disconnect right away and will need to pair again with a QR code.")));
                        if MessageBoxW(hwnd, text.as_ptr(), util::w("PocketDeck").as_ptr(), MB_YESNO | MB_ICONQUESTION) == IDYES {
                            devices::revoke(&dev);
                        }
                    }
                }
                id if (ID_NAME..ID_NAME_EDIT).contains(&id) => {
                    if let Some(n) = name_presets().get(id - ID_NAME) {
                        layout::set_pc_name(n);
                        update_icon(hwnd);
                    }
                }
                ID_NAME_EDIT => {
                    let p = util::w(&util::exe_dir().join("layout.json").to_string_lossy());
                    ShellExecuteW(null_mut(), null(), util::w("notepad.exe").as_ptr(), p.as_ptr(), null(), SW_SHOWNORMAL);
                }
                ID_AUTOSTART => set_autostart(!autostart_enabled()),
                ID_LOG => {
                    let p = util::w(&battery::log_path().to_string_lossy());
                    ShellExecuteW(null_mut(), util::w("open").as_ptr(), p.as_ptr(), null(), null(), SW_SHOWNORMAL);
                }
                ID_EXIT => {
                    let n = nid(hwnd);
                    Shell_NotifyIconW(NIM_DELETE, &n);
                    std::process::exit(0);
                }
                _ => {}
            }
            0
        }
        WM_DEVICECHANGE => {
            if wp as u32 == DBT_DEVICEARRIVAL {
                adb::on_arrival();
            }
            1
        }
        WM_DESTROY => {
            let n = nid(hwnd);
            Shell_NotifyIconW(NIM_DELETE, &n);
            PostQuitMessage(0);
            0
        }
        _ => DefWindowProcW(hwnd, msg, wp, lp),
    }
}

// ------------------------------------------------------------------ autostart (HKCU\...\Run)

fn autostart_enabled() -> bool {
    unsafe {
        let mut k: HKEY = null_mut();
        if RegOpenKeyExW(HKEY_CURRENT_USER, util::w(RUN_KEY).as_ptr(), 0, KEY_READ, &mut k) != 0 {
            return false;
        }
        let ok = RegQueryValueExW(k, util::w(RUN_NAME).as_ptr(), null(), null_mut(), null_mut(), null_mut()) == 0;
        RegCloseKey(k);
        ok
    }
}

fn set_autostart(on: bool) {
    unsafe {
        let mut k: HKEY = null_mut();
        if RegOpenKeyExW(HKEY_CURRENT_USER, util::w(RUN_KEY).as_ptr(), 0, KEY_SET_VALUE, &mut k) != 0 {
            return;
        }
        let name = util::w(RUN_NAME);
        if on {
            let v = util::w(&format!("\"{}\"", util::exe_path().display()));
            RegSetValueExW(k, name.as_ptr(), 0, REG_SZ, v.as_ptr() as *const u8, (v.len() * 2) as u32);
        } else {
            RegDeleteValueW(k, name.as_ptr());
        }
        RegCloseKey(k);
    }
}

/// Tray balloon from any thread (update check, notices).
pub fn balloon(title: &str, text: &str) {
    unsafe {
        let hwnd = state::s().main_hwnd.load(Ordering::Relaxed) as HWND;
        if hwnd.is_null() {
            return;
        }
        let mut n = nid(hwnd);
        n.uFlags = NIF_INFO;
        util::copy_wstr(&mut n.szInfoTitle, title);
        util::copy_wstr(&mut n.szInfo, text);
        n.dwInfoFlags = NIIF_INFO;
        Shell_NotifyIconW(NIM_MODIFY, &n);
    }
}

/// The old "BatteryWidget" autostart entry becomes "PocketDeck", pointing at this exe.
fn migrate_autostart() {
    unsafe {
        let mut k: HKEY = null_mut();
        if RegOpenKeyExW(HKEY_CURRENT_USER, util::w(RUN_KEY).as_ptr(), 0, KEY_READ | KEY_SET_VALUE, &mut k) != 0 {
            return;
        }
        let old = util::w(OLD_RUN_NAME);
        let had_old = RegQueryValueExW(k, old.as_ptr(), null(), null_mut(), null_mut(), null_mut()) == 0;
        if had_old {
            RegDeleteValueW(k, old.as_ptr());
        }
        RegCloseKey(k);
        if had_old {
            set_autostart(true);
        }
    }
}

/// WM_DEVICECHANGE with DBT_DEVICEARRIVAL when an ADB interface appears (phone plugged in).
unsafe fn register_usb_notifications(hwnd: HWND) {
    let mut f: DEV_BROADCAST_DEVICEINTERFACE_W = std::mem::zeroed();
    f.dbcc_size = std::mem::size_of::<DEV_BROADCAST_DEVICEINTERFACE_W>() as u32;
    f.dbcc_devicetype = DBT_DEVTYP_DEVICEINTERFACE;
    f.dbcc_classguid = adb::CLASS;
    RegisterDeviceNotificationW(hwnd as _, &f as *const _ as *const core::ffi::c_void, DEVICE_NOTIFY_WINDOW_HANDLE);
}
