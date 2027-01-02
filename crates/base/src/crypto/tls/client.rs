//! The client's side of a handshake, which goes on in `client13` once the server speaks TLS 1.3.

use super::credentials::{chain, may_be_used, names, ENCIPHERS_KEYS, SIGNS};
use super::errors::Told;
use super::groups::{self, Share};
use super::link::{
    State, CERTIFICATE, CERTIFICATE_REQUEST, CERTIFICATE_STATUS, CERTIFICATE_VERIFY, CLIENT_HELLO, CLIENT_KEY_EXCHANGE,
    IDENTITY_SIZE, NEW_SESSION_TICKET, SERVER_HELLO, SERVER_HELLO_DONE, SERVER_KEY_EXCHANGE,
};
use super::records::{twos, with1, with2, Bytes, Message};
use super::sessions::{Found, Session};
use super::signatures::{Public, EC, ED25519, MD5_AND_SHA1, RSA};
use super::suites::{Agreed, By, Suite};
use super::{alert, client13, extensions, options, told, Answer, Ask, Halt, Step, TLS_1_2, TLS_1_3};
use crate::crypto::digests::Kind;
use crate::crypto::rsa::Padding;
use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum At {
    Start,
    ServerHello,
    Certificate,
    Status,
    Verify,
    KeyExchange,
    Request,
    HelloDone,
    OwnCertificate,
    OwnKeyExchange,
    OwnVerify,
    OwnFinished,
    FlightDone,
    Ticket,
    Change,
    Finished,
    Done,
}

/// The suites of TLS 1.3 as a client has them on a machine that does AES itself.
const NEW_SUITES: [u16; 3] = [0x1301, 0x1302, 0x1303];
/// Tells that this isn't the first try.
pub const FALLBACK: u16 = 0x5600;

/// How a server's random bytes end if it would speak a later version: TLS 1.3, 1.2 or less, and those of a JDK.
pub const DOWNGRADES: [[u8; 8]; 3] = [*b"DOWNGRD\x01", *b"DOWNGRD\0", [0xed, 0xbf, 0xb4, 0xa8, 0xc2, 0x47, 0x10, 0xff]];

pub struct ServerHello {
    pub version: u16,
    pub random: Vec<u8>,
    pub session_id: Vec<u8>,
    pub suite: u16,
    pub compression: u8,
    pub extensions: Vec<u8>,
}

impl ServerHello {
    fn read(message: &Message) -> Result<ServerHello, (u8, Told)> {
        if message.kind != SERVER_HELLO {
            return Err((alert::UNEXPECTED_MESSAGE, told!("UNEXPECTED_MESSAGE", "handshake_client", 553)));
        }
        let mut r = Bytes(&message.body);
        let mut first = || {
            Some(ServerHello {
                version: r.two()?,
                random: r.takes(32)?.to_vec(),
                session_id: r.with1().filter(|id| id.0.len() <= 32)?.0.to_vec(),
                suite: r.two()?,
                compression: r.one()?,
                extensions: vec![],
            })
        };
        let bad = |line| (alert::DECODE_ERROR, told!("DECODE_ERROR", "handshake_client", line));
        let mut hello = first().ok_or_else(|| bad(565))?;
        if !r.is_done() {
            hello.extensions = r.only(|r| r.with2()).ok_or_else(|| bad(575))?.0.to_vec();
        }
        Ok(hello)
    }
}

/// Whether a certificate's key is a point on a curve, with only half of it told.
fn is_compressed(key: &Public, certificate: &[u8]) -> bool {
    let Some(curve) = key.curve() else { return false };
    let (half, size) = (curve.size() + 1, curve.size() * 2 + 1);
    let Public::Ec(_, point) = key else { return false };
    let all = curve.written(point);
    !certificate.windows(size).any(|w| w == all)
        && certificate.windows(half).any(|w| w[0] <= 3 && w[1..] == all[1..half])
}

impl Step<'_, '_> {
    fn to(&mut self, at: At) -> Result<(), Halt> {
        self.goes(State::Client(at))
    }

    pub fn client(&mut self, at: At) -> Result<(), Halt> {
        match at {
            At::Start => self.begins_hello(),
            At::ServerHello => self.hears_server(),
            At::Certificate => self.hears_server_certificate(),
            At::Status => self.hears_status(),
            At::Verify => {
                if self.suite().has_certificate() {
                    self.verifies_peer()?;
                }
                self.to(At::KeyExchange)
            }
            At::KeyExchange => self.hears_key_exchange(),
            At::Request => self.hears_request(),
            At::HelloDone => self.hears_hello_done(),
            At::OwnCertificate => self.says_who(),
            At::OwnKeyExchange => self.says_key_exchange(),
            At::OwnVerify => self.says_verify(),
            At::OwnFinished => {
                self.says_change();
                self.changes_keys(false)?;
                self.says_finished();
                self.link.hs.flushes = true;
                self.to(At::FlightDone)
            }
            At::FlightDone => self.may_go_on_early(),
            At::Ticket => self.hears_ticket(),
            At::Change => {
                self.changes_keys(true)?;
                self.to(At::Finished)
            }
            At::Finished => {
                self.hears_finished()?;
                self.to(if self.link.session.is_some() { At::OwnFinished } else { At::Done })
            }
            At::Done => self.is_done_as_client(),
        }
    }

    /// One that can't be used is forgotten.
    fn drops_session(&mut self) {
        let Some(session) = self.link.session.map(|n| self.session(n)) else { return };
        let goes = !session.is_server
            && self.has_version(session.version)
            && !(self.hides() && session.version < TLS_1_3)
            && match session.found() {
                Found::Never => false,
                Found::Ticket => self.link.options & options::NO_TICKET == 0,
                Found::Id | Found::Shared => true,
            }
            && session.is_in_time(self.outside.now)
            && !self.by_password()
            && !self.link.was_done;
        if !goes {
            self.link.session = None;
        }
    }

    fn begins_hello(&mut self) -> Result<(), Halt> {
        self.link.is_reused = false;
        self.sets_range()?;
        self.chooses_hiding()?;
        let last = self.link.hs.last;
        self.link.hs.client_version = last.min(TLS_1_2);
        self.chooses_password()?;
        self.drops_session();
        self.link.client_random = self.outside.random.takes(32);
        let found = self.link.session.map(|n| self.session(n).found());
        self.link.hs.session_id = match found {
            Some(Found::Id) => self.session(self.link.session.expect("one")).id.clone(),
            _ if found == Some(Found::Ticket) || last >= TLS_1_3 => self.outside.random.takes(32),
            _ => vec![],
        };
        self.link.hs.offers_session = last >= TLS_1_3 && found == Some(Found::Shared);
        self.draws_shares(None)?;
        self.says_hello()?;
        self.link.hs.awaits_server = true;
        self.to(At::ServerHello)
    }

    /// Everything of a hello but the extensions.
    pub fn hello_before(&mut self, random: &[u8], session_id: &[u8], is_hidden: bool) -> Result<Vec<u8>, Halt> {
        let (hs, config) = (&self.link.hs, &self.link.config);
        let mut suites = if hs.last >= TLS_1_3 { NEW_SUITES.to_vec() } else { vec![] };
        if hs.first < TLS_1_3 && !is_hidden {
            let goes = |s: &&Suite| {
                (config.has_client_psk || s.by != By::Shared && s.agreed != Agreed::Psk)
                    && (hs.first..=hs.last).any(|v| s.is_for(v))
            };
            suites.extend(config.suites.iter().map(|s| Suite::known(s.0)).filter(goes).map(|s| s.number));
            if suites.is_empty() {
                return Err(self.stops(told!("NO_CIPHERS_AVAILABLE", "handshake_client", 167)));
            }
        }
        if self.link.mode & options::FALLBACK != 0 {
            suites.push(FALLBACK);
        }
        let version = hs.client_version.to_be_bytes();
        Ok([&version[..], random, &with1(session_id), &with2(&twos(&suites)), &[1, 0]].concat())
    }

    /// Its hello, the first or the second.
    pub fn says_hello(&mut self) -> Result<(), Halt> {
        let (random, id) = (self.link.client_random.clone(), self.link.hs.session_id.clone());
        // A server that doesn't know what comes of it sees none in a renegotiation.
        let id = if self.link.was_done { vec![] } else { id };
        if self.hides() && !self.is_refused() {
            self.hides_hello(&random, &id)?;
        } else if !self.hides() && !self.link.hs.is_second {
            self.greases_hidden();
        }
        let before = self.hello_before(&random, &id, false)?;
        let hello = self.with_offers(&before);
        self.says(CLIENT_HELLO, &hello);
        self.link.hs.flushes = true;
        Ok(())
    }

    pub fn reads_server_hello(&mut self, message: &Message) -> Result<ServerHello, Halt> {
        ServerHello::read(message).map_err(|(alert, told)| self.fails(alert, told))
    }

    fn hears_server(&mut self) -> Result<(), Halt> {
        let message = self.message()?;
        self.link.hs.awaits_server = false;
        let hello = self.reads_server_hello(&message)?;
        let mut version = hello.version;
        if version == TLS_1_2 {
            let [found] = self.picks(&hello.extensions, [(extensions::VERSIONS, true)], true)?;
            if let Some(found) = found {
                let Some(found) = Bytes(&found).only(|r| r.two()) else {
                    self.sends_alert(alert::DECODE_ERROR);
                    return Err(Halt::Fails);
                };
                version = found;
            }
        }
        if !self.has_version(version) {
            let told = told!("UNSUPPORTED_PROTOCOL", "handshake_client", 609);
            return Err(self.fails(alert::PROTOCOL_VERSION, told));
        }
        if !self.link.was_done {
            self.link.version = version;
        } else if version != self.link.version {
            return Err(self.fails(alert::PROTOCOL_VERSION, told!("WRONG_SSL_VERSION", "handshake_client", 623)));
        }
        if version >= TLS_1_3 {
            return self.goes(State::Client13(client13::At::RetryOrHello));
        }
        if !self.takes_certificates() {
            let told = told!("UNSUPPORTED_PROTOCOL", "handshake_client", 674);
            return Err(self.fails(alert::PROTOCOL_VERSION, told));
        }
        (self.link.hs.shares, self.link.hs.share_bytes, self.link.hs.offers_session) = (vec![], vec![], false);
        self.is_not_hidden();
        self.link.server_random = hello.random.clone();
        let illegal = |line, reason| told!(reason, "handshake_client", line);
        if !self.link.was_done
            && self.link.hs.last >= TLS_1_3
            && DOWNGRADES.iter().any(|end| hello.random.ends_with(end))
        {
            return Err(self.fails(alert::ILLEGAL_PARAMETER, illegal(706, "TLS13_DOWNGRADE")));
        }
        let config = &self.link.config;
        let suite = Suite::by_number(hello.suite).filter(|s| {
            (config.has_client_psk || s.by != By::Shared)
                && s.is_for(version)
                && config.suites.iter().any(|own| own.0 == s.number)
        });
        let Some(suite) = suite else {
            return Err(self.fails(alert::ILLEGAL_PARAMETER, illegal(722, "WRONG_CIPHER_RETURNED")));
        };
        self.link.hs.suite = suite.number;
        if !self.link.hs.session_id.is_empty() && hello.session_id == self.link.hs.session_id {
            let session = self.link.session.filter(|_| !self.is_refused()).map(|n| self.session(n));
            let wrong = match session {
                None => Some((739, "SERVER_ECHOED_INVALID_SESSION_ID")),
                Some(s) if s.version != version => Some((744, "OLD_SESSION_VERSION_NOT_RETURNED")),
                Some(s) if s.suite != suite.number => Some((749, "OLD_SESSION_CIPHER_NOT_RETURNED")),
                Some(s) if s.context != self.link.config.session_context => {
                    Some((755, "ATTEMPT_TO_REUSE_SESSION_IN_DIFFERENT_CONTEXT"))
                }
                _ => None,
            };
            if let Some((line, reason)) = wrong {
                return Err(self.fails(alert::ILLEGAL_PARAMETER, illegal(line, reason)));
            }
            self.link.is_reused = true;
        } else {
            if !self.has_new_session() {
                self.sends_alert(alert::INTERNAL_ERROR);
                return Err(Halt::Fails);
            }
            self.new_session().id = hello.session_id.clone();
        }
        self.hears(&message);
        if hello.compression != 0 {
            return Err(self.fails(alert::ILLEGAL_PARAMETER, illegal(796, "UNSUPPORTED_COMPRESSION_ALGORITHM")));
        }
        if let Err(halt) = self.hears_answers(&hello.extensions) {
            self.adds(told!("PARSE_TLSEXT", "handshake_client", 802));
            return Err(halt);
        }
        let was_extended = self.link.session.map(|n| self.session(n).is_extended);
        if was_extended.is_some_and(|was| was != self.link.hs.is_extended) {
            let (line, reason) = match was_extended {
                Some(true) => (809, "RESUMED_EMS_SESSION_WITHOUT_EMS_EXTENSION"),
                _ => (811, "RESUMED_NON_EMS_SESSION_WITH_EMS_EXTENSION"),
            };
            return Err(self.fails(alert::HANDSHAKE_FAILURE, illegal(line, reason)));
        }
        self.next_message();
        self.to(if self.link.session.is_some() { At::Ticket } else { At::Certificate })
    }

    /// Whether the key of a certificate does for the suite.
    pub fn checks_leaf(&mut self, certificate: &[u8]) -> Result<(), Halt> {
        let key = self.link.hs.peer.clone().expect("its key");
        let by = self.suite().by;
        let goes = match key.number() {
            RSA => matches!(by, By::RsaSigns | By::RsaDeciphers),
            EC | ED25519 => by == By::Ecdsa,
            _ => false,
        };
        if !goes {
            return Err(self.fails(alert::ILLEGAL_PARAMETER, told!("WRONG_CERTIFICATE_TYPE", "ssl_cert", 519)));
        }
        let group = key.curve().map(|c| groups::of_curve(c).expect("one of them"));
        if group.is_some_and(|g| !self.has_group(g)) || is_compressed(&key, certificate) {
            return Err(self.fails(alert::ILLEGAL_PARAMETER, told!("BAD_ECC_CERT", "ssl_cert", 530)));
        }
        Ok(())
    }

    fn hears_server_certificate(&mut self) -> Result<(), Halt> {
        if !self.suite().has_certificate() {
            return self.to(At::Status);
        }
        let message = self.message()?;
        self.is(&message, CERTIFICATE)?;
        self.hears(&message);
        let mut body = Bytes(&message.body);
        let (certificates, key) =
            chain(&mut body, &mut self.link.errors).map_err(|told| self.fails(alert::DECODE_ERROR, told))?;
        if certificates.is_empty() || !body.is_done() {
            return Err(self.fails(alert::DECODE_ERROR, told!("DECODE_ERROR", "handshake_client", 885)));
        }
        self.link.hs.peer = key;
        self.checks_leaf(&certificates[0])?;
        self.new_session().certificates = certificates;
        self.next_message();
        self.to(At::Status)
    }

    fn hears_status(&mut self) -> Result<(), Halt> {
        if self.link.hs.status_expected {
            let message = self.message()?;
            if message.kind == CERTIFICATE_STATUS {
                self.hears(&message);
                let Some(found) = status_of(&message.body) else {
                    return Err(self.fails(alert::DECODE_ERROR, told!("DECODE_ERROR", "handshake_client", 934)));
                };
                self.new_session().ocsp = Some(found);
                self.next_message();
            }
        }
        self.to(At::Verify)
    }

    fn hears_key_exchange(&mut self) -> Result<(), Halt> {
        let message = self.message()?;
        let suite = self.suite();
        let bad = |line| told!("DECODE_ERROR", "handshake_client", line);
        if message.kind != SERVER_KEY_EXCHANGE {
            // Only with RSA, and with a key that both share, does it work without.
            if suite.agreed == Agreed::Ecdhe {
                let told = told!("UNEXPECTED_MESSAGE", "handshake_client", 999);
                return Err(self.fails(alert::UNEXPECTED_MESSAGE, told));
            }
            return self.to(At::Request);
        }
        self.hears(&message);
        let mut r = Bytes(&message.body);
        if suite.by == By::Shared {
            let Some(hint) = r.with2() else { return Err(self.fails(alert::DECODE_ERROR, bad(1021))) };
            if hint.0.len() > IDENTITY_SIZE || hint.0.contains(&0) {
                let told = told!("DATA_LENGTH_TOO_LONG", "handshake_client", 1035);
                return Err(self.fails(alert::HANDSHAKE_FAILURE, told));
            }
            self.link.hs.hint = (!hint.is_done()).then(|| hint.0.to_vec());
        }
        if suite.agreed == Agreed::Ecdhe {
            let mut share = || {
                r.one().filter(|kind| *kind == 3)?;
                Some((r.two()?, r.with1()?))
            };
            let Some((group, key)) = share() else { return Err(self.fails(alert::DECODE_ERROR, bad(1063))) };
            if !self.has_group(group) {
                return Err(self.fails(alert::ILLEGAL_PARAMETER, told!("WRONG_CURVE", "handshake_client", 1070)));
            }
            self.new_session().group = group;
            self.link.hs.peer_key = key.0.to_vec();
        } else if suite.agreed != Agreed::Psk {
            return Err(self.fails(alert::UNEXPECTED_MESSAGE, told!("UNEXPECTED_MESSAGE", "handshake_client", 1081)));
        }
        let params = &message.body[..message.body.len() - r.0.len()];
        if suite.has_certificate() {
            let way = if self.link.version >= TLS_1_2 {
                let Some(way) = r.two() else { return Err(self.fails(alert::DECODE_ERROR, bad(1098))) };
                self.takes_way(way)?;
                self.new_session().signed_by = way;
                way
            } else {
                match self.link.hs.peer.as_ref().expect("its key").number() {
                    RSA => MD5_AND_SHA1,
                    EC => super::signatures::ECDSA_SHA1,
                    _ => {
                        let told = told!("PEER_ERROR_UNSUPPORTED_CERTIFICATE_TYPE", "handshake_client", 1111);
                        return Err(self.fails(alert::UNSUPPORTED_CERTIFICATE, told));
                    }
                }
            };
            let Some(signature) = r.only(|r| r.with2()) else { return Err(self.fails(alert::DECODE_ERROR, bad(1120))) };
            let text = [&self.link.client_random[..], &self.link.server_random, params].concat();
            if !self.has_signed(way, &text, signature.0) {
                return Err(self.fails(alert::DECRYPT_ERROR, told!("BAD_SIGNATURE", "handshake_client", 1144)));
            }
        } else if !r.is_done() {
            return Err(self.fails(alert::DECODE_ERROR, told!("EXTRA_DATA_IN_MESSAGE", "handshake_client", 1153)));
        }
        self.next_message();
        self.to(At::Request)
    }

    /// Whether the other side's key made this.
    pub fn has_signed(&mut self, way: u16, text: &[u8], signature: &[u8]) -> bool {
        let peer = self.link.hs.peer.clone().expect("the other's key");
        peer.verifies(way, self.link.version, self.link.is_server(), text, signature, &mut self.link.errors)
    }

    fn hears_request(&mut self) -> Result<(), Halt> {
        if !self.suite().has_certificate() {
            return self.to(At::HelloDone);
        }
        let message = self.message()?;
        if message.kind == SERVER_HELLO_DONE {
            return self.to(At::HelloDone);
        }
        self.is(&message, CERTIFICATE_REQUEST)?;
        self.hears(&message);
        let bad = |line| told!("DECODE_ERROR", "handshake_client", line);
        let mut r = Bytes(&message.body);
        let Some(kinds) = r.with1() else { return Err(self.fails(alert::DECODE_ERROR, bad(1194))) };
        self.link.hs.kinds = kinds.0.to_vec();
        if self.link.version >= TLS_1_2 && r.with2().and_then(|ways| self.hears_ways(ways)).is_none() {
            return Err(self.fails(alert::DECODE_ERROR, bad(1208)));
        }
        let Some(issuers) = names(&mut r, &mut self.link.errors) else {
            self.sends_alert(alert::DECODE_ERROR);
            return Err(Halt::Fails);
        };
        if !r.is_done() {
            return Err(self.fails(alert::DECODE_ERROR, bad(1223)));
        }
        (self.link.hs.has_request, self.link.hs.issuers) = (true, issuers);
        self.next_message();
        self.to(At::HelloDone)
    }

    fn hears_hello_done(&mut self) -> Result<(), Halt> {
        let message = self.message()?;
        self.is(&message, SERVER_HELLO_DONE)?;
        self.hears(&message);
        if !message.body.is_empty() {
            return Err(self.fails(alert::DECODE_ERROR, told!("DECODE_ERROR", "handshake_client", 1251)));
        }
        if self.link.records.has_more() {
            let told = told!("EXCESS_HANDSHAKE_DATA", "handshake_client", 1258);
            return Err(self.fails(alert::UNEXPECTED_MESSAGE, told));
        }
        self.next_message();
        self.to(At::OwnCertificate)
    }

    /// Asks for a certificate, and chooses how its key signs, if there is one to send.
    pub fn chooses_certificate(&mut self, failed: Told, goes: fn(&Self) -> Result<(), Told>) -> Result<(), Halt> {
        if self.is_refused() {
            self.link.config.credential = Default::default();
        } else {
            let hs = &self.link.hs;
            let ask =
                Ask::ClientCertificate { kinds: hs.kinds.clone(), ways: hs.ways.clone(), issuers: hs.issuers.clone() };
            if self.asks(ask)? == Answer::No {
                return Err(self.fails(alert::INTERNAL_ERROR, failed));
            }
        }
        if !self.link.config.credential.is_whole() {
            return Ok(());
        }
        self.link.errors = Default::default();
        match goes(self).and_then(|()| self.way()) {
            Ok(way) => self.link.hs.way = Some(way),
            Err(told) => return Err(self.fails(alert::HANDSHAKE_FAILURE, told)),
        }
        self.link.hs.shows_certificate = true;
        Ok(())
    }

    fn says_who(&mut self) -> Result<(), Halt> {
        if self.link.hs.has_request {
            let goes = |step: &Self| {
                let kind = match step.link.config.credential.public.as_ref().expect("a whole one").number() {
                    RSA => 1,
                    EC | ED25519 => 64,
                    _ => return Err(told!("UNKNOWN_CERTIFICATE_TYPE", "handshake_client", 1291)),
                };
                match step.link.hs.kinds.contains(&kind) {
                    true => Ok(()),
                    false => Err(told!("UNKNOWN_CERTIFICATE_TYPE", "handshake_client", 1296)),
                }
            };
            self.chooses_certificate(told!("CERT_CB_ERROR", "handshake_client", 1326), goes)?;
            self.says_certificates();
        }
        self.to(At::OwnKeyExchange)
    }

    fn says_key_exchange(&mut self) -> Result<(), Halt> {
        let suite = self.suite();
        if suite.has_certificate() {
            let of = if suite.agreed == Agreed::Rsa { ENCIPHERS_KEYS } else { SIGNS };
            let n = self.link.hs.session.expect("a session");
            may_be_used(&self.session(n).certificates[0], of).map_err(|told| self.stops(told))?;
        }
        let (mut body, mut psk) = (vec![], None);
        if suite.by == By::Shared {
            if !self.link.config.has_client_psk {
                return Err(self.stops(told!("PSK_NO_CLIENT_CB", "handshake_client", 1418)));
            }
            let hint = self.link.hs.hint.clone();
            let Answer::Psk { identity, key } = self.asks(Ask::ClientPsk { hint })? else {
                let told = told!("PSK_IDENTITY_NOT_FOUND", "handshake_client", 1428);
                return Err(self.fails(alert::HANDSHAKE_FAILURE, told));
            };
            body = with2(&identity);
            self.new_session().psk_identity = Some(identity);
            psk = Some(key);
        }
        let secret = match suite.agreed {
            Agreed::Rsa => {
                let first = self.link.hs.client_version.to_be_bytes().to_vec();
                let secret = [first, self.outside.random.takes(46)].concat();
                let Some(Public::Rsa(key)) = &self.link.hs.peer else { unreachable!("looked at with the certificate") };
                let sent = key.enciphers(&secret, Padding::Pkcs1, self.outside.random);
                body.extend(with2(&sent.map_err(|reason| {
                    let told = Told::of((4, "RSA routines"), (114, reason), "rsa/rsa_crypt.cc", 232);
                    self.stops(told)
                })?));
                secret
            }
            Agreed::Ecdhe => {
                let group = self.its_session().group;
                if group == groups::X25519_KYBER {
                    return super::unknown("the group X25519Kyber768Draft00");
                }
                let other = std::mem::take(&mut self.link.hs.peer_key);
                let made = Share::answers(group, &other, self.outside.random);
                let (sent, secret) = made.map_err(|told| self.fails(alert::DECODE_ERROR, told))?;
                body.extend(with1(&sent));
                secret
            }
            Agreed::Psk | Agreed::Any => vec![0; psk.as_ref().map_or(0, Vec::len)],
        };
        let secret = match psk {
            Some(key) => [with2(&secret), with2(&key)].concat(),
            None => secret,
        };
        self.says(CLIENT_KEY_EXCHANGE, &body);
        self.sets_master_secret(&secret);
        self.to(At::OwnVerify)
    }

    fn says_verify(&mut self) -> Result<(), Halt> {
        if let Some(way) = self.link.hs.way.filter(|_| self.link.hs.has_request) {
            let text = self.link.hs.said.all.clone();
            let signed = with2(&self.signs(&text)?);
            let way = way.to_be_bytes();
            let way = if self.link.version >= TLS_1_2 { &way[..] } else { &[] };
            self.says(CERTIFICATE_VERIFY, &[way, &signed].concat());
        }
        self.to(At::OwnFinished)
    }

    fn may_go_on_early(&mut self) -> Result<(), Halt> {
        if self.link.session.is_some() {
            return self.to(At::Done);
        }
        let sum = self.link.hs.said.hash(self.sums());
        self.new_session().first_hash = sum;
        let suite = self.suite();
        let may = self.link.mode & options::FALSE_START != 0
            && self.link.version == TLS_1_2
            && suite.agreed == Agreed::Ecdhe
            && suite.by != By::Shared
            && suite.mac.is_none()
            && !self.is_refused()
            && !self.link.protocol.is_empty()
            && !self.link.was_done;
        if may {
            (self.link.hs.stops_early, self.link.hs.can_write) = (true, true);
        }
        self.to(At::Ticket)
    }

    fn hears_ticket(&mut self) -> Result<(), Halt> {
        if self.link.hs.ticket_expected {
            let message = self.message()?;
            self.is(&message, NEW_SESSION_TICKET)?;
            self.hears(&message);
            let Some((hint, ticket)) = Bytes(&message.body).only(|r| Some((r.four()?, r.with2()?))) else {
                return Err(self.fails(alert::DECODE_ERROR, told!("DECODE_ERROR", "handshake_client", 1734)));
            };
            if ticket.is_done() {
                self.link.hs.ticket_expected = false;
            } else {
                if let Some(n) = self.link.session {
                    let session = self.session(n).without_ticket();
                    self.link.hs.session = Some(self.adds_session(session));
                }
                let now = self.outside.now;
                let session = self.new_session();
                session.counts_from(now);
                let id = Kind::Sha256.of(ticket.0);
                (session.ticket, session.ticket_hint, session.id) = (ticket.0.to_vec(), hint, id);
            }
            self.next_message();
        }
        self.link.hs.reads_change = true;
        self.to(At::Change)
    }

    fn is_done_as_client(&mut self) -> Result<(), Halt> {
        if self.is_refused() {
            return self.tells_refused(told!("ECH_REJECTED", "handshake_client", 1810));
        }
        let is_new = self.link.hs.session.is_some();
        if let Some(n) = self.link.hs.session.take() {
            let was_done = self.link.was_done;
            let session = Session { is_only_once: was_done, ..self.session(n).clone() };
            self.link.established = Some(self.adds_session(session));
        } else {
            self.link.established = self.link.session;
        }
        self.is_agreed(is_new)
    }
}

/// An answer about a certificate as it is sent with it.
pub fn status_of(body: &[u8]) -> Option<Vec<u8>> {
    let held = Bytes(body).only(|r| {
        r.one().filter(|kind| *kind == 1)?;
        r.with3()
    })?;
    (!held.is_done()).then(|| held.0.to_vec())
}
