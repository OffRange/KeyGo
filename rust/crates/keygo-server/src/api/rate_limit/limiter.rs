use super::RateLimited;
use governor::clock::{Clock, DefaultClock};
use governor::middleware::NoOpMiddleware;
use governor::state::keyed::DefaultKeyedStateStore;
use governor::{Quota, RateLimiter};
use std::hash::Hash;
use std::num::NonZeroU32;
use std::time::Duration;

pub(super) const MINUTE: Duration = Duration::from_mins(1);
pub(super) const HOUR: Duration = Duration::from_hours(1);
pub(super) const DAY: Duration = Duration::from_hours(24);

pub(super) fn per(count: u32, window: Duration) -> Quota {
    let burst = NonZeroU32::new(count).expect("a quota allows at least one request");
    Quota::with_period(window / count)
        .expect("a quota's window is not zero")
        .allow_burst(burst)
}

pub struct Limiter<K: Hash + Eq + Clone, C: Clock = DefaultClock> {
    inner: RateLimiter<K, DefaultKeyedStateStore<K>, C, NoOpMiddleware<C::Instant>>,
}

impl<K: Hash + Eq + Clone> Limiter<K> {
    pub(super) fn new(quota: Quota) -> Self {
        Self::with_clock(quota, DefaultClock::default())
    }
}

impl<K: Hash + Eq + Clone, C: Clock> Limiter<K, C> {
    fn with_clock(quota: Quota, clock: C) -> Self {
        Self {
            inner: RateLimiter::new(quota, DefaultKeyedStateStore::default(), clock),
        }
    }

    pub fn check(&self, key: &K) -> Result<(), RateLimited> {
        self.inner.check_key(key).map_err(|denied| RateLimited {
            retry_after: denied.wait_time_from(self.inner.clock().now()),
        })
    }

    pub(super) fn sweep(&self) {
        self.inner.retain_recent();
        self.inner.shrink_to_fit();
    }
}

#[cfg(test)]
impl<K: Hash + Eq + Clone, C: Clock> Limiter<K, C> {
    pub fn exhaust(&self, key: &K) -> usize {
        std::iter::from_fn(|| self.check(key).ok()).count()
    }

    pub fn tracked_keys(&self) -> usize {
        self.inner.len()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use governor::clock::FakeRelativeClock;

    fn limiter() -> (Limiter<&'static str, FakeRelativeClock>, FakeRelativeClock) {
        let clock = FakeRelativeClock::default();
        (Limiter::with_clock(per(10, MINUTE), clock.clone()), clock)
    }

    #[test]
    fn whole_quota_is_available_at_once() {
        let (limiter, _) = limiter();

        assert_eq!(limiter.exhaust(&"ada"), 10);
    }

    #[test]
    fn refusal_names_the_wait_until_the_next_request_passes() {
        let (limiter, clock) = limiter();
        limiter.exhaust(&"ada");

        let wait = limiter.check(&"ada").unwrap_err().retry_after;

        assert_eq!(wait, MINUTE / 10);
        clock.advance(wait - Duration::from_millis(1));
        assert!(limiter.check(&"ada").is_err());
        clock.advance(Duration::from_millis(1));
        assert_eq!(limiter.exhaust(&"ada"), 1);
    }

    #[test]
    fn keys_do_not_share_a_quota() {
        let (limiter, _) = limiter();
        limiter.exhaust(&"ada");

        assert!(limiter.check(&"bob").is_ok());
    }

    #[test]
    fn sweep_keeps_only_keys_still_in_use() {
        let (limiter, clock) = limiter();
        limiter.check(&"ada").unwrap();
        clock.advance(MINUTE);
        limiter.exhaust(&"bob");

        limiter.sweep();

        assert_eq!(limiter.tracked_keys(), 1);
        assert!(limiter.check(&"bob").is_err());
    }
}
