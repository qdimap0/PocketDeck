//! Wi-Fi access: one Windows Firewall rule pair for the Private profile only (TCP 47800 for the
//! panel, UDP 47801 for discovery), created once with a single UAC prompt. Until the rule exists
//! the agent listens on 127.0.0.1 only, so Windows never shows its own firewall dialog.

use crate::util;
use std::os::windows::process::CommandExt;
use std::process::Command;
use windows::Win32::Networking::NetworkListManager::*;
use windows::Win32::System::Com::*;

pub const RULE: &str = "PocketDeck Agent";
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

pub fn rule_exists() -> bool {
    Command::new("netsh")
        .args(["advfirewall", "firewall", "show", "rule", &format!("name={RULE}")])
        .creation_flags(CREATE_NO_WINDOW)
        .output()
        .map(|o| o.status.success())
        .unwrap_or(false)
}

/// Runs netsh elevated (one UAC prompt). Blocks until it finishes.
pub fn create_rules() -> bool {
    let exe = util::exe_path().display().to_string();
    let add = |proto: &str, port: u16| {
        format!(
            "netsh advfirewall firewall add rule name=\"{RULE}\" dir=in action=allow program=\"{exe}\" protocol={proto} localport={port} profile=private"
        )
    };
    let script = format!(
        "/c netsh advfirewall firewall delete rule name=\"{RULE}\" >nul 2>&1 & {} & {}",
        add("TCP", crate::server::PORT),
        add("UDP", crate::discovery::PORT)
    );
    util::run_elevated("cmd.exe", &script);
    rule_exists()
}

/// Connected networks and whether each is Private: [(name, private)].
pub fn networks() -> Vec<(String, bool)> {
    let mut out = Vec::new();
    unsafe {
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
        let Ok(nlm): windows::core::Result<INetworkListManager> = CoCreateInstance(&NetworkListManager, None, CLSCTX_ALL) else {
            return out;
        };
        let Ok(en) = nlm.GetNetworks(NLM_ENUM_NETWORK_CONNECTED) else { return out };
        loop {
            let mut item = [None];
            let mut fetched = 0u32;
            if en.Next(&mut item, Some(&mut fetched)).is_err() || fetched == 0 {
                break;
            }
            if let Some(n) = item[0].take() {
                let name = n.GetName().map(|b| b.to_string()).unwrap_or_default();
                let private = matches!(n.GetCategory(), Ok(c) if c == NLM_NETWORK_CATEGORY_PRIVATE || c == NLM_NETWORK_CATEGORY_DOMAIN_AUTHENTICATED);
                out.push((name, private));
            }
        }
    }
    out
}

/// LAN addresses the phone may use: IPv4 of every adapter whose network Windows treats as
/// Private (or domain) — the only networks the firewall rule opens. The address range doesn't
/// matter (some offices use public ranges like 17.x internally); Public-profile adapters (USB
/// tethering, VPNs) and adapters without a network (Hyper-V switch) are skipped. The adapter
/// that routes to the internet comes first. Falls back to private-range hostname addresses.
pub fn lan_ips() -> Vec<String> {
    let ips = private_profile_ips();
    if !ips.is_empty() {
        return ips;
    }
    hostname_private_ips()
}

/// Adapter GUIDs ("{...}", upper case) of connected networks with the Private/Domain profile.
fn private_adapter_ids() -> Vec<String> {
    let mut out = Vec::new();
    unsafe {
        let _ = CoInitializeEx(None, COINIT_MULTITHREADED);
        let Ok(nlm): windows::core::Result<INetworkListManager> = CoCreateInstance(&NetworkListManager, None, CLSCTX_ALL) else {
            return out;
        };
        let Ok(en) = nlm.GetNetworkConnections() else { return out };
        loop {
            let mut item = [None];
            let mut fetched = 0u32;
            if en.Next(&mut item, Some(&mut fetched)).is_err() || fetched == 0 {
                break;
            }
            let Some(c) = item[0].take() else { continue };
            if !c.IsConnected().map(|b| b.as_bool()).unwrap_or(false) {
                continue;
            }
            let private = c.GetNetwork().and_then(|n| n.GetCategory()).map(|cat| cat == NLM_NETWORK_CATEGORY_PRIVATE || cat == NLM_NETWORK_CATEGORY_DOMAIN_AUTHENTICATED);
            if let (Ok(true), Ok(g)) = (private, c.GetAdapterId()) {
                out.push(format!("{{{g:?}}}").to_uppercase());
            }
        }
    }
    out
}

fn private_profile_ips() -> Vec<String> {
    use windows_sys::Win32::NetworkManagement::IpHelper::*;
    use windows_sys::Win32::Networking::WinSock::{AF_INET, SOCKADDR_IN};
    let ids = private_adapter_ids();
    if ids.is_empty() {
        return vec![];
    }
    let mut found: Vec<(bool, String)> = Vec::new();
    unsafe {
        let mut best_if = 0u32;
        let has_best = GetBestInterface(u32::from_ne_bytes([8, 8, 8, 8]), &mut best_if) == 0;
        let flags = GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST | GAA_FLAG_SKIP_DNS_SERVER;
        let mut len: u32 = 16 * 1024;
        let mut buf: Vec<u64>;
        loop {
            buf = vec![0u64; (len as usize).div_ceil(8)];
            match GetAdaptersAddresses(AF_INET as u32, flags, std::ptr::null(), buf.as_mut_ptr() as *mut IP_ADAPTER_ADDRESSES_LH, &mut len) {
                0 => break,
                111 /* ERROR_BUFFER_OVERFLOW */ => continue,
                _ => return vec![],
            }
        }
        let mut p = buf.as_ptr() as *const IP_ADAPTER_ADDRESSES_LH;
        while !p.is_null() {
            let a = &*p;
            p = a.Next;
            if a.AdapterName.is_null() || a.OperStatus != 1 /* IfOperStatusUp */ {
                continue;
            }
            let name = std::ffi::CStr::from_ptr(a.AdapterName as *const std::ffi::c_char).to_string_lossy().to_uppercase();
            if !ids.contains(&name) {
                continue;
            }
            let best = has_best && a.Anonymous1.Anonymous.IfIndex == best_if;
            let mut u = a.FirstUnicastAddress;
            while !u.is_null() {
                let sa = (*u).Address.lpSockaddr as *const SOCKADDR_IN;
                if !sa.is_null() && (*sa).sin_family == AF_INET {
                    let ip = std::net::Ipv4Addr::from(u32::from_be((*sa).sin_addr.S_un.S_addr));
                    let s = ip.to_string();
                    if usable_lan_ip(ip) && !found.iter().any(|(_, x)| *x == s) {
                        found.push((best, s));
                    }
                }
                u = (*u).Next;
            }
        }
    }
    found.sort_by_key(|(best, _)| !*best);
    found.into_iter().map(|(_, s)| s).collect()
}

fn usable_lan_ip(ip: std::net::Ipv4Addr) -> bool {
    !(ip.is_loopback() || ip.is_link_local() || ip.is_unspecified() || ip.is_broadcast() || ip.is_multicast())
}

/// Old behaviour: private-range addresses of this PC's name.
fn hostname_private_ips() -> Vec<String> {
    let mut ips = Vec::new();
    // `ipconfig`-free: ask each adapter via a UDP "connect" trick is unreliable with several NICs,
    // so list addresses through GetAdaptersAddresses-equivalent: the hostname lookup.
    if let Ok(host) = std::env::var("COMPUTERNAME") {
        if let Ok(addrs) = std::net::ToSocketAddrs::to_socket_addrs(&(host.as_str(), 0)) {
            for a in addrs {
                if let std::net::IpAddr::V4(v4) = a.ip() {
                    if v4.is_private() && !ips.contains(&v4.to_string()) {
                        ips.push(v4.to_string());
                    }
                }
            }
        }
    }
    // Prefer typical home LANs first.
    ips.sort_by_key(|ip| if ip.starts_with("192.168.") { 0 } else if ip.starts_with("172.") { 1 } else { 2 });
    ips
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lan_ip_filter() {
        assert!(usable_lan_ip("17.20.30.11".parse().unwrap()));
        assert!(usable_lan_ip("192.168.1.20".parse().unwrap()));
        assert!(!usable_lan_ip("169.254.103.196".parse().unwrap()));
        assert!(!usable_lan_ip("127.0.0.1".parse().unwrap()));
    }

    #[test]
    fn lan_ips_live() {
        // Live check: prints what goes into the QR code on this PC.
        println!("LAN {:?}", lan_ips());
    }
}
