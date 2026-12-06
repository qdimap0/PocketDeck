//! Wake-on-LAN details for the phone: MAC + subnet broadcast of the adapter that carries
//! the route to the internet (so VPN adapters like Radmin/Hamachi are never picked).
//! The phone stores them and sends the magic packet itself while the PC sleeps.

use serde_json::{json, Value};
use windows_sys::Win32::NetworkManagement::IpHelper::*;
use windows_sys::Win32::Networking::WinSock::{AF_INET, SOCKADDR_IN};

const IF_ETHERNET: u32 = 6;
const IF_WIFI: u32 = 71;

fn ip_str(ip: u32) -> String {
    let b = ip.to_be_bytes();
    format!("{}.{}.{}.{}", b[0], b[1], b[2], b[3])
}

/// Broadcast address of `ip` (host order) with a `/prefix` mask.
pub fn broadcast(ip: u32, prefix: u8) -> u32 {
    let mask = if prefix == 0 { 0 } else { u32::MAX << (32 - prefix.min(32) as u32) };
    ip | !mask
}

/// {"mac":"00:11:22:33:44:55","bcast":"192.168.1.255","ip":"192.168.1.20","wired":true,"name":"Ethernet"}
pub fn info() -> Option<Value> {
    unsafe {
        let mut best_if = 0u32;
        let dest = u32::from_ne_bytes([8, 8, 8, 8]);
        if GetBestInterface(dest, &mut best_if) != 0 {
            return None;
        }
        let flags = GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST | GAA_FLAG_SKIP_DNS_SERVER;
        let mut len: u32 = 16 * 1024;
        let mut buf: Vec<u64>;
        loop {
            buf = vec![0u64; (len as usize).div_ceil(8)];
            let r = GetAdaptersAddresses(AF_INET as u32, flags, std::ptr::null(), buf.as_mut_ptr() as *mut IP_ADAPTER_ADDRESSES_LH, &mut len);
            match r {
                0 => break,
                111 /* ERROR_BUFFER_OVERFLOW */ => continue,
                _ => return None,
            }
        }
        let mut p = buf.as_ptr() as *const IP_ADAPTER_ADDRESSES_LH;
        while !p.is_null() {
            let a = &*p;
            p = a.Next;
            if a.Anonymous1.Anonymous.IfIndex != best_if || a.PhysicalAddressLength != 6 {
                continue;
            }
            let u = a.FirstUnicastAddress;
            if u.is_null() {
                return None;
            }
            let sa = (*u).Address.lpSockaddr as *const SOCKADDR_IN;
            if sa.is_null() || (*sa).sin_family != AF_INET {
                return None;
            }
            let ip = u32::from_be((*sa).sin_addr.S_un.S_addr);
            let mac = a.PhysicalAddress[..6].iter().map(|b| format!("{b:02X}")).collect::<Vec<_>>().join(":");
            let mut name = String::new();
            if !a.FriendlyName.is_null() {
                let mut n = 0;
                while *a.FriendlyName.add(n) != 0 {
                    n += 1;
                }
                name = String::from_utf16_lossy(std::slice::from_raw_parts(a.FriendlyName, n));
            }
            return Some(json!({
                "mac": mac,
                "bcast": ip_str(broadcast(ip, (*u).OnLinkPrefixLength)),
                "ip": ip_str(ip),
                "wired": a.IfType == IF_ETHERNET,
                "wifi": a.IfType == IF_WIFI,
                "name": name,
            }));
        }
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn broadcast_math() {
        let ip = u32::from_be_bytes([192, 168, 1, 20]);
        assert_eq!(ip_str(broadcast(ip, 24)), "192.168.1.255");
        assert_eq!(ip_str(broadcast(ip, 16)), "192.168.255.255");
        assert_eq!(ip_str(broadcast(ip, 32)), "192.168.1.20");
    }

    #[test]
    fn finds_this_pcs_adapter() {
        // Live check on the dev PC: prints what the phone would get.
        let v = info();
        println!("WOL {v:?}");
        if let Some(v) = v {
            assert_eq!(v["mac"].as_str().unwrap().len(), 17);
        }
    }
}
