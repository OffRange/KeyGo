use super::limiter::{DAY, MINUTE, per};
use super::{Limiter, RateLimited};
use crate::domain::UserId;

pub struct StepUpStartLimit {
    short: Limiter<UserId>,
    daily: Limiter<UserId>,
}

impl Default for StepUpStartLimit {
    fn default() -> Self {
        Self {
            short: Limiter::new(per(5, 15 * MINUTE)),
            daily: Limiter::new(per(20, DAY)),
        }
    }
}

impl StepUpStartLimit {
    pub fn check(&self, user_id: UserId) -> Result<(), RateLimited> {
        self.short.check(&user_id)?;
        self.daily.check(&user_id)
    }

    pub(super) fn sweep(&self) {
        self.short.sweep();
        self.daily.sweep();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn short_limit_allows_five_at_once() {
        let limit = StepUpStartLimit::default();
        let user_id = UserId::random();

        let allowed = std::iter::from_fn(|| limit.check(user_id).ok()).count();

        assert_eq!(allowed, 5);
        assert!(limit.check(UserId::random()).is_ok());
    }

    #[test]
    fn daily_limit_applies_with_short_quota_left() {
        let limit = StepUpStartLimit::default();
        let user_id = UserId::random();

        assert_eq!(limit.daily.exhaust(&user_id), 20);

        assert!(limit.check(user_id).is_err());
    }
}
