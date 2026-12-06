//! Windows Core Audio: master volume / mute, microphone mute, per-app volumes (mixer).

use serde_json::{json, Value};
use std::cell::Cell;
use windows::core::Interface;
use windows::Win32::Foundation::BOOL;
use windows::Win32::Media::Audio::Endpoints::IAudioEndpointVolume;
use windows::Win32::Media::Audio::*;
use windows::Win32::System::Com::*;
use windows_sys::Win32::Foundation::CloseHandle;
use windows_sys::Win32::System::Threading::{OpenProcess, QueryFullProcessImageNameW, PROCESS_QUERY_LIMITED_INFORMATION};

thread_local!(static COM: Cell<bool> = const { Cell::new(false) });

fn com() {
    COM.with(|c| {
        if !c.get() {
            unsafe {
                let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
            }
            c.set(true);
        }
    });
}

fn device(flow: EDataFlow) -> Option<IMMDevice> {
    com();
    unsafe {
        let e: IMMDeviceEnumerator = CoCreateInstance(&MMDeviceEnumerator, None, CLSCTX_ALL).ok()?;
        e.GetDefaultAudioEndpoint(flow, eConsole).ok()
    }
}

fn endpoint(flow: EDataFlow) -> Option<IAudioEndpointVolume> {
    unsafe { device(flow)?.Activate::<IAudioEndpointVolume>(CLSCTX_ALL, None).ok() }
}

fn exe_of(pid: u32) -> Option<String> {
    unsafe {
        let h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid);
        if h.is_null() {
            return None;
        }
        let mut buf = [0u16; 520];
        let mut n = buf.len() as u32;
        let ok = QueryFullProcessImageNameW(h, 0, buf.as_mut_ptr(), &mut n) != 0;
        CloseHandle(h);
        if !ok {
            return None;
        }
        let path = String::from_utf16_lossy(&buf[..n as usize]);
        path.rsplit('\\').next().map(|s| s.to_lowercase())
    }
}

fn pretty(exe: &str) -> String {
    let stem = exe.trim_end_matches(".exe");
    let mut c = stem.chars();
    c.next().map(|f| f.to_uppercase().collect::<String>() + c.as_str()).unwrap_or_default()
}

/// (exe, volume control, playing now) for every live app session.
fn sessions() -> Vec<(String, ISimpleAudioVolume, bool)> {
    let mut out = Vec::new();
    unsafe {
        let Some(d) = device(eRender) else { return out };
        let Ok(mgr) = d.Activate::<IAudioSessionManager2>(CLSCTX_ALL, None) else { return out };
        let Ok(en) = mgr.GetSessionEnumerator() else { return out };
        let n = en.GetCount().unwrap_or(0);
        for i in 0..n {
            let Ok(c) = en.GetSession(i) else { continue };
            let Ok(c2) = c.cast::<IAudioSessionControl2>() else { continue };
            if c2.IsSystemSoundsSession().is_ok() && c2.IsSystemSoundsSession() == windows::Win32::Foundation::S_OK {
                continue;
            }
            let st = c.GetState();
            if matches!(st, Ok(s) if s == AudioSessionStateExpired) {
                continue;
            }
            let active = matches!(st, Ok(s) if s == AudioSessionStateActive);
            let Ok(pid) = c2.GetProcessId() else { continue };
            let Some(exe) = exe_of(pid) else { continue };
            let Ok(v) = c.cast::<ISimpleAudioVolume>() else { continue };
            out.push((exe, v, active));
        }
    }
    out
}

/// {"vol":0..1,"mute":bool,"mic":bool|null,"apps":[{"id","name","vol","mute"}]}
pub fn snapshot() -> Value {
    unsafe {
        let (vol, mute) = endpoint(eRender)
            .map(|e| (e.GetMasterVolumeLevelScalar().unwrap_or(0.0), e.GetMute().map(|b| b.as_bool()).unwrap_or(false)))
            .unwrap_or((0.0, false));
        let mic = endpoint(eCapture).and_then(|e| e.GetMute().ok()).map(|b| b.as_bool());
        let mut apps: Vec<Value> = Vec::new();
        for (exe, v, active) in sessions() {
            if let Some(a) = apps.iter_mut().find(|a| a["id"] == exe) {
                if active {
                    a["active"] = json!(true);
                }
                continue;
            }
            apps.push(json!({
                "id": exe,
                "name": pretty(&exe),
                "vol": (v.GetMasterVolume().unwrap_or(0.0) * 100.0).round() / 100.0,
                "mute": v.GetMute().map(|b| b.as_bool()).unwrap_or(false),
                "active": active,
            }));
        }
        json!({"vol": (vol * 100.0).round() / 100.0, "mute": mute, "mic": mic, "apps": apps})
    }
}

pub fn set_master(v: f32) {
    if let Some(e) = endpoint(eRender) {
        unsafe {
            let _ = e.SetMasterVolumeLevelScalar(v.clamp(0.0, 1.0), std::ptr::null());
        }
    }
}

fn toggle(flow: EDataFlow) {
    if let Some(e) = endpoint(flow) {
        unsafe {
            let m = e.GetMute().map(|b| b.as_bool()).unwrap_or(false);
            let _ = e.SetMute(BOOL::from(!m), std::ptr::null());
        }
    }
}

pub fn toggle_mute() {
    toggle(eRender);
}

pub fn toggle_mic() {
    toggle(eCapture);
}

/// Push-to-talk: explicit mic state (true = muted).
pub fn set_mic_muted(muted: bool) {
    if let Some(e) = endpoint(eCapture) {
        unsafe {
            let _ = e.SetMute(BOOL::from(muted), std::ptr::null());
        }
    }
}

pub fn set_app(exe: &str, v: f32) {
    for (e, vol, _) in sessions() {
        if e == exe {
            unsafe {
                let _ = vol.SetMasterVolume(v.clamp(0.0, 1.0), std::ptr::null());
            }
        }
    }
}

pub fn toggle_app_mute(exe: &str) {
    let list = sessions();
    let muted = list.iter().find(|(e, _, _)| e == exe).and_then(|(_, v, _)| unsafe { v.GetMute().ok() }).map(|b| b.as_bool()).unwrap_or(false);
    for (e, vol, _) in list {
        if e == exe {
            unsafe {
                let _ = vol.SetMute(BOOL::from(!muted), std::ptr::null());
            }
        }
    }
}
