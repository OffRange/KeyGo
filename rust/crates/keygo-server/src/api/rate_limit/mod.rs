mod baseline;
mod error;
mod limiter;
mod login_start;
mod step_up_start;

pub use baseline::baseline;
pub use error::RateLimited;
pub use limiter::Limiter;

use ipnet::IpNet;
use limiter::{HOUR, MINUTE, per};
use login_start::LoginStartLimit;
use step_up_start::StepUpStartLimit;

pub struct RateLimits {
    pub baseline: Limiter<IpNet>,
    pub register_start: Limiter<IpNet>,
    pub register_finish: Limiter<IpNet>,
    pub login_start: LoginStartLimit,
    pub step_up_start: StepUpStartLimit,
    pub token: Limiter<[u8; 32]>,
}

impl Default for RateLimits {
    fn default() -> Self {
        Self {
            baseline: Limiter::new(per(600, MINUTE)),
            register_start: Limiter::new(per(10, HOUR)),
            register_finish: Limiter::new(per(20, HOUR)),
            login_start: LoginStartLimit::default(),
            step_up_start: StepUpStartLimit::default(),
            token: Limiter::new(per(60, HOUR)),
        }
    }
}

impl RateLimits {
    pub fn sweep(&self) {
        let Self {
            baseline,
            register_start,
            register_finish,
            login_start,
            step_up_start,
            token,
        } = self;

        baseline.sweep();
        register_start.sweep();
        register_finish.sweep();
        login_start.sweep();
        step_up_start.sweep();
        token.sweep();
    }
}

#[cfg(test)]
impl RateLimits {
    /// An hourly baseline, so that no request is freed up while a test runs.
    pub fn with_baseline(count: u32) -> Self {
        Self {
            baseline: Limiter::new(per(count, HOUR)),
            ..Self::default()
        }
    }
}
