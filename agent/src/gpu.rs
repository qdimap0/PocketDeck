//! GPU load, temperature and VRAM through D3DKMT (gdi32), the same kernel statistics Task Manager
//! uses. No vendor DLL is loaded, so this costs no memory (NVML alone took ~19 MB).
//!
//! Layouts (x64, from the WDK d3dkmthk.h): D3DKMT_QUERYSTATISTICS is 0x328 bytes, Type @0,
//! AdapterLuid @4, hProcess @16, QueryResult @24, query union @0x320. Verified against NVML.

use crate::state::Gpu;
use std::time::Instant;

#[repr(C)]
#[derive(Clone, Copy, Default)]
struct Luid {
    low: u32,
    high: i32,
}
#[repr(C)]
#[derive(Clone, Copy, Default)]
struct AdapterInfo {
    h: u32,
    luid: Luid,
    sources: u32,
    precise: i32,
}
#[repr(C)]
struct EnumAdapters2 {
    num: u32,
    adapters: *mut AdapterInfo,
}
#[repr(C)]
struct QueryAdapterInfo {
    h: u32,
    ty: u32,
    data: *mut u8,
    size: u32,
}
#[repr(C)]
struct CloseAdapter {
    h: u32,
}

#[link(name = "gdi32")]
extern "system" {
    fn D3DKMTEnumAdapters2(p: *mut EnumAdapters2) -> i32;
    fn D3DKMTQueryAdapterInfo(p: *mut QueryAdapterInfo) -> i32;
    fn D3DKMTQueryStatistics(p: *mut u8) -> i32;
    fn D3DKMTCloseAdapter(p: *const CloseAdapter) -> i32;
}

const STATS_SIZE: usize = 0x400;
const RESULT: usize = 24;
const QUERY: usize = 0x320;
const Q_ADAPTER: u32 = 0;
const Q_SEGMENT: u32 = 3;
const Q_NODE: u32 = 5;
const QAI_SEGMENT_SIZE: u32 = 3;
const QAI_REGISTRY_INFO: u32 = 8;
const QAI_PERF_DATA: u32 = 62;

fn u32at(b: &[u8], o: usize) -> u32 {
    u32::from_le_bytes(b[o..o + 4].try_into().unwrap())
}
fn u64at(b: &[u8], o: usize) -> u64 {
    u64::from_le_bytes(b[o..o + 8].try_into().unwrap())
}

pub struct GpuMonitor {
    h: u32,
    luid: Luid,
    name: String,
    vram_total: u64,
    /// Integrated GPU: memory figures are shared system memory.
    shared: bool,
    nodes: u32,
    segments: u32,
    last: Option<(Instant, Vec<u64>)>,
}

impl Drop for GpuMonitor {
    fn drop(&mut self) {
        unsafe { D3DKMTCloseAdapter(&CloseAdapter { h: self.h }) };
    }
}

fn query_info(h: u32, ty: u32, buf: &mut [u8]) -> bool {
    let mut q = QueryAdapterInfo { h, ty, data: buf.as_mut_ptr(), size: buf.len() as u32 };
    unsafe { D3DKMTQueryAdapterInfo(&mut q) == 0 }
}

fn stats(luid: Luid, ty: u32, id: u32) -> Option<Vec<u8>> {
    let mut b = vec![0u8; STATS_SIZE];
    b[0..4].copy_from_slice(&ty.to_le_bytes());
    b[4..8].copy_from_slice(&luid.low.to_le_bytes());
    b[8..12].copy_from_slice(&luid.high.to_le_bytes());
    b[QUERY..QUERY + 4].copy_from_slice(&id.to_le_bytes());
    (unsafe { D3DKMTQueryStatistics(b.as_mut_ptr()) } == 0).then_some(b)
}

/// Less dedicated memory than this is an integrated GPU's carve-out, not a discrete card.
const DISCRETE_MIN: u64 = 512 << 20;

fn adapter_name(h: u32) -> String {
    let mut reg = vec![0u8; 260 * 2 * 4];
    if query_info(h, QAI_REGISTRY_INFO, &mut reg) {
        let w: Vec<u16> = reg[..520].chunks(2).map(|c| u16::from_le_bytes([c[0], c[1]])).take_while(|&c| c != 0).collect();
        String::from_utf16_lossy(&w)
    } else {
        "GPU".into()
    }
}

impl GpuMonitor {
    /// The discrete GPU (most dedicated VRAM, with perf data); without one, the integrated GPU
    /// (shared memory). The software renderer is never picked.
    pub fn open() -> Option<GpuMonitor> {
        let mut list = vec![AdapterInfo::default(); 16];
        let mut e = EnumAdapters2 { num: 16, adapters: list.as_mut_ptr() };
        if unsafe { D3DKMTEnumAdapters2(&mut e) } != 0 {
            return None;
        }
        // (score, monitor): discrete beats integrated, then more memory wins.
        let mut best: Option<(u64, GpuMonitor)> = None;
        for a in &list[..e.num as usize] {
            let mut seg = [0u8; 24];
            let (vram, shared) = if query_info(a.h, QAI_SEGMENT_SIZE, &mut seg) { (u64at(&seg, 0), u64at(&seg, 16)) } else { (0, 0) };
            let mut pd = [0u8; 64];
            let perf = query_info(a.h, QAI_PERF_DATA, &mut pd);
            let discrete = vram >= DISCRETE_MIN && perf;
            let name = adapter_name(a.h);
            let ad = stats(a.luid, Q_ADAPTER, 0);
            let usable = !name.contains("Microsoft Basic Render") && ad.is_some() && (discrete || shared > 0);
            let score = if discrete { (1 << 62) + vram } else { shared };
            if !usable || best.as_ref().map_or(false, |(s, _)| *s >= score) {
                unsafe { D3DKMTCloseAdapter(&CloseAdapter { h: a.h }) };
                continue;
            }
            let ad = ad.unwrap();
            best = Some((
                score,
                GpuMonitor {
                    h: a.h,
                    luid: a.luid,
                    name,
                    vram_total: if discrete { vram } else { shared },
                    shared: !discrete,
                    segments: u32at(&ad, RESULT),
                    nodes: u32at(&ad, RESULT + 4),
                    last: None,
                },
            ));
        }
        best.map(|(_, m)| m)
    }

    pub fn read(&mut self) -> Gpu {
        // Load = busiest engine over the interval (what Task Manager shows as "GPU").
        let now = Instant::now();
        let times: Vec<u64> = (0..self.nodes).map(|n| stats(self.luid, Q_NODE, n).map(|b| u64at(&b, RESULT)).unwrap_or(0)).collect();
        let mut util = 0.0f64;
        if let Some((t0, prev)) = &self.last {
            let elapsed_100ns = now.duration_since(*t0).as_nanos() as f64 / 100.0;
            if elapsed_100ns > 0.0 {
                for (a, b) in prev.iter().zip(&times) {
                    util = util.max(b.saturating_sub(*a) as f64 / elapsed_100ns * 100.0);
                }
            }
        }
        self.last = Some((now, times));

        let mut pd = [0u8; 64];
        let temp = if query_info(self.h, QAI_PERF_DATA, &mut pd) { u32at(&pd, 56) / 10 } else { 0 };

        // Memory in use = resident bytes of the non-aperture segments (dedicated VRAM), or of the
        // aperture segments for an integrated GPU (shared system memory).
        let mut used = 0u64;
        for s in 0..self.segments {
            if let Some(b) = stats(self.luid, Q_SEGMENT, s) {
                let aperture = u32at(&b, RESULT + 40) != 0;
                if aperture == self.shared {
                    used += u64at(&b, RESULT + 16);
                }
            }
        }
        Gpu {
            name: self.name.clone(),
            util: util.round().min(100.0) as u32,
            temp: (temp > 0 && temp < 150).then_some(temp),
            vram_used: used,
            vram_total: self.vram_total,
            shared: self.shared,
        }
    }
}
