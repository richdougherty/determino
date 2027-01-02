//! What happens on a connection. A call goes in steps: wherever the library wants to know something of Java's code, the step
//! ends with which method is to be asked, and the next one begins with what came of that.

use super::{gone, null, says, stop, told};
use crate::jvm::native::art::crypto::x509::text_of;
use crate::jvm::native::art::crypto::{Objects, Thing};
use crate::jvm::Trouble;
use determino_base::crypto::digests::Stream;
use determino_base::crypto::tls::errors::{Errors, Told};
use determino_base::crypto::tls::signatures::{Elsewhere, Private};
use determino_base::crypto::tls::{fits, link, Answer, Ask, Halt, Outside, Step, Wire};
use serde::{Deserialize, Serialize};

const HANDSHAKE: &str = "javax/net/ssl/SSLHandshakeException";
const END: &str = "java/io/EOFException";

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Engine {
    Handshakes,
    Reads,
    /// Reads, but leaves it there, and tells nobody what.
    Looks,
    Writes,
    Shuts,
}

/// Whom to ask, each by its place from 1 on: a method of the callbacks that came with the call, and after those the
/// methods of `CryptoUpcalls` that use a key of Java's.
pub(super) const CALLBACKS: [&str; 9] = [
    "onSSLStateChange(II)V",
    "verifyCertificateChain([[BLjava/lang/String;)V",
    "clientCertificateRequested([B[I[[B)V",
    "serverCertificateRequested([I)V",
    "clientPSKKeyRequested(Ljava/lang/String;[B[B)I",
    "serverPSKKeyRequested(Ljava/lang/String;Ljava/lang/String;[B)I",
    "onNewSessionEstablished(J)V",
    "serverSessionRequested([B)J",
    "selectApplicationProtocol([B)I",
];
const STATE_CHANGE: u8 = 1;
const VERIFY: u8 = 2;
const CLIENT_CERTIFICATE: u8 = 3;
const SERVER_CERTIFICATE: u8 = 4;
pub(super) const CLIENT_PSK: u8 = 5;
pub(super) const SERVER_PSK: u8 = 6;
const NEW_SESSION: u8 = 7;
const SESSION: u8 = 8;
const PROTOCOL: u8 = 9;
const SIGNS_EC: u8 = 10;
const SIGNS_RSA: u8 = 11;
const DECIPHERS: u8 = 12;

/// How much room there is for an identity and for a key.
pub(super) const IDENTITY_ROOM: i64 = 129;
pub(super) const KEY_ROOM: i64 = 256;

const PKCS1: i64 = 1;
const NO_PADDING: i64 = 3;

/// What a method is asked with.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
enum Argument {
    Number(i64),
    Bytes(Option<Vec<u8>>),
    Arrays(Vec<Vec<u8>>),
    Numbers(Vec<i64>),
}

/// A call that goes on.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Running {
    what: Engine,
    link: i64,
    /// How much may be read, or is to be written.
    most: i64,
    text: Vec<u8>,
    /// Where chance comes from, and how many steps there were.
    seed: Vec<u8>,
    steps: u64,
    now: u64,
    /// Java's code threw something that is thrown again in the end. Until then nobody is asked any more.
    has_thrown: bool,
    asked: u8,
    arguments: Vec<Argument>,
    gave: i32,
}

fn text(bytes: Option<Vec<u8>>) -> Argument {
    Argument::Bytes(bytes.map(|b| text_of(&b)))
}

/// What the library says when Java's code couldn't use an RSA key.
fn of_rsa(reason: (u32, &str), line: u32) -> Told {
    let file = "external/conscrypt/common/src/jni/main/cpp/conscrypt/native_crypto.cc".into();
    Told { file, ..Told::of((4, "RSA routines"), reason, "", line) }
}

const INTERNAL: (u32, &str) = (68, "internal error");

impl Running {
    fn goes(&self, step: &mut Step) -> Result<i32, Halt> {
        Ok(match self.what {
            Engine::Handshakes => step.handshakes().map(|()| 1)?,
            Engine::Shuts => step.shuts()? as i32,
            Engine::Writes => step.puts_text(&self.text)? as i32,
            Engine::Reads | Engine::Looks => unreachable!("these have a text"),
        })
    }

    /// What it asks, as Java's method wants it.
    fn asks(&mut self, ask: Ask, private: Option<&Private>) {
        use Argument::*;
        let wide = |all: &[u16]| Numbers(all.iter().map(|n| *n as i64).collect());
        (self.asked, self.arguments) = match ask {
            Ask::Begins => (STATE_CHANGE, vec![Number(0x10), Number(1)]),
            Ask::Ends => (STATE_CHANGE, vec![Number(0x20), Number(1)]),
            Ask::Verify { certificates, exchange } => {
                (VERIFY, vec![Arrays(certificates), text(Some(exchange.into_bytes()))])
            }
            Ask::ClientCertificate { kinds, ways, issuers } => {
                (CLIENT_CERTIFICATE, vec![Bytes(Some(kinds)), wide(&ways), Arrays(issuers)])
            }
            // In which ways the client checks is not known yet: Java's method gets none.
            Ask::ServerCertificate => (SERVER_CERTIFICATE, vec![Numbers(vec![])]),
            Ask::ClientPsk { hint } => (CLIENT_PSK, vec![text(hint), Number(IDENTITY_ROOM), Number(KEY_ROOM)]),
            Ask::ServerPsk { hint, identity } => (SERVER_PSK, vec![text(hint), text(Some(identity)), Number(KEY_ROOM)]),
            Ask::NewSession(n) => (NEW_SESSION, vec![Number(n)]),
            Ask::Session(id) => (SESSION, vec![Bytes(Some(id))]),
            Ask::Protocol(all) => (PROTOCOL, vec![Bytes(Some(all))]),
            Ask::Signs(Elsewhere { key, text, .. }) if matches!(private, Some(Private::ElsewhereEc(..))) => {
                (SIGNS_EC, vec![Number(key), Bytes(Some(text))])
            }
            Ask::Signs(Elsewhere { key, text, is_padded }) => {
                let padding = if is_padded { NO_PADDING } else { PKCS1 };
                (SIGNS_RSA, vec![Number(key), Number(padding), Bytes(Some(text))])
            }
            Ask::Deciphers { key, text } => (DECIPHERS, vec![Number(key), Number(NO_PADDING), Bytes(Some(text))]),
        };
    }

    /// What a method's answer is to the library: a number, and arrays; and what is wrong with it, if the library tells.
    fn heard(
        &self,
        number: i64,
        first: Option<Vec<u8>>,
        second: Option<Vec<u8>>,
        size: usize,
    ) -> Result<Answer, Option<Told>> {
        let key = |all: Option<Vec<u8>>| {
            let count = Some(number).filter(|n| (1..=KEY_ROOM).contains(n))?;
            all?.get(..count as usize).map(<[u8]>::to_vec)
        };
        Ok(match self.asked {
            STATE_CHANGE | VERIFY | CLIENT_CERTIFICATE | SERVER_CERTIFICATE | NEW_SESSION => Answer::Yes,
            CLIENT_PSK => match key(second).zip(first) {
                Some((key, mut identity)) => {
                    identity.truncate(identity.iter().position(|b| *b == 0).unwrap_or(identity.len()));
                    Answer::Psk { identity, key }
                }
                None => Answer::No,
            },
            SERVER_PSK => key(second).map_or(Answer::No, Answer::Bytes),
            SESSION if number == 0 => Answer::No,
            SESSION | PROTOCOL => Answer::Number(number),
            SIGNS_EC => match first {
                Some(made) if made.len() <= size => Answer::Bytes(made),
                _ => return Err(None),
            },
            SIGNS_RSA => match first {
                Some(made) if made.len() <= size => Answer::Bytes([vec![0; size - made.len()], made].concat()),
                made => return Err(Some(of_rsa(INTERNAL, if made.is_some() { 697 } else { 689 }))),
            },
            _ => match first {
                Some(made) if made.len() <= size => Answer::Bytes(made),
                Some(_) => return Err(Some(of_rsa((113, "DATA_TOO_LARGE"), 743))),
                None => return Err(Some(of_rsa(INTERNAL, 736))),
            },
        })
    }
}

impl Objects {
    fn running(&mut self, n: i64) -> Result<&mut Running, Trouble> {
        match self.things.get_mut(&n) {
            Some(Thing::Running(r)) => Ok(r),
            _ => Err(gone("a call on a connection")),
        }
    }

    /// The connection, the callbacks, how much, a thing of bytes to write or 0, one of chance, and the time in ms.
    pub(in crate::jvm::native::art::crypto) fn engine_begins(
        &mut self,
        what: Engine,
        o: &[i64],
    ) -> Result<Option<i64>, Trouble> {
        let (text, seed) = (self.bytes(o[3]).unwrap_or_default(), self.needed(o[4])?);
        if what == Engine::Shuts && o[0] == 0 {
            return Ok(Some(0));
        }
        self.link(o[0])?;
        if o[1] == 0 {
            return Err(null(Some("sslHandshakeCallbacks == null")));
        }
        if what == Engine::Writes && o[2] < 0 {
            return stop("a TLS write of less than nothing");
        }
        let running = Running {
            what,
            link: o[0],
            most: o[2],
            text,
            seed,
            steps: 0,
            now: o[5] as u64 / 1000,
            has_thrown: false,
            asked: 0,
            arguments: vec![],
            gave: 0,
        };
        Ok(Some(self.adds(Thing::Running(Box::new(running)))))
    }

    /// Goes on as far as it can: which method is to be asked, or 0 at the end.
    pub(in crate::jvm::native::art::crypto) fn engine_steps(&mut self, n: i64) -> Result<Option<i64>, Trouble> {
        if n == 0 {
            return Ok(Some(0));
        }
        loop {
            let mut running = self.running(n)?.clone();
            running.steps += 1;
            self.link(running.link)?;
            let mut random = Stream::new(&[&running.seed[..], &running.steps.to_be_bytes()].concat());
            let mut outside = Outside { now: running.now, random: &mut random, last: &mut self.last };
            let mut read = None;
            let gave = self.tls.with(running.link, &mut outside, |step| match running.what {
                Engine::Reads | Engine::Looks => {
                    let most = running.most.max(0) as usize;
                    let text = step.reads(most, running.what == Engine::Looks)?;
                    let gave = if running.most <= 0 { running.most } else { text.len() as i64 };
                    read = Some(text);
                    Ok(gave as i32)
                }
                _ => running.goes(step),
            });
            running.text = read.unwrap_or(running.text);
            let mut asks = 0;
            match gave.expect("looked at before") {
                Ok(gave) | Err(Halt::Gives(gave)) => running.gave = gave,
                Err(Halt::Fails) => running.gave = -1,
                Err(Halt::Unknown(what)) => return stop(&what),
                Err(Halt::Asks(ask)) if running.has_thrown => {
                    let answer = match *ask {
                        Ask::Begins | Ask::Ends | Ask::NewSession(_) => Answer::Yes,
                        Ask::Verify { .. } => {
                            return stop("a TLS handshake that goes on to certificates after an exception")
                        }
                        _ => Answer::No,
                    };
                    self.link(running.link)?.answer = Some(answer);
                    *self.running(n)? = running;
                    continue;
                }
                Err(Halt::Asks(ask)) => {
                    let private = self.tls.links[&running.link].config.credential.private.clone();
                    running.asks(*ask, private.as_ref());
                    asks = running.asked;
                }
            }
            *self.running(n)? = running;
            return Ok(Some(asks as i64));
        }
    }

    /// One of what a method is asked with: a number, or a thing.
    pub(in crate::jvm::native::art::crypto) fn engine_argument(
        &mut self,
        n: i64,
        which: u8,
    ) -> Result<Option<i64>, Trouble> {
        let thing = match self.running(n)?.arguments[which as usize].clone() {
            Argument::Number(n) => return Ok(Some(n)),
            Argument::Bytes(None) => return Ok(Some(0)),
            Argument::Bytes(Some(bytes)) => Thing::Bytes(bytes),
            Argument::Arrays(all) => Thing::Parts(all.into_iter().map(Some).collect()),
            Argument::Numbers(all) => Thing::Numbers(all),
        };
        Ok(Some(self.adds(thing)))
    }

    /// What a method answered: a number, and two things of bytes or 0.
    pub(in crate::jvm::native::art::crypto) fn engine_hears(&mut self, o: &[i64]) -> Result<(), Trouble> {
        let (first, second) = (self.bytes(o[2]), self.bytes(o[3]));
        let running = self.running(o[0])?.clone();
        let size = match &self.link(running.link)?.config.credential.private {
            Some(Private::ElsewhereEc(_, curve)) => crate::jvm::native::art::crypto::keys::signature_size(curve),
            Some(private @ Private::ElsewhereRsa(..)) => private.size(),
            _ => 0,
        };
        let heard = running.heard(o[1], first, second, size);
        if let (SESSION, Ok(Answer::Number(session))) = (running.asked, &heard) {
            // What held it there holds it here from now on.
            let held = self.tls.sessions.get_mut(session).ok_or_else(|| gone("a session of TLS"))?;
            held.outside = held.outside.saturating_sub(1);
        }
        let link = self.link(running.link)?;
        link.answer = Some(heard.unwrap_or_else(|told| {
            link.errors = Errors(told.into_iter().collect());
            Answer::No
        }));
        Ok(())
    }

    /// A method threw something: whether that is thrown again in the end.
    pub(in crate::jvm::native::art::crypto) fn engine_threw(&mut self, n: i64) -> Result<Option<i64>, Trouble> {
        let running = self.running(n)?;
        let is_kept = !matches!(running.asked, NEW_SESSION | SESSION);
        running.has_thrown |= is_kept;
        let (link, answer) = match running.asked {
            STATE_CHANGE | NEW_SESSION => (running.link, Answer::Yes),
            // Conscrypt doesn't look, and JNI's answer for what threw is 0.
            PROTOCOL => (running.link, Answer::Number(0)),
            _ => (running.link, Answer::No),
        };
        self.link(link)?.answer = Some(answer);
        Ok(Some(is_kept as i64))
    }

    /// The end of a call: what its method gives back, or a thing of what was read.
    pub(in crate::jvm::native::art::crypto) fn engine_ends(&mut self, n: i64) -> Result<Option<i64>, Trouble> {
        let Some(Thing::Running(running)) = self.things.remove(&n) else { return Ok(Some(0)) };
        let Running { what, link, gave, has_thrown, text, .. } = *running;
        let Some(of) = self.tls.links.get_mut(&link) else { return Err(gone("a connection")) };
        let outcome = link::outcome(of, gave);
        if what == Engine::Writes {
            // Its errors wait for who asks.
            return Ok(Some(gave as i64));
        }
        let errors = std::mem::take(&mut of.errors);
        if has_thrown {
            return Ok(Some(0));
        }
        let wrong = |outcome, text, class| Err(told(link, outcome, text, class, &errors));
        let given = |n: i32| Ok(Some(n as i64));
        match (what, outcome) {
            (Engine::Handshakes, _) if gave > 0 || matches!(outcome, 2 | 3) => given(outcome),
            (Engine::Handshakes, 0 | 5 | 6) if gave == 0 => Err(says(HANDSHAKE, "Connection closed by peer")),
            (Engine::Handshakes, _) if gave == 0 => wrong(outcome, "SSL handshake terminated", HANDSHAKE),
            (Engine::Handshakes, _) => wrong(outcome, "SSL handshake aborted", HANDSHAKE),
            (Engine::Shuts, _) if gave >= 0 => given(0),
            (Engine::Shuts, _) => wrong(outcome, "SSL shutdown failed", super::SSL),
            (Engine::Reads, 0) => self.adds_bytes(text),
            (Engine::Looks, 0 | 2 | 3 | 6) => given(0),
            (_, 2 | 3 | 6) => given(-outcome),
            (_, 5) if gave == 0 => Err(says(END, "Read error")),
            _ => wrong(outcome, "Read error", super::SSL),
        }
    }

    /// The far end of a connection's buffers.
    pub(super) fn wire(&mut self, n: i64) -> Result<&mut Wire, Trouble> {
        if n == 0 {
            return Err(null(Some("bio == null")));
        }
        if !self.tls.links.values().any(|l| l.wire == Some(n)) {
            return stop("a buffer of TLS whose connection is freed");
        }
        self.tls.wires.get_mut(&n).ok_or_else(|| gone("a buffer of TLS"))
    }

    fn engine_wire(&mut self, o: &[i64]) -> Result<&mut Wire, Trouble> {
        self.link(o[0])?;
        if o[1] == 0 {
            return Err(null(Some("sslHandshakeCallbacks == null")));
        }
        self.wire(o[2])
    }

    /// The connection, the callbacks, a buffer, a thing of bytes, and how many: all of them or none.
    pub(in crate::jvm::native::art::crypto) fn wire_takes(&mut self, o: &[i64]) -> Result<Option<i64>, Trouble> {
        let bytes = self.bytes(o[3]).unwrap_or_default();
        let wire = self.engine_wire(o)?;
        if o[4] < 0 || wire.comes.len() as i64 + o[4] > determino_base::crypto::tls::PAIR_SIZE as i64 {
            return Ok(Some(0));
        }
        Ok(Some(fits(&mut wire.comes, &bytes) as i64))
    }

    /// The same with an address and how many at most: a thing, or what is given back in its place.
    pub(in crate::jvm::native::art::crypto) fn wire_gives(&mut self, o: &[i64]) -> Result<Option<i64>, Trouble> {
        let wire = self.engine_wire(o)?;
        if o[3] == 0 {
            return Err(null(Some("destPtr == null")));
        }
        if o[4] <= 0 {
            return Ok(Some(0));
        }
        if wire.goes.is_empty() {
            return Ok(Some(-1));
        }
        let size = wire.goes.len().min(o[4] as usize);
        let bytes = wire.goes.drain(..size).collect();
        self.adds_bytes(bytes)
    }
}
