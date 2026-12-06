//! HyperX Cloud Core Wireless headset (dongle 0951:173F). Where the protocol comes from:
//! see THIRD-PARTY-NOTICES.

use super::{Reading, Source};
use crate::hid::{enumerate, open_rw};
use std::ffi::c_void;
use std::time::Duration;
use windows_sys::Win32::Devices::HumanInterfaceDevice::*;

pub const VID: u16 = 0x0951;
pub const PID: u16 = 0x173F;
pub const ID: &str = "hyperx";

pub const SOURCE: Source = Source { id: ID, every: Duration::from_secs(60), detect, poll };

fn detect() -> Vec<(String, String, &'static str)> {
    if enumerate(VID, PID).is_empty() {
        return vec![];
    }
    vec![(ID.to_string(), crate::tr!("Наушники", "Headset").to_string(), "headset")]
}

fn poll() -> Vec<Reading> {
    if enumerate(VID, PID).is_empty() {
        return vec![];
    }
    let value = headset().map(|(mv, chg)| (headset_percent(mv), chg, Some(mv)));
    vec![Reading { id: ID.into(), name: "HyperX Cloud Core".into(), kind: "headset", value }]
}

/// Li-ion discharge curve for the HyperX headset (3768 mV ≈ 54%).
pub fn headset_percent(mv: u32) -> u8 {
    const CURVE: [(u32, f32); 16] = [
        (4150, 100.0), (4080, 95.0), (4000, 88.0), (3930, 80.0), (3870, 70.0), (3820, 62.0),
        (3780, 56.0), (3750, 50.0), (3720, 42.0), (3690, 33.0), (3660, 24.0), (3620, 15.0),
        (3570, 8.0), (3500, 4.0), (3400, 1.0), (3300, 0.0),
    ];
    if mv >= CURVE[0].0 {
        return 100;
    }
    for w in CURVE.windows(2) {
        let ((hi_mv, hi_p), (lo_mv, lo_p)) = (w[0], w[1]);
        if mv >= lo_mv {
            let t = (mv - lo_mv) as f32 / (hi_mv - lo_mv) as f32;
            return (lo_p + t * (hi_p - lo_p)).round() as u8;
        }
    }
    0
}


// ------------------------------------------------------------------ headset
// HyperX Cloud Core Wireless, 0951:173F, vendor channel COL03 (page 0xFF00).
// SetFeature(FF 07 00 FD 04 0C F1 02 01 04 F0 0C), then GetFeature(FF) until
// the reply starts with FF 12: [11..12] = millivolts (LE), [9] == 05 -> charging.

/// (millivolts, charging). None = dongle absent or headset off.
fn headset() -> Option<(u32, bool)> {
    const REQ: [u8; 12] = [0xFF, 0x07, 0x00, 0xFD, 0x04, 0x0C, 0xF1, 0x02, 0x01, 0x04, 0xF0, 0x0C];
    let ifs = enumerate(VID, PID);
    let it = ifs
        .iter()
        .find(|i| i.path_lc.contains("&col03") && i.feat_len as usize >= REQ.len())
        .or_else(|| ifs.iter().find(|i| i.usage_page == 0xFF00 && i.feat_len as usize >= REQ.len()))?;
    let h = open_rw(it)?;
    let len = it.feat_len as usize;
    let mut pkt = vec![0u8; len];
    pkt[..REQ.len()].copy_from_slice(&REQ);
    unsafe {
        if HidD_SetFeature(h.0, pkt.as_ptr() as *const c_void, len as u32) == 0 {
            return None;
        }
        for _ in 0..8 {
            std::thread::sleep(Duration::from_millis(150));
            let mut fb = vec![0u8; len];
            fb[0] = 0xFF;
            if HidD_GetFeature(h.0, fb.as_mut_ptr() as *mut c_void, len as u32) == 0 {
                continue;
            }
            if fb.len() >= 13 && fb[1] == 0x12 {
                let mv = fb[11] as u32 | ((fb[12] as u32) << 8);
                if mv < 3000 || mv > 4500 {
                    return None; // headset off: the dongle answers with junk/zero
                }
                return Some((mv, fb[9] == 0x05));
            }
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn curve_matches_reference_point() {
        let p = headset_percent(3768);
        assert!((50..=60).contains(&p), "3768 mV -> {p}%");
        assert_eq!(headset_percent(4300), 100);
        assert_eq!(headset_percent(3000), 0);
    }
}
