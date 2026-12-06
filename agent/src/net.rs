//! Network tile: download / upload speed of the physical adapters and ping to 1.1.1.1.
//! Runs only while a phone is connected.

use crate::state;
use serde_json::{json, Value};
use std::sync::Mutex;
use std::time::{Duration, Instant};
use windows_sys::Win32::NetworkManagement::IpHelper::*;

static NET: Mutex<Option<Value>> = Mutex::new(None);
const PING_TARGET: [u8; 4] = [1, 1, 1, 1];

/// Sum of bytes received / sent by hardware (non-filter) interfaces that are up.
fn octets() -> Option<(u64, u64)> {
    unsafe {
        let mut t: *mut MIB_IF_TABLE2 = std::ptr::null_mut();
        if GetIfTable2(&mut t) != 0 || t.is_null() {
            return None;
        }
        let n = (*t).NumEntries as usize;
        let rows = std::slice::from_raw_parts((*t).Table.as_ptr(), n);
        let (mut rx, mut tx) = (0u64, 0u64);
        for r in rows {
            let flags = r.InterfaceAndOperStatusFlags._bitfield;
            let hardware = flags & 1 != 0;
            let filter = flags & 2 != 0;
            if hardware && !filter && r.OperStatus == 1 && r.Type != 24 {
                rx += r.InOctets;
                tx += r.OutOctets;
            }
        }
        FreeMibTable(t as _);
        Some((rx, tx))
    }
}

fn ping() -> Option<u32> {
    unsafe {
        let h = IcmpCreateFile();
        if h.is_null() || h as isize == -1 {
            return None;
        }
        let data = [0u8; 16];
        let mut reply = vec![0u8; std::mem::size_of::<ICMP_ECHO_REPLY>() + data.len() + 8];
        let addr = u32::from_ne_bytes(PING_TARGET);
        let n = IcmpSendEcho(h, addr, data.as_ptr() as _, data.len() as u16, std::ptr::null(), reply.as_mut_ptr() as _, reply.len() as u32, 1000);
        IcmpCloseHandle(h);
        if n == 0 {
            return None;
        }
        let r = &*(reply.as_ptr() as *const ICMP_ECHO_REPLY);
        (r.Status == 0).then_some(r.RoundTripTime)
    }
}

pub fn thread() {
    let mut prev: Option<(Instant, u64, u64)> = None;
    let mut last_ping: Option<Instant> = None;
    let mut ping_ms: Option<u32> = None;
    loop {
        if state::clients() == 0 {
            prev = None;
            *NET.lock().unwrap() = None;
            std::thread::park_timeout(Duration::from_secs(5));
            continue;
        }
        if let Some((rx, tx)) = octets() {
            let now = Instant::now();
            if let Some((t, prx, ptx)) = prev {
                let dt = now.duration_since(t).as_secs_f64().max(0.1);
                let down = (rx.saturating_sub(prx) as f64 / dt) as u64;
                let up = (tx.saturating_sub(ptx) as f64 / dt) as u64;
                *NET.lock().unwrap() = Some(json!({"down": down, "up": up, "ping": ping_ms}));
            }
            prev = Some((now, rx, tx));
        }
        if last_ping.map_or(true, |t| t.elapsed() >= Duration::from_secs(5)) {
            last_ping = Some(Instant::now());
            ping_ms = ping();
        }
        std::thread::sleep(Duration::from_millis(1500));
    }
}

pub fn json() -> Value {
    NET.lock().unwrap().clone().unwrap_or(Value::Null)
}
