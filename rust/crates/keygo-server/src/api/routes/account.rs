use crate::api::authenticated::{AuthError, FreshAuthenticated};
use crate::api::{AppState, ErrorCode, HttpError, Json, ServerResult};
use crate::service::account::{self, PasswordFinishError};
use axum::Router;
use axum::extract::State;
use axum::http::{HeaderMap, StatusCode};
use axum::routing::{delete, post};
use keygo_api::account::{PasswordFinishRequest, PasswordStartRequest, PasswordStartResponse};

pub fn router() -> Router<AppState> {
    Router::new()
        .route("/", delete(delete_account))
        .route("/password/start", post(password_start))
        .route("/password/finish", post(password_finish))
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

impl PasswordFinishError {
    fn auth_error(&self) -> Option<AuthError> {
        match self {
            Self::SessionRevoked(reason) => Some(AuthError::Revoked(*reason)),
            Self::SessionExpired => Some(AuthError::Invalid),
            Self::InvalidWrappedArk(_) | Self::Db(_) => None,
        }
    }
}

impl HttpError for PasswordFinishError {
    fn code(&self) -> ErrorCode {
        match self {
            Self::InvalidWrappedArk(err) => err.code(),
            Self::SessionRevoked(_) => ErrorCode::SessionRevoked,
            Self::SessionExpired => ErrorCode::InvalidToken,
            Self::Db(err) => err.code(),
        }
    }

    fn headers(&self) -> HeaderMap {
        self.auth_error()
            .map(|err| err.headers())
            .unwrap_or_default()
    }

    fn reason(&self) -> Option<&'static str> {
        self.auth_error().and_then(|err| err.reason())
    }
}

async fn password_finish(
    State(state): State<AppState>,
    authenticated: FreshAuthenticated,
    Json(request): Json<PasswordFinishRequest>,
) -> ServerResult<StatusCode> {
    account::finish_password_change(
        &state.db,
        authenticated.claims().user_id(),
        authenticated.claims().session_id(),
        request.registration_upload,
        request.wrapped_ark,
    )
    .await?;

    Ok(StatusCode::NO_CONTENT)
}

#[cfg(test)]
mod tests {
    use crate::api::authenticated::AuthError;
    use crate::api::{AppState, HttpError};
    use crate::db::devices;
    use crate::domain::{DeviceId, FRESH_AUTH_WINDOW, RevokeReason, unix_now};
    use crate::service::account::PasswordFinishError;
    use crate::testing::{
        PASSWORD, count, delete_with_token, device_info, issue_session, post_to, post_with_token,
        prover, signed_in, token_issuer,
    };
    use axum::http::StatusCode;
    use keygo_core::{AccountRootKey, Sealed};
    use keygo_dpop::DpopProver;
    use keygo_dpop::testing::TestSigner;
    use keygo_opaque::client::{ClientLogin, ClientRegistration};
    use keygo_opaque::{CredentialResponse, RegistrationResponse};
    use serde_json::{Value, json};
    use sqlx::PgPool;

    const URI: &str = "/api/v1/account";
    const PASSWORD_START: &str = "/api/v1/account/password/start";
    const PASSWORD_FINISH: &str = "/api/v1/account/password/finish";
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

    async fn finish_body(
        state: &AppState,
        prover: &DpopProver<TestSigner>,
        access_token: &str,
    ) -> Value {
        let (client, request) = ClientRegistration::start(NEW_PASSWORD).unwrap();
        let body = json!({ "registration_request": request.to_base64() });
        let (_, body) = post_with_token(state, prover, PASSWORD_START, access_token, body).await;
        let response =
            RegistrationResponse::from_base64(body["registration_response"].as_str().unwrap())
                .unwrap();
        let upload = client.finish(NEW_PASSWORD, response).unwrap().upload;
        json!({
            "registration_upload": upload.to_base64(),
            "wrapped_ark": Sealed::<AccountRootKey>::from_bytes(&[9; 60]).unwrap(),
        })
    }

    async fn login_opens_with(state: &AppState, password: &[u8]) -> bool {
        let (client, request) = ClientLogin::start(password).unwrap();
        let body = json!({ "username": "ada", "credential_request": request.to_base64() });
        let (status, body) = post_to(state.clone(), "/api/v1/auth/login/start", body).await;
        assert_eq!(status, StatusCode::OK);
        let response =
            CredentialResponse::from_base64(body["credential_response"].as_str().unwrap()).unwrap();
        client.finish(password, response).is_ok()
    }

    #[sqlx::test]
    async fn password_finish_switches_the_login_to_the_new_password(db: PgPool) {
        let prover = prover();
        let (state, issued) = signed_in(&db, &prover).await;
        let token = issued.access_token.expose();
        let body = finish_body(&state, &prover, token).await;

        let (status, answer) = post_with_token(&state, &prover, PASSWORD_FINISH, token, body).await;

        assert_eq!(status, StatusCode::NO_CONTENT);
        assert!(answer.is_null());
        assert!(login_opens_with(&state, NEW_PASSWORD).await);
        assert!(!login_opens_with(&state, PASSWORD).await);
    }

    #[sqlx::test]
    async fn password_finish_can_be_sent_again(db: PgPool) {
        let prover = prover();
        let (state, issued) = signed_in(&db, &prover).await;
        let token = issued.access_token.expose();
        let body = finish_body(&state, &prover, token).await;

        for _ in 0..2 {
            let (status, _) =
                post_with_token(&state, &prover, PASSWORD_FINISH, token, body.clone()).await;
            assert_eq!(status, StatusCode::NO_CONTENT);
        }

        assert!(login_opens_with(&state, NEW_PASSWORD).await);
    }

    #[sqlx::test]
    async fn another_device_learns_that_the_password_changed(db: PgPool) {
        let other_prover = prover();
        let prover = prover();
        let (state, issued) = signed_in(&db, &prover).await;
        let token = issued.access_token.expose();
        let user_id = state.token_issuer.verify(token).unwrap().user_id();
        let device_id = DeviceId::random();
        let mut conn = db.acquire().await.unwrap();
        devices::insert(&mut conn, device_id, user_id, &device_info())
            .await
            .unwrap();
        let other = issue_session(&db, user_id, device_id, other_prover.jkt()).await;
        let body = finish_body(&state, &prover, token).await;
        post_with_token(&state, &prover, PASSWORD_FINISH, token, body).await;

        let (status, body) =
            delete_with_token(&state, &other_prover, URI, other.access_token.expose()).await;

        assert_eq!(status, StatusCode::UNAUTHORIZED);
        assert_eq!(body["code"], "session_revoked");
        assert_eq!(body["reason"], "password_changed");
    }

    #[sqlx::test]
    async fn stale_session_cannot_finish_a_password_change(db: PgPool) {
        let prover = prover();
        let (state, issued) = signed_in(&db, &prover).await;
        let body = finish_body(&state, &prover, issued.access_token.expose()).await;
        let issuer = token_issuer();
        let claims = issuer.verify(issued.access_token.expose()).unwrap();
        let auth_time = unix_now() - FRESH_AUTH_WINDOW.as_secs() - 1;
        let stale = issuer.issue(
            claims.user_id(),
            claims.session_id(),
            auth_time,
            prover.jkt(),
        );

        let (status, body) =
            post_with_token(&state, &prover, PASSWORD_FINISH, stale.expose(), body).await;

        assert_eq!(status, StatusCode::FORBIDDEN);
        assert_eq!(body["code"], "fresh_auth_required");
        assert!(login_opens_with(&state, PASSWORD).await);
    }

    #[test]
    fn session_ending_mid_request_answers_like_a_failed_authentication() {
        let reason = Some(RevokeReason::PasswordChanged);
        for (err, auth) in [
            (
                PasswordFinishError::SessionRevoked(reason),
                AuthError::Revoked(reason),
            ),
            (PasswordFinishError::SessionExpired, AuthError::Invalid),
        ] {
            assert_eq!(err.code(), auth.code());
            assert_eq!(err.status(), auth.status());
            assert_eq!(err.headers(), auth.headers());
            assert_eq!(err.reason(), auth.reason());
        }
    }
}
