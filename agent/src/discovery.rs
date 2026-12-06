//! LAN discovery: the phone broadcasts "CLDESK_DISCOVER" to UDP 47801, the agent answers with
//! its name, id and port. Active only while Wi-Fi access is enabled (firewall rule exists).

use crate::{devices, state};
use serde_json::json;
use std::net::UdpSocket;
use std::sync::atomic::Ordering;
use std::time::Duration;

pub const PORT: u16 = 47801;

pub fn thread() {
    loop {
        if !state::s().wifi.load(Ordering::Relaxed) {
            std::thread::sleep(Duration::from_secs(5));
            continue;
        }
        let Ok(sock) = UdpSocket::bind(("0.0.0.0", PORT)) else {
            std::thread::sleep(Duration::from_secs(10));
            continue;
        };
        sock.set_read_timeout(Some(Duration::from_secs(5))).ok();
        let mut buf = [0u8; 64];
        while state::s().wifi.load(Ordering::Relaxed) {
            if let Ok((n, from)) = sock.recv_from(&mut buf) {
                if &buf[..n] == b"CLDESK_DISCOVER" {
                    // Built per request: the PC name can be changed from the tray.
                    let reply = json!({
                        "t": "cldesk",
                        "pc": crate::layout::pc_name(),
                        "id": devices::agent_id(),
                        "port": crate::server::PORT,
                    });
                    let _ = sock.send_to(reply.to_string().as_bytes(), from);
                }
            }
        }
    }
}
