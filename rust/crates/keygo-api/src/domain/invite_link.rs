use super::InviteCode;
use std::str::FromStr;
use thiserror::Error;
use url::Url;

#[derive(Debug, PartialEq, Eq, Error)]
pub enum InviteLinkError {
    #[error("not a keygo://invite link")]
    NotAnInvite,
    #[error("the invite's server is not an http(s) url")]
    InvalidServer,
    #[error("the invite's code is not valid")]
    InvalidCode,
}

#[derive(Clone, PartialEq, Eq)]
pub struct InviteLink {
    pub server: String,
    pub code: InviteCode,
}

impl InviteLink {
    const SCHEME: &str = "keygo";
    const HOST: &str = "invite";
    const SERVER_KEY: &str = "s";
    const CODE_KEY: &str = "c";

    pub fn new(server: impl Into<String>, code: InviteCode) -> Self {
        Self {
            server: server.into(),
            code,
        }
    }

    pub fn to_url(&self) -> Url {
        Url::parse_with_params(
            &format!("{}://{}", Self::SCHEME, Self::HOST),
            [
                (Self::SERVER_KEY, self.server.as_str()),
                (Self::CODE_KEY, &self.code.to_string()),
            ],
        )
        .expect("keygo://invite is a valid base URL")
    }
}

impl FromStr for InviteLink {
    type Err = InviteLinkError;

    fn from_str(s: &str) -> Result<Self, Self::Err> {
        let url = Url::parse(s.trim()).map_err(|_| InviteLinkError::NotAnInvite)?;
        let is_invite = url.scheme() == Self::SCHEME
            && url
                .host_str()
                .is_some_and(|host| host.eq_ignore_ascii_case(Self::HOST))
            && matches!(url.path(), "" | "/")
            && url.fragment().is_none();
        if !is_invite {
            return Err(InviteLinkError::NotAnInvite);
        }

        let mut server = None;
        let mut code = None;
        for (key, value) in url.query_pairs() {
            let slot = match key.as_ref() {
                Self::SERVER_KEY => &mut server,
                Self::CODE_KEY => &mut code,
                _ => continue,
            };
            if slot.replace(value).is_some() {
                return Err(InviteLinkError::NotAnInvite);
            }
        }
        let (Some(server), Some(code)) = (server, code) else {
            return Err(InviteLinkError::NotAnInvite);
        };

        let is_http = Url::parse(&server).is_ok_and(|url| matches!(url.scheme(), "http" | "https"));
        if !is_http {
            return Err(InviteLinkError::InvalidServer);
        }
        let code = code.parse().map_err(|_| InviteLinkError::InvalidCode)?;
        Ok(Self::new(server, code))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn code() -> InviteCode {
        "7KQ2M9XD4HPA".parse().unwrap()
    }

    #[test]
    fn link_is_pinned() {
        assert_eq!(
            InviteLink::new("https://keygo.example.com", code())
                .to_url()
                .as_str(),
            "keygo://invite?s=https%3A%2F%2Fkeygo.example.com&c=7KQ2-M9XD-4HPA",
        );
    }

    #[test]
    fn round_trips() {
        for server in [
            "https://keygo.example.com",
            "https://keygo.example.com/",
            "http://localhost:8000",
            "http://[::1]:8443",
            "https://keygo.example.com/sync?x=1&y=2",
        ] {
            let link = InviteLink::new(server, code());
            assert!(link.to_url().as_str().parse() == Ok(link), "{server}");
        }
    }

    #[test]
    fn normalises_the_code() {
        let link: InviteLink = "keygo://invite?s=https%3A%2F%2Fkeygo.example.com&c=7kq2+m9xd-4hpa"
            .parse()
            .unwrap();
        assert_eq!(link.code.as_str(), "7KQ2M9XD4HPA");
    }

    #[test]
    fn ignores_order_case_and_unknown_keys() {
        let link: InviteLink =
            "KEYGO://INVITE?v=2&c=7KQ2M9XD4HPA&s=https%3A%2F%2Fkeygo.example.com"
                .parse()
                .unwrap();
        assert_eq!(link.server, "https://keygo.example.com");
    }

    #[test]
    fn rejects_what_is_not_an_invite() {
        for s in [
            "otpauth://totp/Acme:ada?secret=JBSWY3DP",
            "https://keygo.example.com",
            "keygo://vault?s=x&c=y",
            "just some text",
            "",
            "keygo://invite",
            "keygo://invite?c=7KQ2M9XD4HPA",
            "keygo://invite?s=https%3A%2F%2Fkeygo.example.com",
            "keygo://invite/x?s=https%3A%2F%2Fkeygo.example.com&c=7KQ2M9XD4HPA",
            "keygo://invite?s=https%3A%2F%2Fkeygo.example.com&c=7KQ2M9XD4HPA#x",
            "keygo://invite?s=https%3A%2F%2Fkeygo.example.com&s=https%3A%2F%2Fevil.example&c=7KQ2M9XD4HPA",
            "keygo://invite?s=https%3A%2F%2Fkeygo.example.com&c=7KQ2M9XD4HPA&c=0000M9XD4HPA",
        ] {
            assert_eq!(
                s.parse::<InviteLink>().err(),
                Some(InviteLinkError::NotAnInvite),
                "{s}"
            );
        }
    }

    #[test]
    fn rejects_a_server_that_is_no_http_url() {
        for s in [
            "keygo://invite?s=ftp%3A%2F%2Fkeygo.example.com&c=7KQ2M9XD4HPA",
            "keygo://invite?s=&c=7KQ2M9XD4HPA",
            "keygo://invite?s=keygo.example.com&c=7KQ2M9XD4HPA",
        ] {
            assert_eq!(
                s.parse::<InviteLink>().err(),
                Some(InviteLinkError::InvalidServer),
                "{s}"
            );
        }
    }

    #[test]
    fn rejects_an_invalid_code() {
        let server = "keygo://invite?s=https%3A%2F%2Fkeygo.example.com";
        for code in [
            "7KQ2M9XD4HP",
            "7KQ2M9XD4HPAB",
            "7KQ2M9XD4HPU",
            "7KQ2M9XD4HP%21",
            "",
        ] {
            assert_eq!(
                format!("{server}&c={code}").parse::<InviteLink>().err(),
                Some(InviteLinkError::InvalidCode),
                "{code}"
            );
        }
    }
}
