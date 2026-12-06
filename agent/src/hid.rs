//! Battery queries over raw HID (hid.dll + SetupAPI), ported from probe2.ps1.
//! Only read-type requests are sent; nothing in the devices is changed.

use std::ptr::{null, null_mut};
use windows_sys::core::GUID;
use windows_sys::Win32::Devices::DeviceAndDriverInstallation::*;
use windows_sys::Win32::Devices::HumanInterfaceDevice::*;
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::Storage::FileSystem::*;
use windows_sys::Win32::System::IO::*;
use windows_sys::Win32::System::Threading::{CreateEventW, WaitForSingleObject};

const HIDP_STATUS_SUCCESS: i32 = 0x0011_0000;

pub struct Iface {
    pub path: Vec<u16>,
    pub path_lc: String,
    pub usage_page: u16,
    pub in_len: u16,
    pub out_len: u16,
    pub feat_len: u16,
}

pub struct Handle(pub HANDLE);
impl Drop for Handle {
    fn drop(&mut self) {
        unsafe { CloseHandle(self.0) };
    }
}

/// All present HID interfaces whose path matches `guid`-class devices with this VID/PID.
pub fn enumerate(vid: u16, pid: u16) -> Vec<Iface> {
    let mut out = Vec::new();
    let needle_v = format!("vid_{:04x}", vid);
    let needle_p = format!("pid_{:04x}", pid);
    unsafe {
        let mut g: GUID = std::mem::zeroed();
        HidD_GetHidGuid(&mut g);
        for path in interface_paths(&g) {
            let lc = String::from_utf16_lossy(&path[..path.len() - 1]).to_lowercase();
            if !lc.contains(&needle_v) || !lc.contains(&needle_p) {
                continue;
            }
            let h = CreateFileW(path.as_ptr(), 0, FILE_SHARE_READ | FILE_SHARE_WRITE, null(), OPEN_EXISTING, 0, null_mut());
            if h == INVALID_HANDLE_VALUE {
                continue;
            }
            let h = Handle(h);
            let mut it = Iface { path, path_lc: lc, usage_page: 0, in_len: 0, out_len: 0, feat_len: 0 };
            let mut pp: PHIDP_PREPARSED_DATA = 0;
            if HidD_GetPreparsedData(h.0, &mut pp) != 0 {
                let mut caps: HIDP_CAPS = std::mem::zeroed();
                if HidP_GetCaps(pp, &mut caps) == HIDP_STATUS_SUCCESS {
                    it.usage_page = caps.UsagePage;
                    it.in_len = caps.InputReportByteLength;
                    it.out_len = caps.OutputReportByteLength;
                    it.feat_len = caps.FeatureReportByteLength;
                }
                HidD_FreePreparsedData(pp);
            }
            out.push(it);
        }
    }
    out
}

/// Device interface paths (null-terminated UTF-16) of a device interface class.
pub fn interface_paths(class: &GUID) -> Vec<Vec<u16>> {
    let mut out = Vec::new();
    unsafe {
        let set = SetupDiGetClassDevsW(class, null(), null_mut(), DIGCF_PRESENT | DIGCF_DEVICEINTERFACE);
        if set == INVALID_HANDLE_VALUE as HDEVINFO {
            return out;
        }
        let mut idx = 0u32;
        loop {
            let mut d: SP_DEVICE_INTERFACE_DATA = std::mem::zeroed();
            d.cbSize = std::mem::size_of::<SP_DEVICE_INTERFACE_DATA>() as u32;
            if SetupDiEnumDeviceInterfaces(set, null(), class, idx, &mut d) == 0 {
                break;
            }
            idx += 1;
            let mut req = 0u32;
            SetupDiGetDeviceInterfaceDetailW(set, &d, null_mut(), 0, &mut req, null_mut());
            if req < 8 {
                continue;
            }
            // u64 backing keeps the struct aligned.
            let mut buf = vec![0u64; (req as usize + 7) / 8];
            let det = buf.as_mut_ptr() as *mut SP_DEVICE_INTERFACE_DETAIL_DATA_W;
            (*det).cbSize = std::mem::size_of::<SP_DEVICE_INTERFACE_DETAIL_DATA_W>() as u32;
            if SetupDiGetDeviceInterfaceDetailW(set, &d, det, req, null_mut(), null_mut()) == 0 {
                continue;
            }
            let p = (det as *const u8).add(4) as *const u16;
            let mut n = 0usize;
            while *p.add(n) != 0 {
                n += 1;
            }
            let mut v = std::slice::from_raw_parts(p, n).to_vec();
            v.push(0);
            out.push(v);
        }
        SetupDiDestroyDeviceInfoList(set);
    }
    out
}

/// True if at least one interface of this class is present (used for the ADB USB interface).
pub fn class_present(class: &GUID) -> bool {
    !interface_paths(class).is_empty()
}

pub(crate) fn open_rw(it: &Iface) -> Option<Handle> {
    let h = unsafe {
        CreateFileW(
            it.path.as_ptr(),
            GENERIC_READ | GENERIC_WRITE,
            FILE_SHARE_READ | FILE_SHARE_WRITE,
            null(),
            OPEN_EXISTING,
            FILE_FLAG_OVERLAPPED,
            null_mut(),
        )
    };
    if h == INVALID_HANDLE_VALUE { None } else { Some(Handle(h)) }
}

/// Overlapped ReadFile/WriteFile with a timeout. Returns bytes transferred.
pub(crate) fn io(h: &Handle, buf: &mut [u8], write: bool, timeout_ms: u32) -> Option<usize> {
    unsafe {
        let ev = CreateEventW(null(), 1, 0, null());
        if ev.is_null() {
            return None;
        }
        let mut ov: OVERLAPPED = std::mem::zeroed();
        ov.hEvent = ev;
        let mut done = 0u32;
        let ok = if write {
            WriteFile(h.0, buf.as_ptr(), buf.len() as u32, &mut done, &mut ov)
        } else {
            ReadFile(h.0, buf.as_mut_ptr(), buf.len() as u32, &mut done, &mut ov)
        };
        let mut result = None;
        if ok != 0 {
            result = Some(done as usize);
        } else if GetLastError() == ERROR_IO_PENDING {
            if WaitForSingleObject(ev, timeout_ms) == WAIT_OBJECT_0 {
                if GetOverlappedResult(h.0, &ov, &mut done, 0) != 0 {
                    result = Some(done as usize);
                }
            } else {
                // Cancel and wait, so the kernel no longer touches `buf` / `ov`.
                CancelIo(h.0);
                GetOverlappedResult(h.0, &ov, &mut done, 1);
            }
        }
        CloseHandle(ev);
        result
    }
}

