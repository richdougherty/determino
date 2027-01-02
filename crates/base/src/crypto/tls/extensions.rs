//! What hellos say beyond their fixed parts (RFC 8446, 4.2, and those before it).

use super::credentials::is_sct_list;
use super::errors::Told;
use super::groups;
use super::keys::{expanded, extracted};
use super::link::protocols;
use super::records::{twos, with1, with2, Bytes};
use super::sessions::Found;
use super::signatures::TAKEN;
use super::suites::By;
use super::{alert, options, told, Ask, Halt, Step, TLS_1_2, TLS_1_3};
use crate::crypto::digests::hmac;

pub const NAME: u16 = 0;
pub const STATUS: u16 = 5;
pub const GROUPS: u16 = 10;
pub const POINTS: u16 = 11;
pub const WAYS: u16 = 13;
pub const PROTOCOLS: u16 = 16;
pub const SCTS: u16 = 18;
pub const CLIENT_KIND: u16 = 19;
const PADDING: u16 = 21;
pub const EXTENDED_SECRET: u16 = 23;
pub const TICKET: u16 = 35;
pub const PSK: u16 = 41;
pub const EARLY_DATA: u16 = 42;
pub const VERSIONS: u16 = 43;
pub const COOKIE: u16 = 44;
pub const PSK_MODES: u16 = 45;
pub const ISSUERS: u16 = 47;
pub const SHARES: u16 = 51;
pub const FLAGS: u16 = 62;
pub const HIDDEN_HELLO: u16 = 0xfe0d;
pub const RENEGOTIATE: u16 = 0xff01;
pub const PAKE: u16 = 0x8a3b;

const QUIC: u16 = 57;
const COMPRESSES: u16 = 27;
const DELEGATED: u16 = 34;
const ANCHORS: u16 = 0xca34;
const NEXT_PROTOCOL: u16 = 13172;
const SERVER_PADDING: u16 = 4832;
pub const SERVER_KIND: u16 = 20;

/// Those that the library knows, in the order that it says them. What isn't said here is never said by it.
pub const KNOWN: [u16; 31] = [
    NAME,
    HIDDEN_HELLO,
    EXTENDED_SECRET,
    RENEGOTIATE,
    GROUPS,
    POINTS,
    TICKET,
    PROTOCOLS,
    STATUS,
    WAYS,
    NEXT_PROTOCOL,
    SCTS,
    30032,
    14,
    SHARES,
    PSK_MODES,
    EARLY_DATA,
    VERSIONS,
    COOKIE,
    QUIC,
    0xffa5,
    COMPRESSES,
    DELEGATED,
    17613,
    17513,
    ISSUERS,
    PAKE,
    ANCHORS,
    CLIENT_KIND,
    SERVER_KIND,
    SERVER_PADDING,
];

/// Of a suite's number, that the client doesn't know of renegotiation, but means no harm.
const EMPTY_RENEGOTIATION: u16 = 0x00ff;

/// A client's hello.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Hello {
    pub version: u16,
    pub random: Vec<u8>,
    pub session_id: Vec<u8>,
    pub suites: Vec<u16>,
    pub compressions: Vec<u8>,
    pub extensions: Vec<(u16, Vec<u8>)>,
}

/// All of them, if they are, each once at most.
pub fn once(all: &[u8]) -> Option<Vec<(u16, Vec<u8>)>> {
    let (mut r, mut found) = (Bytes(all), vec![]);
    while !r.is_done() {
        let (kind, held) = (r.two()?, r.with2()?.0.to_vec());
        if found.iter().any(|(k, _)| *k == kind) {
            return None;
        }
        found.push((kind, held));
    }
    Some(found)
}

impl Hello {
    /// The hello, and what stands behind it.
    pub fn read_from<'a>(r: &mut Bytes<'a>) -> Result<Hello, Told> {
        let bad = |line| told!("CLIENTHELLO_PARSE_FAILED", "extensions", line);
        let mut first = || {
            let (version, random) = (r.two()?, r.takes(32)?);
            Some((version, random.to_vec(), r.with1().filter(|id| id.0.len() <= 32)?.0.to_vec()))
        };
        let (version, random, session_id) = first().ok_or_else(|| bad(131))?;
        let mut second = || {
            let suites = r.with2()?.twos().filter(|all| !all.is_empty())?;
            Some((suites, r.with1().filter(|all| !all.is_done())?.0.to_vec()))
        };
        let (suites, compressions) = second().ok_or_else(|| bad(158))?;
        let extensions = match r.is_done() {
            true => vec![],
            false => r.with2().and_then(|all| once(all.0)).ok_or_else(|| bad(177))?,
        };
        Ok(Hello { version, random, session_id, suites, compressions, extensions })
    }

    pub fn read(body: &[u8]) -> Result<Hello, Told> {
        let mut r = Bytes(body);
        let hello = Hello::read_from(&mut r)?;
        match r.is_done() {
            true => Ok(hello),
            false => Err(told!("CLIENTHELLO_PARSE_FAILED", "extensions", 5411)),
        }
    }

    pub fn extension(&self, kind: u16) -> Option<&[u8]> {
        self.extensions.iter().find(|(k, _)| *k == kind).map(|(_, held)| &held[..])
    }
}

/// What a parser gives up with: the alert, after it told why, if it does.
type Parsed = Result<(), u8>;

fn is(right: bool) -> Parsed {
    if right {
        Ok(())
    } else {
        Err(alert::DECODE_ERROR)
    }
}

pub fn said(kind: u16, held: &[u8]) -> Vec<u8> {
    [&kind.to_be_bytes()[..], &with2(held)].concat()
}

impl Step<'_, '_> {
    /// The reason is told, and the alert is for who asked.
    fn why<T>(&mut self, alert: u8, told: Told) -> Result<T, u8> {
        self.adds(told);
        Err(alert)
    }

    /// What some of them hold, in the order that they are asked for; others are wrong, unless they don't matter.
    pub fn picks<const N: usize>(
        &mut self,
        all: &[u8],
        kinds: [(u16, bool); N],
        others_go: bool,
    ) -> Result<[Option<Vec<u8>>; N], Halt> {
        let mut found = [const { None }; N];
        let mut r = Bytes(all);
        while !r.is_done() {
            let Some((kind, held)) = r.two().and_then(|kind| Some((kind, r.with2()?))) else {
                return Err(self.fails(alert::DECODE_ERROR, told!("PARSE_TLSEXT", "handshake", 194)));
            };
            let Some(n) = kinds.iter().position(|k| *k == (kind, true)) else {
                if others_go {
                    continue;
                }
                let told = told!("UNEXPECTED_EXTENSION", "handshake", 211).more();
                return Err(self.fails(alert::UNSUPPORTED_EXTENSION, told));
            };
            if found[n].is_some() {
                return Err(self.fails(alert::ILLEGAL_PARAMETER, told!("DUPLICATE_EXTENSION", "handshake", 219)));
            }
            found[n] = Some(held.0.to_vec());
        }
        Ok(found)
    }

    /// What a client says of one, and whether a hello that hides another one may leave it to that.
    pub fn offers(&self, kind: u16, is_hidden: bool) -> Option<(Vec<u8>, bool)> {
        let (hs, config) = (&self.link.hs, &self.link.config);
        let is_old = hs.first < TLS_1_3 && !is_hidden;
        let is_new = hs.last >= TLS_1_3;
        let alone = |held: Vec<u8>| Some((held, false));
        let either = |held: Vec<u8>| Some((held, true));
        match kind {
            NAME => {
                let outer = self.outer_name().filter(|_| !is_hidden);
                let name = outer.or(self.link.name.as_deref())?;
                alone(with2(&[&[0], &with2(name)[..]].concat()))
            }
            HIDDEN_HELLO if is_hidden => alone(vec![1]),
            HIDDEN_HELLO => alone(self.outer_offer()?),
            EXTENDED_SECRET if is_old => alone(vec![]),
            RENEGOTIATE if is_old => alone(with1(&self.link.client_finished)),
            GROUPS if !self.by_password() => {
                let goes = |g: &&u16| is_new || !groups::is_post_quantum(**g);
                either(with2(&twos(&config.groups.iter().filter(goes).copied().collect::<Vec<u16>>())))
            }
            POINTS if is_old => alone(vec![1, 0]),
            TICKET if is_old && self.link.options & options::NO_TICKET == 0 => {
                let offered = self.link.session.filter(|_| !self.link.was_done).map(|n| self.session(n));
                alone(offered.filter(|s| s.found() == Found::Ticket).map_or(vec![], |s| s.ticket.clone()))
            }
            PROTOCOLS if !config.protocols.is_empty() && !self.link.was_done => either(with2(&config.protocols)),
            STATUS if config.wants_ocsp => either(vec![1, 0, 0, 0, 0]),
            WAYS if hs.last >= TLS_1_2 && self.takes_certificates() => either(with2(&twos(&TAKEN))),
            SCTS if config.wants_scts => either(vec![]),
            SHARES if is_new && !self.by_password() => either(with2(&hs.share_bytes)),
            PSK_MODES if is_new && !self.by_password() => either(vec![1, 1]),
            VERSIONS if is_new => {
                let first = if is_hidden { TLS_1_3 } else { hs.first };
                let all: Vec<u16> = (first..=hs.last).rev().collect();
                Some((with1(&twos(&all)), hs.first >= TLS_1_3))
            }
            PAKE => either(self.password_offer()?),
            COOKIE if !hs.cookie.is_empty() => either(with2(&hs.cookie)),
            _ => None,
        }
    }

    /// A client's hello from what comes before its extensions.
    pub fn with_offers(&mut self, before: &[u8]) -> Vec<u8> {
        self.link.hs.sent = vec![];
        let mut all = vec![];
        for kind in KNOWN {
            if let Some((held, _)) = self.offers(kind, false) {
                all.extend(said(kind, &held));
                self.link.hs.sent.push(kind);
            }
        }
        // Only the hidden one tells of a session.
        let hides = self.hides();
        let psk = self.psk_offer().filter(|_| !hides).map_or(0, |(said, _)| said.len());
        // Some servers don't bear these sizes.
        let size = 4 + before.len() + 2 + all.len() + psk;
        if !self.link.hs.is_second && (0x100..0x200).contains(&size) {
            let more = 0x200 - size;
            all.extend(said(PADDING, &vec![0; if more >= 5 { more - 4 } else { 1 }]));
        }
        if hides {
            return [before, &with2(&all)].concat();
        }
        let said = self.link.hs.said.all.clone();
        self.with_psk(before, all, &said)
    }

    /// The session's ticket as it is offered, without what shows that one has its secret; and how long that is.
    fn psk_offer(&self) -> Option<(Vec<u8>, usize)> {
        let session = self.session(self.link.session.filter(|_| self.link.hs.offers_session)?);
        let age = (1000 * self.outside.now.wrapping_sub(session.time)) as u32;
        let age = age.wrapping_add(session.ticket_add.unwrap_or(0));
        let offered = [with2(&session.ticket), age.to_be_bytes().to_vec()].concat();
        let binders = with2(&with1(&vec![0; session.sums().size()]));
        Some((said(PSK, &[with2(&offered), binders.clone()].concat()), binders.len()))
    }

    pub fn with_psk(&self, before: &[u8], mut all: Vec<u8>, heard: &[u8]) -> Vec<u8> {
        let Some((offer, binders)) = self.psk_offer() else {
            return if all.is_empty() { before.to_vec() } else { [before, &with2(&all)].concat() };
        };
        all.extend(offer);
        let mut hello = [before, &with2(&all)].concat();
        let size = hello.len();
        let session = self.session(self.link.session.expect("the one offered"));
        let of = self.binder(&session.secret, session.sums(), heard, size, &hello[..size - binders]);
        hello[size - of.len()..].copy_from_slice(&of);
        hello
    }

    /// What shows that one has the secret: a sum of the hello up to where such stand.
    pub fn binder(
        &self,
        secret: &[u8],
        kind: crate::crypto::digests::Kind,
        heard: &[u8],
        size: usize,
        hello: &[u8],
    ) -> Vec<u8> {
        let early = extracted(kind, &[], secret);
        let key = expanded(kind, &early, "res binder", &kind.of(&[]), kind.size());
        let key = expanded(kind, &key, "finished", &[], kind.size());
        let size = (size as u32).to_be_bytes();
        let head = [super::link::CLIENT_HELLO, size[1], size[2], size[3]];
        hmac(kind, &key, &[&kind.of(&[heard, &head, hello].concat())])
    }

    /// What a server says of what it was offered.
    pub fn hears_answers(&mut self, all: &[u8]) -> Result<(), Halt> {
        self.parses_answers(all).map_err(|alert| {
            self.sends_alert(alert);
            Halt::Fails
        })
    }

    fn parses_answers(&mut self, all: &[u8]) -> Parsed {
        let all = once(all).ok_or(alert::DECODE_ERROR)?;
        for (kind, held) in &all {
            if !self.link.hs.sent.contains(kind) {
                let line = if KNOWN.contains(kind) { 4782 } else { 4771 };
                let told = told!("UNEXPECTED_EXTENSION", "extensions", line);
                return self.why(alert::UNSUPPORTED_EXTENSION, told.more());
            }
            let parsed = self.hears_answer(*kind, Some(Bytes(held)));
            parsed.or_else(|a| self.why(a, told!("ERROR_PARSING_EXTENSION", "extensions", 4792).more()))?;
        }
        for kind in KNOWN.iter().filter(|k| !all.iter().any(|(kind, _)| kind == *k)) {
            let parsed = self.hears_answer(*kind, None);
            parsed.or_else(|a| self.why(a, told!("MISSING_EXTENSION", "extensions", 4805).more()))?;
        }
        Ok(())
    }

    fn hears_answer(&mut self, kind: u16, held: Option<Bytes>) -> Parsed {
        let is_new = self.link.version >= TLS_1_3;
        match (kind, held) {
            (RENEGOTIATE, held) => self.hears_renegotiates(held),
            (EXTENDED_SECRET, held) => {
                is(held.is_none_or(|h| !is_new && h.is_done()))?;
                self.link.hs.is_extended = held.is_some();
                let before = self.link.established.map(|n| self.session(n).is_extended);
                if before.is_some_and(|b| b != held.is_some()) {
                    let told = told!("RENEGOTIATION_EMS_MISMATCH", "extensions", 900);
                    return self.why(alert::ILLEGAL_PARAMETER, told);
                }
                Ok(())
            }
            (_, None) | (GROUPS, _) => Ok(()),
            (NAME, Some(h)) => is(h.is_done()),
            (POINTS, Some(h)) => {
                is(!is_new)?;
                self.hears_points(h)
            }
            (TICKET, Some(h)) => {
                is(!is_new && h.is_done())?;
                self.link.hs.ticket_expected = true;
                Ok(())
            }
            (PROTOCOLS, Some(h)) => {
                let one = h.only(|r| r.with2()).and_then(|all| all.only(|r| r.with1())).filter(|one| !one.is_done());
                let one = one.ok_or(alert::DECODE_ERROR)?;
                if !protocols(&self.link.config.protocols).contains(&one.0) {
                    return self.why(alert::ILLEGAL_PARAMETER, told!("INVALID_ALPN_PROTOCOL", "extensions", 1446));
                }
                self.link.protocol = one.0.to_vec();
                Ok(())
            }
            (STATUS, Some(h)) => {
                is(!is_new && h.is_done() && self.suite().has_certificate())?;
                self.link.hs.status_expected = true;
                Ok(())
            }
            (SCTS, Some(h)) => {
                is(!is_new && is_sct_list(h.0))?;
                if !self.link.is_reused {
                    self.new_session().scts = Some(h.0.to_vec());
                }
                Ok(())
            }
            (HIDDEN_HELLO, Some(h)) => self.hears_retry_configs(h),
            _ => self.why(alert::UNSUPPORTED_EXTENSION, told!("UNEXPECTED_EXTENSION", "extensions", 506)),
        }
    }

    fn hears_points(&mut self, held: Bytes) -> Parsed {
        let all = held.only(|r| r.with1()).ok_or(alert::DECODE_ERROR)?;
        if all.0.contains(&0) {
            Ok(())
        } else {
            Err(alert::ILLEGAL_PARAMETER)
        }
    }

    fn hears_renegotiates(&mut self, held: Option<Bytes>) -> Parsed {
        let mismatch = |line| told!("RENEGOTIATION_MISMATCH", "extensions", line);
        if self.link.version >= TLS_1_3 {
            return if held.is_some() { Err(alert::ILLEGAL_PARAMETER) } else { Ok(()) };
        }
        if self.link.was_done && held.is_some() != self.link.is_bound {
            return self.why(alert::HANDSHAKE_FAILURE, mismatch(744));
        }
        let Some(held) = held else {
            if self.link.options & options::LEGACY_SERVERS == 0 {
                let told = told!("UNSAFE_LEGACY_RENEGOTIATION_DISABLED", "extensions", 755);
                return self.why(alert::HANDSHAKE_FAILURE, told);
            }
            return Ok(());
        };
        let Some(both) = held.only(|r| r.with1()) else {
            return self.why(alert::ILLEGAL_PARAMETER, told!("RENEGOTIATION_ENCODING_ERR", "extensions", 772));
        };
        let before = [&self.link.client_finished[..], &self.link.server_finished].concat();
        if both.0 != before {
            return self.why(alert::HANDSHAKE_FAILURE, mismatch(if both.0.len() == before.len() { 798 } else { 784 }));
        }
        self.link.is_bound = true;
        Ok(())
    }

    /// What a client offers, for a server that knows which version they speak.
    pub fn hears_offers(&mut self, hello: &Hello) -> Result<(), Halt> {
        self.parses_offers(hello).map_err(|alert| {
            self.sends_alert(alert);
            Halt::Fails
        })
    }

    fn parses_offers(&mut self, hello: &Hello) -> Parsed {
        self.link.hs.received = vec![];
        for (kind, held) in hello.extensions.iter().filter(|(kind, _)| KNOWN.contains(kind)) {
            self.link.hs.received.push(*kind);
            let parsed = self.hears_offer(*kind, Bytes(held));
            parsed.or_else(|a| self.why(a, told!("ERROR_PARSING_EXTENSION", "extensions", 4691).more()))?;
        }
        if !self.link.hs.received.contains(&WAYS) {
            self.link.hs.ways = vec![];
        }
        if !self.link.hs.received.contains(&RENEGOTIATE) && hello.suites.contains(&EMPTY_RENEGOTIATION) {
            self.link.hs.received.push(RENEGOTIATE);
            self.hears_offer(RENEGOTIATE, Bytes(&[0])).expect("an empty one");
        }
        Ok(())
    }

    fn hears_offer(&mut self, kind: u16, mut h: Bytes) -> Parsed {
        let is_new = self.link.version >= TLS_1_3;
        let bad = |line| told!("DECODE_ERROR", "extensions", line);
        match kind {
            HIDDEN_HELLO => match h.one() {
                Some(0) => Ok(()),
                Some(1) if h.is_done() => {
                    self.link.hs.is_inner = true;
                    Ok(())
                }
                _ => Err(alert::DECODE_ERROR),
            },
            EXTENDED_SECRET if !is_new => {
                is(h.is_done())?;
                self.link.hs.is_extended = true;
                Ok(())
            }
            RENEGOTIATE if !is_new => {
                let Some(before) = h.only(|r| r.with1()) else {
                    return self.why(alert::DECODE_ERROR, told!("RENEGOTIATION_ENCODING_ERR", "extensions", 826));
                };
                if !before.is_done() {
                    return self.why(alert::HANDSHAKE_FAILURE, told!("RENEGOTIATION_MISMATCH", "extensions", 833));
                }
                self.link.is_bound = true;
                Ok(())
            }
            GROUPS => {
                let all = h.only(|r| r.with2()).filter(|all| !all.is_done()).ok_or(alert::DECODE_ERROR)?;
                let Some(all) = all.twos() else { return self.why(alert::DECODE_ERROR, bad(2796)) };
                self.link.hs.groups = all;
                Ok(())
            }
            POINTS if !is_new => self.hears_points(h),
            STATUS => {
                self.link.hs.wants_ocsp = h.one().ok_or(alert::DECODE_ERROR)? == 1;
                Ok(())
            }
            WAYS => {
                self.link.hs.ways = vec![];
                let all = h.only(|r| r.with2()).ok_or(alert::DECODE_ERROR)?;
                self.hears_ways(all).ok_or(alert::DECODE_ERROR)
            }
            NEXT_PROTOCOL if !is_new => is(h.is_done()),
            SCTS => {
                is(h.is_done())?;
                self.link.hs.wants_scts = true;
                Ok(())
            }
            PSK_MODES => {
                let all = h.only(|r| r.with1()).filter(|all| !all.is_done()).ok_or(alert::DECODE_ERROR)?;
                self.link.hs.accepts_psk = all.0.contains(&1);
                Ok(())
            }
            EARLY_DATA if is_new => {
                is(h.is_done())?;
                self.link.hs.offers_early = true;
                Ok(())
            }
            QUIC => Err(alert::UNSUPPORTED_EXTENSION),
            COMPRESSES => {
                let all = h.only(|r| r.with1()).filter(|all| !all.is_done()).and_then(|all| all.twos());
                let all = all.ok_or(alert::DECODE_ERROR)?;
                is((1..all.len()).all(|n| !all[..n].contains(&all[n])))
            }
            DELEGATED if is_new => {
                let all = h.only(|r| r.with2()).filter(|all| !all.is_done()).ok_or(alert::DECODE_ERROR)?;
                let Some(_) = all.twos() else { return self.why(alert::DECODE_ERROR, bad(2796)) };
                Ok(())
            }
            ISSUERS => {
                is(!h.is_done())?;
                let names = super::credentials::names(&mut h, &mut self.link.errors);
                self.link.hs.issuers = names.filter(|all| !all.is_empty() && h.is_done()).ok_or(alert::DECODE_ERROR)?;
                Ok(())
            }
            PAKE if is_new => self.hears_password_offer(h),
            ANCHORS if is_new => {
                let all = h.only(|r| r.with2()).and_then(|mut all| {
                    while !all.is_done() {
                        all.with1().filter(|one| !one.is_done())?;
                    }
                    Some(())
                });
                all.ok_or(()).or_else(|()| self.why(alert::DECODE_ERROR, bad(3025)))
            }
            SERVER_PADDING if is_new => {
                let size = h.only(|r| r.two());
                size.map(|_| ()).ok_or(()).or_else(|()| self.why(alert::DECODE_ERROR, bad(2916)))
            }
            _ => Ok(()),
        }
    }

    /// The ways that the other side signs, or takes to be signed.
    pub fn hears_ways(&mut self, all: Bytes) -> Option<()> {
        if self.link.version < TLS_1_2 {
            return Some(());
        }
        if all.is_done() {
            return None;
        }
        let Some(all) = all.twos() else {
            self.adds(told!("DECODE_ERROR", "extensions", 2796));
            return None;
        };
        self.link.hs.ways = all;
        Some(())
    }

    /// What a server says back, in both versions of it.
    pub fn answers_offers(&mut self) -> Vec<u8> {
        let is_new = self.link.version >= TLS_1_3;
        let hs = &self.link.hs;
        let suite = self.suite();
        let (mut all, mut expects_status) = (vec![], false);
        let credential = (suite.has_certificate() && !self.link.is_reused).then_some(&self.link.config.credential);
        for kind in KNOWN.into_iter().filter(|k| hs.received.contains(k)) {
            let held = match kind {
                HIDDEN_HELLO if is_new => self.retry_configs(),
                EXTENDED_SECRET => hs.is_extended.then(Vec::new),
                RENEGOTIATE if !is_new => Some(vec![0]),
                POINTS if !is_new && (suite.agreed == super::suites::Agreed::Ecdhe || suite.by == By::Ecdsa) => {
                    Some(vec![1, 0])
                }
                TICKET => hs.ticket_expected.then(Vec::new),
                PROTOCOLS if !self.link.protocol.is_empty() => Some(with2(&with1(&self.link.protocol))),
                STATUS if !is_new && hs.wants_ocsp && credential.is_some_and(|c| c.ocsp.is_some()) => {
                    expects_status = true;
                    Some(vec![])
                }
                SCTS if !is_new => credential.and_then(|c| c.scts.clone()),
                _ => None,
            };
            if let Some(held) = held {
                all.extend(said(kind, &held));
            }
        }
        self.link.hs.status_expected |= expects_status;
        if all.is_empty() && !is_new {
            all
        } else {
            with2(&all)
        }
    }

    /// Which protocol of a client's both speak.
    pub fn chooses_protocol(&mut self, hello: &Hello) -> Result<(), Halt> {
        let config = &self.link.config;
        let Some(held) = hello.extension(PROTOCOLS).filter(|_| config.asks_protocol || config.serves.is_some()) else {
            return Ok(());
        };
        let Some(all) = Bytes(held).only(|r| r.with2()).filter(|all| super::link::is_protocols(all.0)) else {
            return Err(self.fails(alert::DECODE_ERROR, told!("PARSE_TLSEXT", "extensions", 1568)));
        };
        let chosen = if config.asks_protocol {
            match self.asks(Ask::Protocol(all.0.to_vec()))? {
                super::Answer::Number(at) if at >= 0 => {
                    let Some(one) = all.0.get(at as usize..).and_then(|rest| Bytes(rest).with1()) else {
                        return super::unknown("a protocol chosen from behind the client's list");
                    };
                    one.0.to_vec()
                }
                super::Answer::No
                | super::Answer::Yes
                | super::Answer::Number(_)
                | super::Answer::Bytes(_)
                | super::Answer::Psk { .. } => return Ok(()),
            }
        } else {
            let theirs = protocols(all.0);
            let own = protocols(config.serves.as_deref().unwrap_or_default());
            let Some(one) = own.into_iter().find(|p| theirs.contains(p)) else { return Ok(()) };
            one.to_vec()
        };
        if chosen.is_empty() {
            return Err(self.fails(alert::INTERNAL_ERROR, told!("INVALID_ALPN_PROTOCOL", "extensions", 1588)));
        }
        self.link.protocol = chosen;
        Ok(())
    }

    /// What one sends for the groups it guesses the other has, or for one that the other asked for.
    pub fn draws_shares(&mut self, only: Option<u16>) -> Result<(), Halt> {
        (self.link.hs.shares, self.link.hs.share_bytes) = (vec![], vec![]);
        if self.link.hs.last < TLS_1_3 || self.by_password() {
            return Ok(());
        }
        let own = &self.link.config.groups;
        let first = only.unwrap_or(own[0]);
        let is_other = |g: &&u16| groups::is_post_quantum(**g) != groups::is_post_quantum(first);
        let second = own.iter().find(is_other).filter(|_| only.is_none()).copied();
        for group in [Some(first), second].into_iter().flatten() {
            if group == groups::X25519_KYBER {
                return super::unknown("the group X25519Kyber768Draft00");
            }
            let (share, sent) = groups::Share::new(group, self.outside.random);
            self.link.hs.share_bytes.extend([&group.to_be_bytes()[..], &with2(&sent)].concat());
            self.link.hs.shares.push(share);
        }
        Ok(())
    }
}
