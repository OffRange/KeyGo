use crate::cache::{Account, LoginStore, Pending};
use crate::db::opaque_records;
use crate::domain::LoginId;
use keygo_opaque::server::{ServerLogin, ServerSetup};
use keygo_opaque::{
    CredentialFinalization, CredentialRequest, CredentialResponse, DpopBinding, OpaqueError,
    PasswordFile,
};
use sqlx::PgConnection;
use std::time::Duration;

#[derive(Debug, thiserror::Error)]
pub enum Error {
    #[error("login expired or unknown")]
    Expired,
    #[error(transparent)]
    Opaque(#[from] OpaqueError),
    #[error("database error")]
    Db(#[from] sqlx::Error),
}

pub struct Started {
    pub login_id: LoginId,
    pub credential_response: CredentialResponse,
    pub expires_in: Duration,
}

impl From<&opaque_records::Record> for Account {
    fn from(record: &opaque_records::Record) -> Self {
        Self {
            user_id: record.user_id,
            password_epoch: record.password_epoch,
        }
    }
}

pub(super) fn begin<A: Clone + Send + Sync + 'static>(
    states: &LoginStore<A>,
    setup: &ServerSetup,
    account: A,
    password_file: Option<PasswordFile>,
    identifier: &[u8],
    credential_request: CredentialRequest,
) -> Result<Started, Error> {
    let (state, credential_response) =
        ServerLogin::start(setup, password_file, credential_request, identifier)?;

    let login_id = LoginId::random();
    states.insert(login_id, Pending { account, state });

    Ok(Started {
        login_id,
        credential_response,
        expires_in: states.ttl(),
    })
}

pub(super) fn complete<A: Clone + Send + Sync + 'static>(
    states: &LoginStore<A>,
    login_id: &LoginId,
    credential_finalization: CredentialFinalization,
    binding: &DpopBinding,
    jkt: &[u8; 32],
) -> Result<A, Error> {
    let pending = states.take(login_id).ok_or(Error::Expired)?;
    let session_key = pending.state.finish(credential_finalization)?;
    session_key.verify_dpop_binding(jkt, binding)?;
    Ok(pending.account)
}

/// Refuses a login whose password was changed after its `start`. Must run before the transaction
/// touches any session: a password change locks the record first too, so the order avoids deadlocks.
pub(super) async fn check_password_unchanged(
    tx: &mut PgConnection,
    account: &Account,
) -> Result<(), Error> {
    let epoch = opaque_records::lock_password_epoch(tx, account.user_id).await?;
    if epoch != Some(account.password_epoch) {
        return Err(Error::Expired);
    }
    Ok(())
}
