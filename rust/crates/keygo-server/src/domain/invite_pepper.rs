use super::{InviteCode, InviteHash};
use hmac::{Hmac, KeyInit, Mac};
use sha2::Sha256;
use zeroize::{Zeroize, ZeroizeOnDrop};

#[derive(Zeroize, ZeroizeOnDrop)]
pub struct InvitePepper([u8; 32]);

impl InvitePepper {
    pub fn new(bytes: &[u8; 32]) -> Self {
        Self(*bytes)
    }

    pub fn hash(&self, code: &InviteCode) -> InviteHash {
        let mut mac = Hmac::<Sha256>::new_from_slice(&self.0).expect("HMAC accepts any key length");
        mac.update(code.as_str().as_bytes());
        <[u8; 32]>::from(mac.finalize().into_bytes()).into()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pepper(byte: u8) -> InvitePepper {
        InvitePepper::new(&[byte; 32])
    }

    #[test]
    fn spellings_of_one_code_hash_alike() {
        let a: InviteCode = "7KQ2M9XD4HPA".parse().unwrap();
        let b: InviteCode = "7kq2-m9xd 4hpa".parse().unwrap();

        assert_eq!(pepper(1).hash(&a), pepper(1).hash(&b));
    }

    #[test]
    fn hash_depends_on_the_pepper() {
        let code = InviteCode::generate();

        assert_ne!(pepper(1).hash(&code), pepper(2).hash(&code));
    }

    #[test]
    fn hash_is_hmac_sha256_of_the_canonical_code() {
        let code: InviteCode = "7KQ2-M9XD-4HPA".parse().unwrap();
        let mut mac = Hmac::<Sha256>::new_from_slice(&[1; 32]).unwrap();
        mac.update(b"7KQ2M9XD4HPA");

        assert_eq!(
            pepper(1).hash(&code).as_bytes(),
            &<[u8; 32]>::from(mac.finalize().into_bytes())
        );
    }
}
