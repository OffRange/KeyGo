use crate::db::sessions::{self, SessionState};
use crate::db::{key_bundles, opaque_records, users};
use crate::domain::{
    InvalidBlob, RevokeReason, SessionId, UserId, check_wrapped_ark, opaque_identifier,
};
use keygo_core::{AccountRootKey, Sealed};
use keygo_opaque::server::{self, ServerSetup};
use keygo_opaque::{OpaqueError, RegistrationRequest, RegistrationResponse, RegistrationUpload};
use sqlx::PgPool;
use thiserror::Error;

pub async fn delete(db: &PgPool, user_id: UserId) -> sqlx::Result<()> {
    let mut conn = db.acquire().await?;
    users::delete(&mut conn, user_id).await
}

pub fn start_password_change(
    setup: &ServerSetup,
    user_id: UserId,
    registration_request: RegistrationRequest,
) -> Result<RegistrationResponse, OpaqueError> {
    server::registration_start(setup, registration_request, opaque_identifier(&user_id))
}

#[derive(Debug, Error)]
pub enum PasswordFinishError {
    #[error(transparent)]
    InvalidWrappedArk(#[from] InvalidBlob),
    #[error("session revoked")]
    SessionRevoked(Option<RevokeReason>),
    #[error("session expired")]
    SessionExpired,
    #[error("database error")]
    Db(#[from] sqlx::Error),
}

pub async fn finish_password_change(
    db: &PgPool,
    user_id: UserId,
    session_id: SessionId,
    registration_upload: RegistrationUpload,
    wrapped_ark: Sealed<AccountRootKey>,
) -> Result<(), PasswordFinishError> {
    check_wrapped_ark(&wrapped_ark)?;

    let password_file = server::registration_finish(registration_upload);

    let mut tx = db.begin().await?;
    // Takes the row lock, so it must come before the session check: a concurrent change may have
    // revoked this session while we waited.
    let record_updated = opaque_records::update(&mut tx, user_id, &password_file).await?;
    match sessions::state(&mut tx, session_id).await? {
        SessionState::Live => {}
        SessionState::Expired => return Err(PasswordFinishError::SessionExpired),
        SessionState::Revoked(reason) => return Err(PasswordFinishError::SessionRevoked(reason)),
    }

    let ark_updated = key_bundles::update_wrapped_ark(&mut tx, user_id, &wrapped_ark).await?;
    // Registration stores both rows together with the user, so a missing one is a broken account.
    if !record_updated || !ark_updated {
        return Err(sqlx::Error::RowNotFound.into());
    }

    sessions::revoke_others(&mut tx, user_id, session_id, RevokeReason::PasswordChanged).await?;
    tx.commit().await?;

    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::{JKT, WRAPPED_ARK, add_device, add_session, count, register};
    use keygo_opaque::client::ClientRegistration;
    use std::time::Duration;

    const NEW_PASSWORD: &[u8] = b"a brand new password";
    const NEW_ARK: [u8; 60] = [9; 60];

    /// Every table that holds rows for a user, directly or through its devices.
    const OWNED: [&str; 6] = [
        "users",
        "opaque_records",
        "key_bundles",
        "devices",
        "sessions",
        "refresh_tokens",
    ];

    #[sqlx::test]
    async fn delete_removes_everything_the_account_owns(db: PgPool) {
        let user_id = register(&db, &ServerSetup::generate(), "ada").await;
        for table in OWNED {
            assert_eq!(count(&db, table).await, 1, "{table}");
        }

        delete(&db, user_id).await.unwrap();

        for table in OWNED {
            assert_eq!(count(&db, table).await, 0, "{table}");
        }
    }

    #[sqlx::test]
    async fn delete_keeps_other_accounts(db: PgPool) {
        let setup = ServerSetup::generate();
        let ada = register(&db, &setup, "ada").await;
        register(&db, &setup, "bob").await;

        delete(&db, ada).await.unwrap();

        for table in OWNED {
            assert_eq!(count(&db, table).await, 1, "{table}");
        }
    }

    #[sqlx::test]
    async fn delete_frees_the_username(db: PgPool) {
        let setup = ServerSetup::generate();
        let ada = register(&db, &setup, "ada").await;

        delete(&db, ada).await.unwrap();

        // `register` unwraps every step, so a taken name would panic here.
        register(&db, &setup, "ada").await;
    }

    fn upload(setup: &ServerSetup, user_id: UserId) -> RegistrationUpload {
        let (client, request) = ClientRegistration::start(NEW_PASSWORD).unwrap();
        let response = start_password_change(setup, user_id, request).unwrap();
        client.finish(NEW_PASSWORD, response).unwrap().upload
    }

    fn ark(bytes: &[u8]) -> Sealed<AccountRootKey> {
        Sealed::from_bytes(bytes).unwrap()
    }

    async fn stored(db: &PgPool, user_id: UserId) -> (Vec<u8>, Vec<u8>) {
        sqlx::query_as(
            "select r.record, k.wrapped_ark
             from opaque_records r join key_bundles k using (user_id) where user_id = $1",
        )
        .bind(user_id.as_uuid())
        .fetch_one(db)
        .await
        .unwrap()
    }

    async fn state_of(db: &PgPool, session_id: SessionId) -> SessionState {
        let mut conn = db.acquire().await.unwrap();
        sessions::state(&mut conn, session_id).await.unwrap()
    }

    #[sqlx::test]
    async fn password_change_replaces_the_record_and_the_wrapped_ark(db: PgPool) {
        let setup = ServerSetup::generate();
        let ada = register(&db, &setup, "ada").await;
        let session = add_session(&db, ada).await;
        let (old_record, _) = stored(&db, ada).await;

        finish_password_change(&db, ada, session, upload(&setup, ada), ark(&NEW_ARK))
            .await
            .unwrap();

        let (record, wrapped_ark) = stored(&db, ada).await;
        assert_ne!(record, old_record);
        assert_eq!(wrapped_ark, NEW_ARK);
    }

    #[sqlx::test]
    async fn password_change_revokes_only_the_users_other_sessions(db: PgPool) {
        let setup = ServerSetup::generate();
        let ada = register(&db, &setup, "ada").await;
        let bob = register(&db, &setup, "bob").await;
        let caller = add_session(&db, ada).await;
        let other = add_session(&db, ada).await;
        let bobs = add_session(&db, bob).await;

        finish_password_change(&db, ada, caller, upload(&setup, ada), ark(&NEW_ARK))
            .await
            .unwrap();

        assert!(matches!(state_of(&db, caller).await, SessionState::Live));
        assert!(matches!(
            state_of(&db, other).await,
            SessionState::Revoked(Some(RevokeReason::PasswordChanged)),
        ));
        assert!(matches!(state_of(&db, bobs).await, SessionState::Live));
    }

    #[sqlx::test]
    async fn password_change_from_a_revoked_session_writes_nothing(db: PgPool) {
        let setup = ServerSetup::generate();
        let ada = register(&db, &setup, "ada").await;
        let caller = add_session(&db, ada).await;
        let other = add_session(&db, ada).await;
        let before = stored(&db, ada).await;
        let mut conn = db.acquire().await.unwrap();
        sessions::revoke(&mut conn, caller, RevokeReason::Logout)
            .await
            .unwrap();

        let err = finish_password_change(&db, ada, caller, upload(&setup, ada), ark(&NEW_ARK))
            .await
            .unwrap_err();

        assert!(matches!(
            err,
            PasswordFinishError::SessionRevoked(Some(RevokeReason::Logout)),
        ));
        assert_eq!(stored(&db, ada).await, before);
        assert!(matches!(state_of(&db, other).await, SessionState::Live));
    }

    #[sqlx::test]
    async fn second_of_two_concurrent_password_changes_loses(db: PgPool) {
        let setup = ServerSetup::generate();
        let ada = register(&db, &setup, "ada").await;
        let first = add_session(&db, ada).await;
        let second = add_session(&db, ada).await;
        let before = stored(&db, ada).await;

        // Stands in for the first change: holds the record's lock, then revokes the second session.
        let mut tx = db.begin().await.unwrap();
        sqlx::query("select 1 from opaque_records where user_id = $1 for update")
            .bind(ada.as_uuid())
            .execute(&mut *tx)
            .await
            .unwrap();
        let upload = upload(&setup, ada);
        let waiting = tokio::spawn({
            let db = db.clone();
            async move { finish_password_change(&db, ada, second, upload, ark(&NEW_ARK)).await }
        });
        tokio::time::sleep(Duration::from_millis(300)).await;
        assert!(!waiting.is_finished());
        sessions::revoke_others(&mut tx, ada, first, RevokeReason::PasswordChanged)
            .await
            .unwrap();
        tx.commit().await.unwrap();

        assert!(matches!(
            waiting.await.unwrap(),
            Err(PasswordFinishError::SessionRevoked(Some(
                RevokeReason::PasswordChanged
            ))),
        ));
        assert_eq!(stored(&db, ada).await, before);
    }

    #[sqlx::test]
    async fn password_change_revokes_a_login_that_commits_first(db: PgPool) {
        let setup = ServerSetup::generate();
        let ada = register(&db, &setup, "ada").await;
        let caller = add_session(&db, ada).await;
        let login = add_device(&db, ada).await;

        // Stands in for `login::finish`: holds the epoch while its session is not committed yet.
        let mut tx = db.begin().await.unwrap();
        opaque_records::lock_password_epoch(&mut tx, ada)
            .await
            .unwrap();
        let session = SessionId::random();
        sessions::insert(&mut tx, session, login, &JKT, 0, Duration::from_hours(1))
            .await
            .unwrap();
        let upload = upload(&setup, ada);
        let waiting = tokio::spawn({
            let db = db.clone();
            async move { finish_password_change(&db, ada, caller, upload, ark(&NEW_ARK)).await }
        });
        tokio::time::sleep(Duration::from_millis(300)).await;
        assert!(!waiting.is_finished());
        tx.commit().await.unwrap();

        waiting.await.unwrap().unwrap();
        assert!(matches!(
            state_of(&db, session).await,
            SessionState::Revoked(Some(RevokeReason::PasswordChanged)),
        ));
    }

    #[sqlx::test]
    async fn password_change_rejects_a_missized_wrapped_ark(db: PgPool) {
        let setup = ServerSetup::generate();
        let ada = register(&db, &setup, "ada").await;
        let session = add_session(&db, ada).await;

        let err = finish_password_change(&db, ada, session, upload(&setup, ada), ark(&[9; 59]))
            .await
            .unwrap_err();

        assert!(matches!(err, PasswordFinishError::InvalidWrappedArk(_)));
        assert_eq!(stored(&db, ada).await.1, WRAPPED_ARK);
    }
}
