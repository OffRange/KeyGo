use crate::api::authenticated::FreshAuthenticated;
use crate::api::{AppState, Json, ServerResult};
use crate::service::account;
use axum::Router;
use axum::extract::State;
use axum::http::StatusCode;
use axum::routing::{delete, post};
use keygo_api::account::{PasswordStartRequest, PasswordStartResponse};

pub fn router() -> Router<AppState> {
    Router::new()
        .route("/", delete(delete_account))
        .route("/password/start", post(password_start))
}

async fn delete_account(
    State(state): State<AppState>,
    authenticated: FreshAuthenticated,
) -> ServerResult<StatusCode> {
    account::delete(&state.db, authenticated.claims().user_id()).await?;
    Ok(StatusCode::NO_CONTENT)
}

async fn password_start(
    State(state): State<AppState>,
    authenticated: FreshAuthenticated,
    Json(request): Json<PasswordStartRequest>,
) -> ServerResult<Json<PasswordStartResponse>> {
    let registration_response = account::start_password_change(
        &state.opaque_state,
        authenticated.claims().user_id(),
        request.registration_request,
    )?;

    Ok(Json(PasswordStartResponse {
        registration_response,
    }))
}

#[cfg(test)]
mod tests {
    use crate::domain::{FRESH_AUTH_WINDOW, unix_now};
    use crate::testing::{
        count, delete_with_token, post_with_token, prover, signed_in, token_issuer,
    };
    use axum::http::StatusCode;
    use keygo_opaque::RegistrationResponse;
    use keygo_opaque::client::ClientRegistration;
    use serde_json::json;
    use sqlx::PgPool;

    const URI: &str = "/api/v1/account";
    const PASSWORD_START: &str = "/api/v1/account/password/start";
    const NEW_PASSWORD: &[u8] = b"a brand new password";

    #[sqlx::test]
    async fn fresh_session_deletes_the_account(db: PgPool) {
        let prover = prover();
        let (state, issued) = signed_in(&db, &prover).await;
        let token = issued.access_token.expose();

        let (status, body) = delete_with_token(&state, &prover, URI, token).await;

        assert_eq!(status, StatusCode::NO_CONTENT);
        assert!(body.is_null());
        assert_eq!(count(&db, "users").await, 0);
    }

    #[sqlx::test]
    async fn deleted_account_revokes_its_tokens(db: PgPool) {
        let prover = prover();
        let (state, issued) = signed_in(&db, &prover).await;
        let token = issued.access_token.expose();
        delete_with_token(&state, &prover, URI, token).await;

        let (status, body) = delete_with_token(&state, &prover, URI, token).await;

        assert_eq!(status, StatusCode::UNAUTHORIZED);
        assert_eq!(body["code"], "session_revoked");
        assert!(body.get("reason").is_none());
    }

    #[sqlx::test]
    async fn stale_session_cannot_delete_the_account(db: PgPool) {
        let prover = prover();
        let (state, issued) = signed_in(&db, &prover).await;
        let issuer = token_issuer();
        let claims = issuer.verify(issued.access_token.expose()).unwrap();
        let auth_time = unix_now() - FRESH_AUTH_WINDOW.as_secs() - 1;
        let stale = issuer.issue(
            claims.user_id(),
            claims.session_id(),
            auth_time,
            prover.jkt(),
        );

        let (status, body) = delete_with_token(&state, &prover, URI, stale.expose()).await;

        assert_eq!(status, StatusCode::FORBIDDEN);
        assert_eq!(body["code"], "fresh_auth_required");
        assert_eq!(count(&db, "users").await, 1);
    }

    #[sqlx::test]
    async fn password_start_answers_a_registration_the_client_can_finish(db: PgPool) {
        let prover = prover();
        let (state, issued) = signed_in(&db, &prover).await;
        let (client, request) = ClientRegistration::start(NEW_PASSWORD).unwrap();
        let body = json!({ "registration_request": request.to_base64() });

        let token = issued.access_token.expose();
        let (status, body) = post_with_token(&state, &prover, PASSWORD_START, token, body).await;

        assert_eq!(status, StatusCode::OK);
        let response =
            RegistrationResponse::from_base64(body["registration_response"].as_str().unwrap())
                .unwrap();
        assert!(client.finish(NEW_PASSWORD, response).is_ok());
    }

    #[sqlx::test]
    async fn stale_session_cannot_start_a_password_change(db: PgPool) {
        let prover = prover();
        let (state, issued) = signed_in(&db, &prover).await;
        let issuer = token_issuer();
        let claims = issuer.verify(issued.access_token.expose()).unwrap();
        let auth_time = unix_now() - FRESH_AUTH_WINDOW.as_secs() - 1;
        let stale = issuer.issue(
            claims.user_id(),
            claims.session_id(),
            auth_time,
            prover.jkt(),
        );
        let (_, request) = ClientRegistration::start(NEW_PASSWORD).unwrap();
        let body = json!({ "registration_request": request.to_base64() });

        let (status, body) =
            post_with_token(&state, &prover, PASSWORD_START, stale.expose(), body).await;

        assert_eq!(status, StatusCode::FORBIDDEN);
        assert_eq!(body["code"], "fresh_auth_required");
    }
}
