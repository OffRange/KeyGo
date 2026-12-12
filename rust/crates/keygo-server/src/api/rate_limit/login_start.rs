use super::limiter::{HOUR, MINUTE, per};
use super::{Limiter, RateLimited};
use crate::domain::Username;
use ipnet::IpNet;

pub struct LoginStartLimit {
    network: Limiter<IpNet>,
    username_on_network: Limiter<(IpNet, Username)>,
    username: Limiter<Username>,
}

impl Default for LoginStartLimit {
    fn default() -> Self {
        Self {
            network: Limiter::new(per(30, MINUTE)),
            username_on_network: Limiter::new(per(10, 15 * MINUTE)),
            username: Limiter::new(per(10_000, HOUR)),
        }
    }
}

impl LoginStartLimit {
    pub fn check(&self, network: IpNet, username: &Username) -> Result<(), RateLimited> {
        self.network.check(&network)?;
        self.username_on_network
            .check(&(network, username.clone()))?;
        self.username.check(username)
    }

    pub(super) fn sweep(&self) {
        self.network.sweep();
        self.username_on_network.sweep();
        self.username.sweep();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::username;

    fn network(ip: &str) -> IpNet {
        IpNet::from(ip.parse::<std::net::IpAddr>().unwrap())
    }

    fn allowed(limit: &LoginStartLimit, network: IpNet, username: &Username) -> usize {
        std::iter::from_fn(|| limit.check(network, username).ok()).count()
    }

    #[test]
    fn username_is_limited_on_one_network() {
        let limit = LoginStartLimit::default();
        let (home, ada) = (network("203.0.113.7"), username("ada"));

        assert_eq!(allowed(&limit, home, &ada), 10);
        assert!(limit.check(home, &username("bob")).is_ok());
        assert!(limit.check(network("203.0.113.8"), &ada).is_ok());
    }

    #[test]
    fn network_is_limited_across_usernames() {
        let limit = LoginStartLimit::default();
        let home = network("203.0.113.7");
        for i in 0..30 {
            limit.check(home, &username(&format!("user{i}"))).unwrap();
        }

        assert!(limit.check(home, &username("ada")).is_err());
        assert!(
            limit
                .check(network("203.0.113.8"), &username("ada"))
                .is_ok()
        );
    }

    #[test]
    fn username_is_limited_across_networks() {
        let limit = LoginStartLimit::default();
        let ada = username("ada");
        limit.username.exhaust(&ada);

        assert!(limit.check(network("203.0.113.7"), &ada).is_err());
        assert!(
            limit
                .check(network("203.0.113.7"), &username("bob"))
                .is_ok()
        );
    }

    #[test]
    fn request_refused_by_the_network_spends_no_username_quota() {
        let limit = LoginStartLimit::default();
        let (home, ada) = (network("203.0.113.7"), username("ada"));
        limit.network.exhaust(&home);

        assert!(limit.check(home, &ada).is_err());

        assert_eq!(limit.username_on_network.tracked_keys(), 0);
        assert_eq!(limit.username.tracked_keys(), 0);
    }

    #[test]
    fn request_refused_on_one_network_spends_no_shared_quota() {
        let limit = LoginStartLimit::default();
        let (home, ada) = (network("203.0.113.7"), username("ada"));
        limit.username_on_network.exhaust(&(home, ada.clone()));

        assert!(limit.check(home, &ada).is_err());

        assert_eq!(limit.username.tracked_keys(), 0);
    }
}
