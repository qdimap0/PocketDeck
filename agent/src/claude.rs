//! Claude limits (5-hour session + weekly), same source as ClaudeLimits' OAuthUsage:
//! GET https://api.anthropic.com/api/oauth/usage with Claude Code's own access token from
//! ~/.claude/.credentials.json. The token is only read, never refreshed or written (refreshing it
//! could log Claude Code out) and never logged. Polled every 3 minutes, only while the phone is
//! connected.

use crate::state::{self, Limit};
use serde_json::Value;
use std::sync::Arc;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const INTERVAL: Duration = Duration::from_secs(180);
const URL: &str = "https://api.anthropic.com/api/oauth/usage";

pub fn thread() {
    let mut last: Option<Instant> = None;
    loop {
        if state::clients() > 0 && last.map_or(true, |t| t.elapsed() >= INTERVAL) {
            last = Some(Instant::now());
            let r = fetch();
            let mut c = state::s().claude.lock().unwrap();
            match r {
                Ok((five, week)) => {
                    c.five = five;
                    c.week = week;
                    c.error = None;
                }
                Err(e) => {
                    // Rate limited: wait 15 minutes before asking again (keeps the old values shown).
                    if e.contains("429") {
                        last = Some(Instant::now() + Duration::from_secs(12 * 60));
                    }
                    c.error = Some(e);
                }
            }
            c.fetched = Some(Instant::now());
        }
        std::thread::park_timeout(Duration::from_secs(30));
    }
}

fn token() -> Result<String, String> {
    let home = std::env::var("USERPROFILE").map_err(|_| crate::tr!("нет USERPROFILE", "no USERPROFILE").to_string())?;
    let path = std::path::Path::new(&home).join(".claude").join(".credentials.json");
    let text = std::fs::read_to_string(&path).map_err(|_| crate::tr!("Claude Code не залогинен", "Claude Code is not logged in").to_string())?;
    let v: Value = serde_json::from_str(&text).map_err(|_| crate::tr!("не читается .credentials.json", "can't read .credentials.json").to_string())?;
    let o = v.get("claudeAiOauth").ok_or(crate::tr!("в Claude Code нет входа по подписке", "Claude Code is not signed in with a subscription"))?;
    let tok = o.get("accessToken").and_then(Value::as_str).filter(|s| !s.is_empty()).ok_or(crate::tr!("нет токена Claude Code", "no Claude Code token"))?;
    if let Some(exp) = o.get("expiresAt").and_then(Value::as_i64) {
        let now_ms = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0);
        if exp < now_ms + 60_000 {
            return Err(crate::tr!("токен Claude Code истёк — открой Claude Code", "Claude Code token expired — open Claude Code").into());
        }
    }
    Ok(tok.to_string())
}

fn limit(v: &Value, key: &str) -> Option<Limit> {
    let o = v.get(key)?;
    let pct = o.get("utilization")?.as_f64()?;
    let resets_at = o.get("resets_at").and_then(Value::as_str).map(str::to_string);
    Some(Limit { pct, resets_at })
}

fn fetch() -> Result<(Option<Limit>, Option<Limit>), String> {
    let tok = token()?;
    let tls = native_tls::TlsConnector::new().map_err(|_| crate::tr!("TLS недоступен", "TLS unavailable").to_string())?;
    let agent = ureq::AgentBuilder::new()
        .tls_connector(Arc::new(tls))
        .timeout(Duration::from_secs(20))
        .build();
    let resp = agent
        .get(URL)
        .set("Authorization", &format!("Bearer {tok}"))
        .set("anthropic-beta", "oauth-2025-04-20")
        .set("Accept", "application/json")
        .set("User-Agent", "DeskAgent/2.0")
        .call();
    let body = match resp {
        Ok(r) => r.into_string().map_err(|_| crate::tr!("обрыв ответа", "response cut off").to_string())?,
        Err(ureq::Error::Status(code, _)) => return Err(format!("Claude API: HTTP {code}")),
        Err(_) => return Err(crate::tr!("нет связи с Claude API", "can't reach Claude API").into()),
    };
    let v: Value = serde_json::from_str(&body).map_err(|_| crate::tr!("непонятный ответ Claude API", "unexpected Claude API response").to_string())?;
    Ok((limit(&v, "five_hour"), limit(&v, "seven_day")))
}
