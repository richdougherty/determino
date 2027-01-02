//! Hellos that hide another one (Encrypted Client Hello, RFC 9849): the one that everybody can read asks for a name of
//! the server's provider, and holds the one that is meant, enciphered for the server.

use super::errors::Told;
use super::extensions::{said, Hello, HIDDEN_HELLO, KNOWN, VERSIONS};
use super::keys::{expanded, extracted, Said};
use super::link::CLIENT_HELLO;
use super::records::{with1, with2, with3, Bytes, Message};
use super::{alert, told, Halt, Step, TLS_1_3};
use crate::crypto::ciphers::TAG;
use crate::crypto::curves::x25519_public;
use crate::crypto::hpke::{Agrees, Side};
use serde::{Deserialize, Serialize};

/// Of a hidden hello: which extensions of the other one belong to it.
const OF_OUTER: u16 = 0xfd00;
/// The names of the one way that this library has to agree on a secret for it, and to draw keys from that.
const X25519: u16 = 0x20;
const SHA256: u16 = 1;
const SEALED: [u16; 3] = [1, 2, 3];
/// What the server shows that it read the hidden one.
pub const SIGN: usize = 8;
/// Where that stands in a server's hello: the end of its random bytes.
pub const IN_RANDOM: usize = 4 + 2 + 32 - SIGN;
const OLD: [u16; 6] = [0x0300, 0x0301, 0x0302, 0x0303, 0xfeff, 0xfefd];

/// Whether what was hidden was read by the server.
#[derive(Clone, Copy, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Hidden {
    /// Nothing was, or it isn't known yet.
    #[default]
    Not,
    Read,
    Refused,
}

/// What a server gives out for it.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Config {
    pub all: Vec<u8>,
    id: u8,
    agrees: u16,
    key: Vec<u8>,
    /// How keys are drawn, and what a hello is sealed with.
    suites: Vec<(u16, u16)>,
    longest_name: u8,
    /// Whom everybody sees.
    pub name: Vec<u8>,
}

/// A server's own, with the secret that opens what was sealed for it.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Opener {
    pub config: Config,
    secret: [u8; 32],
}

/// What a client has of it during a handshake.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Hides {
    pub by: Option<(Config, Side)>,
    /// What the server needs to open it; only the first hello tells it.
    sent: Vec<u8>,
    random: Vec<u8>,
    /// As if only the hidden ones had been said, and the extensions of the last one.
    said: Said,
    kinds: Vec<u16>,
    /// What the outer hello says of it, or one that hides nothing.
    offer: Vec<u8>,
    /// What to try next, once it is sure who said so.
    pub retry: Vec<u8>,
    pub is_told: bool,
}

/// What a server has of it during a handshake.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Opens {
    by: Option<Opener>,
    side: Option<Side>,
    /// The hidden hello, until it is answered.
    hello: Option<Vec<u8>>,
}

/// Whether it looks like the name of a host, and not like an address.
fn is_name(name: &[u8]) -> bool {
    let is_part = |p: &[u8]| {
        (1..=63).contains(&p.len())
            && p.iter().all(|b| b.is_ascii_alphanumeric() || *b == b'-')
            && p[0] != b'-'
            && p[p.len() - 1] != b'-'
    };
    let last = name.rsplit(|b| *b == b'.').next().expect("one at least");
    let hex = last.strip_prefix(b"0x").or(last.strip_prefix(b"0X"));
    name.split(|b| *b == b'.').all(is_part)
        && !last.iter().all(u8::is_ascii_digit)
        && !hex.is_some_and(|h| h.iter().all(u8::is_ascii_hexdigit))
}

impl Config {
    /// One of several; None if it is of another kind than is known here. A server has to know all of its own.
    fn read(r: &mut Bytes, is_own: bool) -> Result<Option<Config>, Told> {
        let bad = |line| told!("DECODE_ERROR", "encrypted_client_hello", line);
        let before = r.0;
        let (version, held) = r.two().and_then(|v| Some((v, r.with2()?))).ok_or_else(|| bad(432))?;
        if version != HIDDEN_HELLO {
            return Ok(None);
        }
        let all = before[..before.len() - r.0.len()].to_vec();
        let parts = held.only(|r| {
            let (id, agrees) = (r.one()?, r.two()?);
            let key = r.with2().filter(|k| !k.is_done())?;
            let suites = r.with2().filter(|s| !s.is_done() && s.0.len().is_multiple_of(4))?.twos()?;
            let (longest, name) = (r.one()?, r.with1().filter(|n| !n.is_done())?);
            Some((id, agrees, key.0.to_vec(), suites, longest, name.0.to_vec(), r.with2()?))
        });
        let (id, agrees, key, suites, longest_name, name, mut more) = parts.ok_or_else(|| bad(463))?;
        if !is_name(&name) {
            return Ok(None);
        }
        let mut is_known = true;
        while !more.is_done() {
            let kind = more.two().filter(|_| more.with2().is_some()).ok_or_else(|| bad(487))?;
            is_known &= kind < 0x8000 && !is_own;
        }
        let suites = suites.chunks(2).map(|s| (s[0], s[1])).collect();
        Ok(is_known.then_some(Config { all, id, agrees, key, suites, longest_name, name }))
    }

    fn info(&self) -> Vec<u8> {
        [b"tls ech\0", &self.all[..]].concat()
    }
}

/// Whether a server gave out these, known or not; what is wrong with one is told.
pub fn is_list(all: &[u8], tells: &mut impl FnMut(Told)) -> bool {
    let Some(mut all) = Bytes(all).only(|r| r.with2()).filter(|all| !all.is_done()) else { return false };
    while !all.is_done() {
        if let Err(told) = Config::read(&mut all, false) {
            tells(told);
            return false;
        }
    }
    true
}

impl Opener {
    /// None for what isn't a server's config, or not of this key. Who uses this tells no more of it than that.
    pub fn new(secret: &[u8], config: &[u8]) -> Option<Opener> {
        let secret = secret.try_into().ok()?;
        let config = Bytes(config).only(|r| Config::read(r, true).ok().flatten())?;
        let is_known = |(draws, sealed): &(u16, u16)| *draws == SHA256 && SEALED.contains(sealed);
        let is_its = config.agrees == X25519 && config.key == x25519_public(&secret);
        (is_its && config.suites.iter().all(is_known)).then_some(Opener { config, secret })
    }

    fn side(&self, suite: (u16, u16), sent: &[u8]) -> Option<Side> {
        let suite = self.config.suites.iter().find(|s| **s == suite)?;
        Side::receiver(Agrees::X25519, suite.1, &self.secret, sent, &self.config.info()).ok()
    }
}

/// What the extension of an outer hello holds.
struct Offer<'a> {
    suite: (u16, u16),
    id: u8,
    sent: &'a [u8],
    hidden: &'a [u8],
}

impl Offer<'_> {
    fn read(held: Bytes) -> Option<Offer> {
        held.only(|r| {
            let (suite, id) = ((r.two()?, r.two()?), r.one()?);
            Some(Offer { suite, id, sent: r.with2()?.0, hidden: r.with2()?.0 })
        })
    }

    fn written(&self) -> Vec<u8> {
        let (draws, sealed) = (self.suite.0.to_be_bytes(), self.suite.1.to_be_bytes());
        [&[0][..], &draws, &sealed, &[self.id], &with2(self.sent), &with2(self.hidden)].concat()
    }
}

/// Everything of a hello before its extensions.
fn before_extensions(hello: &Hello, session_id: &[u8]) -> Vec<u8> {
    let suites = super::records::twos(&hello.suites);
    let (version, compressions) = (hello.version.to_be_bytes(), with1(&hello.compressions));
    [&version[..], &hello.random, &with1(session_id), &with2(&suites), &compressions].concat()
}

/// The hidden hello as it is meant, from what was sealed and the one that it came in. The alert, and what is wrong.
fn opened(text: &[u8], outer: &Hello) -> Result<Vec<u8>, (u8, Vec<Told>)> {
    let wrong = |alert, reason, line| (alert, vec![told!(reason, "encrypted_client_hello", line)]);
    let bad = |line| wrong(alert::DECODE_ERROR, "DECODE_ERROR", line);
    let mut r = Bytes(text);
    let hello = Hello::read_from(&mut r).map_err(|told| (alert::DECODE_ERROR, vec![told]))?;
    if r.0.iter().any(|b| *b != 0) {
        return Err(wrong(alert::ILLEGAL_PARAMETER, "DECODE_ERROR", 151));
    }
    if hello.extensions.is_empty() || !hello.session_id.is_empty() {
        return Err(bad(161));
    }
    let mut all = vec![];
    for (kind, held) in &hello.extensions {
        if *kind != OF_OUTER {
            all.extend(said(*kind, held));
            continue;
        }
        let mut wanted = Bytes(held).only(|r| r.with1()).filter(|w| !w.is_done()).ok_or_else(|| bad(204))?;
        let mut theirs = outer.extensions.iter();
        while !wanted.is_done() {
            let wanted = wanted.two().ok_or_else(|| bad(214))?;
            let not_there = |line| wrong(alert::ILLEGAL_PARAMETER, "INVALID_OUTER_EXTENSION", line);
            if wanted == HIDDEN_HELLO {
                return Err(not_there(220));
            }
            let (kind, held) = theirs.find(|(kind, _)| *kind == wanted).ok_or_else(|| not_there(230))?;
            all.extend(said(*kind, held));
        }
    }
    if all.len() > 0xffff {
        return Err(wrong(alert::DECODE_ERROR, "internal error", 256));
    }
    let body = [before_extensions(&hello, &outer.session_id), with2(&all)].concat();
    is_hidden_one(&body)?;
    Ok(body)
}

/// Whether it says of itself that it was hidden, and nothing of versions that never were.
fn is_hidden_one(body: &[u8]) -> Result<(), (u8, Vec<Told>)> {
    let illegal = |line| told!("INVALID_CLIENT_HELLO_INNER", "encrypted_client_hello", line);
    let bad = |line| (alert::DECODE_ERROR, vec![told!("DECODE_ERROR", "encrypted_client_hello", line)]);
    let hello = Hello::read(body).map_err(|told| (alert::ILLEGAL_PARAMETER, vec![told, illegal(106)]))?;
    let versions = hello.extension(VERSIONS).filter(|_| hello.extension(HIDDEN_HELLO) == Some(&[1]));
    let Some(versions) = versions else { return Err((alert::ILLEGAL_PARAMETER, vec![illegal(106)])) };
    let mut all = Bytes(versions).only(|r| r.with1()).filter(|all| !all.is_done()).ok_or_else(|| bad(116))?;
    while !all.is_done() {
        if OLD.contains(&all.two().ok_or_else(|| bad(123))?) {
            return Err((alert::ILLEGAL_PARAMETER, vec![illegal(130)]));
        }
    }
    Ok(())
}

/// Where the last `size` bytes of an extension stand in a hello that was read.
fn end_of(body: &[u8], kind: u16) -> Option<usize> {
    let mut r = Bytes(body);
    r.takes(2 + 32)?;
    r.with1()?;
    r.with2()?;
    r.with1()?;
    let mut all = r.with2()?;
    while !all.is_done() {
        let (found, _) = (all.two()?, all.with2()?);
        if found == kind {
            return Some(body.len() - all.0.len());
        }
    }
    None
}

impl Step<'_, '_> {
    /// By the first that is known here of those that the server gave out.
    pub fn chooses_hiding(&mut self) -> Result<(), Halt> {
        let Some(list) = self.link.config.ech.as_ref().filter(|_| self.link.hs.last >= TLS_1_3) else {
            return Ok(());
        };
        let mut all = Bytes(list).with2().expect("looked at when it was set");
        while !all.is_done() {
            let Some(config) = Config::read(&mut all, false).expect("looked at when it was set") else { continue };
            let goes = |s: &&(u16, u16)| s.0 == SHA256 && SEALED.contains(&s.1);
            let Some((_, sealed)) = config.suites.iter().find(goes).filter(|_| config.agrees == X25519) else {
                continue;
            };
            let seed = self.outside.random.takes(32);
            let made = Side::sender(Agrees::X25519, *sealed, &config.key, &config.info(), &seed);
            let Ok((side, sent)) = made else {
                let reason = (134, "INVALID_PEER_KEY");
                return Err(self.stops(Told::of((6, "public key routines"), reason, "hpke/hpke.cc", 250)));
            };
            self.link.hs.hides = Hides { by: Some((config, side)), sent, ..Hides::default() };
            return Ok(());
        }
        Ok(())
    }

    /// Whether its hello hides another.
    pub fn hides(&self) -> bool {
        self.link.hs.hides.by.is_some()
    }

    /// Whether the server couldn't read what was hidden.
    pub fn is_refused(&self) -> bool {
        self.link.hidden == Hidden::Refused
    }

    /// Of an outer hello.
    pub fn outer_name(&self) -> Option<&[u8]> {
        self.link.hs.hides.by.as_ref().map(|(config, _)| &config.name[..])
    }

    pub fn outer_offer(&self) -> Option<Vec<u8>> {
        let offer = &self.link.hs.hides.offer;
        (!offer.is_empty()).then(|| offer.clone())
    }

    /// Something that looks like a hidden hello.
    pub fn greases_hidden(&mut self) {
        if self.link.hs.last < TLS_1_3 || !self.link.config.greases_ech {
            return;
        }
        let random = &mut *self.outside.random;
        let id = random.takes(1)[0];
        let sent = x25519_public(&random.takes(32).try_into().expect("32"));
        let blocks = random.takes(8)[0] as usize % 4 + 4;
        let hidden = random.takes(32 * blocks + TAG);
        self.link.hs.hides.offer = Offer { suite: (SHA256, SEALED[0]), id, sent: &sent, hidden: &hidden }.written();
    }

    /// The hidden one as it is meant goes into what is summed; as it is sealed, it leaves out what the outer one says
    /// too.
    pub fn hides_hello(&mut self, outer_random: &[u8], session_id: &[u8]) -> Result<(), Halt> {
        if self.link.hs.hides.random.is_empty() {
            self.link.hs.hides.random = self.outside.random.takes(32);
        }
        let random = self.link.hs.hides.random.clone();
        let (mut own, mut shared, mut kinds_shared, mut kinds) = (vec![], vec![], vec![], vec![]);
        for kind in KNOWN {
            let Some((held, may_be_shared)) = self.offers(kind, true) else { continue };
            kinds.push(kind);
            if may_be_shared {
                kinds_shared.push(kind);
                shared.extend(said(kind, &held));
            } else {
                own.extend(said(kind, &held));
            }
        }
        let before = self.hello_before(&random, session_id, true)?;
        let summed = self.link.hs.hides.said.all.clone();
        let hello = self.with_psk(&before, [&own[..], &shared].concat(), &summed);
        let psk = &hello[before.len() + 2 + own.len() + shared.len()..];
        let of_outer = said(OF_OUTER, &with1(&super::records::twos(&kinds_shared)));
        let sealed = with2(&[&own[..], &of_outer, psk].concat());
        let mut text = [self.hello_before(&random, &[], true)?, sealed].concat();
        let hides = &mut self.link.hs.hides;
        hides.said.all.extend([&[CLIENT_HELLO], &with3(&hello)[..]].concat());
        hides.kinds = kinds;
        let (config, _) = hides.by.as_ref().expect("one that it hides by");
        let longest = config.longest_name as usize;
        let more = self.link.name.as_ref().map_or(9 + longest, |name| longest.saturating_sub(name.len()));
        text.resize((text.len() + more).next_multiple_of(32), 0);
        // What it is sealed with is the outer one, but for the sealed part itself.
        self.offers_hidden(&vec![0; text.len() + TAG]);
        let before = self.hello_before(outer_random, session_id, false)?;
        let outer = self.with_offers(&before);
        let (_, side) = self.link.hs.hides.by.as_mut().expect("one that it hides by");
        let hidden = side.seals(&outer, &text);
        self.offers_hidden(&hidden);
        self.link.hs.hides.sent = vec![];
        Ok(())
    }

    fn offers_hidden(&mut self, hidden: &[u8]) {
        let hides = &mut self.link.hs.hides;
        let (config, side) = hides.by.as_ref().expect("one that it hides by");
        hides.offer = Offer { suite: (SHA256, side.sealed), id: config.id, sent: &hides.sent, hidden }.written();
    }

    /// The server answered as if nothing were hidden.
    pub fn is_not_hidden(&mut self) {
        if self.hides() {
            self.link.hidden = Hidden::Refused;
        }
    }

    /// What a server shows by, of its hello up to where that stands and from there on (RFC 9849, 7.2).
    fn sign(&self, summed: &Said, random: &[u8], is_retry: bool, hello: &[u8], at: usize) -> Vec<u8> {
        let kind = self.sums().expect("TLS 1.3 has one");
        let sum = kind.of(&[&summed.all[..], &hello[..at], &[0; SIGN], &hello[at + SIGN..]].concat());
        let secret = extracted(kind, &vec![0; kind.size()], random);
        let label = if is_retry { "hrr ech accept confirmation" } else { "ech accept confirmation" };
        expanded(kind, &secret, label, &sum, SIGN)
    }

    /// Whether the server's first answer shows that it read the hidden hello.
    pub fn hears_if_hidden(&mut self, message: &Message, extensions: &[u8], is_retry: bool) -> Result<(), Halt> {
        let sums = self.sums();
        if is_retry && self.hides() {
            self.link.hs.hides.said.begins_again(sums);
        }
        let mut at = Some(IN_RANDOM);
        if is_retry {
            let [sign] = self.picks(extensions, [(HIDDEN_HELLO, true)], true)?;
            if sign.as_ref().is_some_and(|s| s.len() != SIGN) {
                return Err(self.fails(alert::DECODE_ERROR, told!("DECODE_ERROR", "tls13_client", 157)));
            }
            // The extensions are the last part of it.
            let mut r = Bytes(extensions);
            at = None;
            while let (Some(_), Some(kind)) = (&sign, r.two()) {
                r.with2();
                if kind == HIDDEN_HELLO {
                    at = Some(message.all.len() - r.0.len() - SIGN);
                }
            }
        }
        if !self.hides() {
            return Ok(());
        }
        let is_read = at.is_some_and(|at| self.shows_hidden(message, is_retry, at));
        self.link.hidden = if is_read { Hidden::Read } else { Hidden::Refused };
        if is_read && is_retry {
            self.link.hs.hides.said.all.extend(&message.all);
        }
        Ok(())
    }

    fn shows_hidden(&self, message: &Message, is_retry: bool, at: usize) -> bool {
        let hides = &self.link.hs.hides;
        message.all[at..at + SIGN] == self.sign(&hides.said, &hides.random, is_retry, &message.all, at)
    }

    /// From the server's hello on there was only the hidden one, if it read that.
    pub fn goes_on_hidden(&mut self, message: &Message) -> Result<(), Halt> {
        if self.link.hidden != Hidden::Read {
            return Ok(());
        }
        if self.link.hs.is_second && !self.shows_hidden(message, false, IN_RANDOM) {
            let told = told!("INCONSISTENT_ECH_NEGOTIATION", "tls13_client", 470);
            return Err(self.fails(alert::ILLEGAL_PARAMETER, told));
        }
        let hs = &mut self.link.hs;
        (hs.said, hs.sent) = (hs.hides.said.clone(), hs.hides.kinds.clone());
        self.link.client_random = hs.hides.random.clone();
        Ok(())
    }

    /// What a server says to who can't hide something from it.
    pub fn hears_retry_configs(&mut self, held: Bytes) -> Result<(), u8> {
        if self.link.version < TLS_1_3 || self.link.hidden == Hidden::Read {
            self.adds(told!("UNEXPECTED_EXTENSION", "extensions", 629));
            return Err(alert::UNSUPPORTED_EXTENSION);
        }
        if !is_list(held.0, &mut |told| self.link.errors.adds(told)) {
            return Err(alert::DECODE_ERROR);
        }
        if self.is_refused() {
            self.link.hs.hides.retry = held.0.to_vec();
        }
        Ok(())
    }

    /// For a client that hid something which its server couldn't open.
    pub fn retry_configs(&self) -> Option<Vec<u8>> {
        let by = self.link.hs.opens.by.as_ref().filter(|_| self.link.hidden != Hidden::Read)?;
        Some(with2(&by.config.all))
    }

    /// Only now is it sure who the server is, and that it is no use to go on.
    pub fn tells_refused(&mut self, told: Told) -> Result<(), Halt> {
        self.link.hs.hides.is_told = true;
        Err(self.fails(alert::ECH_REQUIRED, told))
    }

    /// What is hidden in a client's first hello, for a server that has the key for it.
    pub fn finds_hidden(&mut self, message: &Message, hello: &Hello) -> Result<(), Halt> {
        let bad = |line| told!("DECODE_ERROR", "handshake_server", line);
        let Some(held) = hello.extension(HIDDEN_HELLO) else { return Ok(()) };
        let mut held = Bytes(held);
        match held.one() {
            None => return Err(self.fails(alert::DECODE_ERROR, bad(415))),
            Some(0) => {}
            _ => return Ok(()),
        }
        let Some(offer) = Offer::read(held) else { return Err(self.fails(alert::DECODE_ERROR, bad(432))) };
        self.link.hs.opens.by = self.context().opener.clone();
        self.link.hidden = Hidden::Refused;
        let by = self.link.hs.opens.by.as_ref().filter(|by| by.config.id == offer.id);
        let Some(side) = by.and_then(|by| by.side(offer.suite, offer.sent)) else { return Ok(()) };
        self.link.hs.opens.side = Some(side);
        let Some(text) = self.opens_hidden(message, offer.hidden) else { return Ok(()) };
        let body = self.reads_hidden(&text, hello, told!("DECRYPTION_FAILED", "handshake_server", 468))?;
        (self.link.hs.opens.hello, self.link.hidden) = (Some(body), Hidden::Read);
        Ok(())
    }

    fn opens_hidden(&mut self, message: &Message, hidden: &[u8]) -> Option<Vec<u8>> {
        let end = end_of(&message.body, HIDDEN_HELLO).expect("read before");
        let mut beside = message.body.clone();
        beside[end - hidden.len()..end].fill(0);
        let side = self.link.hs.opens.side.as_mut().expect("one that was just begun");
        side.opens(&beside, hidden)
    }

    fn reads_hidden(&mut self, text: &[u8], outer: &Hello, after: Told) -> Result<Vec<u8>, Halt> {
        opened(text, outer).map_err(|(alert, why)| {
            self.sends_alert(alert);
            why.into_iter().chain([after]).for_each(|told| self.adds(told));
            Halt::Fails
        })
    }

    /// The same of the second, which has to be hidden like the first.
    pub fn finds_hidden_again(&mut self, message: &Message, hello: &Hello) -> Result<(), Halt> {
        if self.link.hidden != Hidden::Read {
            return Ok(());
        }
        let Some(held) = hello.extension(HIDDEN_HELLO) else {
            return Err(self.fails(alert::MISSING_EXTENSION, told!("MISSING_EXTENSION", "tls13_server", 911)));
        };
        let bad = |line| told!("DECODE_ERROR", "tls13_server", line);
        let offer = held.strip_prefix(&[0]).and_then(|held| Offer::read(Bytes(held)));
        let Some(offer) = offer else { return Err(self.fails(alert::DECODE_ERROR, bad(926))) };
        let opens = &self.link.hs.opens;
        let id = opens.by.as_ref().expect("what opened the first").config.id;
        let sealed = opens.side.as_ref().expect("what opened the first").sealed;
        if offer.suite != (SHA256, sealed) || offer.id != id || !offer.sent.is_empty() {
            return Err(self.fails(alert::ILLEGAL_PARAMETER, bad(935)));
        }
        let failed = told!("DECRYPTION_FAILED", "tls13_server", 947);
        let Some(text) = self.opens_hidden(message, offer.hidden) else {
            self.adds(told!("DECRYPTION_FAILED", "encrypted_client_hello", 336));
            return Err(self.fails(alert::DECRYPT_ERROR, failed));
        };
        self.link.hs.opens.hello = Some(self.reads_hidden(&text, hello, failed)?);
        Ok(())
    }

    /// The hidden hello stands in for the message that it came in, until that is answered.
    pub fn hidden_hello(&self) -> Option<Message> {
        self.link.hs.opens.hello.as_ref().map(|body| Message::of(CLIENT_HELLO, body.clone()))
    }

    pub fn answered_hidden(&mut self) {
        self.link.hs.opens.hello = None;
    }

    /// Room for the sign, in what a server asks another hello with.
    pub fn place_of_sign(&self) -> Vec<u8> {
        if self.link.hs.is_inner {
            said(HIDDEN_HELLO, &[0; SIGN])
        } else {
            vec![]
        }
    }

    /// Shows a client that the hidden hello was read.
    pub fn signs_hidden(&self, body: &mut [u8], is_retry: bool) {
        if !self.link.hs.is_inner {
            return;
        }
        let all = Message::of(super::link::SERVER_HELLO, body.to_vec()).all;
        let at = if is_retry { all.len() - SIGN } else { IN_RANDOM };
        let sign = self.sign(&self.link.hs.said, &self.link.client_random, is_retry, &all, at);
        body[at - 4..][..SIGN].copy_from_slice(&sign);
    }
}
