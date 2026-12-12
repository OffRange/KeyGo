use crate::domain::{AccessTokenKey, InvitePepper};
use crate::secrets::{DbPassword, OpaqueSetup, SecretStore};
use clap::{Args, ValueEnum};
use ipnet::IpNet;
use keygo_opaque::server::ServerSetup;
use secrecy::SecretString;
use std::net::IpAddr;
use std::path::PathBuf;

/// Everything `serve` reads, so `check` validates exactly what the server will run with.
#[derive(Args)]
pub struct DeploymentConfig {
    #[command(flatten)]
    pub server: ServerConfig,
    #[command(flatten)]
    pub secrets: SecretsConfig,
    #[command(flatten)]
    pub database: DatabaseConfig,
}

#[derive(Args)]
#[command(next_help_heading = "Server")]
pub struct ServerConfig {
    /// Deployment environment.
    #[arg(long, env = "KEYGO_ENVIRONMENT", value_enum, default_value_t)]
    pub environment: Environment,
    /// URL that clients reach the server at.
    #[arg(long, env = "KEYGO_PUBLIC_URL", default_value = "http://localhost")]
    pub public_url: String,
    /// Let anyone register without an invite.
    #[arg(long, env = "KEYGO_ALLOW_SIGNUPS")]
    pub allow_signups: bool,
    /// Reverse proxies whose X-Forwarded-For is believed, as comma-separated IPs or networks.
    /// List only the proxies: a client inside one of these networks can forge its address.
    #[arg(
        long,
        value_name = "NETWORKS",
        env = "KEYGO_TRUSTED_PROXIES",
        default_value = "",
        hide_default_value = true,
        value_parser = parse_networks
    )]
    pub trusted_proxies: Networks,
}

/// Clap parses a field spelled `Vec` one entry at a time, which cannot turn a blank variable into
/// an empty list. Behind an alias, one parser gets the whole value.
type Networks = Vec<IpNet>;

fn parse_networks(raw: &str) -> Result<Networks, String> {
    raw.split(',')
        .map(str::trim)
        .filter(|entry| !entry.is_empty())
        .map(parse_network)
        .collect()
}

fn parse_network(raw: &str) -> Result<IpNet, String> {
    if let Ok(ip) = raw.parse::<IpAddr>() {
        return Ok(ip.to_canonical().into());
    }

    match raw.parse::<IpNet>() {
        // Peers are compared in their IPv4 form, so this network would never match one.
        Ok(IpNet::V6(net)) if net.addr().to_ipv4_mapped().is_some() => Err(format!(
            "{raw:?} is an IPv4-mapped network, write it as an IPv4 network"
        )),
        Ok(net) => Ok(net),
        Err(_) => Err(format!(
            "{raw:?} is not an IP address or a network like 10.0.0.0/8"
        )),
    }
}

#[derive(Args)]
#[command(next_help_heading = "Secrets")]
pub struct SecretsConfig {
    /// Directory with one file per secret.
    #[arg(
        long = "secrets-dir",
        value_name = "DIR",
        env = "KEYGO_SECRETS_DIR",
        default_value = "/run/secrets"
    )]
    pub dir: PathBuf,
}

#[derive(Args)]
#[command(next_help_heading = "Database")]
pub struct DatabaseConfig {
    /// Connection URL. Replaces the options below and the db_password secret.
    #[arg(long = "db-url", env = "KEYGO_DATABASE_URL", hide_env_values = true)]
    pub url: Option<SecretString>,
    /// Postgres host.
    #[arg(
        long = "db-host",
        env = "KEYGO_DATABASE_HOST",
        default_value = "postgres"
    )]
    pub host: String,
    /// Postgres port.
    #[arg(long = "db-port", env = "KEYGO_DATABASE_PORT", default_value_t = 5432)]
    pub port: u16,
    /// Database name.
    #[arg(long = "db-name", env = "KEYGO_DATABASE_NAME", default_value = "keygo")]
    pub name: String,
    /// Database user. Its password is the db_password secret.
    #[arg(
        long = "db-user",
        value_name = "USER",
        env = "KEYGO_DATABASE_USERNAME",
        default_value = "keygo"
    )]
    pub username: String,
}

#[derive(ValueEnum, Clone, Copy, Default, Debug, PartialEq, Eq)]
pub enum Environment {
    #[default]
    #[value(alias = "prod")]
    Production,
    #[value(alias = "dev")]
    Development,
}

impl Environment {
    pub fn name(&self) -> &'static str {
        match self {
            Environment::Production => "production",
            Environment::Development => "development",
        }
    }
}

impl SecretsConfig {
    pub(crate) fn store(&self) -> SecretStore {
        SecretStore::new(&self.dir)
    }

    pub(crate) fn opaque_setup(&self) -> anyhow::Result<ServerSetup> {
        self.store().read::<OpaqueSetup>()
    }

    pub(crate) fn db_password(&self) -> anyhow::Result<SecretString> {
        self.store().read::<DbPassword>()
    }

    pub(crate) fn invite_pepper(&self) -> anyhow::Result<InvitePepper> {
        self.store().read::<InvitePepper>()
    }

    pub(crate) fn access_token_key(&self) -> anyhow::Result<AccessTokenKey> {
        self.store().read::<AccessTokenKey>()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use clap::Parser;

    #[derive(Parser)]
    struct Cli {
        #[command(flatten)]
        server: ServerConfig,
    }

    fn trusted_proxies(raw: &str) -> Result<Vec<IpNet>, String> {
        Cli::try_parse_from(["keygo-server", "--trusted-proxies", raw])
            .map(|cli| cli.server.trusted_proxies)
            .map_err(|err| err.to_string())
    }

    fn networks(expected: &[&str]) -> Result<Vec<IpNet>, String> {
        Ok(expected.iter().map(|net| net.parse().unwrap()).collect())
    }

    #[test]
    fn trusted_proxies_are_split_at_commas() {
        assert_eq!(
            trusted_proxies("10.0.0.0/8,2001:db8::/32"),
            networks(&["10.0.0.0/8", "2001:db8::/32"]),
        );
    }

    #[test]
    fn trusted_proxies_may_have_spaces_around_them() {
        assert_eq!(
            trusted_proxies(" 10.0.0.0/8, 172.16.0.0/12 "),
            networks(&["10.0.0.0/8", "172.16.0.0/12"]),
        );
    }

    #[test]
    fn single_trusted_proxy_addresses_cover_only_themselves() {
        assert_eq!(
            trusted_proxies("172.18.0.5,2001:db8::1,::ffff:10.0.0.1"),
            networks(&["172.18.0.5/32", "2001:db8::1/128", "10.0.0.1/32"]),
        );
    }

    #[test]
    fn blank_trusted_proxies_trust_nobody() {
        assert_eq!(trusted_proxies(""), networks(&[]));
        assert_eq!(trusted_proxies(" "), networks(&[]));
    }

    #[test]
    fn trailing_comma_in_trusted_proxies_is_ignored() {
        assert_eq!(trusted_proxies("10.0.0.0/8,"), networks(&["10.0.0.0/8"]));
    }

    #[test]
    fn invalid_trusted_proxy_is_named_in_the_error() {
        let err = trusted_proxies("10.0.0.0/8,caddy").unwrap_err();

        assert!(err.contains("\"caddy\" is not an IP address"), "{err}");
    }

    #[test]
    fn ipv4_mapped_networks_are_rejected() {
        let err = trusted_proxies("::ffff:10.0.0.0/104").unwrap_err();

        assert!(err.contains("write it as an IPv4 network"), "{err}");
    }
}
