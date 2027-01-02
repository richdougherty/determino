//! The suites of ciphers that the library knows, and how a list of them comes of a text.

use super::errors::{Errors, Told};
use super::{told, TLS_1, TLS_1_2, TLS_1_3};
use crate::crypto::digests::Kind;
use Agreed::*;
use By::*;
use Enciphers::*;

/// How both come to a secret.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Agreed {
    Rsa,
    Ecdhe,
    Psk,
    /// Whatever the extensions of TLS 1.3 say.
    Any,
}

/// By what the server shows who it is.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum By {
    RsaSigns,
    RsaDeciphers,
    Ecdsa,
    Shared,
    Anything,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Enciphers {
    TripleDes,
    Aes128,
    Aes256,
    Aes128Gcm,
    Aes256Gcm,
    ChaCha20,
}

pub struct Suite {
    pub number: u16,
    /// As the standard names it, and as OpenSSL does.
    pub standard: &'static str,
    pub name: &'static str,
    pub agreed: Agreed,
    pub by: By,
    pub with: Enciphers,
    /// Of one whose records have a sum of their own.
    pub mac: Option<Kind>,
    /// What the handshake is summed with; None for what the version says.
    sums: Option<Kind>,
}

const fn suite(
    number: u16,
    standard: &'static str,
    name: &'static str,
    (agreed, by): (Agreed, By),
    with: Enciphers,
    (mac, sums): (Option<Kind>, Option<Kind>),
) -> Suite {
    Suite { number, standard, name, agreed, by, with, mac, sums }
}

const SHA: (Option<Kind>, Option<Kind>) = (Some(Kind::Sha1), None);
const SHA_256: (Option<Kind>, Option<Kind>) = (Some(Kind::Sha256), Some(Kind::Sha256));
const GCM_256: (Option<Kind>, Option<Kind>) = (None, Some(Kind::Sha256));
const GCM_384: (Option<Kind>, Option<Kind>) = (None, Some(Kind::Sha384));
const RSA: (Agreed, By) = (Agreed::Rsa, RsaDeciphers);
const PSK: (Agreed, By) = (Psk, Shared);
const ANY: (Agreed, By) = (Any, Anything);
const ECDSA: (Agreed, By) = (Ecdhe, Ecdsa);
const SIGNS: (Agreed, By) = (Ecdhe, RsaSigns);
const WITH_PSK: (Agreed, By) = (Ecdhe, Shared);

/// Those with AEADs first, as a processor with instructions for AES wants them; those of TLS 1.3 stand at the end.
pub static SUITES: [Suite; 25] = [
    suite(
        0xc02b,
        "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256",
        "ECDHE-ECDSA-AES128-GCM-SHA256",
        ECDSA,
        Aes128Gcm,
        GCM_256,
    ),
    suite(0xc02f, "TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256", "ECDHE-RSA-AES128-GCM-SHA256", SIGNS, Aes128Gcm, GCM_256),
    suite(
        0xc02c,
        "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384",
        "ECDHE-ECDSA-AES256-GCM-SHA384",
        ECDSA,
        Aes256Gcm,
        GCM_384,
    ),
    suite(0xc030, "TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384", "ECDHE-RSA-AES256-GCM-SHA384", SIGNS, Aes256Gcm, GCM_384),
    suite(
        0xcca9,
        "TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256",
        "ECDHE-ECDSA-CHACHA20-POLY1305",
        ECDSA,
        ChaCha20,
        GCM_256,
    ),
    suite(
        0xcca8,
        "TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256",
        "ECDHE-RSA-CHACHA20-POLY1305",
        SIGNS,
        ChaCha20,
        GCM_256,
    ),
    suite(
        0xccac,
        "TLS_ECDHE_PSK_WITH_CHACHA20_POLY1305_SHA256",
        "ECDHE-PSK-CHACHA20-POLY1305",
        WITH_PSK,
        ChaCha20,
        GCM_256,
    ),
    suite(0xc009, "TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA", "ECDHE-ECDSA-AES128-SHA", ECDSA, Aes128, SHA),
    suite(0xc013, "TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA", "ECDHE-RSA-AES128-SHA", SIGNS, Aes128, SHA),
    suite(0xc035, "TLS_ECDHE_PSK_WITH_AES_128_CBC_SHA", "ECDHE-PSK-AES128-CBC-SHA", WITH_PSK, Aes128, SHA),
    suite(0xc00a, "TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA", "ECDHE-ECDSA-AES256-SHA", ECDSA, Aes256, SHA),
    suite(0xc014, "TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA", "ECDHE-RSA-AES256-SHA", SIGNS, Aes256, SHA),
    suite(0xc036, "TLS_ECDHE_PSK_WITH_AES_256_CBC_SHA", "ECDHE-PSK-AES256-CBC-SHA", WITH_PSK, Aes256, SHA),
    suite(0xc023, "TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA256", "ECDHE-ECDSA-AES128-SHA256", ECDSA, Aes128, SHA_256),
    suite(0xc027, "TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA256", "ECDHE-RSA-AES128-SHA256", SIGNS, Aes128, SHA_256),
    suite(0x009c, "TLS_RSA_WITH_AES_128_GCM_SHA256", "AES128-GCM-SHA256", RSA, Aes128Gcm, GCM_256),
    suite(0x009d, "TLS_RSA_WITH_AES_256_GCM_SHA384", "AES256-GCM-SHA384", RSA, Aes256Gcm, GCM_384),
    suite(0x002f, "TLS_RSA_WITH_AES_128_CBC_SHA", "AES128-SHA", RSA, Aes128, SHA),
    suite(0x008c, "TLS_PSK_WITH_AES_128_CBC_SHA", "PSK-AES128-CBC-SHA", PSK, Aes128, SHA),
    suite(0x0035, "TLS_RSA_WITH_AES_256_CBC_SHA", "AES256-SHA", RSA, Aes256, SHA),
    suite(0x008d, "TLS_PSK_WITH_AES_256_CBC_SHA", "PSK-AES256-CBC-SHA", PSK, Aes256, SHA),
    suite(0x000a, "TLS_RSA_WITH_3DES_EDE_CBC_SHA", "DES-CBC3-SHA", RSA, TripleDes, SHA),
    suite(0x1301, "TLS_AES_128_GCM_SHA256", "TLS_AES_128_GCM_SHA256", ANY, Aes128Gcm, GCM_256),
    suite(0x1302, "TLS_AES_256_GCM_SHA384", "TLS_AES_256_GCM_SHA384", ANY, Aes256Gcm, GCM_384),
    suite(0x1303, "TLS_CHACHA20_POLY1305_SHA256", "TLS_CHACHA20_POLY1305_SHA256", ANY, ChaCha20, GCM_256),
];

/// How many of them a list may have: all but those of TLS 1.3, which are always on.
const LISTED: usize = 22;

impl Suite {
    pub fn by_number(number: u16) -> Option<&'static Suite> {
        SUITES.iter().find(|s| s.number == number)
    }

    /// One that was found before.
    pub fn known(number: u16) -> &'static Suite {
        Suite::by_number(number).expect("a suite of the library's")
    }

    pub fn first_version(&self) -> u16 {
        match self.sums {
            _ if self.agreed == Any => TLS_1_3,
            Some(_) => TLS_1_2,
            // Of SSL 3.0, which is never on.
            None => TLS_1 - 1,
        }
    }

    pub fn is_for(&self, version: u16) -> bool {
        (self.agreed == Any) == (version >= TLS_1_3) && self.first_version() <= version
    }

    /// Whether the server shows who it is by a certificate.
    pub fn has_certificate(&self) -> bool {
        matches!(self.by, RsaSigns | RsaDeciphers | Ecdsa)
    }

    /// What the handshake is summed with. None for MD5 and SHA-1 together.
    pub fn sums(&self, version: u16) -> Option<Kind> {
        self.sums.or((version >= TLS_1_2).then_some(Kind::Sha256))
    }

    /// How the secret is agreed on and signed, in a word.
    pub fn exchange(&self) -> &'static str {
        match (self.agreed, self.by) {
            (Agreed::Rsa, _) => "RSA",
            (Ecdhe, Ecdsa) => "ECDHE_ECDSA",
            (Ecdhe, Shared) => "ECDHE_PSK",
            (Ecdhe, _) => "ECDHE_RSA",
            (Psk, _) => "PSK",
            (Any, _) => "GENERIC",
        }
    }

    fn bits(&self) -> u32 {
        match self.with {
            TripleDes => 112,
            Aes128 | Aes128Gcm => 128,
            Aes256 | Aes256Gcm | ChaCha20 => 256,
        }
    }

    pub fn key_size(&self) -> usize {
        match self.with {
            TripleDes => 24,
            Aes128 | Aes256 | Aes128Gcm | Aes256Gcm | ChaCha20 => self.bits() as usize / 8,
        }
    }

    /// Of one that goes in blocks.
    pub fn block(&self) -> usize {
        if self.with == TripleDes {
            8
        } else {
            16
        }
    }

    /// Only found by its own name.
    fn is_old(&self) -> bool {
        self.with == TripleDes || self.agreed == Ecdhe && self.mac == Some(Kind::Sha256)
    }

    /// Whether a word stands for it: also of one that goes by its name alone, if this asks for those.
    fn is_called(&self, word: &str) -> Option<bool> {
        Some(match word {
            "ALL" | "HIGH" | "FIPS" => true,
            "kRSA" | "RSA" => self.agreed == Agreed::Rsa,
            "kECDHE" | "kEECDH" | "ECDH" | "ECDHE" | "EECDH" => self.agreed == Ecdhe,
            "kPSK" | "PSK" => self.agreed == Psk,
            "aRSA" => matches!(self.by, RsaSigns | RsaDeciphers),
            "aECDSA" | "ECDSA" => self.by == Ecdsa,
            "aPSK" => self.by == Shared,
            "3DES" => self.with == TripleDes,
            "AES128" => matches!(self.with, Aes128 | Aes128Gcm),
            "AES256" => matches!(self.with, Aes256 | Aes256Gcm),
            "AES" => !matches!(self.with, TripleDes | ChaCha20),
            "AESGCM" => matches!(self.with, Aes128Gcm | Aes256Gcm),
            "CHACHA20" => self.with == ChaCha20,
            "SHA1" | "SHA" => self.mac == Some(Kind::Sha1),
            "SSLv3" | "TLSv1" => self.first_version() < TLS_1,
            "TLSv1.2" => self.first_version() == TLS_1_2,
            _ => return None,
        })
    }
}

#[derive(Clone, Copy, PartialEq)]
enum Rule {
    Adds,
    /// Off, and back to the front.
    Deletes,
    /// To the end.
    Orders,
    /// Off for good.
    Kills,
    Special,
}

/// A list while it is made: where it stands, whether it is on, and whether the next one is as good.
struct List(Vec<(&'static Suite, bool, bool)>);

impl List {
    fn goes(&mut self, rule: Rule, in_group: bool, is_meant: impl Fn(&Suite) -> bool) {
        let all = std::mem::take(&mut self.0);
        let (mut stay, mut moved) = (vec![], vec![]);
        for (suite, is_on, group) in all {
            match rule {
                _ if !is_meant(suite) => stay.push((suite, is_on, group)),
                Rule::Kills => {}
                Rule::Adds if !is_on => moved.push((suite, true, in_group)),
                Rule::Orders if is_on => moved.push((suite, true, false)),
                Rule::Deletes if is_on => moved.push((suite, false, false)),
                Rule::Adds | Rule::Deletes | Rule::Orders | Rule::Special => stay.push((suite, is_on, group)),
            }
        }
        self.0 = if rule == Rule::Deletes { [moved, stay].concat() } else { [stay, moved].concat() };
    }

    fn sorts(&mut self) {
        for bits in [256, 128, 112] {
            self.goes(Rule::Orders, false, |s| s.bits() == bits);
        }
    }

    /// `strict`: an unknown word is an error, and only a colon stands between two.
    fn reads(&mut self, text: &[u8], strict: bool) -> Result<(), Told> {
        let ends = |b: u8| b == b':' || !strict && matches!(b, b' ' | b';' | b',');
        let (mut at, mut in_group, mut has_group) = (0, false, false);
        while let Some(&b) = text.get(at) {
            let rule = match b {
                b']' if in_group => {
                    if let Some(last) = self.0.last_mut() {
                        last.2 = false;
                    }
                    (at, in_group) = (at + 1, false);
                    continue;
                }
                b'|' if in_group => {
                    at += 1;
                    continue;
                }
                _ if in_group && !b.is_ascii_alphanumeric() => {
                    return Err(told!("UNEXPECTED_OPERATOR_IN_GROUP", "ssl_cipher", 862));
                }
                _ if in_group => Rule::Adds,
                b'-' => Rule::Deletes,
                b'+' => Rule::Orders,
                b'!' => Rule::Kills,
                b'@' => Rule::Special,
                b'[' => {
                    (at, in_group, has_group) = (at + 1, true, true);
                    continue;
                }
                _ => Rule::Adds,
            };
            if rule != Rule::Adds {
                at += 1;
                if has_group {
                    return Err(told!("MIXED_SPECIAL_OPERATOR_WITH_GROUPS", "ssl_cipher", 892));
                }
            } else if ends(b) {
                at += 1;
                continue;
            }
            let mut words = vec![];
            loop {
                let from = at;
                while text.get(at).is_some_and(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'.' | b'_')) {
                    at += 1;
                }
                if from == at {
                    return Err(told!("INVALID_COMMAND", "ssl_cipher", 921));
                }
                words.push(std::str::from_utf8(&text[from..at]).expect("letters"));
                if rule == Rule::Special || text.get(at) != Some(&b'+') {
                    break;
                }
                at += 1;
            }
            if rule == Rule::Special {
                if words != ["STRENGTH"] {
                    return Err(told!("INVALID_COMMAND", "ssl_cipher", 986));
                }
                self.sorts();
                while text.get(at).is_some_and(|b| !ends(*b)) {
                    at += 1;
                }
                continue;
            }
            let one = SUITES.iter().find(|s| words == [s.name] || words == [s.standard]);
            if let Some(one) = one {
                self.goes(rule, in_group, |s| s.number == one.number);
                continue;
            }
            if words.iter().any(|w| SUITES[0].is_called(w).is_none()) {
                if strict {
                    return Err(told!("INVALID_COMMAND", "ssl_cipher", 969));
                }
                continue;
            }
            // Two words for versions that differ stand for none.
            let old = rule != Rule::Adds || words.contains(&"3DES");
            let is_meant = |s: &Suite| (old || !s.is_old()) && words.iter().all(|w| s.is_called(w) == Some(true));
            self.goes(rule, in_group, is_meant);
        }
        if in_group {
            return Err(told!("INVALID_COMMAND", "ssl_cipher", 1005));
        }
        Ok(())
    }
}

/// The suites that a text asks for, best first, and whether the one after each is as good. An empty list is an error, too, but it
/// is what there is from then on.
pub fn listed(text: &[u8], strict: bool, errors: &mut Errors) -> (Option<Vec<(u16, bool)>>, bool) {
    let mut list = List(SUITES[..LISTED].iter().map(|s| (s, false, false)).collect());
    let mut read = Ok(());
    let rest = match text.strip_prefix(b"DEFAULT") {
        Some(rest) => {
            read = list.reads(b"ALL", strict);
            rest.strip_prefix(b":").unwrap_or(rest)
        }
        None => text,
    };
    if let Err(e) = read.and_then(|()| list.reads(rest, strict)) {
        errors.adds(e);
        return (None, false);
    }
    let all: Vec<_> = list.0.iter().filter(|s| s.1).map(|s| (s.0.number, s.2)).collect();
    let has_some = !all.is_empty();
    if !has_some {
        errors.adds(told!("NO_CIPHER_MATCH", "ssl_cipher", 1144));
    }
    (Some(all), has_some)
}
