//! Sides that know each other by a password in place of certificates (SPAKE2+ in TLS 1.3, draft-bmw-tls-pake13).

use super::errors::Told;
use super::extensions::{said, PAKE};
use super::records::{with2, Bytes};
use super::signatures::of_point;
use super::{alert, told, Halt, Step, TLS_1_3};
use crate::crypto::big::Limbs;
use crate::crypto::spake2plus::{self, Between, Wrong, CONFIRM_SIZE, SHARE_SIZE};
use serde::{Deserialize, Serialize};

/// The one kind of it that the library knows.
const SPAKE2PLUS: u16 = 0x7d96;

/// What a side has of a password. Connections share it, and how often somebody may still guess wrong.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Password {
    pub is_client: bool,
    pub context: Vec<u8>,
    pub client: Vec<u8>,
    pub server: Vec<u8>,
    pub left: u32,
    w0: Vec<u8>,
    /// The second number of a client, and what was registered of it with a server.
    other: Vec<u8>,
}

impl Password {
    pub fn new(is_client: bool, password: &[u8], [context, client, server]: [&[u8]; 3], left: u32) -> Password {
        let all = spake2plus::registers(password, client, server);
        let [context, client, server] = [context, client, server].map(<[u8]>::to_vec);
        Password {
            is_client,
            context,
            client,
            server,
            left,
            w0: all.w0,
            other: if is_client { all.w1 } else { all.record },
        }
    }

    fn between(&self) -> Between<'_> {
        Between { context: &self.context, prover: &self.client, verifier: &self.server }
    }
}

/// A password in use, by its number.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Used {
    password: i64,
    /// What a client drew.
    drawn: Limbs,
    /// What it says in its hello, and a server in its own.
    says: Vec<u8>,
}

/// What a client sent: both names and its share.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Sent {
    client: Vec<u8>,
    server: Vec<u8>,
    share: Vec<u8>,
}

fn drawn(step: &mut Step) -> Limbs {
    spake2plus::curve().drawn(step.outside.random)
}

impl Step<'_, '_> {
    pub fn by_password(&self) -> bool {
        self.link.hs.password.is_some()
    }

    fn password(&mut self, number: i64) -> &mut Password {
        self.tls.passwords.get_mut(&number).expect("held by the connection")
    }

    /// What the sums say of what is wrong, and where each that says something itself stands.
    fn adds_sums(&mut self, wrong: Wrong, share: &[u8], [size, point, nowhere]: [u32; 3]) {
        let of_curve = |reason, file, line| Told::of((15, "elliptic curve routines"), reason, file, line);
        let (why, line) = match wrong {
            Wrong::Guess => return,
            Wrong::Size => (None, size),
            // Only the long form will do.
            Wrong::Point if share[0] != 4 => {
                (Some(of_curve((109, "INVALID_ENCODING"), "fipsmodule/ec/oct.cc.inc", 73)), point)
            }
            Wrong::Point => (Some(of_point(&spake2plus::curve(), share)), point),
            Wrong::Nowhere => {
                (Some(of_curve((119, "POINT_AT_INFINITY"), "fipsmodule/ec/p256-nistz.cc.inc", 534)), nowhere)
            }
        };
        why.into_iter().for_each(|why| self.adds(why));
        if line != 0 {
            let sums = (14, "common libcrypto routines");
            self.adds(Told::of(sums, (68, "internal error"), "spake2plus/spake2plus.cc", line));
        }
    }

    pub fn chooses_password(&mut self) -> Result<(), Halt> {
        self.link.hs.password = None;
        let all = self.link.config.passwords.clone();
        if self.link.hs.last < TLS_1_3 || !all.iter().any(|n| self.tls.passwords[n].is_client) {
            return Ok(());
        }
        let [number] = all[..] else {
            return Err(self.stops(told!("UNSUPPORTED_CREDENTIAL_LIST", "extensions", 3467)));
        };
        let drawn = drawn(self);
        let own = self.password(number);
        let share = spake2plus::share_of_prover(&own.w0, &drawn);
        let shares = [&SPAKE2PLUS.to_be_bytes()[..], &with2(&share)].concat();
        let says = [with2(&own.client), with2(&own.server), with2(&shares)].concat();
        self.link.hs.password = Some(Used { password: number, drawn, says });
        Ok(())
    }

    pub fn password_offer(&self) -> Option<Vec<u8>> {
        self.link.hs.password.as_ref().map(|used| used.says.clone())
    }

    /// Whether a client goes on with a server that only shows a certificate.
    pub fn takes_certificates(&self) -> bool {
        !self.by_password() && (self.link.config.verifies != 0 || self.link.config.passwords.is_empty())
    }

    /// The secret, for what the server answered.
    pub fn hears_password(&mut self, held: &[u8]) -> Result<Vec<u8>, Halt> {
        let bad = |line| told!("DECODE_ERROR", "extensions", line);
        let read = Bytes(held).only(|r| Some((r.two()?, r.with2()?)));
        let Some((_, sent)) = read.filter(|(kind, _)| *kind == SPAKE2PLUS) else {
            return Err(self.fails(alert::DECODE_ERROR, bad(3542)));
        };
        if sent.0.len() != SHARE_SIZE + CONFIRM_SIZE {
            return Err(self.fails(alert::ILLEGAL_PARAMETER, bad(3549)));
        }
        let used = self.link.hs.password.clone().expect("as it was offered");
        let own = self.password(used.password);
        if own.left == 0 {
            return Err(self.fails(alert::INTERNAL_ERROR, told!("PAKE_EXHAUSTED", "extensions", 3558)));
        }
        let (share, confirms) = sent.0.split_at(SHARE_SIZE);
        let secret = spake2plus::proves(&own.between(), [&own.w0, &own.other], &used.drawn, share, confirms);
        let wrong = match secret {
            Ok(secret) => return Ok(secret),
            Err(wrong) => wrong,
        };
        own.left -= 1;
        self.adds_sums(wrong, share, [0, 335, 0]);
        Err(self.fails(alert::ILLEGAL_PARAMETER, bad(3571)))
    }

    /// What a client would show that it knows a password by.
    pub fn hears_password_offer(&mut self, mut held: Bytes) -> Result<(), u8> {
        let mut wrong = |line| {
            self.adds(told!("DECODE_ERROR", "extensions", line));
            Err(alert::DECODE_ERROR)
        };
        let Some((client, server, mut shares)) = (|| Some((held.with2()?, held.with2()?, held.with2()?)))() else {
            return wrong(3610);
        };
        if !held.is_done() {
            return wrong(3610);
        }
        let (mut last, mut sent) = (None, None);
        while !shares.is_done() {
            let Some((kind, share)) = shares.two().and_then(|kind| Some((kind, shares.with2()?))) else {
                return wrong(3620);
            };
            if last.replace(kind).is_some_and(|last| last >= kind) {
                return wrong(3626);
            }
            if kind == SPAKE2PLUS {
                let [client, server, share] = [client, server, share].map(|b| b.0.to_vec());
                sent = Some(Sent { client, server, share });
            }
        }
        self.link.hs.sent_password = sent;
        Ok(())
    }

    /// Whether this one of a server's is what the client means.
    pub fn takes_password(&mut self, number: i64) -> Result<(), Told> {
        let own = &self.tls.passwords[&number];
        if own.is_client {
            return Err(told!("UNKNOWN_CERTIFICATE_TYPE", "tls13_server", 289));
        }
        let sent = self.link.hs.sent_password.as_ref();
        if !sent.is_some_and(|s| s.client == own.client && s.server == own.server) {
            return Err(told!("PEER_PAKE_MISMATCH", "tls13_server", 318));
        }
        self.link.hs.password = Some(Used { password: number, drawn: vec![], says: vec![] });
        Ok(())
    }

    /// A server's answer. By it the client can find out about one guess, which counts until it shows that it was right.
    pub fn answers_password(&mut self) -> Result<(), Halt> {
        let drawn = drawn(self);
        let number = self.link.hs.password.as_ref().expect("the one chosen").password;
        let share = self.link.hs.sent_password.take().expect("what it was chosen by").share;
        let own = self.password(number);
        if own.left == 0 {
            return Err(self.fails(alert::INTERNAL_ERROR, told!("PAKE_EXHAUSTED", "tls13_server", 808)));
        }
        own.left -= 1;
        match spake2plus::verifies(&own.between(), &own.w0, &own.other, &drawn, &share) {
            Ok((answer, secret)) => {
                let says = [&SPAKE2PLUS.to_be_bytes()[..], &with2(&answer)].concat();
                self.link.hs.password = Some(Used { password: number, drawn, says });
                self.next_secret(Some(&secret));
                Ok(())
            }
            Err(wrong) => {
                self.adds_sums(wrong, &share, [412, 447, 463]);
                Err(self.fails(alert::ILLEGAL_PARAMETER, told!("DECODE_ERROR", "tls13_server", 54)))
            }
        }
    }

    pub fn says_password(&self) -> Option<Vec<u8>> {
        self.password_offer().map(|says| said(PAKE, &says))
    }

    /// The client was right.
    pub fn restores_guess(&mut self) {
        if let Some(number) = self.link.hs.password.as_ref().map(|used| used.password) {
            self.password(number).left += 1;
        }
    }
}
