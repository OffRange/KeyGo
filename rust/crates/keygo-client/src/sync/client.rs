use super::error::{SyncError, SyncResult};
use super::pipeline::store_failure;
use super::signer::SharedSigner;
use super::state::{AuthState, Clock, SystemClock};
use super::tokens::{SessionOwner, TokenStore};
use super::transport::Transport;
use crate::ark_session::{ArkSession, ArkSessionError};
use keygo_api::Endpoint;
use keygo_api::account::{PasswordFinishRequest, PasswordStartRequest};
use keygo_api::auth::{Session, login, register, step_up};
use keygo_api::domain::{Device, DeviceClaim, DeviceInfo, KeyBundle, Username};
use keygo_api::endpoints::{
    DeleteAccount, DeleteDevice, ListDevices, LoginFinish, LoginStart, Logout, Meta,
    PasswordFinish, PasswordStart, RegisterFinish, RegisterStart, StepUpFinish, StepUpStart,
};
use keygo_api::meta::ServerInfo;
use keygo_core::{AccountRootKey, CryptoError, DeviceId, Sealed, UserId};
use keygo_dpop::DpopProver;
use keygo_opaque::client::{ClientLogin, ClientRegistration};
use keygo_opaque::{ExportKey, OpaqueError};
use std::fmt::Debug;
use std::sync::Arc;
use tokio::sync::Mutex;
use url::Url;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Account {
    pub user_id: UserId,
    pub username: Username,
    pub device_id: DeviceId,
}

pub struct SyncClient {
    pub(super) base_url: Url,
    pub(super) transport: Arc<dyn Transport>,
    pub(super) prover: DpopProver<SharedSigner>,
    /// Kept beside `prover` to build a client for the server of a session this one replaces.
    signer: SharedSigner,
    pub(super) tokens: Arc<dyn TokenStore>,
    pub(super) clock: Arc<dyn Clock>,
    pub(super) auth: Mutex<AuthState>,
    /// Not inside `auth`: a refresh holds that lock across the network and signs with the nonce.
    pub(super) nonce: std::sync::Mutex<Option<String>>,
}

fn check_base_url(url: &Url) -> SyncResult<()> {
    let is_origin = matches!(url.scheme(), "http" | "https")
        && url.has_host()
        && url.path() == "/"
        && url.query().is_none()
        && url.fragment().is_none();
    if is_origin {
        return Ok(());
    }
    Err(SyncError::InvalidUrl {
        message: "the server url must be a plain http(s) origin".into(),
    })
}

impl SyncClient {
    pub fn new(
        base_url: Url,
        transport: Arc<dyn Transport>,
        signer: SharedSigner,
        tokens: Arc<dyn TokenStore>,
    ) -> SyncResult<Self> {
        check_base_url(&base_url)?;
        Ok(Self {
            base_url,
            transport,
            prover: DpopProver::new(signer.clone()),
            signer,
            tokens,
            clock: Arc::new(SystemClock),
            auth: Mutex::new(AuthState::default()),
            nonce: std::sync::Mutex::default(),
        })
    }

    #[cfg(any(test, feature = "test-support"))]
    pub fn with_clock(mut self, clock: Arc<dyn Clock>) -> Self {
        self.clock = clock;
        self
    }

    pub async fn meta(&self) -> SyncResult<ServerInfo> {
        self.call(&Meta, &()).await
    }

    pub async fn devices(&self) -> SyncResult<Vec<Device>> {
        Ok(self.call(&ListDevices, &()).await?.devices)
    }

    pub async fn delete_device(&self, id: DeviceId) -> SyncResult<()> {
        self.call(&DeleteDevice { id }, &()).await
    }

    /// Proves the password again for a fresh access token. The refresh token is kept.
    pub async fn step_up(&self, password: &str) -> SyncResult<()> {
        let (login, credential_request) =
            ClientLogin::start(password.as_bytes()).map_err(opaque_failure)?;
        let started = self
            .call(&StepUpStart, &step_up::StartRequest { credential_request })
            .await?;
        let finish = login
            .finish(password.as_bytes(), started.credential_response)
            .map_err(opaque_failure)?;
        let dpop_binding = finish.session_key.dpop_binding(self.prover.jkt());

        let sent_at = self.clock.now_secs();
        let response = self
            .call(
                &StepUpFinish,
                &step_up::FinishRequest {
                    login_id: started.login_id,
                    credential_finalization: finish.finalization,
                    dpop_binding,
                },
            )
            .await?;

        self.auth
            .lock()
            .await
            .replace_access(response.access, sent_at);
        Ok(())
    }

    /// Replaces the account's password and its server-wrapped ARK; the server signs out every
    /// other device. Needs a fresh sign-in (see [`Self::step_up`]). The local copy of the ARK is
    /// the caller's to rewrap.
    pub async fn change_password(
        &self,
        ark_session: &ArkSession,
        new_password: &str,
    ) -> SyncResult<()> {
        if !ark_session.is_active() {
            return Err(SyncError::VaultLocked);
        }
        let user_id = self.stored_session().await?.user_id;
        let (client, registration_request) =
            ClientRegistration::start(new_password.as_bytes()).map_err(opaque_failure)?;

        let started = self
            .call(
                &PasswordStart,
                &PasswordStartRequest {
                    registration_request,
                },
            )
            .await?;
        let finish = client
            .finish(new_password.as_bytes(), started.registration_response)
            .map_err(|error| SyncError::invalid_response(error.to_string()))?;
        let wrapped_ark = wrap_for_server(ark_session, &finish.export_key, user_id)?;

        self.call(
            &PasswordFinish,
            &PasswordFinishRequest {
                registration_upload: finish.upload,
                wrapped_ark,
            },
        )
        .await
    }

    /// Creates an account holding a server-wrapped copy of `ark_session`'s ARK, and signs in.
    ///
    /// `user_id` must be the local account's id: the wrapped ARK is bound to it, and `ark_session`
    /// holds no id to check it against. The previous session is logged out only once the new one
    /// exists.
    pub async fn register(
        &self,
        ark_session: &ArkSession,
        user_id: UserId,
        username: String,
        password: &str,
        invite: Option<String>,
        device: DeviceInfo,
    ) -> SyncResult<Account> {
        if !ark_session.is_active() {
            return Err(SyncError::VaultLocked);
        }
        let (client, registration_request) =
            ClientRegistration::start(password.as_bytes()).map_err(opaque_failure)?;

        let started = self
            .call(
                &RegisterStart,
                &register::StartRequest {
                    username,
                    user_id,
                    invite,
                    registration_request,
                },
            )
            .await?;
        let finish = client
            .finish(password.as_bytes(), started.registration_response)
            .map_err(|error| SyncError::invalid_response(error.to_string()))?;

        let key_bundle = KeyBundle {
            wrapped_ark: wrap_for_server(ark_session, &finish.export_key, user_id)?,
        };

        let sent_at = self.clock.now_secs();
        let response = self
            .call(
                &RegisterFinish,
                &register::FinishRequest {
                    registration_id: started.registration_id,
                    registration_upload: finish.upload,
                    key_bundle,
                    device,
                },
            )
            .await?;

        let account = Account {
            user_id,
            username: response.username,
            device_id: response.session.device_id,
        };
        self.replace_session(response.session, &account, sent_at, None)
            .await;
        Ok(account)
    }

    /// Signs in and unlocks `ark_session` with the server's copy of the ARK. An `ark_session` that
    /// is already unlocked must hold that same ARK, or the login fails with
    /// [`SyncError::AccountMismatch`].
    ///
    /// Claims the device this client last signed in as, so a re-login replaces its session instead
    /// of adding a device.
    pub async fn login(
        &self,
        ark_session: &ArkSession,
        username: String,
        password: &str,
        device: DeviceInfo,
    ) -> SyncResult<Account> {
        let (client, credential_request) =
            ClientLogin::start(password.as_bytes()).map_err(opaque_failure)?;
        let claimed = self.current_device().await;
        let started = self
            .call(
                &LoginStart,
                &login::StartRequest {
                    username,
                    credential_request,
                },
            )
            .await?;
        let finish = client
            .finish(password.as_bytes(), started.credential_response)
            .map_err(opaque_failure)?;
        let dpop_binding = finish.session_key.dpop_binding(self.prover.jkt());

        let sent_at = self.clock.now_secs();
        let response = self
            .call(
                &LoginFinish,
                &login::FinishRequest {
                    login_id: started.login_id,
                    credential_finalization: finish.finalization,
                    device: DeviceClaim {
                        id: claimed,
                        info: device,
                    },
                    dpop_binding,
                },
            )
            .await?;

        let unlocked = ark_session.unlock_with_server(
            &finish.export_key,
            &response.key_bundle.wrapped_ark,
            response.user_id,
        );
        if let Err(error) = unlocked {
            self.discard(&response.session, claimed).await;
            return Err(unlock_failure(error));
        }

        let account = Account {
            user_id: response.user_id,
            username: response.username,
            device_id: response.session.device_id,
        };
        self.replace_session(response.session, &account, sent_at, claimed)
            .await;
        Ok(account)
    }

    async fn current_device(&self) -> Option<DeviceId> {
        let state = self.auth.lock().await;
        if let Some(unsaved) = &state.unsaved {
            return Some(unsaved.device_id);
        }
        // An unreadable store only costs the reattach: the server makes a new device instead.
        self.load_session()
            .await
            .ok()
            .flatten()
            .map(|s| s.device_id)
    }

    async fn replace_session(
        &self,
        session: Session,
        account: &Account,
        sent_at: u64,
        claimed: Option<DeviceId>,
    ) {
        // The server already revoked a reattached device's old session.
        if !is_reattached(&session, claimed) {
            self.end_previous_session().await;
        }
        self.adopt_session(session, SessionOwner::from(account), sent_at)
            .await;
    }

    /// Logs out the session this client's new one replaces, on the server that issued it. A
    /// session of another server is never sent here, so it goes through a client for its own
    /// origin first; this client's logout then ends whatever it still holds itself. Best effort:
    /// the new session is live on the server either way.
    async fn end_previous_session(&self) {
        let stored = self.tokens.load().await.ok().flatten();
        if let Some(stored) = stored.filter(|stored| stored.server != self.base_url)
            && let Ok(issuer) = self.for_server(stored.server)
        {
            let _ = issuer.logout().await;
        }
        let _ = self.logout().await;
    }

    /// A client for another origin that shares this one's transport, key, token store and clock.
    fn for_server(&self, base_url: Url) -> SyncResult<Self> {
        let mut client = Self::new(
            base_url,
            self.transport.clone(),
            self.signer.clone(),
            self.tokens.clone(),
        )?;
        client.clock = self.clock.clone();
        Ok(client)
    }

    /// Ends a session this client will not keep, signing with that session's own token. Best
    /// effort: one left behind expires unused.
    async fn discard(&self, session: &Session, claimed: Option<DeviceId>) {
        let token = Some(session.access.access_token.expose());
        let _ = if is_reattached(session, claimed) {
            // The device was this client's before the login, so it stays.
            self.send_signed(Logout::METHOD, &Logout.path(), token, None)
                .await
        } else {
            // The device exists only for this login. Deleting it ends its session too.
            let endpoint = DeleteDevice {
                id: session.device_id,
            };
            self.send_signed(DeleteDevice::METHOD, &endpoint.path(), token, None)
                .await
        };
    }

    /// Always ends the session locally and returns the server's result. If the server was not told
    /// and the token is still on disk, the store error is returned instead.
    pub async fn logout(&self) -> SyncResult<()> {
        let sent = self.call(&Logout, &()).await;
        let mut state = self.auth.lock().await;
        let cleared = self.end_session(&mut state).await;
        match (sent, cleared) {
            (Err(_), Err(error)) => Err(store_failure(error)),
            (sent, _) => sent,
        }
    }

    /// Permanently deletes the account and all its server data; the local vault is kept.
    /// **This cannot be undone: the account can never be signed in to again, and its server
    /// data is lost and can _not_ be recovered.**
    /// Always proves `password` first (see [`Self::step_up`]), even on a fresh session: typing
    /// it is the confirmation. Ends the local session on success.
    pub async fn delete_account(&self, password: &str) -> SyncResult<()> {
        self.step_up(password).await?;
        self.call(&DeleteAccount, &()).await?;
        let mut state = self.auth.lock().await;
        // Best effort: the token is dead on the server, so one the store keeps is only rejected.
        let _ = self.end_session(&mut state).await;
        Ok(())
    }
}

fn is_reattached(session: &Session, claimed: Option<DeviceId>) -> bool {
    claimed == Some(session.device_id)
}

fn wrap_for_server(
    ark_session: &ArkSession,
    export_key: &ExportKey,
    user_id: UserId,
) -> SyncResult<Sealed<AccountRootKey>> {
    ark_session
        .wrap_for_server(export_key, user_id)
        .map_err(|error| match error {
            ArkSessionError::Locked => SyncError::VaultLocked,
            other => internal_failure(other),
        })
}

fn internal_failure(error: impl std::fmt::Display) -> SyncError {
    SyncError::Internal {
        message: error.to_string(),
    }
}

/// OPAQUE already proved the password, so a key bundle that does not open is the server's fault.
fn unlock_failure(error: ArkSessionError) -> SyncError {
    match error {
        ArkSessionError::AccountMismatch => SyncError::AccountMismatch,
        ArkSessionError::KeyWrap(
            error @ (CryptoError::KeyUnwrapFailed | CryptoError::DecryptionFailed),
        ) => SyncError::invalid_response(format!("the server's key bundle: {error}")),
        other => internal_failure(other),
    }
}

fn opaque_failure(error: OpaqueError) -> SyncError {
    match error {
        OpaqueError::InvalidLogin | OpaqueError::EmptyPassword => SyncError::InvalidCredentials,
        other => internal_failure(other),
    }
}

#[cfg(test)]
mod tests {
    use super::super::error::SyncError;
    use super::super::testing::{error_body, fake_client, header};
    use super::super::tokens::StoredSession;
    use super::super::transport::{HttpRequest, NetworkError};
    use serde_json::json;

    const INFO: &str = r#"{"version":"1","public_url":"https://kg.example","allow_signups":true}"#;

    #[tokio::test]
    async fn none_auth_sends_no_proof_or_token() {
        let (client, transport) = fake_client();
        transport.push(200, &[], INFO.as_bytes());

        client.meta().await.unwrap();

        let requests = transport.requests();
        assert_eq!(requests.len(), 1);
        assert_eq!(header(&requests[0], "dpop"), None);
        assert_eq!(header(&requests[0], "authorization"), None);
        assert_eq!(requests[0].method, keygo_api::Method::Get);
        assert_eq!(requests[0].url, "https://kg.example/api/v1/meta");
    }

    #[tokio::test]
    async fn unit_request_has_no_body_or_content_type() {
        let (client, transport) = fake_client();
        transport.push(200, &[], INFO.as_bytes());

        client.meta().await.unwrap();

        let request = &transport.requests()[0];
        assert!(request.body.is_empty());
        assert_eq!(header(request, "content-type"), None);
    }

    #[tokio::test]
    async fn error_codes_map_to_sync_errors() {
        for (code, expected) in [
            ("invalid_credentials", SyncError::InvalidCredentials),
            ("invalid_username", SyncError::InvalidUsername),
            ("username_taken", SyncError::UsernameTaken),
            ("invite_required", SyncError::InviteRequired),
            ("invite_invalid", SyncError::InviteInvalid),
            ("fresh_auth_required", SyncError::FreshAuthRequired),
            ("rate_limited", SyncError::RateLimited),
        ] {
            let (client, transport) = fake_client();
            transport.push(400, &[], &error_body(code));

            assert_eq!(client.meta().await.unwrap_err(), expected, "{code}");
        }
    }

    #[tokio::test]
    async fn rate_limited_is_not_retried() {
        let (client, transport) = fake_client();
        transport.push(
            429,
            &[],
            br#"{"code":"rate_limited","message":"slow down"}"#,
        );

        assert_eq!(client.meta().await.unwrap_err(), SyncError::RateLimited);
        assert_eq!(transport.requests().len(), 1);
    }

    #[tokio::test]
    async fn unknown_code_is_a_server_error() {
        let (client, transport) = fake_client();
        transport.push(400, &[], br#"{"code":"brand_new","message":"m"}"#);

        assert_eq!(
            client.meta().await.unwrap_err(),
            SyncError::Server {
                code: "unknown".into(),
                message: "m".into(),
            },
        );
    }

    #[tokio::test]
    async fn html_200_is_an_invalid_response() {
        let (client, transport) = fake_client();
        transport.push(200, &[], b"<html>");

        assert!(matches!(
            client.meta().await.unwrap_err(),
            SyncError::InvalidResponse { .. },
        ));
    }

    #[tokio::test]
    async fn html_502_is_an_unexpected_status() {
        let (client, transport) = fake_client();
        transport.push(502, &[], b"<html>");

        assert!(matches!(
            client.meta().await.unwrap_err(),
            SyncError::UnexpectedStatus { status: 502, .. },
        ));
    }

    mod register {
        use super::super::super::testing::{FakeSigner, client_with_store, error_body, header};
        use super::super::super::tokens::StoredSession;
        use super::super::super::transport::HttpRequest;
        use super::super::SyncError;
        use super::{OLD_REFRESH, old_session_reply, paths, previous_session};
        use crate::ark_session::ArkSession;
        use base64::Engine;
        use base64::engine::general_purpose::URL_SAFE_NO_PAD;
        use keygo_api::domain::DeviceInfo;
        use keygo_core::{DeviceId, UserId};
        use keygo_opaque::server::{self, ServerSetup};
        use keygo_opaque::{OpaqueError, RegistrationRequest};
        use serde_json::{Value, json};
        use std::sync::Arc;

        const REGISTRATION_ID: &str = "BwcHBwcHBwcHBwcHBwcHBw";
        const REFRESH: &str = "kgr_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

        fn unlocked() -> (ArkSession, UserId) {
            let ark_session = ArkSession::new();
            let user_id = ark_session
                .create_account("local password")
                .unwrap()
                .user_id;
            (ark_session, user_id)
        }

        fn device() -> DeviceInfo {
            serde_json::from_value(json!({
                "name": "Pixel 9",
                "platform": "android",
                "app_version": "2.3.0",
            }))
            .unwrap()
        }

        fn body(request: &HttpRequest) -> Value {
            serde_json::from_slice(&request.body).unwrap()
        }

        /// What a real server answers to `register/start`.
        fn start_reply(request: &HttpRequest) -> Vec<u8> {
            let registration_request: RegistrationRequest =
                serde_json::from_value(body(request)["registration_request"].clone()).unwrap();
            let response =
                server::registration_start(&ServerSetup::generate(), registration_request, b"u")
                    .unwrap();
            serde_json::to_vec(&json!({
                "registration_id": REGISTRATION_ID,
                "registration_response": response,
                "expires_in": 300,
            }))
            .unwrap()
        }

        fn finish_reply() -> Vec<u8> {
            serde_json::to_vec(&json!({
                "username": "ada",
                "session": {
                    "device_id": "00000000-0000-0000-0000-000000000001",
                    "access_token": "a.b.c",
                    "access_expires_in": 600,
                    "refresh_token": REFRESH,
                    "refresh_expires_in": 86400,
                },
            }))
            .unwrap()
        }

        #[tokio::test]
        async fn registers_and_keeps_the_session() {
            let (client, transport, store) =
                client_with_store("https://kg.example", Arc::new(FakeSigner::new()));
            transport.push_with(200, start_reply);
            transport.push(200, &[], &finish_reply());
            let (ark_session, user_id) = unlocked();

            let account = client
                .register(&ark_session, user_id, "Ada".into(), "pw", None, device())
                .await
                .unwrap();

            assert_eq!(account.user_id, user_id);
            assert_eq!(account.username.as_str(), "ada");
            assert_eq!(store.current_refresh_token().as_deref(), Some(REFRESH));

            let stored = store.current().unwrap();
            assert_eq!(stored.server.as_str(), "https://kg.example/");
            assert_eq!(stored.user_id, user_id);
            assert_eq!(stored.username.as_str(), "ada");

            let requests = transport.requests();
            assert_eq!(requests.len(), 2, "a signed-out client sends no logout");
            assert_eq!(header(&requests[0], "dpop"), None);
            assert!(header(&requests[1], "dpop").is_some());

            let finish = body(&requests[1]);
            assert_eq!(finish["registration_id"], REGISTRATION_ID);
            let wrapped_ark = URL_SAFE_NO_PAD
                .decode(finish["key_bundle"]["wrapped_ark"].as_str().unwrap())
                .unwrap();
            assert_eq!(wrapped_ark.len(), 60);
        }

        #[tokio::test]
        async fn locked_vault_sends_nothing() {
            let (client, transport, _) =
                client_with_store("https://kg.example", Arc::new(FakeSigner::new()));

            let error = client
                .register(
                    &ArkSession::new(),
                    UserId::random(),
                    "ada".into(),
                    "pw",
                    None,
                    device(),
                )
                .await
                .unwrap_err();

            assert_eq!(error, SyncError::VaultLocked);
            assert!(transport.requests().is_empty());
        }

        #[tokio::test]
        async fn empty_password_sends_nothing() {
            let (client, transport, _) =
                client_with_store("https://kg.example", Arc::new(FakeSigner::new()));
            let (ark_session, user_id) = unlocked();

            let error = client
                .register(&ark_session, user_id, "ada".into(), "", None, device())
                .await
                .unwrap_err();

            assert_eq!(error, SyncError::InvalidCredentials);
            assert!(transport.requests().is_empty());
        }

        /// A server that echoes the blinded element would learn the OPRF output; the client
        /// refuses, and that is the server's fault, not a wrong password.
        #[tokio::test]
        async fn reflected_response_is_an_invalid_response() {
            let (client, transport, _) =
                client_with_store("https://kg.example", Arc::new(FakeSigner::new()));
            transport.push_with(200, |request| {
                let blinded = URL_SAFE_NO_PAD
                    .decode(body(request)["registration_request"].as_str().unwrap())
                    .unwrap();
                let reflected = [blinded, ServerSetup::generate().public_key()].concat();
                serde_json::to_vec(&json!({
                    "registration_id": REGISTRATION_ID,
                    "registration_response": URL_SAFE_NO_PAD.encode(reflected),
                    "expires_in": 300,
                }))
                .unwrap()
            });
            let (ark_session, user_id) = unlocked();

            let error = client
                .register(&ark_session, user_id, "ada".into(), "pw", None, device())
                .await
                .unwrap_err();

            assert_eq!(
                error,
                SyncError::invalid_response(OpaqueError::ReflectedValue.to_string()),
            );
            assert_eq!(transport.requests().len(), 1, "finish is never sent");
        }

        #[tokio::test]
        async fn failed_register_keeps_the_previous_session() {
            let (client, transport, store) =
                client_with_store("https://kg.example", Arc::new(FakeSigner::new()));
            store.seed(previous_session());
            transport.push(409, &[], &error_body("username_taken"));
            let (ark_session, user_id) = unlocked();

            let error = client
                .register(&ark_session, user_id, "ada".into(), "pw", None, device())
                .await
                .unwrap_err();

            assert_eq!(error, SyncError::UsernameTaken);
            assert_eq!(store.current_refresh_token().as_deref(), Some(OLD_REFRESH));
            assert_eq!(transport.requests().len(), 1, "no logout");
        }

        /// The other server's session is logged out on that server, and its refresh token never
        /// reaches this one.
        #[tokio::test]
        async fn another_servers_session_is_logged_out_on_its_server() {
            let (client, transport, store) =
                client_with_store("https://kg.example", Arc::new(FakeSigner::new()));
            store.seed(StoredSession::signed_in_to(
                "https://other.example",
                DeviceId::random(),
                OLD_REFRESH.parse().unwrap(),
                u64::MAX / 2,
            ));
            transport.push_with(200, start_reply);
            transport.push(200, &[], &finish_reply());
            transport.push(200, &[], &old_session_reply());
            transport.push(204, &[], b"");
            let (ark_session, user_id) = unlocked();

            client
                .register(&ark_session, user_id, "ada".into(), "pw", None, device())
                .await
                .unwrap();

            let requests = transport.requests();
            assert_eq!(
                paths(&requests),
                [
                    "/api/v1/auth/register/start",
                    "/api/v1/auth/register/finish",
                    "https://other.example/api/v1/auth/token",
                    "https://other.example/api/v1/auth/logout",
                ],
            );
            assert!(
                requests
                    .iter()
                    .filter(|r| r.url.starts_with("https://kg.example/"))
                    .all(|r| !String::from_utf8_lossy(&r.body).contains(OLD_REFRESH)),
            );
            assert_eq!(
                store.current().unwrap().server.as_str(),
                "https://kg.example/"
            );
            assert_eq!(store.current_refresh_token().as_deref(), Some(REFRESH));
        }

        #[tokio::test]
        async fn failed_register_keeps_another_servers_session() {
            let (client, transport, store) =
                client_with_store("https://kg.example", Arc::new(FakeSigner::new()));
            store.seed(StoredSession::signed_in_to(
                "https://other.example",
                DeviceId::random(),
                OLD_REFRESH.parse().unwrap(),
                u64::MAX / 2,
            ));
            transport.push(409, &[], &error_body("username_taken"));
            let (ark_session, user_id) = unlocked();

            client
                .register(&ark_session, user_id, "ada".into(), "pw", None, device())
                .await
                .unwrap_err();

            assert_eq!(transport.requests().len(), 1, "no logout");
            assert_eq!(
                store.current().unwrap().server.as_str(),
                "https://other.example/"
            );
        }

        #[tokio::test]
        async fn previous_session_is_logged_out_once_registered() {
            let (client, transport, store) =
                client_with_store("https://kg.example", Arc::new(FakeSigner::new()));
            store.seed(previous_session());
            transport.push_with(200, start_reply);
            transport.push(200, &[], &finish_reply());
            transport.push(200, &[], &old_session_reply());
            transport.push(204, &[], b"");
            let (ark_session, user_id) = unlocked();

            client
                .register(&ark_session, user_id, "ada".into(), "pw", None, device())
                .await
                .unwrap();

            let paths = paths(&transport.requests());
            assert_eq!(
                paths,
                [
                    "/api/v1/auth/register/start",
                    "/api/v1/auth/register/finish",
                    "/api/v1/auth/token",
                    "/api/v1/auth/logout",
                ],
            );
            assert_eq!(store.current_refresh_token().as_deref(), Some(REFRESH));
        }
    }

    pub(super) const OLD_REFRESH: &str = "kgr___________________________________________8";
    const OLD_DEVICE: &str = "00000000-0000-0000-0000-00000000000d";

    /// A session of whatever account this client was signed in to before.
    pub(super) fn previous_session() -> StoredSession {
        StoredSession::signed_in_to(
            "https://kg.example",
            serde_json::from_value(json!(OLD_DEVICE)).unwrap(),
            OLD_REFRESH.parse().unwrap(),
            u64::MAX / 2,
        )
    }

    /// What the token endpoint answers when the previous session refreshes to log out.
    pub(super) fn old_session_reply() -> Vec<u8> {
        serde_json::to_vec(&json!({
            "device_id": OLD_DEVICE,
            "access_token": "old.access.token",
            "access_expires_in": 600,
            "refresh_token": "kgr_AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE",
            "refresh_expires_in": 86400,
        }))
        .unwrap()
    }

    pub(super) fn paths(requests: &[HttpRequest]) -> Vec<String> {
        requests
            .iter()
            .map(|r| r.url.trim_start_matches("https://kg.example").to_owned())
            .collect()
    }

    mod login {
        use super::super::super::testing::{
            FakeOpaqueAccount, FakeSigner, FakeTokenStore, FakeTransport, client_with_store, header,
        };
        use super::super::super::tokens::StoredSession;
        use super::super::super::transport::HttpRequest;
        use super::super::{SyncClient, SyncError};
        use super::{OLD_DEVICE, OLD_REFRESH, old_session_reply, paths, previous_session};
        use crate::ark_session::ArkSession;
        use keygo_api::Method;
        use keygo_api::domain::DeviceInfo;
        use keygo_core::UserId;
        use keygo_opaque::{CredentialRequest, ExportKey};
        use serde_json::{Value, json};
        use std::sync::Arc;

        const PASSWORD: &str = "pw";
        const LOGIN_ID: &str = "CQkJCQkJCQkJCQkJCQkJCQ";
        const REFRESH: &str = "kgr_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
        const ACCESS: &str = "new.access.token";
        const NEW_DEVICE: &str = "00000000-0000-0000-0000-00000000000e";

        /// A server account whose key bundle wraps the ARK `ark_session` holds.
        struct Server {
            opaque: FakeOpaqueAccount,
            user_id: UserId,
            wrapped_ark: Value,
        }

        impl Server {
            fn holding(ark_session: &ArkSession) -> Self {
                let (opaque, export_key) = FakeOpaqueAccount::register(PASSWORD);
                Self::with_key(opaque, &export_key, ark_session)
            }

            fn with_key(
                opaque: FakeOpaqueAccount,
                export_key: &ExportKey,
                ark_session: &ArkSession,
            ) -> Self {
                let user_id = UserId::random();
                let wrapped = ark_session.wrap_for_server(export_key, user_id).unwrap();
                Self {
                    opaque,
                    user_id,
                    wrapped_ark: serde_json::to_value(wrapped).unwrap(),
                }
            }

            fn answer_start(&self, transport: &FakeTransport) {
                let opaque = self.opaque.clone();
                transport.push_with(200, move |request| {
                    start_body(opaque.credential_response(credential_request(request)))
                });
            }

            fn answer_finish(&self, transport: &FakeTransport, device_id: &str) {
                let body = json!({
                    "user_id": self.user_id,
                    "username": "ada",
                    "key_bundle": { "wrapped_ark": self.wrapped_ark },
                    "session": {
                        "device_id": device_id,
                        "access_token": ACCESS,
                        "access_expires_in": 600,
                        "refresh_token": REFRESH,
                        "refresh_expires_in": 86400,
                    },
                });
                transport.push(200, &[], &serde_json::to_vec(&body).unwrap());
            }
        }

        fn credential_request(request: &HttpRequest) -> CredentialRequest {
            let body: Value = serde_json::from_slice(&request.body).unwrap();
            serde_json::from_value(body["credential_request"].clone()).unwrap()
        }

        fn start_body(response: keygo_opaque::CredentialResponse) -> Vec<u8> {
            serde_json::to_vec(&json!({
                "login_id": LOGIN_ID,
                "credential_response": response,
                "expires_in": 60,
            }))
            .unwrap()
        }

        fn unlocked() -> ArkSession {
            let ark_session = ArkSession::new();
            ark_session.create_account("local password").unwrap();
            ark_session
        }

        fn device() -> DeviceInfo {
            serde_json::from_value(json!({
                "name": "Pixel 9",
                "platform": "android",
                "app_version": "2.3.0",
            }))
            .unwrap()
        }

        fn client() -> (SyncClient, Arc<FakeTransport>, Arc<FakeTokenStore>) {
            client_with_store("https://kg.example", Arc::new(FakeSigner::new()))
        }

        fn claimed_device(request: &HttpRequest) -> Value {
            let body: Value = serde_json::from_slice(&request.body).unwrap();
            body["device"]["device_id"].clone()
        }

        #[tokio::test]
        async fn signs_in_and_keeps_the_session() {
            let (client, transport, store) = client();
            let ark_session = unlocked();
            let server = Server::holding(&ark_session);
            server.answer_start(&transport);
            server.answer_finish(&transport, NEW_DEVICE);

            let account = client
                .login(&ark_session, "Ada".into(), PASSWORD, device())
                .await
                .unwrap();

            assert_eq!(account.user_id, server.user_id);
            assert_eq!(account.device_id.as_uuid().to_string(), NEW_DEVICE);
            assert_eq!(store.current_refresh_token().as_deref(), Some(REFRESH));
            let stored = store.current().unwrap();
            assert_eq!(stored.server.as_str(), "https://kg.example/");
            assert_eq!(stored.user_id, server.user_id);
            assert_eq!(stored.username.as_str(), "ada");

            let requests = transport.requests();
            assert_eq!(requests.len(), 2, "a signed-out client sends no logout");
            assert_eq!(header(&requests[0], "dpop"), None);
            assert!(header(&requests[1], "dpop").is_some());
            assert_eq!(claimed_device(&requests[1]), Value::Null);
        }

        #[tokio::test]
        async fn unlocks_a_locked_session_with_the_server_copy() {
            let (client, transport, _) = client();
            let ark_session = unlocked();
            let server = Server::holding(&ark_session);
            let local = ark_session.export_ark().unwrap();
            ark_session.end();
            server.answer_start(&transport);
            server.answer_finish(&transport, NEW_DEVICE);

            client
                .login(&ark_session, "ada".into(), PASSWORD, device())
                .await
                .unwrap();

            assert_eq!(ark_session.export_ark().unwrap(), local);
        }

        #[tokio::test]
        async fn wrong_password_sends_no_finish() {
            let (client, transport, store) = client();
            store.seed(previous_session());
            let ark_session = unlocked();
            Server::holding(&ark_session).answer_start(&transport);

            let error = client
                .login(&ark_session, "ada".into(), "wrong", device())
                .await
                .unwrap_err();

            assert_eq!(error, SyncError::InvalidCredentials);
            assert_eq!(transport.requests().len(), 1);
            assert_eq!(store.current_refresh_token().as_deref(), Some(OLD_REFRESH));
        }

        #[tokio::test]
        async fn unknown_username_fails_like_a_wrong_password() {
            let (client, transport, _) = client();
            transport.push_with(200, |request| {
                start_body(FakeOpaqueAccount::unknown_user_response(
                    credential_request(request),
                ))
            });

            let error = client
                .login(&unlocked(), "nobody".into(), PASSWORD, device())
                .await
                .unwrap_err();

            assert_eq!(error, SyncError::InvalidCredentials);
            assert_eq!(transport.requests().len(), 1);
        }

        #[tokio::test]
        async fn empty_password_sends_nothing() {
            let (client, transport, _) = client();

            let error = client
                .login(&unlocked(), "ada".into(), "", device())
                .await
                .unwrap_err();

            assert_eq!(error, SyncError::InvalidCredentials);
            assert!(transport.requests().is_empty());
        }

        /// The server reattached the device and ended its old session, so there is nothing to
        /// log out.
        #[tokio::test]
        async fn reclaims_the_device_it_was_signed_in_as() {
            let (client, transport, store) = client();
            store.seed(previous_session());
            let ark_session = unlocked();
            let server = Server::holding(&ark_session);
            server.answer_start(&transport);
            server.answer_finish(&transport, OLD_DEVICE);

            client
                .login(&ark_session, "ada".into(), PASSWORD, device())
                .await
                .unwrap();

            let requests = transport.requests();
            assert_eq!(requests.len(), 2);
            assert_eq!(claimed_device(&requests[1]), OLD_DEVICE);
            assert_eq!(store.current_refresh_token().as_deref(), Some(REFRESH));
        }

        /// The device is never claimed, and the other server's session is ended on that server.
        #[tokio::test]
        async fn never_claims_a_device_of_another_server() {
            let (client, transport, store) = client();
            store.seed(StoredSession::signed_in_to(
                "https://other.example",
                serde_json::from_value(json!(OLD_DEVICE)).unwrap(),
                OLD_REFRESH.parse().unwrap(),
                u64::MAX / 2,
            ));
            let ark_session = unlocked();
            let server = Server::holding(&ark_session);
            server.answer_start(&transport);
            server.answer_finish(&transport, NEW_DEVICE);
            transport.push(200, &[], &old_session_reply());
            transport.push(204, &[], b"");

            client
                .login(&ark_session, "ada".into(), PASSWORD, device())
                .await
                .unwrap();

            let requests = transport.requests();
            assert_eq!(claimed_device(&requests[1]), Value::Null);
            assert_eq!(
                paths(&requests)[2..],
                [
                    "https://other.example/api/v1/auth/token",
                    "https://other.example/api/v1/auth/logout",
                ],
            );
            assert_eq!(
                store.current().unwrap().server.as_str(),
                "https://kg.example/"
            );
        }

        /// The claim went to another account's device, so the server made a new one and the old
        /// session would otherwise stay valid.
        #[tokio::test]
        async fn logs_the_previous_session_out_on_a_new_device() {
            let (client, transport, store) = client();
            store.seed(previous_session());
            let ark_session = unlocked();
            let server = Server::holding(&ark_session);
            server.answer_start(&transport);
            server.answer_finish(&transport, NEW_DEVICE);
            transport.push(200, &[], &old_session_reply());
            transport.push(204, &[], b"");

            client
                .login(&ark_session, "ada".into(), PASSWORD, device())
                .await
                .unwrap();

            let requests = transport.requests();
            assert_eq!(
                paths(&requests),
                [
                    "/api/v1/auth/login/start",
                    "/api/v1/auth/login/finish",
                    "/api/v1/auth/token",
                    "/api/v1/auth/logout",
                ],
            );
            assert_eq!(
                header(&requests[3], "authorization"),
                Some("DPoP old.access.token"),
            );
            assert_eq!(store.current_refresh_token().as_deref(), Some(REFRESH));
        }

        #[tokio::test]
        async fn mismatch_keeps_the_previous_session_and_deletes_the_new_device() {
            let (client, transport, store) = client();
            store.seed(previous_session());
            let ark_session = unlocked();
            let local = ark_session.export_ark().unwrap();
            let server = Server::holding(&unlocked());
            server.answer_start(&transport);
            server.answer_finish(&transport, NEW_DEVICE);
            transport.push(204, &[], b"");

            let error = client
                .login(&ark_session, "ada".into(), PASSWORD, device())
                .await
                .unwrap_err();

            assert_eq!(error, SyncError::AccountMismatch);
            assert_eq!(store.current_refresh_token().as_deref(), Some(OLD_REFRESH));
            assert_eq!(ark_session.export_ark().unwrap(), local);

            let requests = transport.requests();
            assert_eq!(requests.len(), 3);
            assert_eq!(requests[2].method, Method::Delete);
            assert_eq!(
                requests[2].url,
                format!("https://kg.example/api/v1/devices/{NEW_DEVICE}"),
            );
            assert_eq!(
                header(&requests[2], "authorization"),
                Some(format!("DPoP {ACCESS}").as_str()),
            );
        }

        /// A reattached device was this client's before the login, so it stays; only the session
        /// the login made is ended.
        #[tokio::test]
        async fn mismatch_on_a_reattached_device_only_logs_out() {
            let (client, transport, _) = client();
            client_seed(&client).await;
            let server = Server::holding(&unlocked());
            server.answer_start(&transport);
            server.answer_finish(&transport, OLD_DEVICE);
            transport.push(204, &[], b"");

            let error = client
                .login(&unlocked(), "ada".into(), PASSWORD, device())
                .await
                .unwrap_err();

            assert_eq!(error, SyncError::AccountMismatch);
            let requests = transport.requests();
            assert_eq!(requests.len(), 3);
            assert_eq!(requests[2].url, "https://kg.example/api/v1/auth/logout",);
            assert_eq!(
                header(&requests[2], "authorization"),
                Some(format!("DPoP {ACCESS}").as_str()),
            );
        }

        /// OPAQUE proved the password, so a bundle that does not open is the server's fault.
        #[tokio::test]
        async fn bundle_that_does_not_open_is_an_invalid_response() {
            let (client, transport, _) = client();
            let ark_session = unlocked();
            let (opaque, _) = FakeOpaqueAccount::register(PASSWORD);
            let (_, other_key) = FakeOpaqueAccount::register(PASSWORD);
            let server = Server::with_key(opaque, &other_key, &ark_session);
            ark_session.end();
            server.answer_start(&transport);
            server.answer_finish(&transport, NEW_DEVICE);
            transport.push(204, &[], b"");

            let error = client
                .login(&ark_session, "ada".into(), PASSWORD, device())
                .await
                .unwrap_err();

            assert!(
                matches!(&error, SyncError::InvalidResponse { .. }),
                "{error:?}",
            );
            assert!(!ark_session.is_active());
            assert_eq!(transport.requests().len(), 3, "the new device is deleted");
        }

        async fn client_seed(client: &SyncClient) {
            client.tokens.save(&previous_session()).await.unwrap();
        }
    }

    #[tokio::test]
    async fn transport_failure_is_network() {
        let (client, transport) = fake_client();
        transport.push_network_failure(NetworkError::Timeout);

        assert_eq!(
            client.meta().await.unwrap_err(),
            SyncError::Network(NetworkError::Timeout),
        );
    }
}
