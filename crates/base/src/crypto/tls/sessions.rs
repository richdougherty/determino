//! What a connection leaves behind, so that the next one needn't begin from nothing: how it is written, kept and found again.

use super::errors::Told;
use super::suites::Suite;
use super::{told, TLS_1_2, TLS_1_3};
use crate::crypto::big::from_bytes;
use crate::crypto::ciphers::Aes;
use crate::crypto::der::{item, number, open, Reader, BYTES, SEQUENCE};
use crate::crypto::digests::{hmac, Kind, Stream};
use serde::{Deserialize, Serialize};

/// How many bytes an identity, a context and a secret have at most.
pub const ID_SIZE: usize = 32;
const SECRET_SIZE: usize = 48;

#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Session {
    pub is_server: bool,
    /// As it was sent, which for datagrams is a number of their own.
    pub version: u16,
    pub suite: u16,
    pub id: Vec<u8>,
    pub secret: Vec<u8>,
    pub context: Vec<u8>,
    /// In seconds.
    pub time: u64,
    pub timeout: u32,
    /// How long at most, however often it is used again.
    pub most_timeout: u32,
    pub certificates: Vec<Vec<u8>>,
    /// Kept in place of the certificates.
    pub sha256: Option<Vec<u8>>,
    /// The library's number for what came of looking at them.
    pub verified: i64,
    pub ocsp: Option<Vec<u8>>,
    pub scts: Option<Vec<u8>>,
    /// By which way the other signed.
    pub signed_by: u16,
    pub psk_identity: Option<Vec<u8>>,
    pub group: u16,
    pub ticket: Vec<u8>,
    pub ticket_hint: u32,
    pub ticket_add: Option<u32>,
    pub early_data: u32,
    pub first_hash: Vec<u8>,
    /// Whether its secret is of all that was said.
    pub is_extended: bool,
    pub protocol: Vec<u8>,
    pub is_quic: bool,
    pub quic_context: Vec<u8>,
    /// The settings of both for the protocol.
    pub settings: Option<(Vec<u8>, Vec<u8>)>,
    pub is_across_names: bool,
    pub is_only_once: bool,
}

/// By what a server finds it again.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Found {
    Never,
    Id,
    Ticket,
    /// As TLS 1.3 does.
    Shared,
}

/// The version that one sent stands for.
pub fn version_of(sent: u16) -> Option<u16> {
    match sent {
        0x0301..=0x0304 => Some(sent),
        0xfeff => Some(0x0302),
        0xfefd => Some(TLS_1_2),
        0xfefc => Some(TLS_1_3),
        _ => None,
    }
}

pub fn version_name(sent: u16) -> &'static str {
    match sent {
        0x0304 => "TLSv1.3",
        0x0303 => "TLSv1.2",
        0x0302 => "TLSv1.1",
        0x0301 => "TLSv1",
        0xfefc => "DTLSv1.3",
        0xfefd => "DTLSv1.2",
        0xfeff => "DTLSv1",
        _ => "unknown",
    }
}

impl Session {
    pub fn plain_version(&self) -> u16 {
        version_of(self.version).expect("one that was looked at")
    }

    pub fn sums(&self) -> Kind {
        self.suite().sums(self.plain_version()).expect("TLS 1.2 or later")
    }

    pub fn suite(&self) -> &'static Suite {
        Suite::known(self.suite)
    }

    pub fn has_shown_who(&self) -> bool {
        !self.certificates.is_empty() || self.sha256.is_some()
    }

    pub fn found(&self) -> Found {
        match () {
            _ if self.is_only_once => Found::Never,
            _ if self.plain_version() >= TLS_1_3 && self.ticket.is_empty() => Found::Never,
            _ if self.plain_version() >= TLS_1_3 => Found::Shared,
            _ if !self.ticket.is_empty() => Found::Ticket,
            _ if !self.id.is_empty() => Found::Id,
            _ => Found::Never,
        }
    }

    pub fn is_in_time(&self, now: u64) -> bool {
        now.checked_sub(self.time).is_some_and(|gone| self.timeout as u64 > gone)
    }

    /// Only who the other is, with the secret; what belongs to this one connection stays behind.
    pub fn only_who(&self) -> Session {
        Session {
            id: vec![],
            group: 0,
            first_hash: vec![],
            ticket: vec![],
            ticket_hint: 0,
            ticket_add: None,
            early_data: 0,
            is_extended: false,
            protocol: vec![],
            quic_context: vec![],
            settings: None,
            is_across_names: false,
            is_only_once: true,
            ..self.clone()
        }
    }

    pub fn without_ticket(&self) -> Session {
        Session { ticket: vec![], is_only_once: true, is_across_names: false, ticket_add: None, ..self.clone() }
    }

    /// What is left of its time counts from now on.
    pub fn counts_from(&mut self, now: u64) {
        if self.time > now {
            (self.timeout, self.most_timeout) = (0, 0);
        } else {
            let gone = u32::try_from(now - self.time).unwrap_or(u32::MAX);
            self.timeout = self.timeout.saturating_sub(gone);
            self.most_timeout = self.most_timeout.saturating_sub(gone);
        }
        self.time = now;
    }

    pub fn goes_on(&mut self, now: u64, timeout: u32) {
        self.counts_from(now);
        if self.timeout <= timeout {
            self.timeout = timeout.min(self.most_timeout);
        }
    }

    /// As it is kept elsewhere.
    pub fn written(&self) -> Vec<u8> {
        if self.is_only_once {
            return b"NOT RESUMABLE".to_vec();
        }
        self.all_written(false)
    }

    /// `for_ticket`: what the ticket doesn't need in itself is left out.
    pub fn all_written(&self, for_ticket: bool) -> Vec<u8> {
        let n = |n: u64| number(&from_bytes(&n.to_be_bytes()));
        let truth = |is: bool| vec![1u8, 1, if is { 0xff } else { 0 }];
        let bytes = |b: &[u8]| item(BYTES, &[b]);
        let id: &[u8] = if for_ticket { &[] } else { &self.id };
        let mut all =
            [n(1), n(self.version as u64), bytes(&self.suite.to_be_bytes()), bytes(id), bytes(&self.secret)].concat();
        let mut adds = |tag: u8, held: Option<Vec<u8>>| {
            if let Some(held) = held {
                all.extend(tagged(tag, &held));
            }
        };
        let more = |some: u32| (some != 0).then(|| n(some as u64));
        let some = |b: &Vec<u8>| (!b.is_empty()).then(|| bytes(b));
        let has_chain = self.sha256.is_none();
        adds(1, Some(n(self.time)));
        adds(2, Some(n(self.timeout as u64)));
        adds(3, self.certificates.first().filter(|_| has_chain).cloned());
        adds(4, Some(bytes(&self.context)));
        adds(5, (self.verified != 0).then(|| n(self.verified as u64)));
        adds(8, self.psk_identity.as_ref().map(|i| bytes(i)));
        adds(9, more(self.ticket_hint));
        adds(10, some(&self.ticket).filter(|_| !for_ticket));
        adds(13, self.sha256.as_ref().map(|s| bytes(s)));
        adds(14, some(&self.first_hash));
        adds(15, self.scts.as_ref().map(|s| bytes(s)));
        adds(16, self.ocsp.as_ref().map(|s| bytes(s)));
        adds(17, self.is_extended.then(|| truth(true)));
        adds(18, more(self.group as u32));
        adds(19, (has_chain && self.certificates.len() >= 2).then(|| self.certificates[1..].concat()));
        adds(21, self.ticket_add.map(|a| bytes(&a.to_be_bytes())));
        adds(22, (!self.is_server).then(|| truth(false)));
        adds(23, more(self.signed_by as u32));
        adds(24, more(self.early_data));
        adds(25, (self.timeout != self.most_timeout).then(|| n(self.most_timeout as u64)));
        adds(26, some(&self.protocol));
        adds(27, self.is_quic.then(|| truth(true)));
        adds(28, some(&self.quic_context));
        adds(29, self.settings.as_ref().map(|s| bytes(&s.0)));
        adds(30, self.settings.as_ref().map(|s| bytes(&s.1)));
        adds(31, self.is_across_names.then(|| truth(true)));
        item(SEQUENCE, &[&all])
    }

    /// Nothing but it. Of some things that are wrong no reason is told.
    pub fn read(bytes: &[u8]) -> Result<Session, Vec<Told>> {
        let mut all = Reader(bytes);
        let session = Session::read_next(&mut all)?;
        if !all.is_done() {
            return Err(vec![told!("INVALID_SSL_SESSION", "ssl_asn1", 847)]);
        }
        Ok(session)
    }

    fn read_next(all: &mut Reader) -> Result<Session, Vec<Told>> {
        let bad = |line| vec![told!("INVALID_SSL_SESSION", "ssl_asn1", line)];
        // Both who reads a part and who asked for it tell why.
        let twice = |line, then| [bad(line), bad(then)].concat();
        let mut start = || {
            let mut r = all.takes(SEQUENCE)?;
            (r.small()? == 1).then_some(())?;
            let version = u16::try_from(r.small()?).ok().filter(|v| version_of(*v).is_some())?;
            Some((r, version))
        };
        let (mut r, version) = start().ok_or_else(|| bad(524))?;
        let suite = r.takes(BYTES).and_then(|b| b.0.try_into().ok()).ok_or_else(|| bad(534))?;
        let suite = u16::from_be_bytes(suite);
        if Suite::by_number(suite).is_none() {
            return Err(vec![told!("UNSUPPORTED_CIPHER", "ssl_asn1", 539)]);
        }
        let mut s = Session { version, suite, ..Session::default() };
        let mut times = || {
            s.id = r.takes(BYTES).filter(|b| b.0.len() <= ID_SIZE)?.0.to_vec();
            s.secret = r.takes(BYTES).filter(|b| b.0.len() <= SECRET_SIZE)?.0.to_vec();
            s.time = r.takes(open(1, true))?.small()?;
            s.timeout = r.takes(open(2, true))?.small()?.try_into().ok()?;
            Some(())
        };
        times().ok_or_else(|| bad(554))?;
        let peer = r.optional(3).map_err(|()| bad(564))?;
        if peer.is_some_and(|p| p.is_done()) {
            return Err(bad(564));
        }
        // Here the library tells nothing.
        s.context = r.optional_bytes(4).map_err(|()| vec![])?.unwrap_or_default();
        if s.context.len() > ID_SIZE {
            return Err(vec![]);
        }
        s.verified = r.optional_small(5, 0).filter(|n| *n <= i64::MAX as u64).ok_or_else(|| bad(470))? as i64;
        r.optional(6).map_err(|()| bad(582))?;
        s.psk_identity = r.optional_bytes(8).map_err(|()| bad(410))?;
        if s.psk_identity.as_ref().is_some_and(|i| i.contains(&0)) {
            return Err(bad(415));
        }
        s.ticket_hint = r.u32_at(9, 0).ok_or_else(|| bad(483))?;
        s.ticket = r.optional_bytes(10).map_err(|()| bad(436))?.unwrap_or_default();
        s.sha256 = r.optional_bytes(13).map_err(|()| bad(600))?;
        if s.sha256.as_ref().is_some_and(|b| b.len() != 32) {
            return Err(bad(600));
        }
        s.first_hash = r.optional_bytes(14).map_err(|()| vec![])?.unwrap_or_default();
        if s.first_hash.len() > 64 {
            return Err(vec![]);
        }
        s.scts = r.optional_bytes(15).map_err(|()| bad(454))?;
        s.ocsp = r.optional_bytes(16).map_err(|()| bad(454))?;
        s.is_extended = r.truth_at(17, false).ok_or_else(|| bad(627))?;
        s.group = r.u16_at(18).ok_or_else(|| twice(496, 633))?;
        let chain = r.optional(19).map_err(|()| bad(643))?;
        if chain.is_some_and(|c| c.is_done()) {
            return Err(bad(643));
        }
        if chain.is_some() && peer.is_none() {
            return Err(bad(647));
        }
        s.certificates.extend(peer.map(|p| p.0.to_vec()));
        let mut chain = chain.unwrap_or(Reader(&[]));
        while !chain.is_done() {
            s.certificates.push(chain.any().ok_or_else(|| bad(668))?.2.to_vec());
        }
        let add = r.optional_bytes(21).map_err(|()| vec![])?;
        s.ticket_add = match add.map(<[u8; 4]>::try_from) {
            None => None,
            Some(Ok(a)) => Some(u32::from_be_bytes(a)),
            Some(Err(_)) => return Err(vec![]),
        };
        s.is_server = r.truth_at(22, true).ok_or_else(|| bad(694))?;
        s.signed_by = r.u16_at(23).ok_or_else(|| twice(496, 715))?;
        s.early_data = r.u32_at(24, 0).ok_or_else(|| twice(483, 715))?;
        s.most_timeout = r.u32_at(25, s.timeout).ok_or_else(|| twice(483, 715))?;
        s.protocol = r.optional_bytes(26).map_err(|()| twice(436, 715))?.unwrap_or_default();
        s.is_quic = r.truth_at(27, false).ok_or_else(|| bad(715))?;
        s.quic_context = r.optional_bytes(28).map_err(|()| twice(436, 715))?.unwrap_or_default();
        let own = r.optional_bytes(29).map_err(|()| bad(730))?;
        let other = r.optional_bytes(30).map_err(|()| bad(730))?;
        s.is_across_names = r.truth_at(31, false).ok_or_else(|| bad(730))?;
        if r.is_next(open(32, true)) {
            return Err(bad(748));
        }
        if !r.is_done() {
            return Err(bad(771));
        }
        if own.is_some() != other.is_some() || own.is_some() && s.protocol.is_empty() {
            return Err(bad(784));
        }
        s.settings = own.zip(other);
        Ok(s)
    }
}

/// What is open to who writes it, past 30 with a byte of its own for the number.
fn tagged(n: u8, held: &[u8]) -> Vec<u8> {
    let all = item(0xa0 | n.min(31), &[held]);
    if n < 31 {
        return all;
    }
    [&[0xbf, n], &all[1..]].concat()
}

impl<'a> Reader<'a> {
    fn optional(&mut self, n: u8) -> Result<Option<Reader<'a>>, ()> {
        let is_it = if n < 31 { self.is_next(0xa0 | n) } else { self.0.starts_with(&[0xbf, n]) };
        if !is_it {
            return Ok(None);
        }
        Ok(Some(self.any().ok_or(())?.1))
    }

    fn optional_bytes(&mut self, n: u8) -> Result<Option<Vec<u8>>, ()> {
        let Some(mut held) = self.optional(n)? else { return Ok(None) };
        let bytes = held.takes(BYTES).filter(|_| held.is_done()).ok_or(())?;
        Ok(Some(bytes.0.to_vec()))
    }

    fn optional_small(&mut self, n: u8, or: u64) -> Option<u64> {
        let Some(mut held) = self.optional(n).ok()? else { return Some(or) };
        held.small().filter(|_| held.is_done())
    }

    fn u16_at(&mut self, n: u8) -> Option<u16> {
        self.optional_small(n, 0)?.try_into().ok()
    }

    fn u32_at(&mut self, n: u8, or: u32) -> Option<u32> {
        self.optional_small(n, or as u64)?.try_into().ok()
    }

    fn truth_at(&mut self, n: u8, or: bool) -> Option<bool> {
        let Some(mut held) = self.optional(n).ok()? else { return Some(or) };
        match held.takes(1)?.0 {
            [0] if held.is_done() => Some(false),
            [0xff] if held.is_done() => Some(true),
            _ => None,
        }
    }
}

/// What a server's tickets are enciphered with.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct TicketKey {
    name: Vec<u8>,
    sum: Vec<u8>,
    key: Vec<u8>,
    /// Until when it is the one.
    until: u64,
}

const KEYS_TIME: u64 = 172_800;
const SHA_256: usize = 32;

#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct TicketKeys {
    now: Option<TicketKey>,
    before: Option<TicketKey>,
}

impl TicketKeys {
    /// The one to use, and the one before, as long as each goes.
    fn turns(&mut self, now: u64, random: &mut Stream) {
        if self.now.as_ref().is_none_or(|k| k.until <= now) {
            let mut drawn = || random.takes(16);
            let new = TicketKey { name: drawn(), sum: drawn(), key: drawn(), until: now + KEYS_TIME };
            if let Some(mut old) = self.now.replace(new) {
                old.until += KEYS_TIME;
                self.before = Some(old);
            }
        }
        self.before.take_if(|k| k.until <= now);
    }

    /// Nothing for a session that is too long for one.
    pub fn seals(&mut self, session: &Session, now: u64, random: &mut Stream) -> Vec<u8> {
        let mut text = session.all_written(true);
        if text.len() > 0xffff - (16 + 16 + 32 + 64) {
            return vec![];
        }
        self.turns(now, random);
        let key = self.now.as_ref().expect("made just now");
        let more = 16 - text.len() % 16;
        text.extend(vec![more as u8; more]);
        let iv = random.takes(16);
        let (aes, mut last) = (Aes::new(&key.key).expect("16 bytes"), iv.clone());
        for part in text.chunks_mut(16) {
            part.iter_mut().zip(&last).for_each(|(a, b)| *a ^= b);
            aes.enciphers(part.try_into().expect("a block"));
            last = part.to_vec();
        }
        let all = [&key.name[..], &iv, &text].concat();
        let sum = hmac(Kind::Sha256, &key.sum, &[&all]);
        [all, sum].concat()
    }

    /// Nothing if it is none of ours.
    pub fn opens(&mut self, ticket: &[u8], now: u64, random: &mut Stream) -> Option<Session> {
        self.turns(now, random);
        if ticket.len() < 16 + 16 {
            return None;
        }
        let is = |k: &&TicketKey| k.name == ticket[..16];
        let key = self.now.as_ref().filter(is).or(self.before.as_ref().filter(is))?;
        if ticket.len() < 16 + 16 + 1 + SHA_256 {
            return None;
        }
        let (all, sum) = ticket.split_at(ticket.len() - SHA_256);
        let (iv, text) = all[16..].split_at(16);
        if hmac(Kind::Sha256, &key.sum, &[all]) != sum || text.len() % 16 != 0 {
            return None;
        }
        let (aes, mut last, mut held) = (Aes::new(&key.key).expect("16 bytes"), iv, text.to_vec());
        for (part, sent) in held.chunks_mut(16).zip(text.chunks(16)) {
            aes.deciphers(part.try_into().expect("a block"));
            part.iter_mut().zip(last).for_each(|(a, b)| *a ^= b);
            last = sent;
        }
        let more = *held.last()? as usize;
        let is_padded = (1..=16).contains(&more) && held[held.len() - more..].iter().all(|b| *b as usize == more);
        let text = is_padded.then(|| &held[..held.len() - more])?;
        let id = Kind::Sha256.of(ticket);
        Some(Session { id, ..Session::read(text).ok()? })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn one() -> Session {
        Session {
            is_server: true,
            version: TLS_1_2,
            suite: 0xc02b,
            id: vec![7; 32],
            secret: vec![1; 48],
            time: 1_000,
            timeout: 7_200,
            most_timeout: 7_200,
            certificates: vec![item(SEQUENCE, &[&[1, 2]]), item(SEQUENCE, &[])],
            settings: Some((vec![1], vec![])),
            protocol: b"h2".to_vec(),
            is_across_names: true,
            ticket_add: Some(5),
            ..Session::default()
        }
    }

    #[test]
    fn what_is_written_is_read_again() {
        let mut session = one();
        // The first certificate stands in a wrapping of its own.
        session.certificates[0] = vec![1, 2, 3];
        assert_eq!(Session::read(&session.written()), Ok(session.clone()));
        session.is_server = false;
        session.verified = 50;
        assert_eq!(Session::read(&session.written()), Ok(session.clone()));
        let mut all = session.written();
        all.push(0);
        assert_eq!(Session::read(&all).unwrap_err()[0].line, 847);
        session.is_only_once = true;
        assert_eq!(session.written(), b"NOT RESUMABLE");
    }

    #[test]
    fn a_ticket_goes_for_two_turns_of_the_keys() {
        let (mut keys, mut random) = (TicketKeys::default(), Stream::new(b"a seed"));
        let session = Session { id: vec![], ..one() };
        let ticket = keys.seals(&session, 0, &mut random);
        let found = Some(Session { id: Kind::Sha256.of(&ticket), ..session });
        assert_eq!(keys.opens(&ticket, 10, &mut random), found);
        assert_eq!(keys.opens(&ticket, KEYS_TIME, &mut random), found);
        assert_eq!(keys.opens(&ticket, 2 * KEYS_TIME, &mut random), None);
    }
}
