//! CPU temperature through the PawnIO driver (https://pawnio.eu), AMD Zen and Intel.
//! This program never installs PawnIO; if it isn't installed, there is simply no temperature.
//! Signed modules from PawnIO.Modules 0.2.11 are embedded and loaded into the driver:
//!  - AMD (family 17h+): AMDFamily17, SMN register THM_TCON_CUR_TMP (0x59800), decoded like
//!    Linux k10temp / LibreHardwareMonitor;
//!  - Intel (Core 2nd gen+): IntelMSR, package temperature = TjMax (MSR_TEMPERATURE_TARGET 0x1A2)
//!    minus the readout of IA32_PACKAGE_THERM_STATUS (0x1B1), like Linux coretemp.
//! WinRing0 is not used.

use crate::util;
use std::ptr::{null, null_mut};
use windows_sys::Win32::Foundation::*;
use windows_sys::Win32::Storage::FileSystem::*;
use windows_sys::Win32::System::Registry::*;
use windows_sys::Win32::System::IO::DeviceIoControl;

static AMD_FAMILY17: &[u8] = include_bytes!("../res/AMDFamily17.bin");
static INTEL_MSR: &[u8] = include_bytes!("../res/IntelMSR.bin");

const DEVICE_TYPE: u32 = 41394 << 16;
const IOCTL_LOAD_BINARY: u32 = DEVICE_TYPE | (0x821 << 2);
const IOCTL_EXECUTE: u32 = DEVICE_TYPE | (0x841 << 2);
const FN_NAME_LEN: usize = 32;
const THM_TCON_CUR_TMP: u32 = 0x0005_9800;
const MSR_TEMPERATURE_TARGET: u32 = 0x1A2;
const IA32_PACKAGE_THERM_STATUS: u32 = 0x1B1;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Status {
    Ok,
    NotInstalled,
    Denied,
    Unsupported,
    Error,
}

impl Status {
    pub fn code(self) -> &'static str {
        match self {
            Status::Ok => "ok",
            Status::NotInstalled => "no_pawnio",
            Status::Denied => "denied",
            Status::Unsupported => "unsupported",
            Status::Error => "error",
        }
    }
}

/// PawnIO registers an uninstall entry; that's how LibreHardwareMonitor detects it too.
pub fn installed() -> bool {
    unsafe {
        let mut k: HKEY = null_mut();
        let path = util::w("SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\PawnIO");
        let ok = RegOpenKeyExW(HKEY_LOCAL_MACHINE, path.as_ptr(), 0, KEY_READ | KEY_WOW64_64KEY, &mut k) == 0;
        if ok {
            RegCloseKey(k);
        }
        ok
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Cpu {
    AmdZen,
    Intel,
    Other,
}

/// Which temperature method fits this CPU.
pub fn cpu_kind() -> Cpu {
    #[cfg(target_arch = "x86_64")]
    {
        use std::arch::x86_64::__cpuid;
        let v = __cpuid(0);
        let vendor: Vec<u8> = [v.ebx, v.edx, v.ecx].iter().flat_map(|r| r.to_le_bytes()).collect();
        let eax = __cpuid(1).eax;
        if &vendor == b"AuthenticAMD" {
            let family = ((eax >> 8) & 0xF) + ((eax >> 20) & 0xFF);
            return if family >= 0x17 { Cpu::AmdZen } else { Cpu::Other };
        }
        // Intel with the package thermal sensor (CPUID.06H:EAX bit 6).
        if &vendor == b"GenuineIntel" && v.eax >= 6 && __cpuid(6).eax & (1 << 6) != 0 {
            return Cpu::Intel;
        }
    }
    Cpu::Other
}

pub struct Pawn {
    h: HANDLE,
    cpu: Cpu,
    tjmax: f32,
}

impl Drop for Pawn {
    fn drop(&mut self) {
        unsafe { CloseHandle(self.h) };
    }
}

impl Pawn {
    pub fn open() -> Result<Pawn, Status> {
        let cpu = cpu_kind();
        let module = match cpu {
            Cpu::AmdZen => AMD_FAMILY17,
            Cpu::Intel => INTEL_MSR,
            Cpu::Other => return Err(Status::Unsupported),
        };
        if !installed() {
            return Err(Status::NotInstalled);
        }
        unsafe {
            let path = util::w("\\\\?\\GLOBALROOT\\Device\\PawnIO");
            let h = CreateFileW(
                path.as_ptr(),
                GENERIC_READ | GENERIC_WRITE,
                FILE_SHARE_READ | FILE_SHARE_WRITE,
                null(),
                OPEN_EXISTING,
                FILE_ATTRIBUTE_NORMAL,
                null_mut(),
            );
            if h == INVALID_HANDLE_VALUE {
                return Err(match GetLastError() {
                    ERROR_ACCESS_DENIED => Status::Denied,
                    ERROR_FILE_NOT_FOUND | ERROR_PATH_NOT_FOUND => Status::NotInstalled,
                    _ => Status::Error,
                });
            }
            let mut p = Pawn { h, cpu, tjmax: 100.0 };
            let mut ret = 0u32;
            let ok = DeviceIoControl(p.h, IOCTL_LOAD_BINARY, module.as_ptr() as _, module.len() as u32, null_mut(), 0, &mut ret, null_mut());
            if ok == 0 {
                return Err(Status::Error);
            }
            if cpu == Cpu::Intel {
                let tj = p.execute("ioctl_read_msr", MSR_TEMPERATURE_TARGET as u64).map(|v| ((v >> 16) & 0xFF) as f32);
                match tj {
                    Some(t) if (70.0..=125.0).contains(&t) => p.tjmax = t,
                    Some(_) => {}
                    None => return Err(Status::Error),
                }
            }
            Ok(p)
        }
    }

    /// Runs a module function with one 64-bit argument and one 64-bit result.
    fn execute(&self, func: &str, arg: u64) -> Option<u64> {
        let mut input = [0u8; FN_NAME_LEN + 8];
        input[..func.len()].copy_from_slice(func.as_bytes());
        input[FN_NAME_LEN..].copy_from_slice(&arg.to_le_bytes());
        let mut out = [0u8; 8];
        let mut ret = 0u32;
        let ok = unsafe {
            DeviceIoControl(self.h, IOCTL_EXECUTE, input.as_ptr() as _, input.len() as u32, out.as_mut_ptr() as _, out.len() as u32, &mut ret, null_mut())
        };
        (ok != 0 && ret >= 8).then(|| u64::from_le_bytes(out))
    }

    /// CPU temperature in °C (AMD Tctl; Intel package).
    pub fn cpu_temp(&self) -> Option<f32> {
        let t = match self.cpu {
            Cpu::AmdZen => {
                let raw = self.execute("ioctl_read_smn", THM_TCON_CUR_TMP as u64)? as u32;
                amd_decode(raw)
            }
            Cpu::Intel => {
                let raw = self.execute("ioctl_read_msr", IA32_PACKAGE_THERM_STATUS as u64)?;
                self.tjmax - ((raw >> 16) & 0x7F) as f32
            }
            Cpu::Other => return None,
        };
        (1.0..125.0).contains(&t).then_some(t)
    }
}

/// On Ryzen 5000 (Zen 3) Tctl equals Tdie (no offset).
fn amd_decode(raw: u32) -> f32 {
    let range_sel = raw & 0x8_0000 != 0 || raw & 0x3_0000 == 0x3_0000;
    let mut t = ((raw >> 21) * 125) as f32 * 0.001;
    if range_sel {
        t -= 49.0;
    }
    t
}
