//! Keys that stay in Java: the library calls back for what they do.

use super::context::Context;
use super::ec::signature_size;
use super::key::Key;
use crate::jvm::native::art::crypto::errors::{says, wrong, ELSE, PADDING};
use crate::jvm::native::art::crypto::Thing;
use crate::jvm::Trouble;
use determino_base::crypto::curves::Curve;
use determino_base::crypto::digests::Kind;
use determino_base::crypto::rsa::{self};
use serde::{Deserialize, Serialize};

/// What only Java can do with a key of its own.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct ForJava {
    key: i64,
    what: Asked,
    padding: i64,
    text: Vec<u8>,
    /// The most that may come back.
    pub(super) most: usize,
    /// What is thrown where the library doesn't know better.
    class: String,
    /// What is still to be done with what comes back.
    pub(super) of_oaep: Option<([Kind; 2], Vec<u8>)>,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Asked {
    SignsEc,
    SignsRsa,
    Deciphers,
}

impl ForJava {
    pub(crate) fn to_rsa(what: Asked, key: (&rsa::Key, i64), padding: i64, text: Vec<u8>, class: &str) -> ForJava {
        ForJava { key: key.1, what, padding, text, most: key.0.size(), class: class.into(), of_oaep: None }
    }

    pub(crate) fn to_ec(key: (&Curve, i64), text: &[u8]) -> ForJava {
        let (key, most) = (key.1, signature_size(key.0));
        let text = text.to_vec();
        ForJava { key, what: Asked::SignsEc, padding: 0, text, most, class: ELSE.into(), of_oaep: None }
    }

    /// Which method of `CryptoUpcalls` is asked.
    pub(crate) const METHODS: [&str; 3] = [
        "ecSignDigestWithPrivateKey(Ljava/security/PrivateKey;[B)[B",
        "rsaSignDigestWithPrivateKey(Ljava/security/PrivateKey;I[B)[B",
        "rsaDecryptWithPrivateKey(Ljava/security/PrivateKey;I[B)[B",
    ];

    /// By number: that method from 1 on, or -1 for a key that isn't there; the key, the padding.
    pub(crate) fn tells(&self, which: u8) -> i64 {
        let method = if self.key == 0 { -1 } else { self.what as i64 + 1 };
        [method, self.key, self.padding][which as usize]
    }

    pub(crate) fn text(&mut self) -> Vec<u8> {
        std::mem::take(&mut self.text)
    }

    pub(crate) fn key(&self) -> i64 {
        self.key
    }

    /// What comes of an answer.
    pub(crate) fn answered(self, answer: Option<Vec<u8>>) -> Result<Vec<u8>, Trouble> {
        let class = [ELSE, PADDING].into_iter().find(|c| *c == self.class).expect("one of these");
        let bad = |why| Err(wrong("RSA", why, class));
        match (self.what, answer) {
            (Asked::SignsEc, Some(a)) if a.len() <= self.most => Ok(a),
            (Asked::SignsEc, _) => Err(says(class, "Unknown BoringSSL error")),
            (Asked::SignsRsa, Some(a)) if a.len() <= self.most => Ok([vec![0; self.most - a.len()], a].concat()),
            (Asked::Deciphers, Some(a)) if a.len() > self.most => bad("DATA_TOO_LARGE"),
            (Asked::Deciphers, Some(a)) => match self.of_oaep {
                Some((kinds, label)) => rsa::Key::held_in_oaep(&a, kinds, &label).map_err(|e| wrong("RSA", e, class)),
                None => Ok(a),
            },
            _ => bad("internal error"),
        }
    }
}

impl Thing {
    /// An object of Java's that it keeps.
    pub(crate) fn of_java(&self) -> i64 {
        match self {
            Thing::Key(k) | Thing::Context(Context { key: k, .. }) => match k {
                Key::JavasRsa(_, at) | Key::JavasEc(_, at) => *at,
                _ => 0,
            },
            Thing::ForJava(a) => a.key(),
            Thing::Stream(s) => s.object(),
            _ => 0,
        }
    }
}
