//! Attack Shark X8 Ultimate wireless mouse (dongle 3554:F517). Where the protocol comes from:
//! see THIRD-PARTY-NOTICES.

use super::{Reading, Source};
use crate::hid::{enumerate, io, open_rw, Handle};
use std::ffi::c_void;
use std::time::{Duration, Instant};
use windows_sys::Win32::Devices::HumanInterfaceDevice::*;

pub const VID: u16 = 0x3554;
pub const PID: u16 = 0xF517;
pub const ID: &str = "attackshark";

pub const SOURCE: Source = Source { id: ID, every: Duration::from_secs(60), detect, poll };

fn detect() -> Vec<(String, String, &'static str)> {
    if enumerate(VID, PID).is_empty() {
        return vec![];
    }
    vec![(ID.to_string(), crate::tr!("Мышь", "Mouse").to_string(), "mouse")]
}

fn poll() -> Vec<Reading> {
    if enumerate(VID, PID).is_empty() {
        return vec![];
    }
    // The dongle sometimes misses the first request: one retry.
    let value = mouse()
        .or_else(|| {
            std::thread::sleep(Duration::from_millis(300));
            mouse()
        })
        .map(|(p, chg, mv)| (p, chg, Some(mv)));
    vec![Reading { id: ID.into(), name: "Attack Shark X8".into(), kind: "mouse", value }]
}

// ------------------------------------------------------------------ mouse
// Attack Shark X8 Ultimate, 3554:F517, vendor channel COL05.
// Packet (17 bytes): [08][cmd][status][addr hi][addr lo][len][data x10][checksum],
// checksum = 0x55 - sum(previous bytes). cmd 0x04 = battery.
// Reply: [6] = percent reported by the mouse, [7] = charging, [8..9] = millivolts (big-endian),
// as in Linux drivers/hid/hid-kysona.c.

/// (percent, charging, millivolts). None = dongle absent or mouse asleep.
fn mouse() -> Option<(u8, bool, u32)> {
    let ifs = enumerate(VID, PID);
    let target = ifs
        .iter()
        .position(|i| i.path_lc.contains("&col05") && i.out_len >= 17)
        .or_else(|| ifs.iter().position(|i| i.usage_page >= 0xFF00 && i.out_len >= 17))?;

    // Replies may arrive on any vendor channel of the dongle: listen on all of them.
    let mut readers: Vec<(usize, Handle)> = Vec::new();
    for (i, it) in ifs.iter().enumerate() {
        if it.usage_page >= 0xFF00 && it.in_len > 0 {
            if let Some(h) = open_rw(it) {
                readers.push((i, h));
            }
        }
    }
    let own;
    let writer: &Handle = match readers.iter().find(|(i, _)| *i == target) {
        Some((_, h)) => h,
        None => {
            own = open_rw(&ifs[target])?;
            &own
        }
    };

    // Drop anything already queued.
    for (i, h) in &readers {
        let mut b = vec![0u8; ifs[*i].in_len as usize];
        for _ in 0..4 {
            if io(h, &mut b, false, 15).is_none() {
                break;
            }
        }
    }

    let mut pkt = vec![0u8; ifs[target].out_len as usize];
    pkt[0] = 0x08;
    pkt[1] = 0x04;
    pkt[16] = 0x55u8.wrapping_sub(0x08 + 0x04);
    if io(writer, &mut pkt, true, 500).is_none() {
        let ok = unsafe { HidD_SetOutputReport(writer.0, pkt.as_ptr() as *const c_void, pkt.len() as u32) };
        if ok == 0 {
            return None;
        }
    }

    let end = Instant::now() + Duration::from_millis(1200);
    while Instant::now() < end {
        for (i, h) in &readers {
            let mut b = vec![0u8; ifs[*i].in_len as usize];
            if let Some(n) = io(h, &mut b, false, 100) {
                if n >= 10 && b[0] == 0x08 && b[1] == 0x04 {
                    let (pct, chg, mv) = (b[6], b[7] != 0, (b[8] as u32) << 8 | b[9] as u32);
                    if pct == 0 && mv == 0 {
                        return None; // asleep / not linked to the dongle
                    }
                    return Some((pct.min(100), chg, mv));
                }
            }
        }
    }
    None
}

