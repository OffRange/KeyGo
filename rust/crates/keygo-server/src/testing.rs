use crate::api::{AppState, router};
use crate::cache::{LoginStates, StepUpStates};
use crate::db::sessions::SessionState;
use crate::db::{devices, invites, sessions, users};
use crate::domain::{
    AccessTokenKey, DeviceClaim, DeviceId, DeviceInfo, FRESH_AUTH_WINDOW, InviteHash, InvitePepper,
    KeyBundle, SessionId, TokenIssuer, UserId, Username, unix_now,
};
use crate::service::login::{self, FinishLogin, StartLogin};
use crate::service::registration::{self, FinishRegistration, Signup, StartRegistration};
use crate::service::session::{self, Issued};
use crate::service::{account, handshake, invite};
use axum::body::Body;
use axum::http::header::AUTHORIZATION;
use axum::http::{HeaderMap, Method, Request, StatusCode};
use http_body_util::BodyExt;
use keygo_core::{AccountRootKey, Sealed};
use keygo_dpop::DpopVerifier;
use keygo_dpop::testing::TestSigner;
use keygo_dpop::{DpopProver, Htm, ProofRequest};
use keygo_opaque::RegistrationUpload;
use keygo_opaque::client::{ClientLogin, ClientRegistration};
use keygo_opaque::server::ServerSetup;
use serde_json::{Value, json};
use sqlx::{AssertSqlSafe, PgPool};
use std::sync::Arc;
use std::time::Duration;
use tokio::task::JoinHandle;
use tower::ServiceExt;

pub const PASSWORD: &[u8] = b"correct horse battery staple";
pub const JKT: [u8; 32] = [7; 32];
pub const ISS: &str = "http://localhost";
/// A well-formed wrapped ARK: nonce ‖ 32 B key ‖ tag. Only its length means anything to the server.
pub const WRAPPED_ARK: [u8; 60] = [7; 60];
pub const NEW_PASSWORD: &[u8] = b"a brand new password";
pub const NEW_WRAPPED_ARK: [u8; 60] = [9; 60];

pub fn token_issuer() -> TokenIssuer {
    TokenIssuer::new(AccessTokenKey::new(&[0; 32]), ISS)
}

pub fn username(raw: &str) -> Username {
    Username::parse(raw).unwrap()
}
pub fn device_json() -> Value {
    json!({ "name": "Pixel 9", "platform": "android", "app_version": "2.3.0" })
}
pub fn device_info() -> DeviceInfo {
    serde_json::from_value(device_json()).unwrap()
}
pub fn device_claim(id: Option<DeviceId>) -> DeviceClaim {
    DeviceClaim {
        id,
        info: device_info(),
    }
}

pub fn key_bundle_json() -> Value {
    json!({ "wrapped_ark": Sealed::<AccountRootKey>::from_bytes(&WRAPPED_ARK).unwrap() })
}
pub fn key_bundle() -> KeyBundle {
    serde_json::from_value(key_bundle_json()).unwrap()
}

pub async fn register(db: &PgPool, setup: &ServerSetup, name: &str) -> UserId {
    let user_id = UserId::random();
    let (client, registration_request) = ClientRegistration::start(PASSWORD).unwrap();

    let input = StartRegistration {
        username: username(name),
        user_id,
        invite: None,
        registration_request,
    };
    let started = registration::start(db, setup, &Signup::Open, input)
        .await
        .unwrap();

    let finish = client
        .finish(PASSWORD, started.registration_response)
        .unwrap();
    let input = FinishRegistration {
        registration_id: started.registration_id,
        registration_upload: finish.upload,
        device_info: device_info(),
        jkt: JKT,
        key_bundle: key_bundle(),
    };
    registration::finish(db, &token_issuer(), input)
        .await
        .unwrap();

    user_id
}
pub async fn insert_device(db: &PgPool) -> (UserId, DeviceId) {
    let user_id = UserId::random();
    let device_id = DeviceId::random();
    let mut conn = db.acquire().await.unwrap();
    users::insert(&mut conn, user_id, &username("ada"))
        .await
        .unwrap();
    devices::insert(&mut conn, device_id, user_id, &device_info())
        .await
        .unwrap();
    (user_id, device_id)
}
pub async fn add_device(db: &PgPool, user_id: UserId) -> DeviceId {
    let device_id = DeviceId::random();
    let mut conn = db.acquire().await.unwrap();
    devices::insert(&mut conn, device_id, user_id, &device_info())
        .await
        .unwrap();
    device_id
}
pub async fn add_session(db: &PgPool, user_id: UserId) -> SessionId {
    let device_id = add_device(db, user_id).await;
    open_session(db, device_id).await
}
pub fn password_upload(
    setup: &ServerSetup,
    user_id: UserId,
    password: &[u8],
) -> RegistrationUpload {
    let (client, request) = ClientRegistration::start(password).unwrap();
    let response = account::start_password_change(setup, user_id, request).unwrap();
    client.finish(password, response).unwrap().upload
}
/// Registers `PASSWORD` again: a new record is enough, the server cannot tell the passwords apart.
pub async fn change_password(
    db: &PgPool,
    setup: &ServerSetup,
    user_id: UserId,
    session_id: SessionId,
) {
    let upload = password_upload(setup, user_id, PASSWORD);
    let wrapped_ark = Sealed::from_bytes(&WRAPPED_ARK).unwrap();
    account::finish_password_change(db, user_id, session_id, upload, wrapped_ark)
        .await
        .unwrap();
}
pub async fn session_state(db: &PgPool, session_id: SessionId) -> SessionState {
    let mut conn = db.acquire().await.unwrap();
    sessions::state(&mut conn, session_id).await.unwrap()
}
/// Waits until some query is stuck on a row lock, then checks `task` is the one still waiting.
pub async fn assert_waits_on_a_lock<T>(db: &PgPool, task: &JoinHandle<T>) {
    for _ in 0..500 {
        let waiting: bool =
            sqlx::query_scalar("select exists(select 1 from pg_locks where not granted)")
                .fetch_one(db)
                .await
                .unwrap();
        if waiting {
            assert!(!task.is_finished());
            return;
        }
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
    panic!("nothing waited on a lock");
}
/// The same session, as if it signed in just outside the fresh-auth window.
pub fn stale_token(issued: &Issued, prover: &DpopProver<TestSigner>) -> String {
    let issuer = token_issuer();
    let claims = issuer.verify(issued.access_token.expose()).unwrap();
    let auth_time = unix_now() - FRESH_AUTH_WINDOW.as_secs() - 1;
    issuer
        .issue(
            claims.user_id(),
            claims.session_id(),
            auth_time,
            prover.jkt(),
        )
        .expose()
        .to_owned()
}
pub async fn insert_session(db: &PgPool) -> (DeviceId, SessionId) {
    let (_, device_id) = insert_device(db).await;
    (device_id, open_session(db, device_id).await)
}
pub async fn open_session(db: &PgPool, device_id: DeviceId) -> SessionId {
    let session_id = SessionId::random();
    let mut conn = db.acquire().await.unwrap();
    sessions::insert(
        &mut conn,
        session_id,
        device_id,
        &JKT,
        0,
        Duration::from_hours(24),
    )
    .await
    .unwrap();
    session_id
}
pub async fn issue_session(
    db: &PgPool,
    user_id: UserId,
    device_id: DeviceId,
    jkt: &[u8; 32],
) -> Issued {
    let mut tx = db.begin().await.unwrap();
    let issued = session::issue(&mut tx, &token_issuer(), user_id, device_id, jkt)
        .await
        .unwrap();
    tx.commit().await.unwrap();
    issued
}
/// A registered user signed in on a device bound to the prover's key.
pub async fn signed_in(db: &PgPool, prover: &DpopProver<TestSigner>) -> (AppState, Issued) {
    let setup = ServerSetup::generate();
    let user_id = register(db, &setup, "ada").await;
    let device_id = DeviceId::random();
    let mut conn = db.acquire().await.unwrap();
    devices::insert(&mut conn, device_id, user_id, &device_info())
        .await
        .unwrap();
    let issued = issue_session(db, user_id, device_id, prover.jkt()).await;
    (app_state(db, &setup), issued)
}
pub async fn start_login(
    db: &PgPool,
    login_states: &LoginStates,
    setup: &ServerSetup,
    name: &str,
) -> (ClientLogin, handshake::Started) {
    let (client, credential_request) = ClientLogin::start(PASSWORD).unwrap();
    let input = StartLogin {
        username: username(name),
        credential_request,
    };
    (
        client,
        login::start(db, login_states, setup, input).await.unwrap(),
    )
}
pub fn finish_login(
    client: ClientLogin,
    started: handshake::Started,
    device_id: Option<DeviceId>,
) -> FinishLogin {
    let finish = client
        .finish(PASSWORD, started.credential_response)
        .unwrap();
    FinishLogin {
        login_id: started.login_id,
        credential_finalization: finish.finalization,
        device: device_claim(device_id),
        binding: finish.session_key.dpop_binding(&JKT),
        jkt: JKT,
    }
}

pub fn invite_hash(prefix: &[u8]) -> InviteHash {
    let mut hash = [0; 32];
    hash[..prefix.len()].copy_from_slice(prefix);
    hash.into()
}
pub async fn insert_invite(db: &PgPool, hash: InviteHash) {
    let mut conn = db.acquire().await.unwrap();
    invites::insert(&mut conn, &hash, Duration::from_hours(24))
        .await
        .unwrap();
}

const INVITE_PEPPER: [u8; 32] = [1; 32];

pub fn invite_only() -> Signup {
    Signup::InviteOnly(Arc::new(InvitePepper::new(&INVITE_PEPPER)))
}
pub async fn create_invite(db: &PgPool) -> String {
    let pepper = InvitePepper::new(&INVITE_PEPPER);
    let created = invite::create(db, &pepper, Duration::from_hours(24))
        .await
        .unwrap();
    created.code.to_string()
}

pub async fn count(db: &PgPool, table: &str) -> i64 {
    sqlx::query_scalar(AssertSqlSafe(format!("select count(*) from {table}")))
        .fetch_one(db)
        .await
        .unwrap()
}
pub async fn expire(db: &PgPool, table: &str) {
    sqlx::query(AssertSqlSafe(format!(
        "update {table} set expires_at = now() - interval '1 second'"
    )))
    .execute(db)
    .await
    .unwrap();
}
pub async fn expires_in_secs(db: &PgPool, table: &str) -> f64 {
    sqlx::query_scalar(AssertSqlSafe(format!(
        "select extract(epoch from max(expires_at) - now())::float8 from {table}"
    )))
    .fetch_one(db)
    .await
    .unwrap()
}

pub fn assert_expires_after(remaining: f64, ttl: Duration) {
    assert!(
        (ttl.as_secs_f64() - 5.0..=ttl.as_secs_f64()).contains(&remaining),
        "{remaining}"
    );
}

/// Requests that must see each other's login states share one `AppState` through `post_to`.
pub fn app_state(db: &PgPool, setup: &ServerSetup) -> AppState {
    AppState {
        public_url: url::Url::parse(ISS).unwrap(),
        signup: Signup::Open,
        opaque_state: setup.clone(),
        db: db.clone(),
        login_states: LoginStates::new(),
        step_up_states: StepUpStates::new(),
        dpop_verifier: Arc::new(DpopVerifier::new()),
        token_issuer: Arc::new(token_issuer()),
    }
}
pub async fn post(db: &PgPool, setup: &ServerSetup, uri: &str, body: Value) -> (StatusCode, Value) {
    post_to(app_state(db, setup), uri, body).await
}
pub async fn post_to(state: AppState, uri: &str, body: Value) -> (StatusCode, Value) {
    let (status, _, body) = send(&state, json_post(uri, &body)).await;
    (status, body)
}

pub fn prover() -> DpopProver<TestSigner> {
    DpopProver::new(TestSigner::new())
}

/// Sends the request `build` makes and, on a nonce challenge, once more with the nonce, the way a
/// real client would.
pub async fn send_with_nonce(
    state: &AppState,
    build: impl Fn(Option<&str>) -> Request<Body>,
) -> (StatusCode, Value) {
    let (status, headers, body) = send(state, build(None)).await;
    if body["code"] != "use_dpop_nonce" {
        return (status, body);
    }

    let nonce = headers["dpop-nonce"].to_str().unwrap();
    let (status, _, body) = send(state, build(Some(nonce))).await;
    (status, body)
}
pub async fn post_with_proof(
    state: &AppState,
    prover: &DpopProver<TestSigner>,
    uri: &str,
    body: Value,
) -> (StatusCode, Value) {
    send_with_nonce(state, |nonce| proof_post(state, prover, uri, &body, nonce)).await
}
/// Posts as the session behind `access_token`.
pub async fn post_with_token(
    state: &AppState,
    prover: &DpopProver<TestSigner>,
    uri: &str,
    access_token: &str,
    body: Value,
) -> (StatusCode, Value) {
    send_with_nonce(state, |nonce| {
        let request = json_post(uri, &body);
        with_proof(state, prover, request, Some(access_token), nonce)
    })
    .await
}
pub fn proof_post(
    state: &AppState,
    prover: &DpopProver<TestSigner>,
    uri: &str,
    body: &Value,
    nonce: Option<&str>,
) -> Request<Body> {
    with_proof(state, prover, json_post(uri, body), None, nonce)
}
/// Deletes as the session behind `access_token`.
pub async fn delete_with_token(
    state: &AppState,
    prover: &DpopProver<TestSigner>,
    uri: &str,
    access_token: &str,
) -> (StatusCode, Value) {
    send_with_nonce(state, |nonce| {
        let request = Request::delete(uri).body(Body::empty()).unwrap();
        with_proof(state, prover, request, Some(access_token), nonce)
    })
    .await
}
/// Signs a proof for the `request` it is given and attaches it, with the access token it is bound
/// to when one is given.
pub fn with_proof(
    state: &AppState,
    prover: &DpopProver<TestSigner>,
    mut request: Request<Body>,
    access_token: Option<&str>,
    nonce: Option<&str>,
) -> Request<Body> {
    let htu = state.public_url.join(request.uri().path()).unwrap();
    let proof = prover
        .proof(&ProofRequest {
            htm: htm(request.method()),
            htu: htu.as_str(),
            access_token,
            nonce,
        })
        .unwrap();
    let headers = request.headers_mut();
    headers.insert("dpop", proof.parse().unwrap());
    if let Some(access_token) = access_token {
        headers.insert(
            AUTHORIZATION,
            format!("DPoP {access_token}").parse().unwrap(),
        );
    }
    request
}

fn htm(method: &Method) -> Htm {
    match *method {
        Method::GET => Htm::Get,
        Method::POST => Htm::Post,
        Method::DELETE => Htm::Delete,
        ref other => panic!("no DPoP htm for {other}"),
    }
}

/// Signs one proof carrying the verifier's nonce and builds identical requests around it, the way
/// an attacker replays a captured request. Fetching the nonce takes a challenge, which keeps state.
pub async fn replayable_post(
    state: &AppState,
    prover: &DpopProver<TestSigner>,
    uri: &str,
    body: &Value,
) -> impl Fn() -> Request<Body> + use<> {
    let (_, headers, challenge) = send(state, proof_post(state, prover, uri, body, None)).await;
    assert_eq!(challenge["code"], "use_dpop_nonce");
    let nonce = headers["dpop-nonce"].to_str().unwrap();
    let proof = proof_post(state, prover, uri, body, Some(nonce)).headers()["dpop"].clone();
    let (uri, body) = (uri.to_owned(), body.clone());

    move || {
        let mut request = json_post(&uri, &body);
        request.headers_mut().insert("dpop", proof.clone());
        request
    }
}

pub async fn send(state: &AppState, request: Request<Body>) -> (StatusCode, HeaderMap, Value) {
    let response = router(state.clone()).oneshot(request).await.unwrap();
    let status = response.status();
    let headers = response.headers().clone();
    let body = response.into_body().collect().await.unwrap().to_bytes();
    // Responses without content have an empty body, which is not JSON.
    let body = if body.is_empty() {
        Value::Null
    } else {
        serde_json::from_slice(&body).unwrap()
    };
    (status, headers, body)
}
fn json_post(uri: &str, body: &Value) -> Request<Body> {
    Request::post(uri)
        .header("content-type", "application/json")
        .body(Body::from(body.to_string()))
        .unwrap()
}
