//! Battery source modules: one file per device family. Each module finds its own hardware; a
//! module whose hardware isn't there reports nothing, so the same exe works on any PC.
//!
//! Adding a device: create `sources/<device>.rs` with `pub const SOURCE: Source` (see
//! attack_shark_x8.rs for a HID example) and add it to `ALL` below. Nothing else changes:
//! the tray, the phone tiles and the battery log pick it up by its readings.

pub mod attack_shark_x8;
pub mod bluetooth;
pub mod hyperx_cloud_core;

use std::collections::HashMap;
use std::sync::Mutex;
use std::time::{Duration, Instant};

pub const HYPERX: &str = hyperx_cloud_core::ID;
pub const ATTACK_SHARK: &str = attack_shark_x8::ID;
pub const BLUETOOTH: &str = bluetooth::ID;

/// Every source module, polled in this order.
pub const ALL: &[&Source] = &[&hyperx_cloud_core::SOURCE, &attack_shark_x8::SOURCE, &bluetooth::SOURCE];

/// One device answer. `value` = (percent, charging, millivolts); None = found but silent.
#[derive(Clone, Debug)]
pub struct Reading {
    pub id: String,
    pub name: String,
    pub kind: &'static str,
    pub value: Option<(u8, bool, Option<u32>)>,
}

pub struct Source {
    /// Device id, or the prefix of its ids ("bt" -> "bt:0123456789AB").
    pub id: &'static str,
    pub every: Duration,
    /// (id, name, kind) of devices present right now, without talking to them.
    pub detect: fn() -> Vec<(String, String, &'static str)>,
    pub poll: fn() -> Vec<Reading>,
}

static LAST: Mutex<Option<HashMap<&'static str, Instant>>> = Mutex::new(None);

/// Source module of a device id.
pub fn source_of(id: &str) -> &'static str {
    ALL.iter()
        .find(|s| id == s.id || id.strip_prefix(s.id).map_or(false, |r| r.starts_with(':')))
        .map(|s| s.id)
        .unwrap_or(BLUETOOTH)
}

/// Polls the modules that are due (or all of them). Returns readings + which modules ran.
pub fn poll(force: bool) -> (Vec<Reading>, Vec<&'static str>) {
    let mut out = Vec::new();
    let mut ran = Vec::new();
    for s in ALL {
        let due = {
            let mut g = LAST.lock().unwrap();
            let last = g.get_or_insert_with(HashMap::new);
            // 5 s slack: the battery thread ticks every 60 s.
            let due = force || last.get(s.id).map_or(true, |t| t.elapsed() + Duration::from_secs(5) >= s.every);
            if due {
                last.insert(s.id, Instant::now());
            }
            due
        };
        if due {
            out.extend((s.poll)());
            ran.push(s.id);
        }
    }
    (out, ran)
}

/// Devices that are there right now, without talking to them (for the default layout).
pub fn detect() -> Vec<(String, String, &'static str)> {
    ALL.iter().flat_map(|s| (s.detect)()).collect()
}
