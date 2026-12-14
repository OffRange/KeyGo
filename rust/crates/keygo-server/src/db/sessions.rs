use crate::db::revoke_reason;
use crate::domain::{DeviceId, RevokeReason, SessionId, UserId};
use sqlx::PgConnection;
use std::time::Duration;

pub async fn insert(
    conn: &mut PgConnection,
    session_id: SessionId,
    device_id: DeviceId,
    jkt: &[u8; 32],
    auth_time: u64,
    ttl: Duration,
) -> sqlx::Result<()> {
    sqlx::query!(
        "insert into sessions (id, device_id, dpop_jkt, auth_time, expires_at)
         values ($1, $2, $3, to_timestamp($4::int8), now() + make_interval(secs => $5))",
        session_id.as_uuid(),
        device_id.as_uuid(),
        jkt,
        i64::try_from(auth_time).expect("auth_time fits a timestamptz"),
        ttl.as_secs_f64(),
    )
    .execute(conn)
    .await?;

    Ok(())
}

pub async fn touch_auth_time(
    conn: &mut PgConnection,
    session_id: SessionId,
    auth_time: u64,
) -> sqlx::Result<bool> {
    let result = sqlx::query!(
        "update sessions set auth_time = to_timestamp($1::int8)
         where id = $2 and revoked_at is null and expires_at > now()",
        i64::try_from(auth_time).expect("auth_time fits a timestamptz"),
        session_id.as_uuid(),
    )
    .execute(conn)
    .await?;

    Ok(result.rows_affected() == 1)
}

pub async fn revoke_by_device(
    conn: &mut PgConnection,
    device_id: DeviceId,
    reason: RevokeReason,
) -> sqlx::Result<()> {
    sqlx::query!(
        "update sessions
         set revoked_at = now(), revoke_reason = $1
         where device_id = $2 and revoked_at is null",
        reason.as_str(),
        device_id.as_uuid(),
    )
    .execute(conn)
    .await?;

    Ok(())
}

pub async fn revoke(
    conn: &mut PgConnection,
    id: SessionId,
    reason: RevokeReason,
) -> sqlx::Result<()> {
    sqlx::query!(
        "update sessions
         set revoked_at = now(), revoke_reason = $1
         where id = $2 and revoked_at is null",
        reason.as_str(),
        id.as_uuid(),
    )
    .execute(conn)
    .await?;

    Ok(())
}

pub async fn revoke_others(
    conn: &mut PgConnection,
    user_id: UserId,
    keep: SessionId,
    reason: RevokeReason,
) -> sqlx::Result<()> {
    sqlx::query!(
        "update sessions s
         set revoked_at = now(), revoke_reason = $1
         from devices d
         where d.id = s.device_id and d.user_id = $2 and s.id <> $3 and s.revoked_at is null",
        reason.as_str(),
        user_id.as_uuid(),
        keep.as_uuid(),
    )
    .execute(conn)
    .await?;

    Ok(())
}

pub enum SessionState {
    Live,
    Expired,
    Revoked(Option<RevokeReason>),
}

pub async fn state(conn: &mut PgConnection, session_id: SessionId) -> sqlx::Result<SessionState> {
    let Some(record) = sqlx::query!(
        r#"select revoked_at is not null as "revoked!",
           revoke_reason,
           expires_at <= now() as "expired!"
           from sessions
           where id = $1"#,
        session_id.as_uuid(),
    )
    .fetch_optional(conn)
    .await?
    else {
        return Ok(SessionState::Revoked(None));
    };

    Ok(if record.revoked {
        SessionState::Revoked(revoke_reason(record.revoke_reason)?)
    } else if record.expired {
        SessionState::Expired
    } else {
        SessionState::Live
    })
}

pub async fn device_id(
    conn: &mut PgConnection,
    session_id: SessionId,
) -> sqlx::Result<Option<DeviceId>> {
    let device_id = sqlx::query_scalar!(
        "select device_id from sessions where id = $1",
        session_id.as_uuid(),
    )
    .fetch_optional(conn)
    .await?;

    Ok(device_id.map(DeviceId::from))
}

pub async fn delete_ended(conn: &mut PgConnection, retention: Duration) -> sqlx::Result<u64> {
    let result = sqlx::query!(
        "delete from sessions
         where least(revoked_at, expires_at) <= now() - make_interval(secs => $1)",
        retention.as_secs_f64(),
    )
    .execute(conn)
    .await?;

    Ok(result.rows_affected())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::{
        JKT, assert_expires_after, count, expire, expires_in_secs, insert_device, insert_session,
        open_session,
    };
    use sqlx::PgPool;
    use uuid::Uuid;

    const TTL: Duration = Duration::from_hours(24);

    const AUTH_TIME: u64 = 1_791_504_000;

    #[sqlx::test]
    async fn session_is_bound_to_device_and_key(db: PgPool) {
        let (_, device_id) = insert_device(&db).await;
        let session_id = SessionId::random();
        let mut conn = db.acquire().await.unwrap();

        insert(&mut conn, session_id, device_id, &JKT, AUTH_TIME, TTL)
            .await
            .unwrap();

        let stored: (Uuid, Uuid, Vec<u8>, i64) = sqlx::query_as(
            "select id, device_id, dpop_jkt, extract(epoch from auth_time)::int8 from sessions",
        )
        .fetch_one(&db)
        .await
        .unwrap();
        assert_eq!(
            stored,
            (
                session_id.as_uuid(),
                device_id.as_uuid(),
                JKT.to_vec(),
                AUTH_TIME as i64,
            )
        );
    }

    #[sqlx::test]
    async fn session_expires_after_ttl(db: PgPool) {
        let (_, device_id) = insert_device(&db).await;
        let mut conn = db.acquire().await.unwrap();

        insert(
            &mut conn,
            SessionId::random(),
            device_id,
            &JKT,
            AUTH_TIME,
            TTL,
        )
        .await
        .unwrap();

        assert_expires_after(expires_in_secs(&db, "sessions").await, TTL);
    }

    #[sqlx::test]
    async fn session_requires_a_device(db: PgPool) {
        let mut conn = db.acquire().await.unwrap();

        let err = insert(
            &mut conn,
            SessionId::random(),
            DeviceId::random(),
            &JKT,
            AUTH_TIME,
            TTL,
        )
        .await
        .unwrap_err();

        assert!(err.as_database_error().unwrap().is_foreign_key_violation());
    }

    #[sqlx::test]
    async fn session_is_deleted_with_its_device(db: PgPool) {
        let (device_id, _) = insert_session(&db).await;

        sqlx::query("delete from devices where id = $1")
            .bind(device_id.as_uuid())
            .execute(&db)
            .await
            .unwrap();

        assert_eq!(count(&db, "sessions").await, 0);
    }

    async fn auth_time_of(db: &PgPool) -> i64 {
        sqlx::query_scalar("select extract(epoch from auth_time)::int8 from sessions")
            .fetch_one(db)
            .await
            .unwrap()
    }

    #[sqlx::test]
    async fn touch_auth_time_restarts_a_live_session(db: PgPool) {
        let (_, id) = insert_session(&db).await;
        let mut conn = db.acquire().await.unwrap();

        assert!(touch_auth_time(&mut conn, id, AUTH_TIME).await.unwrap());
        assert_eq!(auth_time_of(&db).await, AUTH_TIME as i64);
    }

    #[sqlx::test]
    async fn touch_auth_time_leaves_a_revoked_session_alone(db: PgPool) {
        let (_, id) = insert_session(&db).await;
        let mut conn = db.acquire().await.unwrap();
        revoke(&mut conn, id, RevokeReason::Logout).await.unwrap();

        assert!(!touch_auth_time(&mut conn, id, AUTH_TIME).await.unwrap());
        assert_eq!(auth_time_of(&db).await, 0);
    }

    #[sqlx::test]
    async fn touch_auth_time_leaves_an_expired_session_alone(db: PgPool) {
        let (_, id) = insert_session(&db).await;
        expire(&db, "sessions").await;
        let mut conn = db.acquire().await.unwrap();

        assert!(!touch_auth_time(&mut conn, id, AUTH_TIME).await.unwrap());
        assert_eq!(auth_time_of(&db).await, 0);
    }

    #[sqlx::test]
    async fn revoke_records_the_reason(db: PgPool) {
        let (device_id, _) = insert_session(&db).await;
        let mut conn = db.acquire().await.unwrap();

        revoke_by_device(&mut conn, device_id, RevokeReason::Replaced)
            .await
            .unwrap();

        let (reason, revoked): (String, bool) =
            sqlx::query_as("select revoke_reason, revoked_at is not null from sessions")
                .fetch_one(&db)
                .await
                .unwrap();
        assert_eq!((reason.as_str(), revoked), ("replaced", true));
    }

    #[sqlx::test]
    async fn revoke_leaves_revoked_sessions_alone(db: PgPool) {
        let (device_id, _) = insert_session(&db).await;
        let mut conn = db.acquire().await.unwrap();
        sqlx::query(
            "update sessions set revoked_at = now() - interval '1 day', revoke_reason = 'logout'",
        )
        .execute(&db)
        .await
        .unwrap();

        revoke_by_device(&mut conn, device_id, RevokeReason::Replaced)
            .await
            .unwrap();

        let (reason, old): (String, bool) = sqlx::query_as(
            "select revoke_reason, revoked_at < now() - interval '1 hour' from sessions",
        )
        .fetch_one(&db)
        .await
        .unwrap();
        assert_eq!((reason.as_str(), old), ("logout", true));
    }

    const RETENTION: Duration = Duration::from_hours(30 * 24);

    async fn end_live_session(db: &PgPool, column: &str, ago: &str) {
        sqlx::query(sqlx::AssertSqlSafe(format!(
            "update sessions set {column} = now() - interval '{ago}' where revoked_at is null"
        )))
        .execute(db)
        .await
        .unwrap();
    }

    #[sqlx::test]
    async fn delete_ended_removes_sessions_past_retention(db: PgPool) {
        let (device_id, _) = insert_session(&db).await;
        end_live_session(&db, "revoked_at", "31 days").await;
        open_session(&db, device_id).await;
        end_live_session(&db, "expires_at", "31 days").await;
        let mut conn = db.acquire().await.unwrap();

        assert_eq!(delete_ended(&mut conn, RETENTION).await.unwrap(), 2);
        assert_eq!(count(&db, "sessions").await, 0);
    }

    #[sqlx::test]
    async fn delete_ended_keeps_live_and_recently_ended_sessions(db: PgPool) {
        let (device_id, _) = insert_session(&db).await;
        end_live_session(&db, "revoked_at", "29 days").await;
        open_session(&db, device_id).await;
        let mut conn = db.acquire().await.unwrap();

        assert_eq!(delete_ended(&mut conn, RETENTION).await.unwrap(), 0);
        assert_eq!(count(&db, "sessions").await, 2);
    }

    async fn state_of(db: &PgPool, id: SessionId) -> SessionState {
        let mut conn = db.acquire().await.unwrap();
        state(&mut conn, id).await.unwrap()
    }

    #[sqlx::test]
    async fn state_of_a_fresh_session_is_live(db: PgPool) {
        let (_, id) = insert_session(&db).await;

        assert!(matches!(state_of(&db, id).await, SessionState::Live));
    }

    #[sqlx::test]
    async fn state_past_the_cap_is_expired(db: PgPool) {
        let (_, id) = insert_session(&db).await;
        expire(&db, "sessions").await;

        assert!(matches!(state_of(&db, id).await, SessionState::Expired));
    }

    #[sqlx::test]
    async fn revocation_wins_over_expiry(db: PgPool) {
        let (_, id) = insert_session(&db).await;
        let mut conn = db.acquire().await.unwrap();
        revoke(&mut conn, id, RevokeReason::Replaced).await.unwrap();
        expire(&db, "sessions").await;

        assert!(matches!(
            state_of(&db, id).await,
            SessionState::Revoked(Some(RevokeReason::Replaced))
        ));
    }

    #[sqlx::test]
    async fn state_of_a_missing_session_is_revoked_without_a_reason(db: PgPool) {
        assert!(matches!(
            state_of(&db, SessionId::random()).await,
            SessionState::Revoked(None)
        ));
    }
}
