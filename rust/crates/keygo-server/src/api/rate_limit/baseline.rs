use crate::api::client_ip::ClientIp;
use crate::api::{AppState, ServerResult};
use axum::extract::{Request, State};
use axum::middleware::Next;
use axum::response::Response;

/// A layer, unlike the endpoints' own limits, so that requests which fail authentication or
/// parsing count as well.
pub async fn baseline(
    State(state): State<AppState>,
    client_ip: ClientIp,
    request: Request,
    next: Next,
) -> ServerResult<Response> {
    state.rate_limits.baseline.check(&client_ip.network())?;
    Ok(next.run(request).await)
}
