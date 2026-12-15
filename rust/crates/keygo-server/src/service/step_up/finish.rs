use crate::cache::StepUpStates;
use crate::domain::{LoginId, SessionId, TokenIssuer, UserId};
use crate::service;
use crate::service::handshake::{self, Error};
use crate::service::session::Freshened;
use keygo_opaque::{CredentialFinalization, DpopBinding};
use sqlx::PgPool;
use thiserror::Error;

pub struct FinishStepUp {
    pub session_id: SessionId,
    pub user_id: UserId,
    pub login_id: LoginId,
    pub credential_finalization: CredentialFinalization,
    pub binding: DpopBinding,
    pub jkt: [u8; 32],
}

#[derive(Debug, Error)]
pub enum FinishError {
    #[error(transparent)]
    Handshake(#[from] Error),
    #[error("session ended")]
    SessionEnded,
}

impl From<sqlx::Error> for FinishError {
    fn from(err: sqlx::Error) -> Self {
        Self::Handshake(err.into())
    }
}

pub async fn finish(
    db: &PgPool,
    step_up_states: &StepUpStates,
    token_issuer: &TokenIssuer,
    input: FinishStepUp,
) -> Result<Freshened, FinishError> {
    let FinishStepUp {
        session_id,
        user_id,
        login_id,
        credential_finalization,
        binding,
        jkt,
    } = input;

    let account = handshake::complete(
        step_up_states,
        &login_id,
        credential_finalization,
        &binding,
        &jkt,
    )?;
    if account.user_id != user_id {
        return Err(Error::Expired.into());
    }

    let mut tx = db.begin().await?;
    handshake::check_password_unchanged(&mut tx, &account).await?;
    let freshened = service::session::freshen(&mut tx, token_issuer, user_id, session_id, &jkt)
        .await?
        .ok_or(FinishError::SessionEnded)?;
    tx.commit().await?;

    Ok(freshened)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::db::{devices, sessions};
    use crate::domain::{DeviceId, RevokeReason};
    use crate::service::step_up::{StartStepUp, start};
    use crate::testing::{
        JKT, PASSWORD, add_session, change_password, device_info, issue_session, register,
        token_issuer,
    };
    use keygo_opaque::client::ClientLogin;
    use keygo_opaque::server::ServerSetup;

    async fn started_step_up(
        db: &PgPool,
        states: &StepUpStates,
        setup: &ServerSetup,
        started_by: UserId,
        finished_by: UserId,
        session_id: SessionId,
    ) -> FinishStepUp {
        let (client, credential_request) = ClientLogin::start(PASSWORD).unwrap();
        let input = StartStepUp {
            user_id: started_by,
            credential_request,
        };
        let started = start(db, states, setup, input).await.unwrap();
        let finished = client
            .finish(PASSWORD, started.credential_response)
            .unwrap();
        FinishStepUp {
            session_id,
            user_id: finished_by,
            login_id: started.login_id,
            credential_finalization: finished.finalization,
            binding: finished.session_key.dpop_binding(&JKT),
            jkt: JKT,
        }
    }

    async fn step_up_as(
        db: &PgPool,
        states: &StepUpStates,
        setup: &ServerSetup,
        started_by: UserId,
        finished_by: UserId,
        session_id: SessionId,
    ) -> Result<Freshened, FinishError> {
        let input = started_step_up(db, states, setup, started_by, finished_by, session_id).await;
        finish(db, states, &token_issuer(), input).await
    }

    async fn auth_time_of(db: &PgPool, session_id: SessionId) -> i64 {
        sqlx::query_scalar("select extract(epoch from auth_time)::int8 from sessions where id = $1")
            .bind(session_id.as_uuid())
            .fetch_one(db)
            .await
            .unwrap()
    }

    // The session that changed the password stays live, so only the epoch can stop this one.
    #[sqlx::test]
    async fn step_up_started_before_a_password_change_is_expired(db: PgPool) {
        let states = StepUpStates::new();
        let setup = ServerSetup::generate();
        let ada = register(&db, &setup, "ada").await;
        let session_id = add_session(&db, ada).await;
        let input = started_step_up(&db, &states, &setup, ada, ada, session_id).await;
        change_password(&db, &setup, ada, session_id).await;

        let result = finish(&db, &states, &token_issuer(), input).await;

        assert!(matches!(
            result,
            Err(FinishError::Handshake(Error::Expired))
        ));
        assert_eq!(auth_time_of(&db, session_id).await, 0);
    }

    #[sqlx::test]
    async fn step_up_freshens_the_session(db: PgPool) {
        let states = StepUpStates::new();
        let setup = ServerSetup::generate();
        let ada = register(&db, &setup, "ada").await;
        let session_id = add_session(&db, ada).await;
        change_password(&db, &setup, ada, session_id).await;

        let freshened = step_up_as(&db, &states, &setup, ada, ada, session_id)
            .await
            .unwrap();

        assert_eq!(
            auth_time_of(&db, session_id).await,
            freshened.auth_time as i64
        );
    }

    #[sqlx::test]
    async fn finish_rejects_a_step_up_started_by_another_user(db: PgPool) {
        let states = StepUpStates::new();
        let setup = ServerSetup::generate();
        let ada = register(&db, &setup, "ada").await;
        let bob = register(&db, &setup, "bob").await;

        let result = step_up_as(&db, &states, &setup, ada, bob, SessionId::random()).await;

        assert!(matches!(
            result,
            Err(FinishError::Handshake(Error::Expired))
        ));
    }

    #[sqlx::test]
    async fn finish_refuses_a_session_that_ended_meanwhile(db: PgPool) {
        let states = StepUpStates::new();
        let setup = ServerSetup::generate();
        let ada = register(&db, &setup, "ada").await;
        let device_id = DeviceId::random();
        let mut conn = db.acquire().await.unwrap();
        devices::insert(&mut conn, device_id, ada, &device_info())
            .await
            .unwrap();
        let issued = issue_session(&db, ada, device_id, &JKT).await;
        let session_id = token_issuer()
            .verify(issued.access_token.expose())
            .unwrap()
            .session_id();
        sessions::revoke(&mut conn, session_id, RevokeReason::Logout)
            .await
            .unwrap();

        let result = step_up_as(&db, &states, &setup, ada, ada, session_id).await;

        assert!(matches!(result, Err(FinishError::SessionEnded)));
    }
}
