use crate::api::client_ip::ClientIp;
use crate::api::dpop::SingleUseDpopProof;
use crate::api::{AppState, Json, ServerResult};
use crate::domain::Username;
use crate::service::login::{self, FinishLogin, StartLogin};
use axum::Router;
use axum::extract::State;
use axum::routing::post;
use keygo_api::auth::handshake::StartResponse;
use keygo_api::auth::login::{FinishRequest, FinishResponse, StartRequest};

pub fn router() -> Router<AppState> {
    Router::new()
        .route("/start", post(start))
        .route("/finish", post(finish))
}

async fn start(
    State(state): State<AppState>,
    client_ip: ClientIp,
    Json(request): Json<StartRequest>,
) -> ServerResult<Json<StartResponse>> {
    let username = Username::parse(&request.username)?;
    state
        .rate_limits
        .login_start
        .check(client_ip.network(), &username)?;

    let input = StartLogin {
        username,
        credential_request: request.credential_request,
    };

    let started = login::start(&state.db, &state.login_states, &state.opaque_state, input).await?;

    Ok(Json(started.into()))
}

async fn finish(
    State(state): State<AppState>,
    proof: SingleUseDpopProof,
    Json(request): Json<FinishRequest>,
) -> ServerResult<Json<FinishResponse>> {
    let input = FinishLogin {
        login_id: request.login_id,
        credential_finalization: request.credential_finalization,
        device: request.device,
        binding: request.dpop_binding,
        jkt: proof.jkt,
    };

    let finished =
        login::finish(&state.db, &state.token_issuer, &state.login_states, input).await?;

    Ok(Json(FinishResponse {
        user_id: finished.user_id,
        username: finished.username,
        key_bundle: finished.key_bundle,
        session: finished.session.into(),
    }))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::domain::LoginId;
    use crate::testing::{
        PASSWORD, app_state, count, device_json, key_bundle_json, post_to, post_with_proof,
        proof_post, prover, register, replayable_post, send,
    };
    use axum::http::StatusCode;
    use keygo_opaque::CredentialResponse;
    use keygo_opaque::client::ClientLogin;
    use keygo_opaque::server::ServerSetup;
    use serde_json::{Value, json};
    use sqlx::PgPool;
    use uuid::Uuid;

    const START: &str = "/api/v1/auth/login/start";
    const FINISH: &str = "/api/v1/auth/login/finish";

    async fn start_over_http(state: &AppState, username: &str) -> (ClientLogin, Value) {
        let (client, request) = ClientLogin::start(PASSWORD).unwrap();
        let body = json!({ "username": username, "credential_request": request.to_base64() });
        let (status, started) = post_to(state.clone(), START, body).await;
        assert_eq!(status, StatusCode::OK);
        (client, started)
    }

    fn finish_body(
        login_id: &Value,
        client: ClientLogin,
        started: &Value,
        jkt: &[u8; 32],
    ) -> Value {
        let response =
            CredentialResponse::from_base64(started["credential_response"].as_str().unwrap())
                .unwrap();
        let finish = client.finish(PASSWORD, response).unwrap();
        json!({
            "login_id": login_id,
            "credential_finalization": finish.finalization.to_base64(),
            "dpop_binding": finish.session_key.dpop_binding(jkt).to_base64(),
            "device": device_json(),
        })
    }

    #[sqlx::test]
    async fn logs_in_over_http(db: PgPool) {
        let setup = ServerSetup::generate();
        let state = app_state(&db, &setup);
        let user_id = register(&db, &setup, "ada").await;
        let (client, started) = start_over_http(&state, "Ada").await;

        assert_eq!(started["expires_in"], state.login_states.ttl().as_secs());
        let prover = prover();
        let body = finish_body(&started["login_id"], client, &started, prover.jkt());

        let (status, finished) = post_with_proof(&state, &prover, FINISH, body).await;

        assert_eq!(status, StatusCode::OK);
        assert_eq!(finished["user_id"], user_id.as_uuid().to_string());
        assert_eq!(finished["username"], "ada");
        assert_eq!(finished["key_bundle"], key_bundle_json());
        assert_eq!(state.login_states.count(), 0);
    }

    #[sqlx::test]
    async fn finish_returns_a_session_bound_to_the_proof_key(db: PgPool) {
        let setup = ServerSetup::generate();
        let state = app_state(&db, &setup);
        let user_id = register(&db, &setup, "ada").await;
        let (client, started) = start_over_http(&state, "ada").await;
        let prover = prover();
        let body = finish_body(&started["login_id"], client, &started, prover.jkt());

        let (_, finished) = post_with_proof(&state, &prover, FINISH, body).await;

        let session = &finished["session"];
        assert!(
            session["refresh_token"]
                .as_str()
                .unwrap()
                .starts_with("kgr_")
        );
        let claims = state
            .token_issuer
            .verify(session["access_token"].as_str().unwrap())
            .unwrap();
        assert_eq!(claims.user_id(), user_id);
        assert_eq!(claims.jkt(), prover.jkt());
        let (device_id, jkt): (Uuid, Vec<u8>) = sqlx::query_as(
            "select device_id, dpop_jkt from sessions where id = $1 and revoked_at is null",
        )
        .bind(claims.session_id().as_uuid())
        .fetch_one(&db)
        .await
        .unwrap();
        assert_eq!(session["device_id"], device_id.to_string());
        assert_eq!(jkt, prover.jkt());
    }

    #[sqlx::test]
    async fn returned_device_id_is_kept_across_sign_ins(db: PgPool) {
        let setup = ServerSetup::generate();
        let state = app_state(&db, &setup);
        register(&db, &setup, "ada").await;
        let prover = prover();
        let (client, started) = start_over_http(&state, "ada").await;
        let body = finish_body(&started["login_id"], client, &started, prover.jkt());
        let (_, first) = post_with_proof(&state, &prover, FINISH, body).await;
        let device_id = &first["session"]["device_id"];

        let (client, started) = start_over_http(&state, "ada").await;
        let mut body = finish_body(&started["login_id"], client, &started, prover.jkt());
        body["device"]["device_id"] = device_id.clone();
        let (status, second) = post_with_proof(&state, &prover, FINISH, body).await;

        assert_eq!(status, StatusCode::OK);
        assert_eq!(&second["session"]["device_id"], device_id);
        let reasons: Vec<Option<String>> = sqlx::query_scalar(
            "select revoke_reason from sessions where device_id = $1 order by created_at",
        )
        .bind(Uuid::parse_str(device_id.as_str().unwrap()).unwrap())
        .fetch_all(&db)
        .await
        .unwrap();
        assert_eq!(reasons, [Some("replaced".to_owned()), None]);
    }

    #[sqlx::test]
    async fn finish_requires_a_device(db: PgPool) {
        let setup = ServerSetup::generate();
        let state = app_state(&db, &setup);
        register(&db, &setup, "ada").await;
        let (client, started) = start_over_http(&state, "ada").await;
        let prover = prover();
        let mut body = finish_body(&started["login_id"], client, &started, prover.jkt());
        body.as_object_mut().unwrap().remove("device");

        let (status, body) = post_with_proof(&state, &prover, FINISH, body).await;

        assert_eq!(status, StatusCode::BAD_REQUEST);
        assert_eq!(body["code"], "invalid_request");
        assert_eq!(state.login_states.count(), 1);
    }

    #[sqlx::test]
    async fn finish_without_a_proof_keeps_the_login(db: PgPool) {
        let setup = ServerSetup::generate();
        let state = app_state(&db, &setup);
        register(&db, &setup, "ada").await;
        let (client, started) = start_over_http(&state, "ada").await;
        let body = finish_body(&started["login_id"], client, &started, prover().jkt());

        let (status, body) = post_to(state.clone(), FINISH, body).await;

        assert_eq!(status, StatusCode::BAD_REQUEST);
        assert_eq!(body["code"], "invalid_dpop_proof");
        assert_eq!(state.login_states.count(), 1);
    }

    #[sqlx::test]
    async fn nonce_challenge_keeps_the_login(db: PgPool) {
        let setup = ServerSetup::generate();
        let state = app_state(&db, &setup);
        register(&db, &setup, "ada").await;
        let (client, started) = start_over_http(&state, "ada").await;
        let prover = prover();
        let body = finish_body(&started["login_id"], client, &started, prover.jkt());

        // A verifier that just started accepts no proof without one of its own nonces.
        let request = proof_post(&state, &prover, FINISH, &body, None);
        let (status, headers, challenge) = send(&state, request).await;

        assert_eq!(status, StatusCode::BAD_REQUEST);
        assert_eq!(challenge["code"], "use_dpop_nonce");
        assert!(headers.contains_key("dpop-nonce"));
        assert_eq!(state.login_states.count(), 1);

        let (status, _) = post_with_proof(&state, &prover, FINISH, body).await;

        assert_eq!(status, StatusCode::OK);
    }

    /// Finish skips the jti check: the taken login state already turns a replay away.
    #[sqlx::test]
    async fn replayed_finish_is_expired(db: PgPool) {
        let setup = ServerSetup::generate();
        let state = app_state(&db, &setup);
        register(&db, &setup, "ada").await;
        let (client, started) = start_over_http(&state, "ada").await;
        let prover = prover();
        let body = finish_body(&started["login_id"], client, &started, prover.jkt());
        let replay = replayable_post(&state, &prover, FINISH, &body).await;
        let sessions = count(&db, "sessions").await;

        let (accepted, _, _) = send(&state, replay()).await;
        let (status, _, body) = send(&state, replay()).await;

        assert_eq!(accepted, StatusCode::OK);
        assert_eq!(status, StatusCode::BAD_REQUEST);
        assert_eq!(body["code"], "login_expired");
        assert_eq!(count(&db, "sessions").await, sessions + 1);
    }

    #[sqlx::test]
    async fn binding_for_another_key_is_unauthorized(db: PgPool) {
        let setup = ServerSetup::generate();
        let state = app_state(&db, &setup);
        register(&db, &setup, "ada").await;
        let (client, started) = start_over_http(&state, "ada").await;
        let body = finish_body(&started["login_id"], client, &started, &[0x41; 32]);

        let (status, body) = post_with_proof(&state, &prover(), FINISH, body).await;

        assert_eq!(status, StatusCode::UNAUTHORIZED);
        assert_eq!(body["code"], "invalid_credentials");
        assert_eq!(state.login_states.count(), 0);
    }

    #[sqlx::test]
    async fn unknown_user_starts_like_a_known_one(db: PgPool) {
        let setup = ServerSetup::generate();
        let state = app_state(&db, &setup);
        register(&db, &setup, "ada").await;

        let (_, known) = start_over_http(&state, "ada").await;
        let (_, unknown) = start_over_http(&state, "bob").await;

        let shape = |body: &Value| {
            body.as_object()
                .unwrap()
                .iter()
                .map(|(key, value)| (key.clone(), value.as_str().map(str::len)))
                .collect::<Vec<_>>()
        };
        assert_eq!(shape(&known), shape(&unknown));
    }

    #[sqlx::test]
    async fn start_rejects_an_invalid_username(db: PgPool) {
        let state = app_state(&db, &ServerSetup::generate());
        let (_, request) = ClientLogin::start(PASSWORD).unwrap();
        let body = json!({ "username": "a", "credential_request": request.to_base64() });

        let (status, body) = post_to(state.clone(), START, body).await;

        assert_eq!(status, StatusCode::BAD_REQUEST);
        assert_eq!(body["code"], "invalid_username");
    }

    #[sqlx::test]
    async fn start_rejects_a_malformed_credential_request(db: PgPool) {
        let state = app_state(&db, &ServerSetup::generate());
        let body = json!({ "username": "ada", "credential_request": "AAAA" });

        let (status, body) = post_to(state.clone(), START, body).await;

        assert_eq!(status, StatusCode::BAD_REQUEST);
        assert_eq!(body["code"], "invalid_request");
        assert_eq!(state.login_states.count(), 0);
    }

    #[sqlx::test]
    async fn foreign_finalization_is_unauthorized(db: PgPool) {
        let setup = ServerSetup::generate();
        let state = app_state(&db, &setup);
        register(&db, &setup, "ada").await;
        let (_, target) = start_over_http(&state, "ada").await;
        let (client, other) = start_over_http(&state, "ada").await;
        let prover = prover();
        let body = finish_body(&target["login_id"], client, &other, prover.jkt());

        let (status, body) = post_with_proof(&state, &prover, FINISH, body).await;

        assert_eq!(status, StatusCode::UNAUTHORIZED);
        assert_eq!(body["code"], "invalid_credentials");
    }

    #[sqlx::test]
    async fn unknown_user_finish_is_unauthorized(db: PgPool) {
        let setup = ServerSetup::generate();
        let state = app_state(&db, &setup);
        register(&db, &setup, "ada").await;
        let (_, fake) = start_over_http(&state, "bob").await;
        let (client, real) = start_over_http(&state, "ada").await;
        let prover = prover();
        let body = finish_body(&fake["login_id"], client, &real, prover.jkt());

        let (status, body) = post_with_proof(&state, &prover, FINISH, body).await;

        assert_eq!(status, StatusCode::UNAUTHORIZED);
        assert_eq!(body["code"], "invalid_credentials");
    }

    #[sqlx::test]
    async fn finish_rejects_an_unknown_login(db: PgPool) {
        let setup = ServerSetup::generate();
        let state = app_state(&db, &setup);
        register(&db, &setup, "ada").await;
        let (client, started) = start_over_http(&state, "ada").await;
        let prover = prover();
        let body = finish_body(&json!(LoginId::random()), client, &started, prover.jkt());

        let (status, body) = post_with_proof(&state, &prover, FINISH, body).await;

        assert_eq!(status, StatusCode::BAD_REQUEST);
        assert_eq!(body["code"], "login_expired");
    }

    #[sqlx::test]
    async fn finish_rejects_a_malformed_login_id(db: PgPool) {
        let state = app_state(&db, &ServerSetup::generate());
        let body = json!({
            "login_id": "short",
            "credential_finalization": "AAAA",
            "dpop_binding": "AAAA",
        });

        let (status, body) = post_with_proof(&state, &prover(), FINISH, body).await;

        assert_eq!(status, StatusCode::BAD_REQUEST);
        assert_eq!(body["code"], "invalid_request");
    }

    #[sqlx::test]
    async fn start_is_limited_alike_for_known_and_unknown_usernames(db: PgPool) {
        let setup = ServerSetup::generate();
        let state = app_state(&db, &setup);
        register(&db, &setup, "ada").await;

        for username in ["ada", "bob"] {
            for _ in 0..10 {
                start_over_http(&state, username).await;
            }
            let (_, request) = ClientLogin::start(PASSWORD).unwrap();
            let body = json!({ "username": username, "credential_request": request.to_base64() });

            let (status, body) = post_to(state.clone(), START, body).await;

            assert_eq!(status, StatusCode::TOO_MANY_REQUESTS, "{username}");
            assert_eq!(body["code"], "rate_limited");
        }
        assert_eq!(state.login_states.count(), 20);
    }

    #[sqlx::test]
    async fn spellings_of_a_username_share_a_limit(db: PgPool) {
        let state = app_state(&db, &ServerSetup::generate());
        for _ in 0..10 {
            start_over_http(&state, "ada").await;
        }
        let (_, request) = ClientLogin::start(PASSWORD).unwrap();
        let body = json!({ "username": "ADA", "credential_request": request.to_base64() });

        let (status, _) = post_to(state, START, body).await;

        assert_eq!(status, StatusCode::TOO_MANY_REQUESTS);
    }
}
