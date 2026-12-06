//! CPU temperature from HWiNFO's shared memory ("Shared Memory Support" in HWiNFO settings).
//! No kernel drivers are used by this program. If HWiNFO isn't running, returns None.

use crate::util;
use std::ffi::c_void;
use windows_sys::Win32::Foundation::CloseHandle;
use windows_sys::Win32::System::Memory::*;

const SIGNATURE: u32 = 0x5369_5748; // "HWiS"
const TYPE_TEMP: u32 = 1;

unsafe fn rd<T: Copy>(base: *const u8, off: usize) -> T {
    std::ptr::read_unaligned(base.add(off) as *const T)
}

fn cstr(bytes: &[u8]) -> String {
    let n = bytes.iter().position(|&b| b == 0).unwrap_or(bytes.len());
    String::from_utf8_lossy(&bytes[..n]).to_string()
}

pub fn cpu_temp() -> Option<f32> {
    unsafe {
        let name = util::w("Global\\HWiNFO_SENS_SM2");
        let h = OpenFileMappingW(FILE_MAP_READ, 0, name.as_ptr());
        if h.is_null() {
            return None;
        }
        let view = MapViewOfFile(h, FILE_MAP_READ, 0, 0, 0);
        let result = if view.Value.is_null() { None } else { parse(view.Value as *const u8) };
        if !view.Value.is_null() {
            UnmapViewOfFile(view);
        }
        CloseHandle(h);
        result
    }
}

unsafe fn parse(base: *const u8) -> Option<f32> {
    let mut mbi: MEMORY_BASIC_INFORMATION = std::mem::zeroed();
    if VirtualQuery(base as *const c_void, &mut mbi, std::mem::size_of::<MEMORY_BASIC_INFORMATION>()) == 0 {
        return None;
    }
    let size = mbi.RegionSize;
    if size < 44 || rd::<u32>(base, 0) != SIGNATURE {
        return None;
    }
    // Packed header: sig, ver, rev, poll_time(8), sensor off/size/num, reading off/size/num.
    let off = rd::<u32>(base, 32) as usize;
    let esize = rd::<u32>(base, 36) as usize;
    let num = rd::<u32>(base, 40) as usize;
    if esize < 292 || off + esize * num > size {
        return None;
    }
    const PRIORITY: [&str; 6] = ["cpu package", "cpu (tctl/tdie)", "cpu die", "core max", "cpu ccd1", "cpu"];
    let mut best: Option<(usize, f32)> = None;
    for i in 0..num {
        let e = base.add(off + i * esize);
        if rd::<u32>(e, 0) != TYPE_TEMP {
            continue;
        }
        let label = cstr(std::slice::from_raw_parts(e.add(12), 128)).to_lowercase();
        let value = rd::<f64>(e, 284) as f32;
        if !(1.0..150.0).contains(&value) {
            continue;
        }
        if let Some(rank) = PRIORITY.iter().position(|p| label.starts_with(p)) {
            if best.map_or(true, |(r, _)| rank < r) {
                best = Some((rank, value));
            }
        }
    }
    best.map(|(_, v)| v)
}
