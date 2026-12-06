use crate::sources::{self, Reading};
use crate::{state, util};
use std::collections::HashMap;
use std::collections::VecDeque;
use std::io::Write;
use std::time::{Duration, Instant, SystemTime};

/// Gaps between samples longer than this (device off/asleep, PC off, agent not running)
/// count only as this much, so idle time doesn't make the battery look slower to drain.
const GAP_CAP: i64 = 5 * 60;
/// Only the last few hours of use shape the forecast.
const ETA_WINDOW: f64 = 4.0 * 3600.0;
/// Before giving a number: at least this much use observed…
const ETA_MIN_SPAN: f64 = 30.0 * 60.0;
/// …and at least this many percent lost (the headset percent comes from voltage and jitters).
const ETA_MIN_DROP: f64 = 2.0;

/// Discharge history since the last charge, on an "active time" axis (see GAP_CAP).
#[derive(Clone, Debug, Default)]
pub struct Discharge {
    last_wall: Option<i64>,
    active: f64,
    pts: VecDeque<(f64, f64)>,
}

impl Discharge {
    pub fn reset(&mut self) {
        *self = Self::default();
    }

    /// `wall` = local time in seconds (see `local_secs`).
    pub fn push(&mut self, wall: i64, pct: u8) {
        if let Some(prev) = self.last_wall {
            self.active += (wall - prev).clamp(0, GAP_CAP) as f64;
        }
        self.last_wall = Some(wall);
        self.pts.push_back((self.active, pct as f64));
        while self.pts.front().map_or(false, |p| self.active - p.0 > ETA_WINDOW) {
            self.pts.pop_front();
        }
    }

    /// Minutes until empty at the recent rate (least-squares slope), or None while unsure.
    pub fn eta_min(&self, pct: u8) -> Option<u32> {
        let (first, last) = (self.pts.front()?.0, self.pts.back()?.0);
        let span = last - first;
        if self.pts.len() < 10 || span < ETA_MIN_SPAN {
            return None;
        }
        let n = self.pts.len() as f64;
        let mt = self.pts.iter().map(|p| p.0).sum::<f64>() / n;
        let mp = self.pts.iter().map(|p| p.1).sum::<f64>() / n;
        let (mut num, mut den) = (0.0, 0.0);
        for &(t, p) in &self.pts {
            num += (t - mt) * (p - mp);
            den += (t - mt) * (t - mt);
        }
        let slope = num / den; // percent per second, negative while draining
        if !slope.is_finite() || -slope * span < ETA_MIN_DROP {
            return None;
        }
        Some((pct as f64 / -slope / 60.0).min(99.0 * 60.0).round() as u32)
    }
}

/// 45 -> "45 мин", 200 -> "3 ч 20 мин", 1180 -> "19 ч", 3000 -> "2 дн".
pub fn eta_text(min: u32) -> String {
    match min {
        0..=59 => crate::tr!(format!("{min} мин"), format!("{min} min")),
        60..=599 if min % 60 >= 5 => crate::tr!(format!("{} ч {} мин", min / 60, min % 60), format!("{} h {} min", min / 60, min % 60)),
        60..=2879 => crate::tr!(format!("{} ч", (min + 30) / 60), format!("{} h", (min + 30) / 60)),
        _ => crate::tr!(format!("{} дн", (min + 720) / 1440), format!("{} d", (min + 720) / 1440)),
    }
}

/// "2026-11-30 20:01:05" -> seconds on a local-time axis (only differences matter).
pub fn local_secs(ts: &str) -> Option<i64> {
    let num = |r: std::ops::Range<usize>| ts.get(r)?.parse::<i64>().ok();
    let (y, m, d) = (num(0..4)?, num(5..7)?, num(8..10)?);
    let (hh, mm, ss) = (num(11..13)?, num(14..16)?, num(17..19)?);
    // Days from civil date (Howard Hinnant's algorithm).
    let y2 = if m <= 2 { y - 1 } else { y };
    let era = y2.div_euclid(400);
    let yoe = y2 - era * 400;
    let doy = (153 * (m + if m > 2 { -3 } else { 9 }) + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    let days = era * 146_097 + doe - 719_468;
    Some(days * 86_400 + hh * 3600 + mm * 60 + ss)
}

/// After charging stops the voltage stays inflated for a while.
const HOLD_AFTER_CHARGE: Duration = Duration::from_secs(180);
/// How long a sleeping/off device keeps showing its last value (dimmed).
const STALE_KEEP: Duration = Duration::from_secs(30 * 60);

#[derive(Clone, Debug, Default)]
pub struct DevState {
    /// Answered at the last poll.
    pub present: bool,
    /// Percent to display (honest value held during charging).
    pub pct: Option<u8>,
    /// Charging or within 3 min after: show the charging mark.
    pub charging: bool,
    pub mv: Option<u32>,
    pub updated: Option<SystemTime>,
    updated_mono: Option<Instant>,
    honest: Option<u8>,
    was_charging: bool,
    charge_end: Option<Instant>,
    pub low_notified: bool,
    pub discharge: Discharge,
}

impl DevState {
    /// `reading` = (raw percent, charging, millivolts).
    #[cfg(test)]
    pub fn apply(&mut self, reading: Option<(u8, bool, Option<u32>)>) {
        self.apply_at(reading, local_secs(&util::local_timestamp()).unwrap_or(0));
    }

    /// Minutes left at the current drain rate (only while running on battery).
    pub fn eta_min(&self) -> Option<u32> {
        match self.pct {
            Some(p) if self.present && !self.charging => self.discharge.eta_min(p),
            _ => None,
        }
    }

    pub fn apply_at(&mut self, reading: Option<(u8, bool, Option<u32>)>, wall: i64) {
        let now = Instant::now();
        let Some((raw, chg, mv)) = reading else {
            self.present = false;
            self.charging = false;
            if self.updated_mono.map_or(true, |t| now - t > STALE_KEEP) {
                self.pct = None;
            }
            return;
        };
        if chg {
            self.was_charging = true;
            self.charge_end = None;
        } else if self.was_charging {
            self.was_charging = false;
            self.charge_end = Some(now);
        }
        let holding = chg || self.charge_end.map_or(false, |e| now - e < HOLD_AFTER_CHARGE);
        if !holding {
            self.charge_end = None;
            self.honest = Some(raw);
        }
        if holding {
            self.discharge.reset();
        } else {
            self.discharge.push(wall, raw);
        }
        self.pct = if holding { self.honest.or(Some(raw)) } else { Some(raw) };
        self.charging = holding;
        self.present = true;
        self.mv = mv;
        self.updated = Some(SystemTime::now());
        self.updated_mono = Some(now);
    }

    pub fn age_secs(&self) -> Option<u64> {
        self.updated_mono.map(|t| t.elapsed().as_secs())
    }
}


/// One battery-powered device reported by a source module (see sources.rs).
#[derive(Clone, Debug)]
pub struct Dev {
    /// Stable id: "hyperx", "attackshark", "bt:0123456789AB".
    pub id: String,
    pub name: String,
    /// "headset" | "mouse" | "bt" (other Bluetooth device).
    pub kind: &'static str,
    pub state: DevState,
}

#[derive(Default)]
pub struct Batteries {
    /// In order of first appearance; only devices that were actually found.
    pub devs: Vec<Dev>,
    pub last_poll: Option<SystemTime>,
    pub last_poll_hhmm: String,
    /// Discharge history from the log, handed to a device when it first shows up.
    seeded: HashMap<String, Discharge>,
}

impl Batteries {
    pub fn get(&self, id: &str) -> Option<&Dev> {
        self.devs.iter().find(|d| d.id == id)
    }

    /// Legacy "headset" / "mouse" slot (old tiles and phone apps): the HID device if present,
    /// otherwise the first Bluetooth device of that kind.
    pub fn slot(&self, kind: &str) -> Option<&Dev> {
        let hid = if kind == "headset" { sources::HYPERX } else { sources::ATTACK_SHARK };
        self.get(hid).or_else(|| self.devs.iter().find(|d| d.kind == kind))
    }

    /// `polled` = sources asked this time; their devices that didn't answer go stale and are
    /// dropped once the stale value expires. Devices of other sources are left alone.
    pub fn apply(&mut self, readings: Vec<Reading>, polled: &[&'static str], wall: i64) {
        let mut seen = Vec::new();
        for r in readings {
            seen.push(r.id.clone());
            let i = match self.devs.iter().position(|d| d.id == r.id) {
                Some(i) => i,
                None => {
                    let mut st = DevState::default();
                    if let Some(d) = self.seeded.remove(&r.id) {
                        st.discharge = d;
                    }
                    self.devs.push(Dev { id: r.id.clone(), name: r.name.clone(), kind: r.kind, state: st });
                    self.devs.len() - 1
                }
            };
            let d = &mut self.devs[i];
            d.name = r.name;
            d.kind = r.kind;
            d.state.apply_at(r.value, wall);
        }
        for d in self.devs.iter_mut() {
            if polled.contains(&sources::source_of(&d.id)) && !seen.contains(&d.id) {
                d.state.apply_at(None, wall);
            }
        }
        self.devs.retain(|d| d.state.pct.is_some() || d.state.present);
    }
}

/// `force`: poll every source now (tray "Обновить", phone refresh), not only those that are due.
pub fn poll_once(force: bool) {
    let (readings, polled) = sources::poll(force);
    if polled.is_empty() {
        return;
    }
    let wall = local_secs(&util::local_timestamp()).unwrap_or(0);
    let mut b = state::s().bat.lock().unwrap();
    b.apply(readings, &polled, wall);
    b.last_poll = Some(SystemTime::now());
    b.last_poll_hhmm = util::local_hhmm();
    log_csv(&b, &polled);
}

pub fn log_path() -> std::path::PathBuf {
    util::exe_dir().join("battery-log.csv")
}

const LOG_HEADER: &str = "time;device;pct;mv;charging";
const OLD_HEADER: &str = "time;headset_pct";

/// Rebuilds the discharge history from battery-log.csv, so the forecast survives agent restarts.
pub fn seed_from_log() {
    let mut text = std::fs::read_to_string(log_path().with_extension("old.csv")).unwrap_or_default();
    text += "\n";
    text += &std::fs::read_to_string(log_path()).unwrap_or_default();
    let seeded = seed(&text);
    state::s().bat.lock().unwrap().seeded = seeded;
}

/// Reads both log formats: the current one (a row per device) and the old fixed
/// headset/mouse columns (HyperX = columns 1-3, Attack Shark = 4-6).
fn seed(text: &str) -> HashMap<String, Discharge> {
    let mut out: HashMap<String, Discharge> = HashMap::new();
    let mut old = false;
    let mut push = |id: &str, wall: i64, pct: Option<&str>, chg: Option<&str>| {
        let (Some(pct), Some(chg)) = (pct.and_then(|v| v.parse::<u8>().ok()), chg) else { return };
        let d = out.entry(id.to_string()).or_default();
        if chg == "1" {
            d.reset();
        } else {
            d.push(wall, pct);
        }
    };
    for line in text.lines() {
        if line.starts_with("time;") {
            old = line.starts_with(OLD_HEADER);
            continue;
        }
        let c: Vec<&str> = line.split(';').collect();
        let Some(wall) = c.first().and_then(|t| local_secs(t)) else { continue };
        if old {
            push(sources::HYPERX, wall, c.get(1).copied(), c.get(3).copied());
            push(sources::ATTACK_SHARK, wall, c.get(4).copied(), c.get(6).copied());
        } else if let Some(id) = c.get(1) {
            push(id, wall, c.get(2).copied(), c.get(4).copied());
        }
    }
    out
}

/// One row per device of the sources polled this time (no repeated cached values).
fn log_csv(b: &Batteries, polled: &[&'static str]) {
    let path = log_path();
    let first_line = std::fs::read_to_string(&path).ok().and_then(|t| t.lines().next().map(str::to_string));
    let old_format = first_line.as_deref().map_or(false, |l| l != LOG_HEADER);
    if old_format || std::fs::metadata(&path).map_or(false, |m| m.len() > 2 * 1024 * 1024) {
        let _ = std::fs::rename(&path, path.with_extension("old.csv"));
    }
    let new = !path.exists();
    let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(&path) else { return };
    if new {
        let _ = writeln!(f, "{LOG_HEADER}");
    }
    let ts = util::local_timestamp();
    for d in b.devs.iter().filter(|d| d.state.present && polled.contains(&sources::source_of(&d.id))) {
        let s = &d.state;
        let _ = writeln!(
            f,
            "{ts};{};{};{};{}",
            d.id,
            s.pct.map(|p| p.to_string()).unwrap_or_default(),
            s.mv.map(|v| v.to_string()).unwrap_or_default(),
            s.charging as u8
        );
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn local_secs_parses_and_orders() {
        let a = local_secs("2026-11-30 23:59:30").unwrap();
        let b = local_secs("2026-12-01 00:00:30").unwrap();
        assert_eq!(b - a, 60);
        assert_eq!(local_secs("1970-01-01 00:00:00"), Some(0));
        assert_eq!(local_secs("garbage"), None);
    }

    #[test]
    fn eta_from_steady_drain() {
        // 4 %/h for 2 h, sampled every minute: 60% left -> ~15 h.
        let mut d = Discharge::default();
        for i in 0..=120 {
            d.push(i * 60, (100.0 - 4.0 * i as f64 / 60.0).round() as u8);
        }
        let eta = d.eta_min(92).unwrap();
        assert!((1300..=1460).contains(&eta), "eta {eta} min");
    }

    #[test]
    fn eta_needs_enough_data() {
        let mut d = Discharge::default();
        for i in 0..20 {
            d.push(i * 60, 80); // flat: nothing lost yet
        }
        assert_eq!(d.eta_min(80), None);
        let mut short = Discharge::default();
        for i in 0..15 {
            short.push(i * 60, (80 - i) as u8); // fast but only 14 min
        }
        assert_eq!(short.eta_min(66), None);
    }

    #[test]
    fn idle_gaps_dont_slow_the_rate() {
        // 1 h of use (-4%), 10 h switched off, 1 h of use (-4%): rate stays 4 %/h.
        let mut d = Discharge::default();
        for i in 0..=60 {
            d.push(i * 60, (100.0 - 4.0 * i as f64 / 60.0).round() as u8);
        }
        for i in 0..=60 {
            d.push(36_000 + 3600 + i * 60, (96.0 - 4.0 * i as f64 / 60.0).round() as u8);
        }
        let eta = d.eta_min(92).unwrap();
        assert!((1250..=1500).contains(&eta), "eta {eta} min");
    }

    #[test]
    fn seed_resets_on_charge_and_skips_absent() {
        let mut csv = String::from("time;headset_pct;headset_mv;headset_charging;mouse_pct;mouse_mv;mouse_charging\n");
        for i in 0..60 {
            csv += &format!("2026-11-30 10:{:02}:00;{};3900;0;;;\n", i, 90 - i / 10);
        }
        csv += "2026-11-30 11:00:00;95;4100;1;50;1500;0\n";
        for i in 0..40 {
            csv += &format!("2026-11-30 12:{:02}:00;{};4000;0;;;\n", i, 100 - i / 5);
        }
        let s = seed(&csv);
        let h = &s[sources::HYPERX];
        assert_eq!(h.pts.len(), 40, "history restarts after the charge");
        assert_eq!(s[sources::ATTACK_SHARK].pts.len(), 1, "mouse only answered once");
        assert!(h.eta_min(93).is_some());
    }

    #[test]
    fn seed_reads_new_format_after_old() {
        let mut csv = String::from("time;headset_pct;headset_mv;headset_charging;mouse_pct;mouse_mv;mouse_charging\n");
        csv += "2026-11-30 10:00:00;90;3900;0;;;\n";
        csv += "time;device;pct;mv;charging\n";
        for i in 0..30 {
            csv += &format!("2026-11-30 10:{:02}:30;bt:0123456789AB;{};;0\n", i, 80 - i / 3);
        }
        let s = seed(&csv);
        assert_eq!(s["bt:0123456789AB"].pts.len(), 30);
        assert_eq!(s[sources::HYPERX].pts.len(), 1);
    }

    #[test]
    fn devices_appear_go_stale_and_disappear() {
        let r = |id: &str, v: Option<(u8, bool, Option<u32>)>| Reading {
            id: id.into(),
            name: id.into(),
            kind: "bt",
            value: v,
        };
        let mut b = Batteries::default();
        b.apply(vec![r("bt:AA", Some((50, false, None)))], &[sources::BLUETOOTH], 0);
        assert_eq!(b.devs.len(), 1);
        // A HID poll doesn't touch Bluetooth devices.
        b.apply(vec![], &[sources::HYPERX], 60);
        assert!(b.get("bt:AA").unwrap().state.present);
        // Bluetooth poll without it: stale but still shown (value kept for 30 min).
        b.apply(vec![], &[sources::BLUETOOTH], 120);
        let d = b.get("bt:AA").unwrap();
        assert!(!d.state.present);
        assert_eq!(d.state.pct, Some(50));
        // Found but never gave a value: not listed.
        b.apply(vec![r("bt:BB", None)], &[sources::BLUETOOTH], 180);
        assert!(b.get("bt:BB").is_none());
    }

    #[test]
    fn legacy_slots_fall_back_to_bluetooth() {
        let mut b = Batteries::default();
        let bt = Reading { id: "bt:AA".into(), name: "Redmi".into(), kind: "headset", value: Some((10, false, None)) };
        b.apply(vec![bt], &[sources::BLUETOOTH], 0);
        assert_eq!(b.slot("headset").unwrap().id, "bt:AA");
        assert!(b.slot("mouse").is_none());
        let hx = Reading { id: sources::HYPERX.into(), name: "HyperX".into(), kind: "headset", value: Some((60, false, None)) };
        b.apply(vec![hx], &[sources::HYPERX], 60);
        assert_eq!(b.slot("headset").unwrap().id, sources::HYPERX);
    }

    #[test]
    fn charging_clears_history() {
        let mut d = DevState::default();
        for i in 0..40 {
            d.apply_at(Some(((90 - i / 4) as u8, false, None)), i * 60);
        }
        assert!(d.eta_min().is_some());
        d.apply_at(Some((80, true, None)), 41 * 60);
        assert_eq!(d.eta_min(), None);
        assert!(d.discharge.pts.is_empty());
    }

    #[test]
    fn holds_honest_value_while_charging() {
        let mut d = DevState::default();
        d.apply(Some((40, false, None)));
        d.apply(Some((90, true, None)));
        assert_eq!(d.pct, Some(40));
        assert!(d.charging);
        d.apply(Some((88, false, None))); // just unplugged: still holding
        assert_eq!(d.pct, Some(40));
        assert!(d.charging);
    }
}
