//! Any paired Bluetooth device whose battery level Windows knows (PnP property, or the GATT
//! Battery Service for connected BLE devices). See bt.rs.

use super::{Reading, Source};
use crate::bt;
use std::time::Duration;

pub const ID: &str = "bt";

// Windows refreshes the Bluetooth value by itself; every 2 min is plenty.
pub const SOURCE: Source = Source { id: ID, every: Duration::from_secs(120), detect, poll };

fn detect() -> Vec<(String, String, &'static str)> {
    bt::devices().into_iter().map(|d| (format!("bt:{}", d.addr), d.name, d.kind)).collect()
}

fn poll() -> Vec<Reading> {
    bt::devices()
        .into_iter()
        .map(|d| {
            let pct = if !d.connected {
                None
            } else {
                d.battery.or_else(|| if d.le { bt::gatt_battery(&d.addr) } else { None })
            };
            Reading { id: format!("bt:{}", d.addr), name: d.name, kind: d.kind, value: pct.map(|p| (p, false, None)) }
        })
        .collect()
}
