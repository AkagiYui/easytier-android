//! One state per network. Time comes from Android elapsedRealtime (includes suspend).
//! No timer, background thread or wake lock is created here.
use std::sync::{
    Mutex,
    atomic::{AtomicBool, AtomicU8, Ordering},
};

#[derive(Default)]
pub struct MobilePower {
    level: AtomicU8,
    active: AtomicBool,
    since: Mutex<Option<u64>>,
    // Loopback exposure is opt-in per instance and immutable while connected.
    services: std::sync::OnceLock<(Vec<u16>, Vec<u16>)>,
}

impl MobilePower {
    pub fn allow_services(&self, tcp: Vec<u16>, udp: Vec<u16>) {
        let _ = self.services.set((tcp, udp));
    }

    pub fn service_allowed(&self, port: u16, is_udp: bool) -> bool {
        port != 0
            && self.services.get().is_some_and(|(tcp, udp)| {
                if is_udp {
                    udp.contains(&port)
                } else {
                    tcp.contains(&port)
                }
            })
    }

    pub fn traffic(&self) {
        if !self.active.load(Ordering::Relaxed) {
            self.active.store(true, Ordering::Release);
        }
        if self.saving() {
            self.level.store(0, Ordering::Release);
        }
    }

    pub fn saving(&self) -> bool {
        self.level.load(Ordering::Acquire) != 0
    }

    pub fn deep(&self) -> bool {
        self.level.load(Ordering::Acquire) == 2
    }

    /// The caller samples from a single serialized controller. Incoming data always wins.
    pub fn sample(&self, elapsed: u64, eligible: bool) -> (u8, u64) {
        let mut since = self.since.lock().unwrap_or_else(|e| e.into_inner());
        let active = self.active.swap(false, Ordering::AcqRel);
        if !eligible || active || since.is_some_and(|s| s > elapsed) {
            *since = None;
        }
        let idle = if eligible {
            elapsed - *since.get_or_insert(elapsed)
        } else {
            0
        };
        let level = match idle {
            0..300 => 0,
            300..900 => 1,
            _ => 2,
        };
        self.level.store(level, Ordering::Release);
        if self.active.load(Ordering::Acquire) {
            self.level.store(0, Ordering::Release);
            *since = None;
            return (0, 0);
        }
        (level, idle)
    }
}

#[cfg(test)]
mod tests {
    use super::MobilePower;
    #[test]
    fn loopback_is_closed_unless_explicitly_opened() {
        let p = MobilePower::default();
        assert!(!p.service_allowed(8080, false));
        p.allow_services(vec![8080], vec![5353]);
        assert!(p.service_allowed(8080, false));
        assert!(p.service_allowed(5353, true));
        assert!(!p.service_allowed(5353, false));
        assert!(!p.service_allowed(8080, true));
        assert!(!p.service_allowed(0, true));
        p.allow_services(vec![9999], vec![]);
        assert!(!p.service_allowed(9999, false));
    }

    #[test]
    fn independent_stages_and_immediate_recovery() {
        let a = MobilePower::default();
        let b = MobilePower::default();
        for p in [&a, &b] {
            assert_eq!(p.sample(1, true), (0, 0));
            assert_eq!(p.sample(300, true), (0, 299));
            assert_eq!(p.sample(301, true), (1, 300));
            assert_eq!(p.sample(901, true), (2, 900));
        }
        a.traffic();
        assert!(!a.saving());
        assert!(b.deep());
        assert_eq!(a.sample(920, true), (0, 0));
        assert_eq!(b.sample(921, false), (0, 0));
        assert_eq!(b.sample(985, true), (0, 0));
        assert_eq!(a.sample(12, true), (0, 0));
    }
}
