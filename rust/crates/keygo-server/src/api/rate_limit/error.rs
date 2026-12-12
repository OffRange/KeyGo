use crate::api::{ErrorCode, HttpError};
use axum::http::header::RETRY_AFTER;
use axum::http::{HeaderMap, HeaderValue};
use std::time::Duration;
use thiserror::Error;

#[derive(Debug, Error)]
#[error("too many requests")]
pub struct RateLimited {
    pub retry_after: Duration,
}

impl HttpError for RateLimited {
    fn code(&self) -> ErrorCode {
        ErrorCode::RateLimited
    }

    fn headers(&self) -> HeaderMap {
        let secs = self.retry_after.as_secs_f64().ceil() as u64;
        HeaderMap::from_iter([(RETRY_AFTER, HeaderValue::from(secs))])
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn retry_after_is_rounded_up_to_whole_seconds() {
        for (wait, header) in [
            (Duration::from_millis(360), "1"),
            (Duration::from_secs(90), "90"),
            (Duration::from_millis(90_001), "91"),
        ] {
            let headers = RateLimited { retry_after: wait }.headers();

            assert_eq!(headers[RETRY_AFTER], header, "{wait:?}");
        }
    }
}
