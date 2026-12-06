//! One-to-many event bus for connected phones (notifications, Claude permission prompts).
//! Every WebSocket session remembers the last sequence number it sent and forwards newer events.

use serde_json::Value;
use std::collections::VecDeque;
use std::sync::Mutex;

const KEEP: usize = 64;

static Q: Mutex<(u64, VecDeque<(u64, Value)>)> = Mutex::new((0, VecDeque::new()));

pub fn push(v: Value) {
    let mut q = Q.lock().unwrap();
    q.0 += 1;
    let seq = q.0;
    q.1.push_back((seq, v));
    while q.1.len() > KEEP {
        q.1.pop_front();
    }
}

/// Current head: a new session starts here (it doesn't replay old notifications).
pub fn head() -> u64 {
    Q.lock().unwrap().0
}

/// Events after `seq`, and the new head.
pub fn since(seq: u64) -> (u64, Vec<Value>) {
    let q = Q.lock().unwrap();
    (q.0, q.1.iter().filter(|(s, _)| *s > seq).map(|(_, v)| v.clone()).collect())
}
