//! Battery of paired Bluetooth devices, as Windows already knows it. Nothing here connects to a
//! device on its own:
//!  1. PnP property DEVPKEY_Bluetooth_Battery ({104EA319-…} 2). Windows fills it for classic
//!     headsets (HFP battery report) and many BLE devices; reading it is a registry-like lookup.
//!  2. Only for a BLE device that is already connected and has no such property: one read of the
//!     GATT Battery Level (service 0x180F) through WinRT, cached service discovery, then closed.
//!
//! Stale nodes left by old Bluetooth adapters are skipped (only present devnodes are enumerated),
//! and a device that is paired but not connected reports no value (it shows as asleep).

use crate::util;
use std::collections::BTreeMap;
use std::ptr::{null, null_mut};
use windows_sys::core::GUID;
use windows_sys::Win32::Devices::DeviceAndDriverInstallation::*;
use windows_sys::Win32::Devices::Properties::DEVPROPKEY;
use windows_sys::Win32::Foundation::INVALID_HANDLE_VALUE;

const fn key(g: u128, pid: u32) -> DEVPROPKEY {
    DEVPROPKEY { fmtid: GUID::from_u128(g), pid }
}
const BATTERY: DEVPROPKEY = key(0x104EA319_6EE2_4701_BD47_8DDBF425BBE5, 2);
/// DEVPKEY_Device_IsConnected (what Settings → Bluetooth shows as "Подключено").
const CONNECTED: DEVPROPKEY = key(0x83DA6326_97A6_4088_9453_A1923F573B29, 15);
const FRIENDLY_NAME: DEVPROPKEY = key(0xA45C254E_DF1C_4EFD_8020_67D146A850E0, 14);
const CLASS_OF_DEVICE: DEVPROPKEY = key(0x2BD67D8B_8BEB_48D5_87E0_6CDA3428040A, 10);

#[derive(Clone, Debug, Default, PartialEq)]
pub struct BtDevice {
    /// 12 hex digits, upper case ("0123456789AB").
    pub addr: String,
    pub name: String,
    pub le: bool,
    pub connected: bool,
    /// "headset" | "mouse" | "bt".
    pub kind: &'static str,
    /// From the PnP property (any present devnode of this device).
    pub battery: Option<u8>,
}

/// Present Bluetooth devices that have (or, for connected BLE, may have) a battery value.
/// No device I/O happens here.
pub fn devices() -> Vec<BtDevice> {
    let mut by_addr: BTreeMap<String, BtDevice> = BTreeMap::new();
    for enumerator in ["BTHENUM", "BTHLE", "BTHLEDEVICE"] {
        for_each_node(enumerator, |inst, get| {
            let Some(addr) = addr_of(inst) else { return };
            let d = by_addr.entry(addr.clone()).or_insert_with(|| BtDevice { addr, kind: "bt", ..Default::default() });
            if let Some(b) = get(&BATTERY).and_then(|v| v.first().copied()) {
                if b <= 100 {
                    d.battery = d.battery.max(Some(b));
                }
            }
            // The device node itself (not a profile/service child) carries name and state.
            let upper = inst.to_ascii_uppercase();
            let is_dev_node = upper.starts_with("BTHENUM\\DEV_") || upper.starts_with("BTHLE\\DEV_");
            if is_dev_node {
                d.le = upper.starts_with("BTHLE");
                d.connected = get(&CONNECTED).and_then(|v| v.first().copied()).map_or(false, |b| b != 0);
                if let Some(n) = get(&FRIENDLY_NAME).map(|v| wide(&v)).filter(|n| !n.is_empty()) {
                    d.name = n;
                }
                if let Some(cod) = get(&CLASS_OF_DEVICE).filter(|v| v.len() >= 4).map(|v| u32::from_le_bytes([v[0], v[1], v[2], v[3]])) {
                    d.kind = kind_from_cod(cod);
                }
            }
        });
    }
    for d in by_addr.values_mut() {
        if d.le && d.kind == "bt" {
            d.kind = kind_from_name(&d.name);
        }
    }
    by_addr
        .into_values()
        .filter(|d| !d.name.is_empty() && (d.battery.is_some() || (d.le && d.connected)))
        .collect()
}

/// Bluetooth Class of Device: major 4 = audio/video, major 5 = peripheral (bit 7 = pointing).
pub fn kind_from_cod(cod: u32) -> &'static str {
    match (cod >> 8) & 0x1F {
        4 => "headset",
        5 if cod & 0x80 != 0 => "mouse",
        _ => "bt",
    }
}

/// BLE devices have no Class of Device: guess from the name.
pub fn kind_from_name(name: &str) -> &'static str {
    let n = name.to_lowercase();
    if ["mouse", "мыш"].iter().any(|k| n.contains(k)) {
        "mouse"
    } else if ["head", "buds", "phone", "ear", "наушн", "airpods"].iter().any(|k| n.contains(k)) {
        "headset"
    } else {
        "bt"
    }
}

/// "BTHENUM\{0000111e-…}_LOCALMFG&000a\8&1a2b3c&0&0123456789AB_C00000000" -> "0123456789AB".
pub fn addr_of(inst: &str) -> Option<String> {
    inst.split(|c| c == '\\' || c == '_' || c == '&')
        .rev()
        .find(|t| t.len() == 12 && t.chars().all(|c| c.is_ascii_hexdigit()) && t.chars().any(|c| c != '0'))
        .map(|t| t.to_ascii_uppercase())
}

fn wide(v: &[u8]) -> String {
    let w: Vec<u16> = v.chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).take_while(|&c| c != 0).collect();
    String::from_utf16_lossy(&w)
}

/// Calls `f(instance_id, get_property)` for every present devnode of an enumerator.
fn for_each_node(enumerator: &str, mut f: impl FnMut(&str, &dyn Fn(&DEVPROPKEY) -> Option<Vec<u8>>)) {
    unsafe {
        let en = util::w(enumerator);
        let set = SetupDiGetClassDevsW(null(), en.as_ptr(), null_mut(), DIGCF_ALLCLASSES | DIGCF_PRESENT);
        if set == INVALID_HANDLE_VALUE as HDEVINFO {
            return;
        }
        let mut idx = 0u32;
        loop {
            let mut di: SP_DEVINFO_DATA = std::mem::zeroed();
            di.cbSize = std::mem::size_of::<SP_DEVINFO_DATA>() as u32;
            if SetupDiEnumDeviceInfo(set, idx, &mut di) == 0 {
                break;
            }
            idx += 1;
            let mut buf = [0u16; 512];
            let mut req = 0u32;
            if SetupDiGetDeviceInstanceIdW(set, &di, buf.as_mut_ptr(), buf.len() as u32, &mut req) == 0 {
                continue;
            }
            let n = buf.iter().position(|&c| c == 0).unwrap_or(buf.len());
            let inst = String::from_utf16_lossy(&buf[..n]);
            let get = |k: &DEVPROPKEY| -> Option<Vec<u8>> {
                let mut ty = 0u32;
                let mut need = 0u32;
                SetupDiGetDevicePropertyW(set, &di, k, &mut ty, null_mut(), 0, &mut need, 0);
                if need == 0 || need > 4096 {
                    return None;
                }
                let mut v = vec![0u8; need as usize];
                (SetupDiGetDevicePropertyW(set, &di, k, &mut ty, v.as_mut_ptr(), need, &mut need, 0) != 0).then_some(v)
            };
            f(&inst, &get);
        }
        SetupDiDestroyDeviceInfoList(set);
    }
}

/// GATT Battery Level of an already connected BLE device (one read, nothing kept open).
pub fn gatt_battery(addr: &str) -> Option<u8> {
    use windows::Devices::Bluetooth::GenericAttributeProfile::{GattCharacteristicUuids, GattCommunicationStatus, GattServiceUuids};
    use windows::Devices::Bluetooth::{BluetoothCacheMode, BluetoothConnectionStatus, BluetoothLEDevice};
    use windows::Storage::Streams::DataReader;
    let a = u64::from_str_radix(addr, 16).ok()?;
    unsafe {
        let _ = windows::Win32::System::Com::CoInitializeEx(None, windows::Win32::System::Com::COINIT_MULTITHREADED);
    }
    let dev = BluetoothLEDevice::FromBluetoothAddressAsync(a).ok()?.get().ok()?;
    let result = (|| {
        if dev.ConnectionStatus().ok()? != BluetoothConnectionStatus::Connected {
            return None; // don't wake or connect a device that isn't in use
        }
        let services = dev.GetGattServicesForUuidWithCacheModeAsync(GattServiceUuids::Battery().ok()?, BluetoothCacheMode::Cached).ok()?.get().ok()?;
        let svc = services.Services().ok()?.GetAt(0).ok()?;
        let value = (|| {
            let chars = svc.GetCharacteristicsForUuidWithCacheModeAsync(GattCharacteristicUuids::BatteryLevel().ok()?, BluetoothCacheMode::Cached).ok()?.get().ok()?;
            let ch = chars.Characteristics().ok()?.GetAt(0).ok()?;
            let r = ch.ReadValueWithCacheModeAsync(BluetoothCacheMode::Uncached).ok()?.get().ok()?;
            if r.Status().ok()? != GattCommunicationStatus::Success {
                return None;
            }
            let reader = DataReader::FromBuffer(&r.Value().ok()?).ok()?;
            reader.ReadByte().ok().filter(|b| *b <= 100)
        })();
        let _ = svc.Close();
        value
    })();
    let _ = dev.Close();
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn address_from_instance_ids() {
        assert_eq!(addr_of(r"BTHENUM\DEV_0123456789AB\8&1A2B3C&0&BLUETOOTHDEVICE_0123456789AB").as_deref(), Some("0123456789AB"));
        assert_eq!(
            addr_of(r"BTHENUM\{0000111E-0000-1000-8000-00805F9B34FB}_LOCALMFG&000A\8&1A2B3C&0&0123456789AB_C00000000").as_deref(),
            Some("0123456789AB")
        );
        assert_eq!(addr_of(r"BTHLE\DEV_c1d2e3f4a5b6\7&1&0").as_deref(), Some("C1D2E3F4A5B6"));
        assert_eq!(addr_of(r"BTH\MS_BTHLE\7&1E2E336B&1&3"), None);
    }

    #[test]
    fn kinds() {
        assert_eq!(kind_from_cod(0x240404), "headset"); // Redmi Headphones Neo
        assert_eq!(kind_from_cod(0x002580), "mouse");
        assert_eq!(kind_from_cod(0x5A020C), "bt"); // phone
        assert_eq!(kind_from_name("MX Anywhere Mouse"), "mouse");
        assert_eq!(kind_from_name("Redmi Buds 5"), "headset");
    }
}
