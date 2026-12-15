use async_trait::async_trait;
use axum::body::Body;
use axum::http::{HeaderName, HeaderValue, Request};
use http_body_util::BodyExt;
use keygo_api::domain::{Device, RevokeReason};
use keygo_client::ark_session::ArkSession;
use keygo_client::sync::testing::{FakeSigner, FakeTokenStore, FixedClock};
use keygo_client::sync::{
    Clock, Header, HttpRequest, HttpResponse, NetworkError, StoredSession, SyncClient, SyncError,
    SystemClock, Transport,
};
use keygo_core::{AccountRootKey, KeyMaterial, OpaqueKek, Sealed, UserId, Wraps};
use keygo_dpop::testing::TestSigner;
use keygo_opaque::server::ServerSetup;
use keygo_server::api::{AppState, router};
use keygo_server::testing;
use sqlx::PgPool;
use std::sync::Arc;
use tower::ServiceExt;
use url::Url;

struct TowerTransport(AppState);

#[async_trait]
impl Transport for TowerTransport {
    async fn send(&self, request: HttpRequest) -> Result<HttpResponse, NetworkError> {
        let mut built = Request::builder()
            .method(request.method.as_str())
            .uri(&request.url);
        for header in &request.headers {
            built = built.header(
                HeaderName::try_from(header.name.as_str()).map_err(|_| NetworkError::Other)?,
                HeaderValue::try_from(header.value.as_str()).map_err(|_| NetworkError::Other)?,
            );
        }
        let built = built
            .body(Body::from(request.body))
            .map_err(|_| NetworkError::Other)?;

        let response = router(self.0.clone())
            .oneshot(built)
            .await
            .map_err(|_| NetworkError::Other)?;
        let status = response.status().as_u16();
        let headers = response
            .headers()
            .iter()
            .map(|(name, value)| Header {
                name: name.as_str().to_owned(),
                value: value.to_str().unwrap_or_default().to_owned(),
            })
            .collect();
        let body = response
            .into_body()
            .collect()
            .await
            .map_err(|_| NetworkError::Other)?
            .to_bytes()
            .to_vec();
        Ok(HttpResponse {
            status,
            headers,
            body,
        })
    }
}

/// Several servers behind one transport, each picked by the origin a request goes to.
struct ServersTransport(Vec<AppState>);

#[async_trait]
impl Transport for ServersTransport {
    async fn send(&self, request: HttpRequest) -> Result<HttpResponse, NetworkError> {
        let url = Url::parse(&request.url).map_err(|_| NetworkError::Other)?;
        let state = self
            .0
            .iter()
            .find(|state| state.public_url.origin() == url.origin())
            .ok_or(NetworkError::Other)?;
        TowerTransport(state.clone()).send(request).await
    }
}

struct Harness {
    client: SyncClient,
    store: Arc<FakeTokenStore>,
    clock: Arc<FixedClock>,
    state: AppState,
    prover: keygo_dpop::DpopProver<TestSigner>,
    device_id: keygo_core::DeviceId,
    access_token: String,
    seed_token: String,
}

async fn harness(db: &PgPool) -> Harness {
    let prover = testing::prover();
    let (state, issued) = testing::signed_in(db, &prover).await;
    let seed_token = issued.refresh_token.expose_encoded().to_string();
    let access_token = issued.access_token.expose().to_owned();
    let device_id = issued.device_id;

    let store = Arc::new(FakeTokenStore::new());
    store.seed(StoredSession::signed_in_to(
        testing::ISS,
        device_id,
        issued.refresh_token,
        SystemClock.now_secs() + issued.refresh_expires_in.as_secs(),
    ));
    let clock = FixedClock::new(SystemClock.now_secs());
    let client = SyncClient::new(
        Url::parse(testing::ISS).unwrap(),
        Arc::new(TowerTransport(state.clone())),
        Arc::new(FakeSigner::new()),
        store.clone(),
    )
    .unwrap()
    .with_clock(clock.clone());

    Harness {
        client,
        store,
        clock,
        state,
        prover,
        device_id,
        access_token,
        seed_token,
    }
}

/// A client with nothing stored, against a server with no session for it.
fn signed_out(db: &PgPool) -> (SyncClient, Arc<FakeTokenStore>, AppState) {
    let state = testing::app_state(db, &ServerSetup::generate());
    let (client, store) = client_of(&state);
    (client, store, state)
}

/// Another install with nothing stored, against the same server.
fn client_of(state: &AppState) -> (SyncClient, Arc<FakeTokenStore>) {
    let store = Arc::new(FakeTokenStore::new());
    let client = SyncClient::new(
        Url::parse(testing::ISS).unwrap(),
        Arc::new(TowerTransport(state.clone())),
        Arc::new(FakeSigner::new()),
        store.clone(),
    )
    .unwrap();
    (client, store)
}

async fn device_count(db: &PgPool, user_id: UserId) -> i64 {
    sqlx::query_scalar("select count(*) from devices where user_id = $1")
        .bind(user_id.as_uuid())
        .fetch_one(db)
        .await
        .unwrap()
}

fn local_account() -> (ArkSession, UserId) {
    let ark_session = ArkSession::new();
    let user_id = ark_session.create_account(password()).unwrap().user_id;
    (ark_session, user_id)
}

async fn register(client: &SyncClient, ark_session: &ArkSession, user_id: UserId, name: &str) {
    client
        .register(
            ark_session,
            user_id,
            name.into(),
            password(),
            None,
            testing::device_info(),
        )
        .await
        .unwrap();
}

fn password() -> &'static str {
    std::str::from_utf8(testing::PASSWORD).unwrap()
}

fn other(devices: &[Device], mine: keygo_core::DeviceId) -> keygo_core::DeviceId {
    devices.iter().find(|d| d.id != mine).unwrap().id
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn meta_reports_the_server(db: PgPool) {
    let h = harness(&db).await;

    let info = h.client.meta().await.unwrap();

    assert!(info.allow_signups);
    assert_eq!(info.public_url, "http://localhost/");
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn first_call_refreshes_and_rotates(db: PgPool) {
    let h = harness(&db).await;

    assert_eq!(h.client.devices().await.unwrap().len(), 2);

    assert_ne!(h.store.current_refresh_token().unwrap(), h.seed_token);
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn expired_access_token_refreshes_again(db: PgPool) {
    let h = harness(&db).await;
    h.client.devices().await.unwrap();
    let first = h.store.current_refresh_token().unwrap();

    h.clock.advance(601);
    h.client.devices().await.unwrap();

    assert_ne!(h.store.current_refresh_token().unwrap(), first);
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn revoked_session_signs_out(db: PgPool) {
    let h = harness(&db).await;
    let (status, _) = testing::post_with_token(
        &h.state,
        &h.prover,
        "/api/v1/auth/logout",
        &h.access_token,
        serde_json::Value::Null,
    )
    .await;
    assert!(status.is_success(), "{status}");

    assert_eq!(
        h.client.devices().await.unwrap_err(),
        SyncError::SignedOut {
            reason: Some(RevokeReason::Logout),
        },
    );
    assert_eq!(h.store.current_refresh_token(), None);
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn fresh_auth_required_then_step_up_then_retry(db: PgPool) {
    let h = harness(&db).await;
    sqlx::query("update sessions set auth_time = to_timestamp($1) where device_id = $2")
        .bind((SystemClock.now_secs() - 301) as f64)
        .bind(h.device_id.as_uuid())
        .execute(&db)
        .await
        .unwrap();

    let devices = h.client.devices().await.unwrap();
    let other = other(&devices, h.device_id);
    assert_eq!(
        h.client.delete_device(other).await.unwrap_err(),
        SyncError::FreshAuthRequired,
    );

    h.client.step_up(password()).await.unwrap();
    h.client.delete_device(other).await.unwrap();

    assert_eq!(h.client.devices().await.unwrap().len(), 1);
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn step_up_replaces_the_access_token_without_rotating(db: PgPool) {
    let h = harness(&db).await;
    h.client.devices().await.unwrap();
    let stored = h.store.current_refresh_token().unwrap();

    h.client.step_up(password()).await.unwrap();
    h.client.devices().await.unwrap();

    assert_eq!(h.store.current_refresh_token().unwrap(), stored);
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn wrong_step_up_password_is_invalid_credentials(db: PgPool) {
    let h = harness(&db).await;

    assert_eq!(
        h.client.step_up("wrong").await.unwrap_err(),
        SyncError::InvalidCredentials,
    );
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn empty_step_up_password_is_invalid_credentials(db: PgPool) {
    let h = harness(&db).await;

    assert_eq!(
        h.client.step_up("").await.unwrap_err(),
        SyncError::InvalidCredentials,
    );
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn client_logout_ends_the_session_on_the_server(db: PgPool) {
    let h = harness(&db).await;

    h.client.logout().await.unwrap();
    assert_eq!(h.store.current_refresh_token(), None);

    let (status, _) = testing::post_with_token(
        &h.state,
        &h.prover,
        "/api/v1/auth/logout",
        &h.access_token,
        serde_json::Value::Null,
    )
    .await;
    assert!(!status.is_success(), "{status}");
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn delete_account_steps_up_a_stale_session(db: PgPool) {
    let h = harness(&db).await;
    sqlx::query("update sessions set auth_time = to_timestamp($1) where device_id = $2")
        .bind((SystemClock.now_secs() - 301) as f64)
        .bind(h.device_id.as_uuid())
        .execute(&db)
        .await
        .unwrap();

    h.client.delete_account(password()).await.unwrap();

    assert_eq!(testing::count(&db, "users").await, 0);
    assert_eq!(h.store.current_refresh_token(), None);
    assert_eq!(
        h.client.devices().await.unwrap_err(),
        SyncError::SignedOut { reason: None },
    );
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn delete_account_with_a_wrong_password_keeps_the_account(db: PgPool) {
    let h = harness(&db).await;

    assert_eq!(
        h.client.delete_account("wrong").await.unwrap_err(),
        SyncError::InvalidCredentials,
    );

    assert_eq!(testing::count(&db, "users").await, 1);
    h.client.devices().await.unwrap();
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn deleted_account_cannot_sign_in_and_frees_the_username(db: PgPool) {
    let (client, _, state) = signed_out(&db);
    let (ark_session, user_id) = local_account();
    register(&client, &ark_session, user_id, "ada").await;

    client.delete_account(password()).await.unwrap();

    let error = client
        .login(
            &ark_session,
            "ada".into(),
            password(),
            testing::device_info(),
        )
        .await
        .unwrap_err();
    assert_eq!(error, SyncError::InvalidCredentials);

    let (newcomer, _) = client_of(&state);
    let (ark_session, user_id) = local_account();
    register(&newcomer, &ark_session, user_id, "ada").await;
}

const NEW_PASSWORD: &str = "a brand new password";

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn changed_password_signs_in_and_unlocks_the_same_vault(db: PgPool) {
    let (client, _, state) = signed_out(&db);
    let (ark_session, user_id) = local_account();
    register(&client, &ark_session, user_id, "ada").await;

    client
        .change_password(&ark_session, NEW_PASSWORD)
        .await
        .unwrap();

    let (fresh, _) = client_of(&state);
    let locked = ArkSession::new();
    assert_eq!(
        fresh
            .login(&locked, "ada".into(), password(), testing::device_info())
            .await
            .unwrap_err(),
        SyncError::InvalidCredentials,
    );
    let account = fresh
        .login(&locked, "ada".into(), NEW_PASSWORD, testing::device_info())
        .await
        .unwrap();
    assert_eq!(account.user_id, user_id);
    assert_eq!(
        locked.export_ark().unwrap(),
        ark_session.export_ark().unwrap()
    );
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn changing_the_password_signs_out_only_the_other_devices(db: PgPool) {
    let (client, _, state) = signed_out(&db);
    let (ark_session, user_id) = local_account();
    register(&client, &ark_session, user_id, "ada").await;
    let (other, other_store) = client_of(&state);
    other
        .login(
            &ArkSession::new(),
            "ada".into(),
            password(),
            testing::device_info(),
        )
        .await
        .unwrap();

    client
        .change_password(&ark_session, NEW_PASSWORD)
        .await
        .unwrap();

    client.devices().await.unwrap();
    assert_eq!(
        other.devices().await.unwrap_err(),
        SyncError::SignedOut {
            reason: Some(RevokeReason::PasswordChanged),
        },
    );
    assert_eq!(other_store.current_refresh_token(), None);
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn stale_session_steps_up_before_changing_the_password(db: PgPool) {
    let h = harness(&db).await;
    let ark_session = ArkSession::new();
    ark_session.create_account(password()).unwrap();
    sqlx::query("update sessions set auth_time = to_timestamp($1) where device_id = $2")
        .bind((SystemClock.now_secs() - 301) as f64)
        .bind(h.device_id.as_uuid())
        .execute(&db)
        .await
        .unwrap();

    assert_eq!(
        h.client
            .change_password(&ark_session, NEW_PASSWORD)
            .await
            .unwrap_err(),
        SyncError::FreshAuthRequired,
    );

    h.client.step_up(password()).await.unwrap();
    h.client
        .change_password(&ark_session, NEW_PASSWORD)
        .await
        .unwrap();
    assert_eq!(
        h.client.step_up(password()).await.unwrap_err(),
        SyncError::InvalidCredentials,
    );
    h.client.step_up(NEW_PASSWORD).await.unwrap();
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn locked_vault_keeps_the_password(db: PgPool) {
    let h = harness(&db).await;

    assert_eq!(
        h.client
            .change_password(&ArkSession::new(), NEW_PASSWORD)
            .await
            .unwrap_err(),
        SyncError::VaultLocked,
    );

    h.client.step_up(password()).await.unwrap();
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn register_signs_the_device_in(db: PgPool) {
    let (client, store, _) = signed_out(&db);
    let (ark_session, user_id) = local_account();

    let account = client
        .register(
            &ark_session,
            user_id,
            "Ada".into(),
            password(),
            None,
            testing::device_info(),
        )
        .await
        .unwrap();

    assert_eq!(account.user_id, user_id);
    assert_eq!(account.username.as_str(), "ada");
    assert!(store.current_refresh_token().is_some());
    let devices = client.devices().await.unwrap();
    assert_eq!(devices.len(), 1);
    assert_eq!(devices[0].id, account.device_id);
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn server_wrapped_ark_opens_after_sign_in(db: PgPool) {
    let (client, _, state) = signed_out(&db);
    let (ark_session, user_id) = local_account();
    register(&client, &ark_session, user_id, "ada").await;

    let (login, started) =
        testing::start_login(&db, &state.login_states, &state.opaque_state, "ada").await;
    let export_key = login
        .finish(testing::PASSWORD, started.credential_response)
        .unwrap()
        .export_key;
    let stored: Vec<u8> =
        sqlx::query_scalar("select wrapped_ark from key_bundles where user_id = $1")
            .bind(user_id.as_uuid())
            .fetch_one(&db)
            .await
            .unwrap();

    let opened = OpaqueKek::from_export_key(export_key.as_bytes(), user_id)
        .unwrap()
        .unwrap_key(
            &Sealed::<AccountRootKey>::from_bytes(&stored).unwrap(),
            &user_id,
        )
        .unwrap();

    assert_eq!(
        opened.as_bytes(),
        ark_session.export_ark().unwrap().as_slice()
    );
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn registering_while_signed_in_ends_the_old_session(db: PgPool) {
    let h = harness(&db).await;
    let (ark_session, user_id) = local_account();

    register(&h.client, &ark_session, user_id, "bob").await;

    let (status, _) = testing::post_with_token(
        &h.state,
        &h.prover,
        "/api/v1/auth/logout",
        &h.access_token,
        serde_json::Value::Null,
    )
    .await;
    assert!(!status.is_success(), "{status}");
    assert_ne!(h.store.current_refresh_token().unwrap(), h.seed_token);
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn registering_on_another_server_ends_the_old_session(db: PgPool) {
    let h = harness(&db).await;
    let other = AppState {
        public_url: Url::parse("http://other.localhost").unwrap(),
        ..h.state.clone()
    };
    let client = SyncClient::new(
        other.public_url.clone(),
        Arc::new(ServersTransport(vec![h.state.clone(), other])),
        Arc::new(FakeSigner::new()),
        h.store.clone(),
    )
    .unwrap();
    let (ark_session, user_id) = local_account();

    register(&client, &ark_session, user_id, "bob").await;

    let (status, _) = testing::post_with_token(
        &h.state,
        &h.prover,
        "/api/v1/auth/logout",
        &h.access_token,
        serde_json::Value::Null,
    )
    .await;
    assert!(
        !status.is_success(),
        "the first server's session is revoked: {status}"
    );
    assert_eq!(
        h.store.current().unwrap().server.as_str(),
        "http://other.localhost/"
    );
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn refused_save_does_not_trip_reuse_detection(db: PgPool) {
    let h = harness(&db).await;
    h.store.fail_saves();

    h.client.devices().await.unwrap();
    h.clock.advance(601);
    h.client.devices().await.unwrap();

    assert_eq!(h.store.current_refresh_token().unwrap(), h.seed_token);
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn login_on_a_fresh_install_unlocks_the_vault(db: PgPool) {
    let (client, _, state) = signed_out(&db);
    let (ark_session, user_id) = local_account();
    register(&client, &ark_session, user_id, "ada").await;

    let (fresh, store) = client_of(&state);
    let locked = ArkSession::new();
    let account = fresh
        .login(&locked, "ada".into(), password(), testing::device_info())
        .await
        .unwrap();

    assert_eq!(account.user_id, user_id);
    assert_eq!(
        locked.export_ark().unwrap(),
        ark_session.export_ark().unwrap()
    );
    assert!(store.current_refresh_token().is_some());
    assert_eq!(fresh.devices().await.unwrap().len(), 2);
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn logging_in_again_reuses_the_device(db: PgPool) {
    let (client, _, _) = signed_out(&db);
    let (ark_session, user_id) = local_account();
    register(&client, &ark_session, user_id, "ada").await;
    let registered = client.devices().await.unwrap()[0].id;

    let account = client
        .login(
            &ark_session,
            "ada".into(),
            password(),
            testing::device_info(),
        )
        .await
        .unwrap();

    assert_eq!(account.device_id, registered);
    assert_eq!(device_count(&db, user_id).await, 1);
    client.devices().await.unwrap();
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn login_into_another_vault_leaves_nothing_behind(db: PgPool) {
    let (client, _, state) = signed_out(&db);
    let (ark_session, user_id) = local_account();
    register(&client, &ark_session, user_id, "ada").await;

    let (other, store) = client_of(&state);
    let (other_ark, _) = local_account();
    let error = other
        .login(&other_ark, "ada".into(), password(), testing::device_info())
        .await
        .unwrap_err();

    assert_eq!(error, SyncError::AccountMismatch);
    assert_eq!(store.current_refresh_token(), None);
    assert_eq!(
        device_count(&db, user_id).await,
        1,
        "the new device is deleted"
    );
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn failed_login_keeps_the_previous_session(db: PgPool) {
    let h = harness(&db).await;
    h.client.devices().await.unwrap();
    let before = h.store.current_refresh_token().unwrap();

    let error = h
        .client
        .login(
            &ArkSession::new(),
            "ada".into(),
            "wrong",
            testing::device_info(),
        )
        .await
        .unwrap_err();

    assert_eq!(error, SyncError::InvalidCredentials);
    assert_eq!(h.store.current_refresh_token().unwrap(), before);
    h.client.devices().await.unwrap();
}

#[sqlx::test(migrations = "../keygo-server/migrations")]
async fn unknown_username_is_invalid_credentials(db: PgPool) {
    let (client, _, _) = signed_out(&db);

    let error = client
        .login(
            &ArkSession::new(),
            "nobody".into(),
            password(),
            testing::device_info(),
        )
        .await
        .unwrap_err();

    assert_eq!(error, SyncError::InvalidCredentials);
}
