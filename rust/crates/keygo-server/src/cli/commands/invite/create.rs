use super::{Connection, format_utc, with_db};
use crate::service::invite::{self, Created};
use anstream::{eprintln, println};
use anstyle::{AnsiColor, Style};
use anyhow::ensure;
use clap::Args;
use keygo_api::domain::InviteLink;
use qrcode::QrCode;
use qrcode::render::unicode::Dense1x2;
use std::fmt::{self, Display};
use std::time::Duration;
use url::Url;

const MIN_TTL: Duration = Duration::from_hours(24);
const MAX_TTL: Duration = Duration::from_hours(30 * 24);

const SHOWN_ONCE_WARNING: [&str; 3] = [
    "This is the only time this invite code and its QR code are shown.",
    "They are not stored and can never be displayed again: hand them over now,",
    "or revoke the invite later and create a new one.",
];

#[derive(Args)]
pub struct CreateInviteArgs {
    /// How long the invite stays redeemable, from 1 to 30 days, e.g. "72h" or "2weeks".
    #[arg(short, long, default_value = "1d", value_parser = parse_ttl)]
    ttl: Duration,
    /// URL that clients reach the server at, encoded into the invite's QR code.
    #[arg(long, env = "KEYGO_PUBLIC_URL", default_value = "http://localhost")]
    public_url: String,
    #[command(flatten)]
    connection: Connection,
}

fn parse_ttl(s: &str) -> anyhow::Result<Duration> {
    let ttl = humantime::parse_duration(s)?;
    ensure!(
        ttl >= MIN_TTL,
        "ttl must be at least {}",
        humantime::format_duration(MIN_TTL)
    );
    ensure!(
        ttl <= MAX_TTL,
        "ttl must be at most {}",
        humantime::format_duration(MAX_TTL)
    );
    Ok(ttl)
}

pub fn run(args: &CreateInviteArgs) -> anyhow::Result<()> {
    let pepper = args.connection.secrets.invite_pepper()?;

    let created = with_db(&args.connection, async |db| {
        Ok(invite::create(db, &pepper, args.ttl).await?)
    })?;

    let qr = qr_code(&InviteLink::new(&args.public_url, created.code).to_url())?;
    println!();
    println!("{}", details(&created, &args.public_url));
    // The QR code's own quiet zone spaces it from the details and the warning.
    println!("{qr}");
    eprintln!("{}", warning());
    Ok(())
}

fn details(created: &Created, public_url: &str) -> String {
    let Created { code, invite } = created;
    let label = Style::new().dimmed();
    let code_style = Style::new().fg_color(Some(AnsiColor::Green.into())).bold();
    [
        ("Invite code", format!("{code_style}{code}{code_style:#}")),
        ("Expires", format_utc(invite.expires_at)),
        ("ID", invite.id.to_string()),
        ("Server", public_url.to_owned()),
    ]
    .map(|(name, value)| format!("  {label}{name:<12}{label:#} {value}"))
    .join("\n")
}

fn warning() -> impl Display {
    const STYLE: Style = Style::new()
        .fg_color(Some(anstyle::Color::Ansi(AnsiColor::Yellow)))
        .bold();
    fmt::from_fn(|f| {
        for (i, line) in SHOWN_ONCE_WARNING.iter().enumerate() {
            let marker = if i == 0 { "! " } else { "  " };

            let newline = if i + 1 < SHOWN_ONCE_WARNING.len() {
                "\n"
            } else {
                ""
            };
            write!(f, "  {STYLE}{marker}{line}{STYLE:#}{newline}")?;
        }
        Ok(())
    })
}

fn qr_code(link: &Url) -> anyhow::Result<String> {
    Ok(QrCode::new(link.as_str())?
        .render::<Dense1x2>()
        .dark_color(Dense1x2::Dark)
        .light_color(Dense1x2::Light)
        .build())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::domain::InviteId;
    use crate::service::invite::Invite;
    use time::macros::datetime;

    #[test]
    fn ttl_accepts_its_bounds() {
        assert_eq!(parse_ttl("1d").unwrap(), MIN_TTL);
        assert_eq!(parse_ttl("30d").unwrap(), MAX_TTL);
    }

    #[test]
    fn ttl_outside_its_bounds_is_rejected() {
        assert!(parse_ttl("23h").is_err());
        assert!(parse_ttl("31d").is_err());
    }

    #[test]
    fn unparseable_ttl_is_rejected() {
        assert!(parse_ttl("soon").is_err());
    }

    #[test]
    fn details_show_code_expiry_id_and_server() {
        let created = Created {
            code: "7KQ2M9XD4HPA".parse().unwrap(),
            invite: Invite {
                id: InviteId::new(&[0xa3; 32].into(), &[]),
                created_at: datetime!(2026-10-17 08:30 UTC),
                expires_at: datetime!(2026-10-18 08:30 UTC),
            },
        };

        let details = details(&created, "https://keygo.example.com");

        assert_eq!(
            anstream::adapter::strip_str(&details).to_string(),
            [
                "  Invite code  7KQ2-M9XD-4HPA",
                "  Expires      2026-10-18 08:30 UTC",
                "  ID           a3a3a",
                "  Server       https://keygo.example.com",
            ]
            .join("\n"),
        );
    }
}
