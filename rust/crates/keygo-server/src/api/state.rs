use crate::api::{RateLimits, TrustedProxies};
use crate::cache::{LoginStates, StepUpStates};
use crate::config::DeploymentConfig;
use crate::domain::TokenIssuer;
use crate::service::registration::Signup;
use anyhow::Context;
use keygo_dpop::DpopVerifier;
use sqlx::PgPool;
use std::sync::Arc;
use url::Url;

#[derive(Clone)]
pub struct AppState {
    pub public_url: Url,
    pub signup: Signup,
    pub opaque_state: keygo_opaque::server::ServerSetup,
    pub db: PgPool,
    pub login_states: LoginStates,
    pub step_up_states: StepUpStates,
    pub dpop_verifier: Arc<DpopVerifier>,
    pub token_issuer: Arc<TokenIssuer>,
    pub trusted_proxies: TrustedProxies,
    pub rate_limits: Arc<RateLimits>,
}

impl AppState {
    pub fn new(config: &DeploymentConfig, db: PgPool) -> anyhow::Result<Self> {
        let secrets = &config.secrets;
        let public_url = Url::parse(&config.server.public_url).context("invalid public url")?;
        let issuer = public_url.as_str().trim_end_matches('/').to_owned();
        Ok(Self {
            public_url,
            signup: if config.server.allow_signups {
                Signup::Open
            } else {
                Signup::InviteOnly(Arc::new(secrets.invite_pepper()?))
            },
            opaque_state: secrets.opaque_setup()?,
            db,
            login_states: LoginStates::new(),
            step_up_states: StepUpStates::new(),
            dpop_verifier: Arc::new(DpopVerifier::new()),
            token_issuer: Arc::new(TokenIssuer::new(secrets.access_token_key()?, issuer)),
            trusted_proxies: TrustedProxies::new(&config.server.trusted_proxies),
            rate_limits: Arc::default(),
        })
    }
}
