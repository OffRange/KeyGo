use crate::api::{AppState, ErrorCode, HttpError, ServerError};
use axum::extract::{ConnectInfo, FromRequestParts};
use axum::http::request::Parts;
use axum::http::{HeaderMap, HeaderName};
use ipnet::IpNet;
use std::net::{IpAddr, SocketAddr};
use std::sync::Arc;
use thiserror::Error;

const X_FORWARDED_FOR: HeaderName = HeaderName::from_static("x-forwarded-for");
const IPV4_PREFIX: u8 = 32;
const IPV6_PREFIX: u8 = 64;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ClientIp(IpAddr);

impl ClientIp {
    pub fn network(self) -> IpNet {
        let prefix = match self.0 {
            IpAddr::V4(_) => IPV4_PREFIX,
            IpAddr::V6(_) => IPV6_PREFIX,
        };

        IpNet::new(self.0, prefix)
            .expect("prefix fits addr family")
            .trunc()
    }
}

#[derive(Clone)]
pub struct TrustedProxies(Arc<[IpNet]>);

#[derive(Debug, Clone, Copy, PartialEq, Eq, Error)]
#[error("x-forwarded-for has an entry that is not an ip address")]
pub struct ResolveError;

impl TrustedProxies {
    pub fn new(proxies: &[IpNet]) -> Self {
        Self(proxies.into())
    }

    pub fn contains(&self, ip: IpAddr) -> bool {
        self.0.iter().any(|net| net.contains(&ip))
    }

    pub fn resolve(&self, peer: IpAddr, headers: &HeaderMap) -> Result<ClientIp, ResolveError> {
        let hops = headers
            .get_all(X_FORWARDED_FOR)
            .iter()
            .rev()
            .flat_map(|value| value.as_bytes().rsplit(|&byte| byte == b','));

        let mut peer = peer.to_canonical();
        for hop in hops {
            if !self.contains(peer) {
                break;
            }

            peer = parse_hop(hop)?;
        }

        Ok(ClientIp(peer))
    }
}

fn parse_hop(hop: &[u8]) -> Result<IpAddr, ResolveError> {
    std::str::from_utf8(hop)
        .ok()
        .and_then(|hop| hop.trim().parse::<IpAddr>().ok())
        .map(|ip| ip.to_canonical())
        .ok_or(ResolveError)
}

impl HttpError for ResolveError {
    fn code(&self) -> ErrorCode {
        ErrorCode::Internal
    }
}

impl FromRequestParts<AppState> for ClientIp {
    type Rejection = ServerError;

    async fn from_request_parts(
        parts: &mut Parts,
        state: &AppState,
    ) -> Result<Self, Self::Rejection> {
        let ConnectInfo(peer) = ConnectInfo::<SocketAddr>::from_request_parts(parts, state).await?;

        Ok(state.trusted_proxies.resolve(peer.ip(), &parts.headers)?)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::api::error::render;
    use axum::http::{HeaderValue, Request, StatusCode};

    const PROXY: &str = "10.0.0.1";
    const CLIENT: &str = "203.0.113.7";

    fn resolve(peer: &str, forwarded_for: &[&[u8]]) -> Result<ClientIp, ResolveError> {
        let proxies = TrustedProxies::new(&["10.0.0.0/8".parse().unwrap()]);
        let headers = forwarded_for
            .iter()
            .map(|value| (X_FORWARDED_FOR, HeaderValue::from_bytes(value).unwrap()))
            .collect();

        proxies.resolve(peer.parse().unwrap(), &headers)
    }

    fn client(ip: &str) -> Result<ClientIp, ResolveError> {
        Ok(ClientIp(ip.parse().unwrap()))
    }

    async fn extract(peer: &str, forwarded_for: &str) -> Result<ClientIp, ServerError> {
        let state = AppState {
            trusted_proxies: TrustedProxies::new(&["10.0.0.0/8".parse().unwrap()]),
            ..crate::api::tests::state()
        };
        let peer = SocketAddr::new(peer.parse().unwrap(), 443);
        let (mut parts, ()) = Request::get("/")
            .extension(ConnectInfo(peer))
            .header(X_FORWARDED_FOR, forwarded_for)
            .body(())
            .unwrap()
            .into_parts();

        ClientIp::from_request_parts(&mut parts, &state).await
    }

    #[tokio::test]
    async fn extractor_resolves_through_the_configured_proxies() {
        assert_eq!(extract(PROXY, CLIENT).await.ok(), client(CLIENT).ok());
    }

    #[tokio::test]
    async fn extractor_uses_the_connected_peer() {
        assert_eq!(
            extract(CLIENT, "198.51.100.1").await.ok(),
            client(CLIENT).ok(),
        );
    }

    #[tokio::test]
    async fn extractor_reports_a_bad_entry_as_internal() {
        let (status, body) = render(extract(PROXY, "unknown").await.unwrap_err()).await;

        assert_eq!(status, StatusCode::INTERNAL_SERVER_ERROR);
        assert_eq!(body["code"], "internal");
    }

    #[tokio::test]
    async fn extractor_without_connect_info_is_internal() {
        let (mut parts, ()) = Request::get("/").body(()).unwrap().into_parts();
        let err = ClientIp::from_request_parts(&mut parts, &crate::api::tests::state())
            .await
            .unwrap_err();

        let (status, body) = render(err).await;
        assert_eq!(status, StatusCode::INTERNAL_SERVER_ERROR);
        assert_eq!(body["code"], "internal");
    }

    #[test]
    fn untrusted_peer_cannot_forward_an_address() {
        assert_eq!(resolve(CLIENT, &[b"198.51.100.1"]), client(CLIENT));
    }

    #[test]
    fn untrusted_peer_cannot_cause_an_error() {
        assert_eq!(resolve(CLIENT, &[b"garbage"]), client(CLIENT));
    }

    #[test]
    fn trusted_peer_without_the_header_is_the_client() {
        assert_eq!(resolve(PROXY, &[]), client(PROXY));
    }

    #[test]
    fn trusted_peer_forwards_the_client() {
        assert_eq!(resolve(PROXY, &[CLIENT.as_bytes()]), client(CLIENT));
    }

    #[test]
    fn trusted_hops_are_skipped() {
        assert_eq!(resolve(PROXY, &[b"203.0.113.7, 10.0.0.2"]), client(CLIENT));
    }

    #[test]
    fn entries_left_of_the_client_are_ignored() {
        assert_eq!(
            resolve(PROXY, &[b"garbage, 10.0.0.9, 203.0.113.7"]),
            client(CLIENT),
        );
    }

    #[test]
    fn repeated_headers_are_read_from_the_last_one() {
        assert_eq!(
            resolve(PROXY, &[b"198.51.100.1", b"203.0.113.7, 10.0.0.2"]),
            client(CLIENT),
        );
    }

    #[test]
    fn hops_continue_into_the_previous_header() {
        assert_eq!(
            resolve(PROXY, &[b"198.51.100.1, 203.0.113.7", b"10.0.0.2"]),
            client(CLIENT),
        );
    }

    #[test]
    fn chain_of_only_trusted_hops_ends_at_the_first() {
        assert_eq!(resolve(PROXY, &[b"10.0.0.3, 10.0.0.2"]), client("10.0.0.3"));
    }

    #[test]
    fn ipv4_mapped_addresses_are_treated_as_ipv4() {
        assert_eq!(
            resolve("::ffff:10.0.0.1", &[b"::ffff:203.0.113.7, ::ffff:10.0.0.2"]),
            client(CLIENT),
        );
    }

    #[test]
    fn ipv6_clients_are_resolved() {
        assert_eq!(resolve(PROXY, &[b"2001:db8::1"]), client("2001:db8::1"));
    }

    #[test]
    fn entry_from_a_trusted_hop_must_be_an_ip() {
        for value in [
            b"".as_slice(),
            b"unknown",
            b"203.0.113.7,",
            b"203.0.113.7:443",
            b"\xff",
        ] {
            assert_eq!(resolve(PROXY, &[value]), Err(ResolveError), "{value:?}",);
        }
    }

    #[test]
    fn long_trusted_chains_are_walked_to_the_client() {
        let forwarded_for = format!("{CLIENT}{}", ", 10.0.0.2".repeat(50));

        assert_eq!(resolve(PROXY, &[forwarded_for.as_bytes()]), client(CLIENT));
    }

    #[test]
    fn ipv4_addresses_dont_share_a_network() {
        let a = ClientIp("10.2.1.12".parse().unwrap());
        let b = ClientIp("10.2.1.13".parse().unwrap());

        assert_ne!(a.network(), b.network());
    }

    #[test]
    fn ipv6_addresses_in_one_64_share_a_network() {
        let a = ClientIp("2001:db8:1:2::1".parse().unwrap());
        let b = ClientIp("2001:db8:1:2:ffff::9".parse().unwrap());

        assert_eq!(a.network(), b.network());
    }
}
