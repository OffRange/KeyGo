use std::str::FromStr;
use std::sync::Arc;

use keygo_api::domain::{InviteLink as CoreInviteLink, InviteLinkError as CoreInviteLinkError};

#[derive(Debug, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum InviteLinkError {
    #[error("not a keygo invite link")]
    NotAnInvite,
    #[error("the invite's server is not an http(s) url")]
    InvalidServer,
    #[error("the invite's code is not valid")]
    InvalidCode,
}

impl From<CoreInviteLinkError> for InviteLinkError {
    fn from(value: CoreInviteLinkError) -> Self {
        match value {
            CoreInviteLinkError::NotAnInvite => Self::NotAnInvite,
            CoreInviteLinkError::InvalidServer => Self::InvalidServer,
            CoreInviteLinkError::InvalidCode => Self::InvalidCode,
        }
    }
}

#[derive(Debug, PartialEq, Eq, uniffi::Record)]
pub struct InviteLink {
    pub server_url: String,
    pub code: String,
}

impl From<CoreInviteLink> for InviteLink {
    fn from(value: CoreInviteLink) -> Self {
        Self {
            server_url: value.server,
            code: value.code.as_str().to_owned(),
        }
    }
}

#[derive(uniffi::Object)]
pub struct InviteLinkParser;

#[uniffi::export]
impl InviteLinkParser {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self)
    }

    pub fn parse(&self, link: String) -> Result<InviteLink, InviteLinkError> {
        Ok(CoreInviteLink::from_str(&link)?.into())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn parse(link: &str) -> Result<InviteLink, InviteLinkError> {
        InviteLinkParser.parse(link.to_owned())
    }

    #[test]
    fn returns_the_server_and_canonical_code() {
        assert_eq!(
            parse("keygo://invite?s=https%3A%2F%2Fkeygo.example.com&c=7kq2-m9xd-4hpa"),
            Ok(InviteLink {
                server_url: "https://keygo.example.com".to_owned(),
                code: "7KQ2M9XD4HPA".to_owned(),
            }),
        );
    }
}
