//! Small in-memory limiters for the public (token-less) routes: a token bucket
//! per client IP plus a global one, and a failure guard for `/pair`.
//! This must be in place before the API listens on the LAN.

use std::collections::{HashMap, VecDeque};
use std::net::IpAddr;
use std::sync::Mutex;
use std::time::{Duration, Instant};

/// Most client addresses remembered before old ones are dropped.
const MAX_TRACKED_IPS: usize = 1024;
/// A bucket untouched this long is forgotten.
const IDLE_FORGET: Duration = Duration::from_secs(60);

#[derive(Debug, Clone, Copy)]
pub struct BucketConfig {
    pub burst: f64,
    pub per_second: f64,
}

#[derive(Debug)]
struct Bucket {
    tokens: f64,
    last: Instant,
}

impl Bucket {
    fn new(cfg: BucketConfig, now: Instant) -> Self {
        Self {
            tokens: cfg.burst,
            last: now,
        }
    }

    fn refill(&mut self, cfg: BucketConfig, now: Instant) {
        let dt = now.saturating_duration_since(self.last).as_secs_f64();
        self.tokens = (self.tokens + dt * cfg.per_second).min(cfg.burst);
        self.last = now;
    }

    fn take(&mut self, cfg: BucketConfig, now: Instant) -> Result<(), Duration> {
        self.refill(cfg, now);
        if self.tokens >= 1.0 {
            self.tokens -= 1.0;
            Ok(())
        } else {
            let wait = (1.0 - self.tokens) / cfg.per_second;
            Err(Duration::from_secs_f64(wait.max(0.0)))
        }
    }
}

/// Keeps the table under `MAX_TRACKED_IPS` before `ip` is added: idle buckets go first, then the
/// one that was used longest ago. Everyone else keeps their bucket (the table is never cleared).
fn make_room(per_ip: &mut HashMap<IpAddr, Bucket>, ip: IpAddr, now: Instant) {
    if per_ip.len() < MAX_TRACKED_IPS || per_ip.contains_key(&ip) {
        return;
    }
    per_ip.retain(|_, b| now.saturating_duration_since(b.last) < IDLE_FORGET);
    while per_ip.len() >= MAX_TRACKED_IPS {
        let oldest = per_ip.iter().min_by_key(|(_, b)| b.last).map(|(k, _)| *k);
        match oldest {
            Some(k) => per_ip.remove(&k),
            None => break,
        };
    }
}

struct LimiterInner {
    per_ip: HashMap<IpAddr, Bucket>,
    global: Bucket,
}

/// Token bucket per IP and globally.
pub struct RateLimiter {
    ip_cfg: BucketConfig,
    global_cfg: BucketConfig,
    inner: Mutex<LimiterInner>,
}

impl RateLimiter {
    pub fn new(ip_cfg: BucketConfig, global_cfg: BucketConfig) -> Self {
        Self {
            ip_cfg,
            global_cfg,
            inner: Mutex::new(LimiterInner {
                per_ip: HashMap::new(),
                global: Bucket::new(global_cfg, Instant::now()),
            }),
        }
    }

    /// Defaults for the public routes: 30 burst, 2 per second per IP; 200 burst, 20 per second overall.
    pub fn public_defaults() -> Self {
        Self::new(
            BucketConfig {
                burst: 30.0,
                per_second: 2.0,
            },
            BucketConfig {
                burst: 200.0,
                per_second: 20.0,
            },
        )
    }

    /// Takes one token for `ip`; `Err(wait)` says how long until one is free.
    pub fn check(&self, ip: IpAddr, now: Instant) -> Result<(), Duration> {
        let Ok(mut inner) = self.inner.lock() else {
            return Ok(());
        };
        make_room(&mut inner.per_ip, ip, now);
        let ip_cfg = self.ip_cfg;
        let bucket = inner
            .per_ip
            .entry(ip)
            .or_insert_with(|| Bucket::new(ip_cfg, now));
        bucket.take(ip_cfg, now)?;
        if let Err(wait) = inner.global.take(self.global_cfg, now) {
            // Give the per-IP token back: this caller was not the cause.
            if let Some(b) = inner.per_ip.get_mut(&ip) {
                b.tokens = (b.tokens + 1.0).min(ip_cfg.burst);
            }
            return Err(wait);
        }
        Ok(())
    }
}

const FAIL_WINDOW: Duration = Duration::from_secs(60);
const FAIL_PER_IP: usize = 5;
const FAIL_GLOBAL: usize = 10;
const LOCK_WINDOW: Duration = Duration::from_secs(300);
const LOCK_AFTER: usize = 20;
const LOCK_FOR: Duration = Duration::from_secs(60);

/// The shared limits (everyone at once, and the 60 second lock) only apply once this many
/// different addresses have failed. One or two noisy devices run into their own per-address limit
/// instead of locking out the person who is pairing.
const SHARED_LIMIT_MIN_IPS: usize = 3;

#[derive(Default)]
struct FailInner {
    global: VecDeque<(Instant, IpAddr)>,
    per_ip: HashMap<IpAddr, VecDeque<Instant>>,
    long: VecDeque<(Instant, IpAddr)>,
    locked_until: Option<Instant>,
}

fn distinct_ips(q: &VecDeque<(Instant, IpAddr)>) -> usize {
    q.iter()
        .map(|(_, ip)| *ip)
        .collect::<std::collections::HashSet<_>>()
        .len()
}

fn prune_pairs(q: &mut VecDeque<(Instant, IpAddr)>, now: Instant, window: Duration) {
    while q
        .front()
        .is_some_and(|(t, _)| now.saturating_duration_since(*t) >= window)
    {
        q.pop_front();
    }
}

fn prune(q: &mut VecDeque<Instant>, now: Instant, window: Duration) {
    while q
        .front()
        .is_some_and(|t| now.saturating_duration_since(*t) >= window)
    {
        q.pop_front();
    }
}

fn wait_for(q: &VecDeque<Instant>, now: Instant, window: Duration) -> Duration {
    q.front()
        .map(|t| (*t + window).saturating_duration_since(now))
        .unwrap_or_default()
}

/// Limits failed pairing tries.
#[derive(Default)]
pub struct FailureGuard {
    inner: Mutex<FailInner>,
}

impl FailureGuard {
    pub fn check(&self, ip: IpAddr, now: Instant) -> Result<(), Duration> {
        self.check_for(ip, now, false)
    }

    /// Like `check`; a request that carries a RIGHT pairing code (`has_right_code`) skips the
    /// shared limits (the 60 second lock and the all-addresses window), so strangers who guess
    /// wrong cannot jam the person who is pairing. The per-address limit always applies.
    ///
    /// The exemption holds only for an address with no failure in the last minute (v2.1):
    /// a guesser who has just been wrong is not told apart from one who is wrong again.
    pub fn check_for(
        &self,
        ip: IpAddr,
        now: Instant,
        has_right_code: bool,
    ) -> Result<(), Duration> {
        let Ok(mut s) = self.inner.lock() else {
            return Ok(());
        };
        prune_pairs(&mut s.global, now, FAIL_WINDOW);
        s.per_ip.retain(|_, q| {
            prune(q, now, FAIL_WINDOW);
            !q.is_empty()
        });
        let has_right_code = has_right_code && !s.per_ip.contains_key(&ip);
        if let Some(until) = s.locked_until {
            if until <= now {
                s.locked_until = None;
            } else if !has_right_code {
                return Err(until - now);
            }
        }
        if let Some(q) = s.per_ip.get(&ip)
            && q.len() >= FAIL_PER_IP
        {
            return Err(wait_for(q, now, FAIL_WINDOW));
        }
        if !has_right_code
            && s.global.len() >= FAIL_GLOBAL
            && distinct_ips(&s.global) >= SHARED_LIMIT_MIN_IPS
        {
            let wait = s
                .global
                .front()
                .map(|(t, _)| (*t + FAIL_WINDOW).saturating_duration_since(now))
                .unwrap_or_default();
            return Err(wait);
        }
        Ok(())
    }

    pub fn record(&self, ip: IpAddr, now: Instant) {
        let Ok(mut s) = self.inner.lock() else {
            return;
        };
        s.global.push_back((now, ip));
        s.per_ip.entry(ip).or_default().push_back(now);
        s.long.push_back((now, ip));
        prune_pairs(&mut s.long, now, LOCK_WINDOW);
        if s.long.len() >= LOCK_AFTER && distinct_ips(&s.long) >= SHARED_LIMIT_MIN_IPS {
            s.locked_until = Some(now + LOCK_FOR);
            s.long.clear();
        }
    }
}

/// Whole seconds to put in `Retry-After` (at least 1).
pub fn retry_after_secs(wait: Duration) -> u64 {
    wait.as_secs_f64().ceil().max(1.0) as u64
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ip(n: u8) -> IpAddr {
        IpAddr::from([192, 168, 1, n])
    }

    fn small() -> RateLimiter {
        RateLimiter::new(
            BucketConfig {
                burst: 3.0,
                per_second: 1.0,
            },
            BucketConfig {
                burst: 5.0,
                per_second: 1.0,
            },
        )
    }

    #[test]
    fn burst_then_refuse_then_refill() {
        let l = small();
        let t0 = Instant::now();
        for _ in 0..3 {
            assert!(l.check(ip(1), t0).is_ok());
        }
        let wait = l.check(ip(1), t0).unwrap_err();
        assert!(retry_after_secs(wait) >= 1);
        assert!(l.check(ip(1), t0 + Duration::from_secs(2)).is_ok());
    }

    #[test]
    fn each_ip_has_its_own_bucket_but_the_global_one_caps_all() {
        let l = small();
        let t0 = Instant::now();
        for _ in 0..3 {
            assert!(l.check(ip(1), t0).is_ok());
        }
        assert!(l.check(ip(2), t0).is_ok());
        assert!(l.check(ip(2), t0).is_ok());
        // 5 global tokens are gone; a fresh IP is refused by the global bucket.
        assert!(l.check(ip(3), t0).is_err());
    }

    #[test]
    fn failures_block_one_ip_after_five() {
        let g = FailureGuard::default();
        let t0 = Instant::now();
        for _ in 0..5 {
            assert!(g.check(ip(1), t0).is_ok());
            g.record(ip(1), t0);
        }
        assert!(g.check(ip(1), t0).is_err());
        assert!(g.check(ip(2), t0).is_ok());
        assert!(g.check(ip(1), t0 + Duration::from_secs(61)).is_ok());
    }

    #[test]
    fn ten_failures_overall_block_everyone() {
        let g = FailureGuard::default();
        let t0 = Instant::now();
        for n in 0..10u8 {
            g.record(ip(n), t0);
        }
        assert!(g.check(ip(200), t0).is_err());
    }

    #[test]
    fn one_or_two_noisy_devices_never_lock_out_somebody_else() {
        let g = FailureGuard::default();
        let t0 = Instant::now();
        // Two devices keep guessing for ten minutes: each hits its own limit, nobody else does.
        for minute in 0..10u64 {
            for k in 0..5u64 {
                let at = t0 + Duration::from_secs(minute * 60 + k);
                for noisy in [1u8, 2] {
                    if g.check(ip(noisy), at).is_ok() {
                        g.record(ip(noisy), at);
                    }
                }
            }
            let at = t0 + Duration::from_secs(minute * 60 + 30);
            assert!(g.check(ip(77), at).is_ok(), "minute {minute}");
        }
    }

    #[test]
    fn a_right_code_skips_the_shared_limits_but_not_its_own_address_limit() {
        let g = FailureGuard::default();
        let t0 = Instant::now();
        for i in 0..20u64 {
            g.record(ip((i % 50) as u8), t0 + Duration::from_secs(i));
        }
        let at = t0 + Duration::from_secs(25);
        assert!(
            g.check(ip(99), at).is_err(),
            "the lock applies to a stranger"
        );
        assert!(
            g.check_for(ip(99), at, true).is_ok(),
            "a right code is exempt"
        );
        // Its own address, after five wrong tries, is still refused.
        for _ in 0..5 {
            g.record(ip(98), at);
        }
        assert!(g.check_for(ip(98), at, true).is_err());
    }

    #[test]
    fn ten_failures_from_many_addresses_do_not_stop_a_right_code() {
        let g = FailureGuard::default();
        let t0 = Instant::now();
        for n in 0..10u8 {
            g.record(ip(n), t0);
        }
        assert!(g.check(ip(200), t0).is_err());
        assert!(g.check_for(ip(200), t0, true).is_ok());
    }

    fn addr(n: u32) -> IpAddr {
        IpAddr::from(n.to_be_bytes())
    }

    #[test]
    fn a_full_table_evicts_the_oldest_address_and_keeps_the_rest() {
        let big = BucketConfig {
            burst: 1000.0,
            per_second: 1000.0,
        };
        let l = RateLimiter::new(
            BucketConfig {
                burst: 3.0,
                per_second: 0.001,
            },
            big,
        );
        let t0 = Instant::now();
        for n in 0..MAX_TRACKED_IPS as u32 {
            assert!(
                l.check(addr(n + 1), t0 + Duration::from_millis(n as u64))
                    .is_ok()
            );
        }
        // Address 1 used two of its three tokens; the table is full.
        let late = t0 + Duration::from_secs(1);
        assert!(l.check(addr(2), late).is_ok());
        assert!(l.check(addr(2), late).is_ok());
        assert!(l.check(addr(3), late).is_ok());
        assert!(
            l.check(addr(5000), late).is_ok(),
            "a new address is admitted"
        );
        let inner = l.inner.lock().unwrap();
        assert!(inner.per_ip.len() <= MAX_TRACKED_IPS);
        assert!(!inner.per_ip.contains_key(&addr(1)), "the oldest is gone");
        assert!(
            inner.per_ip.contains_key(&addr(2)),
            "a recently used one stays"
        );
        assert!(inner.per_ip.contains_key(&addr(MAX_TRACKED_IPS as u32)));
    }

    #[test]
    fn a_right_code_loses_the_lock_exemption_after_a_wrong_one_from_the_same_address() {
        let g = FailureGuard::default();
        let t0 = Instant::now();
        for i in 0..20u64 {
            g.record(ip((i % 50) as u8), t0 + Duration::from_secs(i));
        }
        let at = t0 + Duration::from_secs(25);
        assert!(
            g.check_for(ip(99), at, true).is_ok(),
            "a clean address is exempt"
        );
        g.record(ip(99), at);
        assert!(
            g.check_for(ip(99), at, true).is_err(),
            "no oracle after one failure"
        );
        assert!(
            g.check_for(ip(99), at + Duration::from_secs(61), true)
                .is_ok()
        );
    }

    #[test]
    fn twenty_failures_lock_the_endpoint_for_a_minute() {
        let g = FailureGuard::default();
        let t0 = Instant::now();
        for i in 0..20u64 {
            g.record(ip((i % 50) as u8), t0 + Duration::from_secs(i * 10));
        }
        let at = t0 + Duration::from_secs(200);
        assert!(g.check(ip(99), at + Duration::from_secs(30)).is_err());
        assert!(g.check(ip(99), at + Duration::from_secs(70)).is_ok());
    }
}
