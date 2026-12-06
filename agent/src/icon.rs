//! Tray icon: one horizontal bar per device (the first two found), drawn at runtime.

use crate::battery::DevState;
use std::ptr::{null, null_mut};
use windows_sys::Win32::Graphics::Gdi::*;
use windows_sys::Win32::UI::WindowsAndMessaging::*;

pub fn level_color(pct: u8, charging: bool) -> u32 {
    if charging {
        0xFF3DA5FF
    } else if pct <= 20 {
        0xFFE5484D
    } else if pct <= 50 {
        0xFFF5C02B
    } else {
        0xFF30C46C
    }
}

/// Premultiplies an 0xAARRGGBB colour by an extra alpha.
pub fn premul(argb: u32, alpha: u8) -> u32 {
    let a = ((argb >> 24) & 0xFF) * alpha as u32 / 255;
    let ch = |shift: u32| (((argb >> shift) & 0xFF) * a / 255) << shift;
    (a << 24) | ch(16) | ch(8) | ch(0)
}

fn fill(px: &mut [u32], size: i32, x: i32, y: i32, w: i32, h: i32, c: u32) {
    for yy in y.max(0)..(y + h).min(size) {
        for xx in x.max(0)..(x + w).min(size) {
            px[(yy * size + xx) as usize] = c;
        }
    }
}

fn bar(px: &mut [u32], size: i32, y: i32, h: i32, d: Option<&DevState>) {
    fill(px, size, 0, y, size, h, premul(0xFF000000, 0xC0));
    fill(px, size, 1, y + 1, size - 2, h - 2, premul(0xFF4A4A52, 0xFF));
    let Some(d) = d else { return };
    if let Some(p) = d.pct {
        let inner = size - 2;
        let w = ((inner as f32 * p as f32 / 100.0).round() as i32).clamp(1, inner);
        let a = if d.present { 0xFF } else { 0x80 };
        fill(px, size, 1, y + 1, w, h - 2, premul(level_color(p, d.charging), a));
    }
}

/// Bars for up to two devices; with none, one empty bar ("nothing found").
pub fn make(devs: &[&DevState]) -> HICON {
    unsafe {
        let size = GetSystemMetrics(SM_CXSMICON).max(16);
        let mut px = vec![0u32; (size * size) as usize];
        if devs.len() >= 2 {
            let h = ((size as f32) * 0.38).round() as i32;
            let gap = size - 2 * h;
            let y1 = gap / 3;
            let y2 = y1 + h + (gap - 2 * (gap / 3)).max(1);
            bar(&mut px, size, y1, h, Some(devs[0]));
            bar(&mut px, size, y2, h, Some(devs[1]));
        } else {
            let h = ((size as f32) * 0.5).round() as i32;
            bar(&mut px, size, (size - h) / 2, h, devs.first().copied());
        }

        let mut bmi: BITMAPINFO = std::mem::zeroed();
        bmi.bmiHeader.biSize = std::mem::size_of::<BITMAPINFOHEADER>() as u32;
        bmi.bmiHeader.biWidth = size;
        bmi.bmiHeader.biHeight = -size;
        bmi.bmiHeader.biPlanes = 1;
        bmi.bmiHeader.biBitCount = 32;
        let mut bits: *mut core::ffi::c_void = null_mut();
        let color = CreateDIBSection(null_mut(), &bmi, DIB_RGB_COLORS, &mut bits, null_mut(), 0);
        if color.is_null() {
            return null_mut();
        }
        std::ptr::copy_nonoverlapping(px.as_ptr(), bits as *mut u32, px.len());
        let mask_bits = vec![0u8; ((size + 15) / 16 * 2 * size) as usize];
        let mask = CreateBitmap(size, size, 1, 1, mask_bits.as_ptr() as *const _);
        let ii = ICONINFO { fIcon: 1, xHotspot: 0, yHotspot: 0, hbmMask: mask, hbmColor: color };
        let icon = CreateIconIndirect(&ii);
        DeleteObject(color);
        DeleteObject(mask);
        let _ = null::<u8>();
        icon
    }
}
