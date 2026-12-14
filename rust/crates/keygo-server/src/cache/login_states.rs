use crate::domain::{LoginId, UserId};
use keygo_opaque::server::ServerLogin;
use moka::ops::compute::{CompResult, Op};
use moka::sync::Cache;
use std::time::Duration;

const TTL: Duration = Duration::from_mins(1);
const MAX_ENTRIES: u64 = 10_000;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Account {
    pub user_id: UserId,
    /// Read together with the record the login runs against.
    pub password_epoch: i32,
}

#[derive(Clone)]
pub struct Pending<A> {
    pub account: A,
    pub state: ServerLogin,
}

/// Server halves of OPAQUE logins waiting for their `finish`. Sign-in and step-up each get their
/// own store, so a `login_id` from one flow can never be finished through the other.
#[derive(Clone)]
pub struct LoginStore<A> {
    states: Cache<LoginId, Pending<A>>,
    ttl: Duration,
}

/// The account is `None` on the fake path for an unknown username.
pub type LoginStates = LoginStore<Option<Account>>;

/// The user from the access token: step-up has no fake path.
pub type StepUpStates = LoginStore<Account>;

impl<A: Clone + Send + Sync + 'static> LoginStore<A> {
    pub fn new() -> Self {
        Self::with_ttl(TTL)
    }

    pub fn with_ttl(ttl: Duration) -> Self {
        Self {
            states: Cache::builder()
                .max_capacity(MAX_ENTRIES)
                .time_to_live(ttl)
                .build(),
            ttl,
        }
    }

    pub fn ttl(&self) -> Duration {
        self.ttl
    }

    pub fn insert(&self, key: LoginId, value: Pending<A>) {
        self.states.insert(key, value);
    }

    pub fn take(&self, key: &LoginId) -> Option<Pending<A>> {
        // Not `Cache::remove`: that returns an entry even after it expired, until maintenance drops
        // it. `and_compute_with` reads the entry the way `get` does, so it never sees an expired one,
        // and it runs calls on the same key one at a time, so a state can be taken only once.
        let result = self
            .states
            .entry_by_ref(key)
            .and_compute_with(|entry| match entry {
                Some(_) => Op::Remove,
                None => Op::Nop,
            });
        match result {
            CompResult::Removed(entry) => Some(entry.into_value()),
            _ => None,
        }
    }

    #[cfg(test)]
    pub fn count(&self) -> u64 {
        self.states.run_pending_tasks();
        self.states.entry_count()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use keygo_opaque::client::ClientLogin;
    use keygo_opaque::server::ServerSetup;

    fn pending() -> Pending<Option<Account>> {
        let (_, request) = ClientLogin::start(b"password").unwrap();
        let (state, _) =
            ServerLogin::start(&ServerSetup::generate(), None, request, b"identifier").unwrap();
        Pending {
            account: None,
            state,
        }
    }

    #[test]
    fn logins_live_a_minute() {
        assert_eq!(LoginStates::new().ttl(), Duration::from_secs(60));
        assert_eq!(StepUpStates::new().ttl(), Duration::from_secs(60));
    }

    #[test]
    fn a_state_is_taken_once() {
        let states = LoginStates::new();
        let id = LoginId::random();
        states.insert(id, pending());

        assert!(states.take(&id).is_some());
        assert!(states.take(&id).is_none());
    }

    #[test]
    fn concurrent_takes_get_the_state_once() {
        let states = LoginStates::new();
        let id = LoginId::random();
        states.insert(id, pending());

        let taken = std::thread::scope(|scope| {
            let handles: Vec<_> = (0..8)
                .map(|_| scope.spawn(|| states.take(&id).is_some()))
                .collect();
            handles
                .into_iter()
                .map(|handle| handle.join().unwrap())
                .filter(|&taken| taken)
                .count()
        });

        assert_eq!(taken, 1);
    }

    #[test]
    fn an_expired_state_cannot_be_taken() {
        let states = LoginStates::with_ttl(Duration::from_millis(10));
        let id = LoginId::random();
        states.insert(id, pending());
        std::thread::sleep(Duration::from_millis(50));

        assert!(states.take(&id).is_none());
    }
}
