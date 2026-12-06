use crate::util;
use std::ptr::{null, null_mut};
use windows_sys::Win32::UI::Input::KeyboardAndMouse::*;
use windows_sys::Win32::UI::Shell::ShellExecuteW;
use windows_sys::Win32::UI::WindowsAndMessaging::{
    AllowSetForegroundWindow, FindWindowW, PostMessageW, SendMessageW, ASFW_ANY, SW_SHOWNORMAL, WM_APPCOMMAND, WM_COMMAND,
};

fn key(vk: u16, up: bool) -> INPUT {
    let extended = matches!(
        vk,
        0x21..=0x2E | 0x5B | 0x5C | 0xA3 | 0xA5 | 0xAD..=0xB7 // nav keys, win, right ctrl/alt, media
    );
    let mut flags = 0;
    if up {
        flags |= KEYEVENTF_KEYUP;
    }
    if extended {
        flags |= KEYEVENTF_EXTENDEDKEY;
    }
    let mut i: INPUT = unsafe { std::mem::zeroed() };
    i.r#type = INPUT_KEYBOARD;
    i.Anonymous.ki = KEYBDINPUT { wVk: vk, wScan: 0, dwFlags: flags, time: 0, dwExtraInfo: 0 };
    i
}

fn send(keys: &[u16]) {
    let mut v: Vec<INPUT> = keys.iter().map(|&k| key(k, false)).collect();
    v.extend(keys.iter().rev().map(|&k| key(k, true)));
    unsafe { SendInput(v.len() as u32, v.as_ptr(), std::mem::size_of::<INPUT>() as i32) };
}

fn vk_of(name: &str) -> Option<u16> {
    let n = name.trim().to_lowercase();
    let vk = match n.as_str() {
        "ctrl" | "control" => VK_CONTROL,
        "shift" => VK_SHIFT,
        "alt" => VK_MENU,
        "win" | "meta" => VK_LWIN,
        "esc" | "escape" => VK_ESCAPE,
        "tab" => VK_TAB,
        "enter" | "return" => VK_RETURN,
        "space" => VK_SPACE,
        "backspace" => VK_BACK,
        "del" | "delete" => VK_DELETE,
        "ins" | "insert" => VK_INSERT,
        "home" => VK_HOME,
        "end" => VK_END,
        "pgup" | "pageup" => VK_PRIOR,
        "pgdn" | "pagedown" => VK_NEXT,
        "left" => VK_LEFT,
        "right" => VK_RIGHT,
        "up" => VK_UP,
        "down" => VK_DOWN,
        "printscreen" | "prtsc" => VK_SNAPSHOT,
        "playpause" => VK_MEDIA_PLAY_PAUSE,
        "next" => VK_MEDIA_NEXT_TRACK,
        "prev" => VK_MEDIA_PREV_TRACK,
        "volup" => VK_VOLUME_UP,
        "voldown" => VK_VOLUME_DOWN,
        "mute" => VK_VOLUME_MUTE,
        s if s.len() == 1 => {
            let c = s.chars().next()?.to_ascii_uppercase();
            if c.is_ascii_alphanumeric() { c as u16 } else { return None }
        }
        s if s.starts_with('f') => {
            let k: u16 = s[1..].parse().ok()?;
            if (1..=24).contains(&k) { VK_F1 + k - 1 } else { return None }
        }
        _ => return None,
    };
    Some(vk)
}

/// "ctrl+shift+esc" -> presses all keys in order, releases in reverse.
/// Well-known system combos are done without injected input: anti-cheats (FACEIT AC) block
/// SendInput system-wide while they run, so those go through the shell instead.
pub fn hotkey(combo: &str) {
    let norm: String = combo.to_lowercase().split('+').map(|s| s.trim()).collect::<Vec<_>>().join("+");
    match norm.as_str() {
        "ctrl+shift+esc" | "ctrl+shift+escape" => return launch("taskmgr.exe", ""),
        "win+d" => return tray_command(407),  // show desktop / restore (toggle)
        "win+m" => return tray_command(419),  // minimize all
        "win+e" => return launch("explorer.exe", ""),
        "win+l" => unsafe {
            windows_sys::Win32::System::Shutdown::LockWorkStation();
            return;
        },
        _ => {}
    }
    let keys: Option<Vec<u16>> = combo.split('+').map(vk_of).collect();
    if let Some(k) = keys {
        if !k.is_empty() {
            send(&k);
        }
    }
}

fn tray() -> windows_sys::Win32::Foundation::HWND {
    unsafe { FindWindowW(util::w("Shell_TrayWnd").as_ptr(), null()) }
}

/// WM_COMMAND to the taskbar (407 = toggle desktop, 419 = minimize all).
fn tray_command(id: usize) {
    unsafe {
        PostMessageW(tray(), WM_COMMAND, id, 0);
    }
}

/// Media and volume via WM_APPCOMMAND to the taskbar: handled by the shell like hardware media
/// keys, but it isn't injected input, so it works even while an anti-cheat blocks SendInput.
pub fn media(action: &str) {
    let cmd: isize = match action {
        "playpause" => 14,
        "next" => 11,
        "prev" => 12,
        "volup" => 10,
        "voldown" => 9,
        "mute" => 8,
        _ => return,
    };
    unsafe {
        let t = tray();
        SendMessageW(t, WM_APPCOMMAND, t as usize, cmd << 16);
    }
}

pub fn launch(target: &str, args: &str) {
    unsafe {
        AllowSetForegroundWindow(ASFW_ANY);
        let t = util::w(target);
        let a = util::w(args);
        ShellExecuteW(
            null_mut(),
            util::w("open").as_ptr(),
            t.as_ptr(),
            if args.is_empty() { null() } else { a.as_ptr() },
            null(),
            SW_SHOWNORMAL,
        );
    }
}

/// Dictation: types text into the focused window as Unicode key events (any language, no layout
/// switching). Line breaks become Enter.
pub fn type_text(text: &str) {
    let mut v: Vec<INPUT> = Vec::new();
    for c in text.chars().take(4000) {
        if c == '\n' {
            v.push(key(VK_RETURN, false));
            v.push(key(VK_RETURN, true));
            continue;
        }
        if c == '\r' {
            continue;
        }
        let mut buf = [0u16; 2];
        for &u in c.encode_utf16(&mut buf).iter() {
            for up in [false, true] {
                let mut i: INPUT = unsafe { std::mem::zeroed() };
                i.r#type = INPUT_KEYBOARD;
                i.Anonymous.ki = KEYBDINPUT { wVk: 0, wScan: u, dwFlags: KEYEVENTF_UNICODE | if up { KEYEVENTF_KEYUP } else { 0 }, time: 0, dwExtraInfo: 0 };
                v.push(i);
            }
        }
    }
    for chunk in v.chunks(200) {
        unsafe { SendInput(chunk.len() as u32, chunk.as_ptr(), std::mem::size_of::<INPUT>() as i32) };
        std::thread::sleep(std::time::Duration::from_millis(5));
    }
}
