use super::limiter::{DAY, MINUTE, per};
use super::{Limiter, RateLimited};
use crate::domain::SessionId;

pub struct StepUpStartLimit {
    short: Limiter<SessionId>,
    daily: Limiter<SessionId>,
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
    pub fn check(&self, session_id: SessionId) -> Result<(), RateLimited> {
        self.short.check(&session_id)?;
        self.daily.check(&session_id)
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
        let session_id = SessionId::random();

        let allowed = std::iter::from_fn(|| limit.check(session_id).ok()).count();

        assert_eq!(allowed, 5);
        assert!(limit.check(SessionId::random()).is_ok());
    }

    #[test]
    fn daily_limit_applies_with_short_quota_left() {
        let limit = StepUpStartLimit::default();
        let session_id = SessionId::random();

        assert_eq!(limit.daily.exhaust(&session_id), 20);

        assert!(limit.check(session_id).is_err());
    }
}
