use std::fmt::{Display, Formatter};
use std::str::FromStr;
use thiserror::Error;

#[cfg(feature = "server")]
const ALPHABET: &[u8; 32] = b"0123456789ABCDEFGHJKMNPQRSTVWXYZ"; // no I, L, O, U

#[derive(Clone, Copy, PartialEq, Eq, Hash)]
pub struct InviteCode([u8; 12]);

impl InviteCode {
    #[cfg(feature = "server")]
    pub fn generate() -> Self {
        let mut code = [0; 12];
        getrandom::fill(&mut code).expect("getrandom failed");
        for b in &mut code {
            *b = ALPHABET[(*b & 0x1F) as usize];
        }
        InviteCode(code)
    }

    pub fn as_str(&self) -> &str {
        std::str::from_utf8(&self.0).expect("invite code is ASCII")
    }
}

#[derive(Debug, PartialEq, Eq, Error)]
pub enum ParseInviteCodeError {
    #[error("too short: {0} of 12 characters")]
    TooShort(usize),
    #[error("too long: more than 12 characters")]
    TooLong,
    #[error("invalid char: {0:?}")]
    InvalidCharacter(char),
}

impl FromStr for InviteCode {
    type Err = ParseInviteCodeError;

    fn from_str(s: &str) -> Result<Self, Self::Err> {
        let mut code = [0; 12];
        let mut len = 0;

        for c in s.chars() {
            let c = match c.to_ascii_uppercase() {
                c if c == '-' || c.is_whitespace() => continue,
                'O' => '0',
                'I' | 'L' => '1',
                c @ ('0'..='9' | 'A'..='Z') if c != 'U' => c,
                _ => return Err(ParseInviteCodeError::InvalidCharacter(c)),
            };

            if len == code.len() {
                return Err(ParseInviteCodeError::TooLong);
            }
            code[len] = c as u8;
            len += 1;
        }

        if len != code.len() {
            return Err(ParseInviteCodeError::TooShort(len));
        }

        Ok(InviteCode(code))
    }
}

impl Display for InviteCode {
    fn fmt(&self, f: &mut Formatter<'_>) -> std::fmt::Result {
        let s = self.as_str();
        write!(f, "{}-{}-{}", &s[0..4], &s[4..8], &s[8..12])
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn parse(s: &str) -> Result<String, ParseInviteCodeError> {
        s.parse::<InviteCode>().map(|code| code.as_str().to_owned())
    }

    #[test]
    fn spellings_of_one_code_parse_alike() {
        for s in ["7KQ2M9XD4HPA", "7kq2-m9xd 4hpa", "7KQ2-M9XD-4HPA"] {
            assert_eq!(parse(s), Ok("7KQ2M9XD4HPA".to_owned()), "{s}");
        }
    }

    #[test]
    fn maps_look_alikes() {
        assert_eq!(parse("OIL2M9XD4HPA"), Ok("0112M9XD4HPA".to_owned()));
    }

    #[test]
    fn rejects_malformed_codes() {
        assert_eq!(
            parse("7KQ2M9XD4HP"),
            Err(ParseInviteCodeError::TooShort(11))
        );
        assert_eq!(parse("7KQ2M9XD4HPAB"), Err(ParseInviteCodeError::TooLong));
        assert_eq!(
            parse("7KQ2M9XD4HPU"),
            Err(ParseInviteCodeError::InvalidCharacter('U'))
        );
        assert_eq!(
            parse("7KQ2M9XD4HP!"),
            Err(ParseInviteCodeError::InvalidCharacter('!'))
        );
    }

    #[test]
    fn displays_in_groups_of_four() {
        let code: InviteCode = "7KQ2M9XD4HPA".parse().unwrap();
        assert_eq!(code.to_string(), "7KQ2-M9XD-4HPA");
    }

    #[cfg(feature = "server")]
    #[test]
    fn generated_codes_round_trip() {
        let code = InviteCode::generate();

        assert_eq!(parse(code.as_str()).as_deref(), Ok(code.as_str()));
        assert_eq!(parse(&code.to_string()).as_deref(), Ok(code.as_str()));
    }
}
