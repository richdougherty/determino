//! The server's side of a handshake, which goes on in `server13` if both speak TLS 1.3.

use super::credentials::{chain, may_be_used, names_written, SIGNS};
use super::errors::{Errors, Told};
use super::extensions::{self, Hello};
use super::groups::{self, Share};
use super::link::{
    State, CERTIFICATE, CERTIFICATE_REQUEST, CERTIFICATE_STATUS, CERTIFICATE_VERIFY, CLIENT_HELLO, CLIENT_KEY_EXCHANGE,
    FINE, IDENTITY_SIZE, MUST_TELL, NEW_SESSION_TICKET, PSK_SIZE, SERVER_HELLO, SERVER_HELLO_DONE, SERVER_KEY_EXCHANGE,
    VERIFIES,
};
use super::records::{twos, with1, with2, with3, Bytes, Message};
use super::signatures::{EC, ECDSA_SHA1, ED25519, MD5_AND_SHA1, RSA, TAKEN};
use super::suites::{Agreed, By, Suite};
use super::{
    alert, client, options, server13, told, unknown, Answer, Ask, Halt, Session, Step, TLS_1, TLS_1_2, TLS_1_3,
};
use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum At {
    ClientHello,
    Version,
    Parameters,
    Protocol,
    OwnHello,
    OwnCertificate,
    OwnKeyExchange,
    OwnHelloDone,
    Certificate,
    Verify,
    KeyExchange,
    HasKey,
    Change,
    Finished,
    OwnFinished,
    Done,
}

/// Whose certificates it takes: kinds of keys.
const KINDS: [u8; 2] = [1, 64];
const MOST_OF_NAME: usize = 255;

fn is_zero(b: &u8) -> bool {
    *b == 0
}

impl Step<'_, '_> {
    fn goes_on_to(&mut self, at: At) -> Result<(), Halt> {
        self.goes(State::Server(at))
    }

    pub fn server(&mut self, at: At) -> Result<(), Halt> {
        match at {
            At::ClientHello => self.hears_client(),
            At::Version => self.chooses_version(),
            At::Parameters => self.chooses_parameters(),
            At::Protocol => {
                let (message, hello) = self.its_hello()?;
                self.chooses_protocol(&hello)?;
                self.hears(&message);
                self.next_message();
                self.goes_on_to(At::OwnHello)
            }
            At::OwnHello => self.says_server_hello(),
            At::OwnCertificate => self.says_server_certificate(),
            At::OwnKeyExchange => self.says_params(),
            At::OwnHelloDone => {
                if self.link.hs.has_request {
                    let ways = if self.link.version >= TLS_1_2 { with2(&twos(&TAKEN)) } else { vec![] };
                    let issuers = names_written(&self.link.config.issuers);
                    self.says(CERTIFICATE_REQUEST, &[with1(&KINDS), ways, issuers].concat());
                }
                self.says(SERVER_HELLO_DONE, &[]);
                self.link.hs.flushes = true;
                self.goes_on_to(At::Certificate)
            }
            At::Certificate => self.hears_client_certificate(),
            At::Verify => {
                if self.link.hs.peer.is_some() {
                    self.verifies_peer()?;
                }
                self.goes_on_to(At::KeyExchange)
            }
            At::KeyExchange => self.hears_client_key(),
            At::HasKey => self.hears_client_verify(),
            At::Change => {
                self.changes_keys(true)?;
                self.goes_on_to(At::Finished)
            }
            At::Finished => {
                self.hears_finished()?;
                self.goes_on_to(if self.link.session.is_some() { At::Done } else { At::OwnFinished })
            }
            At::OwnFinished => self.says_ticket_and_finished(),
            At::Done => self.is_done_as_server(),
        }
    }

    /// The client's hello, which stays there until it is answered.
    pub fn its_hello(&mut self) -> Result<(Message, Hello), Halt> {
        let message = match self.hidden_hello() {
            Some(hidden) => hidden,
            None => self.message()?,
        };
        let hello = Hello::read(&message.body).map_err(|told| self.fails(alert::DECODE_ERROR, told))?;
        Ok((message, hello))
    }

    fn hears_client(&mut self) -> Result<(), Halt> {
        let message = self.message()?;
        self.is(&message, CLIENT_HELLO)?;
        let (_, hello) = self.its_hello()?;
        if self.link.records.has_more() {
            let told = told!("EXCESS_HANDSHAKE_DATA", "handshake_server", 557);
            return Err(self.fails(alert::UNEXPECTED_MESSAGE, told));
        }
        self.finds_hidden(&message, &hello)?;
        let (_, hello) = self.its_hello()?;
        self.link.asked_name = None;
        if let Some(held) = hello.extension(extensions::NAME) {
            let one = Bytes(held).only(|r| r.with2()).and_then(|all| all.only(|r| Some((r.one()?, r.with2()?))));
            let bad = |line| told!("ERROR_PARSING_EXTENSION", "handshake_server", line);
            let Some((kind, name)) = one else { return Err(self.fails(alert::DECODE_ERROR, bad(510))) };
            if kind != 0 || name.is_done() || name.0.len() > MOST_OF_NAME || name.0.contains(&0) {
                return Err(self.fails(alert::UNRECOGNIZED_NAME, bad(519)));
            }
            self.link.asked_name = Some(name.0.to_vec());
        }
        self.goes_on_to(At::Version)
    }

    fn chooses_version(&mut self) -> Result<(), Halt> {
        let (_, hello) = self.its_hello()?;
        if self.asks(Ask::ServerCertificate)? == Answer::No {
            let told = told!("CONNECTION_REJECTED", "handshake_server", 614);
            return Err(self.fails(alert::HANDSHAKE_FAILURE, told));
        }
        self.sets_range()?;
        let theirs = match hello.extension(extensions::VERSIONS) {
            Some(held) => match Bytes(held).only(|r| r.with1()).filter(|all| !all.is_done()) {
                Some(all) => all.0.to_vec(),
                None => return Err(self.fails(alert::DECODE_ERROR, told!("DECODE_ERROR", "handshake_server", 76))),
            },
            None => twos(&(TLS_1..=hello.version.min(TLS_1_2)).rev().collect::<Vec<u16>>()),
        };
        // Those up to an odd end are looked at, for each of its own.
        let (pairs, is_odd) = (theirs.chunks_exact(2), theirs.len() % 2 != 0);
        let theirs: Vec<u16> = pairs.map(|p| u16::from_be_bytes([p[0], p[1]])).collect();
        let found = if is_odd {
            Some(self.link.hs.last).filter(|v| theirs.contains(v)).ok_or((330, "DECODE_ERROR", alert::DECODE_ERROR))
        } else {
            let own = (self.link.hs.first..=self.link.hs.last).rev().find(|v| theirs.contains(v));
            own.ok_or((342, "UNSUPPORTED_PROTOCOL", alert::PROTOCOL_VERSION))
        };
        self.link.version = found.map_err(|(line, why, alert)| self.fails(alert, told!(why, "ssl_versions", line)))?;
        if hello.suites.contains(&client::FALLBACK) && self.link.version < self.link.hs.last {
            let told = told!("INAPPROPRIATE_FALLBACK", "handshake_server", 122);
            return Err(self.fails(alert::INAPPROPRIATE_FALLBACK, told));
        }
        let is_new = self.link.version >= TLS_1_3;
        self.link.hs.client_version = hello.version;
        self.link.client_random = hello.random.clone();
        if !hello.compressions.contains(&0) || is_new && hello.compressions.len() != 1 {
            let told = told!("INVALID_COMPRESSION_LIST", "handshake_server", 653);
            return Err(self.fails(alert::ILLEGAL_PARAMETER, told));
        }
        if let Err(halt) = self.hears_offers(&hello) {
            self.adds(told!("PARSE_TLSEXT", "handshake_server", 668));
            return Err(halt);
        }
        if is_new {
            return self.goes(State::Server13(server13::At::Parameters));
        }
        self.goes_on_to(At::Parameters)
    }

    /// One that both have, by the one's order or the other's.
    pub fn shared_group(&self) -> Option<u16> {
        let (own, theirs) = (&self.link.config.groups, &self.link.hs.groups);
        let own_first = self.link.options & options::SERVER_CHOOSES != 0;
        let (first, other) = if own_first { (own, theirs) } else { (theirs, own) };
        let goes = |g: &&u16| other.contains(g) && (self.link.version >= TLS_1_3 || !groups::is_post_quantum(**g));
        first.iter().find(goes).copied()
    }

    /// Who the other is may be told by more than certificates, which are all that is modelled.
    pub fn checks_kinds_of_certificates(&mut self, hello: &Hello, of_client: bool) -> Result<(), Halt> {
        let of = if of_client { extensions::CLIENT_KIND } else { extensions::SERVER_KIND };
        let Some(held) = hello.extension(of) else { return Ok(()) };
        let all = Bytes(held).only(|r| r.with1());
        let wrong = match all {
            None => Some(3885),
            Some(Bytes([] | [0])) => Some(3894),
            _ => None,
        };
        if let Some(line) = wrong {
            self.adds(told!("DECODE_ERROR", "extensions", line));
            if !of_client {
                self.adds(told!("ERROR_PARSING_EXTENSION", "extensions", 4041));
            }
            self.sends_alert(alert::ILLEGAL_PARAMETER);
            return Err(Halt::Fails);
        }
        if all.is_some_and(|all| !all.0.contains(&0)) {
            if of_client && !self.link.hs.has_request {
                return Ok(());
            }
            let told = match of_client {
                true => told!("UNSUPPORTED_CERTIFICATE", "extensions", 3966),
                false => told!("UNKNOWN_CERTIFICATE_TYPE", "handshake_server", 247),
            };
            let what = if of_client { alert::UNSUPPORTED_CERTIFICATE } else { alert::HANDSHAKE_FAILURE };
            return Err(self.fails(what, told));
        }
        Ok(())
    }

    /// The suite, and how its own certificate signs, if it does.
    fn suite_for(&self, hello: &Hello, with_certificate: bool) -> Result<(&'static Suite, Option<u16>), Told> {
        let config = &self.link.config;
        let (mut agreed, mut by, mut way) = (vec![], vec![], None);
        if self.shared_group().is_some() {
            agreed.push(Agreed::Ecdhe);
        }
        if config.has_server_psk {
            agreed.push(Agreed::Psk);
            by.push(By::Shared);
        }
        if let Some(key) = config.credential.public.as_ref().filter(|_| with_certificate) {
            way = self.way().ok();
            let group = key.curve().map(|c| groups::of_curve(c).expect("one of them"));
            if group.is_some_and(|g| !self.link.hs.groups.contains(&g)) {
                way = None;
                if by.is_empty() {
                    return Err(told!("WRONG_CURVE", "handshake_server", 269));
                }
            }
            match key.number() {
                RSA => {
                    by.push(By::RsaDeciphers);
                    agreed.push(Agreed::Rsa);
                    by.extend(way.map(|_| By::RsaSigns));
                }
                EC | ED25519 => by.extend(way.map(|_| By::Ecdsa)),
                _ => {}
            }
        }
        let goes = |s: &Suite| s.is_for(self.link.version) && agreed.contains(&s.agreed) && by.contains(&s.by);
        let theirs: Vec<u16> = hello.suites.iter().copied().filter(|n| Suite::by_number(*n).is_some()).collect();
        let own: Vec<u16> = config.suites.iter().map(|s| s.0).collect();
        let found = if self.link.options & options::SERVER_CHOOSES != 0 {
            let mut best: Option<usize> = None;
            let mut found = None;
            for (n, with_next) in &config.suites {
                let at = theirs.iter().position(|t| t == n).filter(|_| goes(Suite::known(*n)));
                best = best.into_iter().chain(at).min();
                if let Some(best) = best.filter(|_| !with_next) {
                    found = Some(theirs[best]);
                    break;
                }
            }
            found
        } else {
            theirs.iter().find(|n| own.contains(n) && goes(Suite::known(**n))).copied()
        };
        let suite = Suite::known(found.ok_or_else(|| told!("NO_SHARED_CIPHER", "handshake_server", 215))?);
        Ok((suite, way.filter(|_| suite.agreed == Agreed::Ecdhe && suite.has_certificate())))
    }

    /// One that the client comes back with, by its identity.
    fn looks_up(&mut self, id: &[u8]) -> Result<Option<i64>, Halt> {
        if id.is_empty() {
            return Ok(None);
        }
        let now = self.outside.now;
        let cache = self.context().cache.clone();
        let mut found = cache.into_iter().find(|n| self.session(*n).id == id);
        if found.is_none() {
            let Answer::Number(n) = self.asks(Ask::Session(id.to_vec()))? else { return Ok(None) };
            if self.tls.session(n).is_none() {
                return unknown("a session that is no session of this library's");
            }
            self.keeps(n);
            found = Some(n);
        }
        let n = found.expect("one");
        if !self.session(n).is_in_time(now) {
            self.context().cache.retain(|m| *m != n);
            return Ok(None);
        }
        Ok(Some(n))
    }

    fn chooses_parameters(&mut self) -> Result<(), Halt> {
        let (_, hello) = self.its_hello()?;
        self.checks_kinds_of_certificates(&hello, false)?;
        let has_certificate = self.link.config.credential.is_whole();
        let has_password = !self.link.config.passwords.is_empty();
        if (has_certificate || has_password) && self.link.answer.is_none() {
            self.link.errors = Errors::default();
        }
        // A password is no help before TLS 1.3, but comes first where a shared key goes with it.
        let without = self.suite_for(&hello, false).ok().filter(|_| has_password);
        let found = without.map_or_else(|| self.suite_for(&hello, has_certificate), Ok);
        let (suite, way) = found.map_err(|told| self.fails(alert::HANDSHAKE_FAILURE, told))?;
        (self.link.hs.suite, self.link.hs.way) = (suite.number, way);
        self.link.hs.shows_certificate = suite.has_certificate();
        self.link.hs.session_id = hello.session_id.clone();
        let ticket = hello.extension(extensions::TICKET).filter(|_| self.link.options & options::NO_TICKET == 0);
        let found = match ticket.filter(|t| !t.is_empty()) {
            Some(ticket) => self.opens_ticket(ticket, false).map(|s| self.adds_session(s)),
            None => self.looks_up(&hello.session_id)?,
        };
        let is_extended = self.link.hs.is_extended;
        if let Some(session) = found.map(|n| self.session(n)) {
            if session.is_extended && !is_extended {
                let told = told!("RESUMED_EMS_SESSION_WITHOUT_EMS_EXTENSION", "handshake_server", 813);
                return Err(self.fails(alert::HANDSHAKE_FAILURE, told));
            }
        }
        let goes = |n: &i64| self.goes_on_with(self.session(*n)) && self.session(*n).is_extended == is_extended;
        if let Some(n) = found.filter(goes) {
            (self.link.session, self.link.is_reused) = (Some(n), true);
            return self.goes_on_to(At::Protocol);
        }
        self.link.hs.ticket_expected = ticket.is_some();
        if !self.has_new_session() {
            return Err(Halt::Fails);
        }
        if ticket.is_none() {
            self.new_session().id = self.outside.random.takes(32);
        }
        if suite.agreed == Agreed::Ecdhe {
            self.new_session().group = self.shared_group().expect("as the suite needs one");
        }
        self.link.hs.has_request = self.link.config.verifies & VERIFIES != 0 && suite.has_certificate();
        if !self.link.hs.has_request {
            self.new_session().verified = FINE;
        }
        self.checks_kinds_of_certificates(&hello, true)?;
        self.goes_on_to(At::Protocol)
    }

    fn says_server_hello(&mut self) -> Result<(), Halt> {
        let time = (self.outside.now as u32).to_be_bytes().to_vec();
        let mut random = [time, self.outside.random.takes(28)].concat();
        if self.link.hs.last >= TLS_1_3 {
            let of = if self.link.version == TLS_1_2 { 0 } else { 1 };
            random[24..].copy_from_slice(&client::DOWNGRADES[of]);
        }
        self.link.server_random = random.clone();
        let is_reused = self.link.session.is_some();
        let id = if is_reused { self.link.hs.session_id.clone() } else { self.its_session().id.clone() };
        let (version, suite) = (self.link.version.to_be_bytes(), self.link.hs.suite.to_be_bytes());
        let offers = self.answers_offers();
        let body = [&version[..], &random, &with1(&id), &suite, &[0], &offers].concat();
        self.says(SERVER_HELLO, &body);
        self.goes_on_to(if is_reused { At::OwnFinished } else { At::OwnCertificate })
    }

    fn says_server_certificate(&mut self) -> Result<(), Halt> {
        let suite = self.suite();
        if suite.has_certificate() {
            self.says_certificates();
            if let Some(ocsp) = self.link.config.credential.ocsp.clone().filter(|_| self.link.hs.status_expected) {
                self.says(CERTIFICATE_STATUS, &[&[1], &with3(&ocsp)[..]].concat());
            }
        }
        let hint = self.link.config.psk_hint.clone().filter(|_| suite.by == By::Shared);
        let mut params = vec![];
        if suite.agreed == Agreed::Ecdhe || hint.is_some() {
            if suite.by == By::Shared {
                params = with2(&hint.unwrap_or_default());
            }
            if suite.agreed == Agreed::Ecdhe {
                let group = self.its_session().group;
                let (share, sent) = Share::new(group, self.outside.random);
                self.link.hs.shares = vec![share];
                params.extend([&[3][..], &group.to_be_bytes(), &with1(&sent)].concat());
            }
        }
        self.link.hs.params = params;
        self.goes_on_to(At::OwnKeyExchange)
    }

    fn says_params(&mut self) -> Result<(), Halt> {
        if self.link.hs.params.is_empty() {
            return self.goes_on_to(At::OwnHelloDone);
        }
        let mut body = self.link.hs.params.clone();
        if let Some(way) = self.link.hs.way {
            let text = [&self.link.client_random[..], &self.link.server_random, &body].concat();
            let signed = self.signs(&text)?;
            if self.link.version >= TLS_1_2 {
                body.extend(way.to_be_bytes());
            }
            body.extend(with2(&signed));
        }
        self.says(SERVER_KEY_EXCHANGE, &body);
        self.link.hs.params = vec![];
        self.goes_on_to(At::OwnHelloDone)
    }

    fn hears_client_certificate(&mut self) -> Result<(), Halt> {
        if !self.link.hs.has_request {
            return self.goes_on_to(At::Verify);
        }
        let message = self.message()?;
        self.is(&message, CERTIFICATE)?;
        self.hears(&message);
        let mut body = Bytes(&message.body);
        let (certificates, key) =
            chain(&mut body, &mut self.link.errors).map_err(|told| self.fails(alert::DECODE_ERROR, told))?;
        if !body.is_done() {
            return Err(self.fails(alert::DECODE_ERROR, told!("DECODE_ERROR", "handshake_server", 1274)));
        }
        if certificates.is_empty() {
            if self.link.config.verifies & MUST_TELL != 0 {
                let told = told!("PEER_DID_NOT_RETURN_A_CERTIFICATE", "handshake_server", 1285);
                return Err(self.fails(alert::HANDSHAKE_FAILURE, told));
            }
            self.new_session().verified = FINE;
        }
        self.link.hs.peer = key;
        self.new_session().certificates = certificates;
        self.next_message();
        self.goes_on_to(At::Verify)
    }

    fn hears_client_key(&mut self) -> Result<(), Halt> {
        let message = self.message()?;
        self.is(&message, CLIENT_KEY_EXCHANGE)?;
        let suite = self.suite();
        let bad = |line| told!("DECODE_ERROR", "handshake_server", line);
        let mut r = Bytes(&message.body);
        let mut identity = vec![];
        if suite.by == By::Shared {
            let found = r.with2().filter(|_| suite.agreed != Agreed::Psk || r.is_done());
            let Some(found) = found else { return Err(self.fails(alert::DECODE_ERROR, bad(1342))) };
            if found.0.len() > IDENTITY_SIZE || found.0.contains(&0) {
                let told = told!("DATA_LENGTH_TOO_LONG", "handshake_server", 1349);
                return Err(self.fails(alert::ILLEGAL_PARAMETER, told));
            }
            identity = found.0.to_vec();
        }
        let mut secret = match suite.agreed {
            Agreed::Rsa => {
                let Some(sent) = r.only(|r| r.with2()) else { return Err(self.fails(alert::DECODE_ERROR, bad(1368))) };
                self.opens_secret(sent.0)?
            }
            Agreed::Ecdhe => {
                let Some(sent) = r.only(|r| r.with1()) else { return Err(self.fails(alert::DECODE_ERROR, bad(1444))) };
                self.link.hs.shares[0].opens(sent.0).map_err(|told| self.fails(alert::ILLEGAL_PARAMETER, told))?
            }
            Agreed::Psk | Agreed::Any => vec![],
        };
        if suite.by == By::Shared {
            let hint = self.link.config.psk_hint.clone();
            let key = match self.asks(Ask::ServerPsk { hint, identity: identity.clone() })? {
                Answer::Bytes(key) if key.len() > PSK_SIZE => {
                    return Err(self.fails(alert::INTERNAL_ERROR, told!("internal error", "handshake_server", 1478)));
                }
                Answer::Bytes(key) if !key.is_empty() => key,
                Answer::No | Answer::Yes | Answer::Number(_) | Answer::Bytes(_) | Answer::Psk { .. } => {
                    let told = told!("PSK_IDENTITY_NOT_FOUND", "handshake_server", 1483);
                    return Err(self.fails(alert::UNKNOWN_PSK_IDENTITY, told));
                }
            };
            self.new_session().psk_identity = Some(identity);
            if suite.agreed == Agreed::Psk {
                secret = vec![0; key.len()];
            }
            secret = [with2(&secret), with2(&key)].concat();
        }
        self.link.hs.shares = vec![];
        self.hears(&message);
        self.sets_master_secret(&secret);
        self.next_message();
        self.goes_on_to(At::HasKey)
    }

    /// What the client enciphered for the certificate's key. If that isn't as it should be nobody is told: the secret
    /// is then another one.
    fn opens_secret(&mut self, sent: &[u8]) -> Result<Vec<u8>, Halt> {
        const SIZE: usize = 48;
        let all = self.deciphers(sent)?;
        let size = self.link.config.credential.private.as_ref().expect("a whole one").size();
        let bad = |line| told!("DECRYPTION_FAILED", "handshake_server", line);
        if all.len() != size {
            return Err(self.fails(alert::DECRYPT_ERROR, bad(1395)));
        }
        let other = self.outside.random.takes(SIZE);
        if all.len() < 11 + SIZE {
            return Err(self.fails(alert::DECRYPT_ERROR, bad(1412)));
        }
        let (front, secret) = all.split_at(all.len() - SIZE);
        let is_right = front[..2] == [0, 2]
            && !front[2..front.len() - 1].iter().any(is_zero)
            && front.last().is_some_and(is_zero)
            && secret[..2] == self.link.hs.client_version.to_be_bytes();
        Ok(if is_right { secret.to_vec() } else { other })
    }

    fn hears_client_verify(&mut self) -> Result<(), Halt> {
        self.link.hs.reads_change = true;
        let Some(number) = self.link.hs.peer.as_ref().map(|p| p.number()) else { return self.goes_on_to(At::Change) };
        self.link.hs.reads_change = false;
        let message = self.message()?;
        self.is(&message, CERTIFICATE_VERIFY)?;
        let leaf = self.its_session().certificates[0].clone();
        may_be_used(&leaf, SIGNS).map_err(|told| self.stops(told))?;
        let bad = |line| told!("DECODE_ERROR", "handshake_server", line);
        let mut r = Bytes(&message.body);
        let way = if self.link.version >= TLS_1_2 {
            let Some(way) = r.two() else { return Err(self.fails(alert::DECODE_ERROR, bad(1572))) };
            self.takes_way(way)?;
            self.new_session().signed_by = way;
            way
        } else {
            match number {
                RSA => MD5_AND_SHA1,
                EC => ECDSA_SHA1,
                _ => {
                    let told = told!("PEER_ERROR_UNSUPPORTED_CERTIFICATE_TYPE", "handshake_server", 1585);
                    return Err(self.fails(alert::UNSUPPORTED_CERTIFICATE, told));
                }
            }
        };
        let Some(signature) = r.only(|r| r.with2()) else { return Err(self.fails(alert::DECODE_ERROR, bad(1593))) };
        let text = self.link.hs.said.all.clone();
        if !self.has_signed(way, &text, signature.0) {
            return Err(self.fails(alert::DECRYPT_ERROR, told!("BAD_SIGNATURE", "handshake_server", 1600)));
        }
        self.hears(&message);
        self.next_message();
        self.link.hs.reads_change = true;
        self.goes_on_to(At::Change)
    }

    fn says_ticket_and_finished(&mut self) -> Result<(), Halt> {
        let is_reused = self.link.session.is_some();
        if self.link.hs.ticket_expected {
            let now = self.outside.now;
            self.new_session().counts_from(now);
            let session = self.its_session().clone();
            let ticket = self.seals_ticket(&session);
            self.says(NEW_SESSION_TICKET, &[&session.timeout.to_be_bytes()[..], &with2(&ticket)].concat());
        }
        self.says_change();
        self.changes_keys(false)?;
        self.says_finished();
        self.link.hs.flushes = true;
        if is_reused {
            self.link.hs.reads_change = true;
            return self.goes_on_to(At::Change);
        }
        self.goes_on_to(At::Done)
    }

    fn is_done_as_server(&mut self) -> Result<(), Halt> {
        let fresh = self.link.hs.session.take();
        if let Some(n) = fresh {
            let session = Session { is_only_once: false, ..self.session(n).clone() };
            self.link.established = Some(self.adds_session(session));
        } else {
            self.link.established = self.link.session;
        }
        self.is_agreed(fresh.is_some())
    }
}
