use crate::cache::LoginStates;
use crate::db::{key_bundles, users};
use crate::domain::{DeviceClaim, KeyBundle, LoginId, TokenIssuer, UserId, Username};
use crate::service;
use crate::service::handshake::{self, Error};
use crate::service::session::Issued;
use keygo_opaque::{CredentialFinalization, DpopBinding, OpaqueError};
use sqlx::PgPool;

pub struct FinishLogin {
    pub login_id: LoginId,
    pub credential_finalization: CredentialFinalization,
    pub device: DeviceClaim,
    pub binding: DpopBinding,
    pub jkt: [u8; 32],
}

pub struct Finished {
    pub user_id: UserId,
    pub username: Username,
    pub key_bundle: KeyBundle,
    pub session: Issued,
}

pub async fn finish(
    db: &PgPool,
    token_issuer: &TokenIssuer,
    login_states: &LoginStates,
    input: FinishLogin,
) -> Result<Finished, Error> {
    let FinishLogin {
        login_id,
        credential_finalization,
        device,
        binding,
        jkt,
    } = input;

    let account = handshake::complete(
        login_states,
        &login_id,
        credential_finalization,
        &binding,
        &jkt,
    )?;

    // The fake path cannot produce a valid finalization, and an account deleted since `start` has
    // no user left to log into; both answer exactly like a wrong password.
    let account = account.ok_or(OpaqueError::InvalidLogin)?;
    let user_id = account.user_id;

    let mut tx = db.begin().await?;
    let username = users::find_username(&mut tx, user_id)
        .await?
        .ok_or(OpaqueError::InvalidLogin)?;
    handshake::check_password_unchanged(&mut tx, &account).await?;
    // Registration stores the bundle together with the user, so a missing one is a broken account.
    // The caller has proven the password, so it must not answer like a wrong one.
    let key_bundle = key_bundles::find(&mut tx, user_id)
        .await?
        .ok_or(sqlx::Error::RowNotFound)?;

    let device_id = service::device::attach_or_create(&mut tx, user_id, device).await?;
    let issued = service::session::issue(&mut tx, token_issuer, user_id, device_id, &jkt).await?;

    tx.commit().await?;

    Ok(Finished {
        user_id,
        username,
        key_bundle,
        session: issued,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::domain::DeviceId;
    use crate::testing::{
        PASSWORD, WRAPPED_ARK, add_session, change_password, count, device_claim, finish_login,
        register, start_login, token_issuer, username,
    };
    use keygo_opaque::server::ServerSetup;
    use std::time::Duration;
    use uuid::Uuid;

    fn copy(input: &FinishLogin) -> FinishLogin {
        FinishLogin {
            login_id: input.login_id,
            credential_finalization: CredentialFinalization::from_bytes(
                &input.credential_finalization.to_bytes(),
            )
            .unwrap(),
            device: device_claim(None),
            binding: DpopBinding::from_bytes(&input.binding.to_bytes()).unwrap(),
            jkt: input.jkt,
        }
    }

    #[sqlx::test]
    async fn right_password_logs_in(db: PgPool) {
        let login_states = LoginStates::new();
        let setup = ServerSetup::generate();
        let user_id = register(&db, &setup, "ada").await;
        let (client, started) = start_login(&db, &login_states, &setup, "ADA").await;

        let finished = finish(
            &db,
            &token_issuer(),
            &login_states,
            finish_login(client, started, None),
        )
        .await
        .unwrap();

        assert_eq!(finished.user_id, user_id);
        assert_eq!(finished.username, username("ada"));
        assert_eq!(finished.key_bundle.wrapped_ark.to_bytes(), WRAPPED_ARK);
        assert_eq!(login_states.count(), 0);
    }

    #[sqlx::test]
    async fn missing_bundle_fails_without_issuing_a_session(db: PgPool) {
        let login_states = LoginStates::new();
        let setup = ServerSetup::generate();
        register(&db, &setup, "ada").await;
        let (client, started) = start_login(&db, &login_states, &setup, "ada").await;
        let sessions = count(&db, "sessions").await;
        sqlx::query("delete from key_bundles")
            .execute(&db)
            .await
            .unwrap();

        let err = finish(
            &db,
            &token_issuer(),
            &login_states,
            finish_login(client, started, None),
        )
        .await
        .err()
        .unwrap();

        assert!(matches!(err, Error::Db(_)), "{err:?}");
        assert_eq!(count(&db, "sessions").await, sessions);
    }

    #[sqlx::test]
    async fn login_cannot_be_finished_twice(db: PgPool) {
        let login_states = LoginStates::new();
        let setup = ServerSetup::generate();
        register(&db, &setup, "ada").await;
        let (client, started) = start_login(&db, &login_states, &setup, "ada").await;
        let input = finish_login(client, started, None);
        let replay = copy(&input);
        finish(&db, &token_issuer(), &login_states, input)
            .await
            .unwrap();

        let err = finish(&db, &token_issuer(), &login_states, replay)
            .await
            .err()
            .unwrap();

        assert!(matches!(err, Error::Expired), "{err:?}");
    }

    #[sqlx::test]
    async fn foreign_finalization_is_invalid_and_consumes_the_login(db: PgPool) {
        let login_states = LoginStates::new();
        let setup = ServerSetup::generate();
        register(&db, &setup, "ada").await;
        let (_, target) = start_login(&db, &login_states, &setup, "ada").await;
        let (client, other) = start_login(&db, &login_states, &setup, "ada").await;
        let forged = FinishLogin {
            login_id: target.login_id,
            ..finish_login(client, other, None)
        };
        let retry = copy(&forged);

        let err = finish(&db, &token_issuer(), &login_states, forged)
            .await
            .err()
            .unwrap();
        let retried = finish(&db, &token_issuer(), &login_states, retry)
            .await
            .err()
            .unwrap();

        assert!(
            matches!(err, Error::Opaque(OpaqueError::InvalidLogin)),
            "{err:?}"
        );
        assert!(matches!(retried, Error::Expired), "{retried:?}");
    }

    #[sqlx::test]
    async fn binding_for_another_key_is_invalid_and_consumes_the_login(db: PgPool) {
        let login_states = LoginStates::new();
        let setup = ServerSetup::generate();
        register(&db, &setup, "ada").await;
        let (client, started) = start_login(&db, &login_states, &setup, "ada").await;
        let input = FinishLogin {
            jkt: [0x41; 32],
            ..finish_login(client, started, None)
        };

        let err = finish(&db, &token_issuer(), &login_states, input)
            .await
            .err()
            .unwrap();

        assert!(
            matches!(err, Error::Opaque(OpaqueError::InvalidLogin)),
            "{err:?}"
        );
        assert_eq!(login_states.count(), 0);
    }

    #[sqlx::test]
    async fn wrong_password_fails_at_the_client(db: PgPool) {
        let login_states = LoginStates::new();
        let setup = ServerSetup::generate();
        register(&db, &setup, "ada").await;
        let (_, started) = start_login(&db, &login_states, &setup, "ada").await;
        let (client, _) = keygo_opaque::client::ClientLogin::start(b"wrong password").unwrap();

        let err = client
            .finish(b"wrong password", started.credential_response)
            .err()
            .unwrap();

        assert_eq!(err, OpaqueError::InvalidLogin);
    }

    #[sqlx::test]
    async fn unknown_user_fails_at_the_client_like_a_wrong_password(db: PgPool) {
        let login_states = LoginStates::new();
        let (client, started) =
            start_login(&db, &login_states, &ServerSetup::generate(), "ada").await;

        let err = client
            .finish(PASSWORD, started.credential_response)
            .err()
            .unwrap();

        assert_eq!(err, OpaqueError::InvalidLogin);
    }

    #[sqlx::test]
    async fn unknown_user_rejects_any_finalization(db: PgPool) {
        let login_states = LoginStates::new();
        let setup = ServerSetup::generate();
        register(&db, &setup, "ada").await;
        let (_, fake) = start_login(&db, &login_states, &setup, "bob").await;
        let (client, real) = start_login(&db, &login_states, &setup, "ada").await;
        let input = FinishLogin {
            login_id: fake.login_id,
            ..finish_login(client, real, None)
        };

        let err = finish(&db, &token_issuer(), &login_states, input)
            .await
            .err()
            .unwrap();

        assert!(
            matches!(err, Error::Opaque(OpaqueError::InvalidLogin)),
            "{err:?}"
        );
    }

    #[sqlx::test]
    async fn deleted_user_cannot_finish(db: PgPool) {
        let login_states = LoginStates::new();
        let setup = ServerSetup::generate();
        let user_id = register(&db, &setup, "ada").await;
        let (client, started) = start_login(&db, &login_states, &setup, "ada").await;
        sqlx::query("delete from users where id = $1")
            .bind(user_id.as_uuid())
            .execute(&db)
            .await
            .unwrap();

        let err = finish(
            &db,
            &token_issuer(),
            &login_states,
            finish_login(client, started, None),
        )
        .await
        .err()
        .unwrap();

        assert!(
            matches!(err, Error::Opaque(OpaqueError::InvalidLogin)),
            "{err:?}"
        );
    }

    #[sqlx::test]
    async fn login_started_before_a_password_change_is_expired(db: PgPool) {
        let login_states = LoginStates::new();
        let setup = ServerSetup::generate();
        let user_id = register(&db, &setup, "ada").await;
        let caller = add_session(&db, user_id).await;
        let (client, started) = start_login(&db, &login_states, &setup, "ada").await;
        change_password(&db, &setup, user_id, caller).await;
        let sessions = count(&db, "sessions").await;
        let devices = count(&db, "devices").await;

        let err = finish(
            &db,
            &token_issuer(),
            &login_states,
            finish_login(client, started, None),
        )
        .await
        .err()
        .unwrap();

        assert!(matches!(err, Error::Expired), "{err:?}");
        assert_eq!(count(&db, "sessions").await, sessions);
        assert_eq!(count(&db, "devices").await, devices);
    }

    #[sqlx::test]
    async fn login_waits_for_a_running_password_change(db: PgPool) {
        let login_states = LoginStates::new();
        let setup = ServerSetup::generate();
        register(&db, &setup, "ada").await;
        let (client, started) = start_login(&db, &login_states, &setup, "ada").await;

        // Stands in for a password change that has not committed yet.
        let mut tx = db.begin().await.unwrap();
        sqlx::query("update opaque_records set password_epoch = password_epoch + 1")
            .execute(&mut *tx)
            .await
            .unwrap();
        let waiting = tokio::spawn({
            let db = db.clone();
            let input = finish_login(client, started, None);
            async move { finish(&db, &token_issuer(), &login_states, input).await }
        });
        tokio::time::sleep(Duration::from_millis(300)).await;
        assert!(!waiting.is_finished());
        tx.commit().await.unwrap();

        let err = waiting.await.unwrap().err().unwrap();
        assert!(matches!(err, Error::Expired), "{err:?}");
    }

    #[sqlx::test]
    async fn login_works_after_a_password_change(db: PgPool) {
        let login_states = LoginStates::new();
        let setup = ServerSetup::generate();
        let user_id = register(&db, &setup, "ada").await;
        let caller = add_session(&db, user_id).await;
        change_password(&db, &setup, user_id, caller).await;
        let (client, started) = start_login(&db, &login_states, &setup, "ada").await;

        let finished = finish(
            &db,
            &token_issuer(),
            &login_states,
            finish_login(client, started, None),
        )
        .await;

        assert!(finished.is_ok());
    }

    #[sqlx::test]
    async fn unknown_login_is_expired(db: PgPool) {
        let login_states = LoginStates::new();
        let setup = ServerSetup::generate();
        register(&db, &setup, "ada").await;
        let (client, started) = start_login(&db, &login_states, &setup, "ada").await;
        let input = FinishLogin {
            login_id: LoginId::random(),
            ..finish_login(client, started, None)
        };

        let err = finish(&db, &token_issuer(), &login_states, input)
            .await
            .err()
            .unwrap();

        assert!(matches!(err, Error::Expired), "{err:?}");
        assert_eq!(login_states.count(), 1);
    }

    #[sqlx::test]
    async fn expired_login_is_expired(db: PgPool) {
        let login_states = LoginStates::with_ttl(Duration::from_millis(10));
        let setup = ServerSetup::generate();
        register(&db, &setup, "ada").await;
        let (client, started) = start_login(&db, &login_states, &setup, "ada").await;
        tokio::time::sleep(Duration::from_millis(50)).await;

        let err = finish(
            &db,
            &token_issuer(),
            &login_states,
            finish_login(client, started, None),
        )
        .await
        .err()
        .unwrap();

        assert!(matches!(err, Error::Expired), "{err:?}");
    }

    async fn registered_device(db: &PgPool) -> DeviceId {
        let id: Uuid = sqlx::query_scalar("select id from devices")
            .fetch_one(db)
            .await
            .unwrap();
        serde_json::from_value(serde_json::json!(id)).unwrap()
    }

    async fn sessions_by_state(db: &PgPool) -> Vec<Option<String>> {
        sqlx::query_scalar("select revoke_reason from sessions order by revoked_at nulls last")
            .fetch_all(db)
            .await
            .unwrap()
    }

    #[sqlx::test]
    async fn sign_in_on_a_known_device_replaces_its_session(db: PgPool) {
        let login_states = LoginStates::new();
        let setup = ServerSetup::generate();
        register(&db, &setup, "ada").await;
        let device_id = registered_device(&db).await;
        let (client, started) = start_login(&db, &login_states, &setup, "ada").await;
        let input = finish_login(client, started, Some(device_id));

        let finished = finish(&db, &token_issuer(), &login_states, input)
            .await
            .unwrap();

        assert_eq!(finished.session.device_id, device_id);
        assert_eq!(
            sessions_by_state(&db).await,
            [Some("replaced".to_owned()), None]
        );
        let claims = token_issuer()
            .verify(finished.session.access_token.expose())
            .unwrap();
        let live: Uuid = sqlx::query_scalar("select id from sessions where revoked_at is null")
            .fetch_one(&db)
            .await
            .unwrap();
        assert_eq!(claims.session_id().as_uuid(), live);
    }

    #[sqlx::test]
    async fn sign_in_without_a_device_id_adds_a_device(db: PgPool) {
        let login_states = LoginStates::new();
        let setup = ServerSetup::generate();
        register(&db, &setup, "ada").await;
        let registered = registered_device(&db).await;
        let (client, started) = start_login(&db, &login_states, &setup, "ada").await;

        let finished = finish(
            &db,
            &token_issuer(),
            &login_states,
            finish_login(client, started, None),
        )
        .await
        .unwrap();

        assert_ne!(finished.session.device_id, registered);
        assert_eq!(sessions_by_state(&db).await, [None, None]);
    }

    #[sqlx::test]
    async fn failed_sign_in_leaves_the_device_signed_in(db: PgPool) {
        let login_states = LoginStates::new();
        let setup = ServerSetup::generate();
        register(&db, &setup, "ada").await;
        let device_id = registered_device(&db).await;
        let (client, started) = start_login(&db, &login_states, &setup, "ada").await;
        let input = FinishLogin {
            jkt: [0x41; 32],
            ..finish_login(client, started, Some(device_id))
        };

        finish(&db, &token_issuer(), &login_states, input)
            .await
            .err()
            .unwrap();

        assert_eq!(sessions_by_state(&db).await, [None]);
    }

    #[sqlx::test]
    async fn concurrent_sign_ins_on_one_device_replace_each_other(db: PgPool) {
        let login_states = LoginStates::new();
        let setup = ServerSetup::generate();
        register(&db, &setup, "ada").await;
        let device_id = registered_device(&db).await;
        let (first, first_started) = start_login(&db, &login_states, &setup, "ada").await;
        let (second, second_started) = start_login(&db, &login_states, &setup, "ada").await;
        let issuer = token_issuer();

        let results = tokio::join!(
            finish(
                &db,
                &issuer,
                &login_states,
                finish_login(first, first_started, Some(device_id)),
            ),
            finish(
                &db,
                &issuer,
                &login_states,
                finish_login(second, second_started, Some(device_id)),
            ),
        );

        // The device row lock in `attach` serializes the two, so the later one replaces the earlier
        // instead of tripping `sessions_one_live_per_device`.
        let sessions = [results.0.unwrap(), results.1.unwrap()]
            .map(|finished| {
                issuer
                    .verify(finished.session.access_token.expose())
                    .unwrap()
            })
            .map(|claims| claims.session_id().as_uuid());
        assert_eq!(
            sessions_by_state(&db).await,
            [
                Some("replaced".to_owned()),
                Some("replaced".to_owned()),
                None
            ]
        );
        let live: Uuid = sqlx::query_scalar("select id from sessions where revoked_at is null")
            .fetch_one(&db)
            .await
            .unwrap();
        assert!(sessions.contains(&live), "{live} not in {sessions:?}");
    }
}
