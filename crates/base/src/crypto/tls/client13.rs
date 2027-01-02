//! The client's side of a handshake in TLS 1.3, from the server's first answer on.

use super::both13::{group_and_share, wrong_hello, COMPRESSED_CERTIFICATE, RETRY};
use super::client::{self, ServerHello};
use super::extensions::{COOKIE, HIDDEN_HELLO, ISSUERS, PAKE, PSK, SHARES, VERSIONS, WAYS};
use super::link::{State, CERTIFICATE, CERTIFICATE_REQUEST, ENCRYPTED_EXTENSIONS};
use super::records::{Bytes, Message};
use super::suites::Suite;
use super::{alert, credentials, told, Halt, Step, TLS_1_2};
use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum At {
    RetryOrHello,
    SecondHello,
    ServerHello,
    Extensions,
    Request,
    Certificate,
    Verify,
    Finished,
    OwnCertificate,
    OwnVerify,
    OwnFinished,
}

impl Step<'_, '_> {
    fn to13(&mut self, at: At) -> Result<(), Halt> {
        self.goes(State::Client13(at))
    }

    pub fn client13(&mut self, at: At) -> Result<(), Halt> {
        match at {
            At::RetryOrHello => self.hears_retry(),
            At::SecondHello => {
                self.link.hs.is_second = true;
                self.says_hello()?;
                (self.link.hs.cookie, self.link.hs.share_bytes) = (vec![], vec![]);
                self.to13(At::ServerHello)
            }
            At::ServerHello => self.hears_server13(),
            At::Extensions => self.hears_extensions(),
            At::Request => self.hears_request13(),
            At::Certificate => {
                let message = self.message()?;
                if message.kind != COMPRESSED_CERTIFICATE {
                    self.is(&message, CERTIFICATE)?;
                }
                self.hears_certificates13(&message, false)?;
                self.hears(&message);
                self.next_message();
                self.to13(At::Verify)
            }
            At::Verify => {
                self.hears_verify13()?;
                self.to13(At::Finished)
            }
            At::Finished => self.hears_finished_of_server(),
            At::OwnCertificate => self.says_who13(),
            At::OwnVerify => {
                if self.link.hs.shows_certificate {
                    self.says_verify13()?;
                }
                self.to13(At::OwnFinished)
            }
            At::OwnFinished => {
                self.says_finished13();
                self.sets_writes13(self.link.hs.client_data.clone());
                self.sets_reads13(self.link.hs.server_data.clone())?;
                self.has_resumption_secret();
                self.link.hs.flushes = true;
                self.goes(State::Client(client::At::Done))
            }
        }
    }

    fn reads_server_hello13(&mut self, message: &Message) -> Result<ServerHello, Halt> {
        let hello = self.reads_server_hello(message)?;
        let is_right = hello.version == TLS_1_2
            && hello.compression == 0
            && hello.session_id == self.link.hs.session_id
            && !hello.extensions.is_empty();
        match is_right {
            true => Ok(hello),
            false => Err(self.fails(alert::DECODE_ERROR, wrong_hello(129))),
        }
    }

    fn hears_retry(&mut self) -> Result<(), Halt> {
        let message = self.message()?;
        self.says_change();
        let hello = self.reads_server_hello13(&message)?;
        let suite = Suite::by_number(hello.suite).filter(|s| s.is_for(self.link.version));
        let Some(suite) = suite else {
            let told = told!("WRONG_CIPHER_RETURNED", "tls13_client", 216);
            return Err(self.fails(alert::ILLEGAL_PARAMETER, told));
        };
        self.link.hs.suite = suite.number;
        let sums = self.sums();
        let is_retry = hello.random == RETRY;
        if is_retry {
            self.link.hs.said.begins_again(sums);
        }
        self.hears_if_hidden(&message, &hello.extensions, is_retry)?;
        if !is_retry {
            return self.to13(At::ServerHello);
        }
        let may_sign = self.hides() || self.link.config.greases_ech;
        let kinds = [(COOKIE, true), (SHARES, !self.by_password()), (VERSIONS, true), (HIDDEN_HELLO, may_sign)];
        let [cookie, share, ..] = self.picks(&hello.extensions, kinds, false)?;
        if cookie.is_none() && share.is_none() {
            let told = told!("EMPTY_HELLO_RETRY_REQUEST", "tls13_client", 273);
            return Err(self.fails(alert::ILLEGAL_PARAMETER, told));
        }
        if let Some(cookie) = cookie {
            let Some(cookie) = Bytes(&cookie).only(|r| r.with2()).filter(|c| !c.is_done()) else {
                return Err(self.fails(alert::DECODE_ERROR, wrong_hello(282)));
            };
            self.link.hs.cookie = cookie.0.to_vec();
        }
        if let Some(share) = share {
            let Some(group) = Bytes(&share).only(|r| r.two()) else {
                return Err(self.fails(alert::DECODE_ERROR, wrong_hello(298)));
            };
            let wrong = match () {
                _ if !self.has_group(group) => Some(306),
                _ if self.link.hs.shares.iter().any(|s| s.group() == group) => Some(317),
                _ => None,
            };
            if let Some(line) = wrong {
                return Err(self.fails(alert::ILLEGAL_PARAMETER, told!("WRONG_CURVE", "tls13_client", line)));
            }
            self.draws_shares(Some(group))?;
        }
        self.hears(&message);
        let offered = self.link.session.map(|n| self.session(n));
        if self.link.hs.offers_session && offered.is_some_and(|s| Some(s.sums()) != sums) {
            self.link.hs.offers_session = false;
        }
        if self.link.records.has_more() {
            let told = told!("EXCESS_HANDSHAKE_DATA", "tls13_client", 349);
            return Err(self.fails(alert::UNEXPECTED_MESSAGE, told));
        }
        self.next_message();
        self.to13(At::SecondHello)
    }

    fn hears_server13(&mut self) -> Result<(), Halt> {
        let message = self.message()?;
        let hello = self.reads_server_hello13(&message)?;
        if hello.random == RETRY {
            let told = told!("UNEXPECTED_MESSAGE", "tls13_client", 450);
            return Err(self.fails(alert::UNEXPECTED_MESSAGE, told));
        }
        if hello.suite != self.link.hs.suite {
            let told = told!("WRONG_CIPHER_RETURNED", "tls13_client", 456);
            return Err(self.fails(alert::ILLEGAL_PARAMETER, told));
        }
        self.goes_on_hidden(&message)?;
        self.link.server_random = hello.random.clone();
        let offers = self.link.hs.offers_session && !self.is_refused();
        let (shares, by_password) = (!self.link.hs.shares.is_empty(), self.by_password());
        let kinds = [(SHARES, shares), (PSK, offers), (VERSIONS, true), (PAKE, by_password)];
        let [share, shared, version, password] = self.picks(&hello.extensions, kinds, false)?;
        if version.and_then(|v| Bytes(&v).only(|r| r.two())) != Some(self.link.version) {
            let told = told!("SECOND_SERVERHELLO_VERSION_MISMATCH", "tls13_client", 507);
            return Err(self.fails(alert::ILLEGAL_PARAMETER, told));
        }
        if password.is_none() && shared.is_none() && !self.takes_certificates() {
            return Err(self.fails(alert::MISSING_EXTENSION, told!("MISSING_EXTENSION", "tls13_client", 519)));
        }
        if password.is_none() && share.is_none() {
            let told = told!("MISSING_KEY_SHARE", "tls13_client", 538);
            return Err(self.fails(alert::MISSING_EXTENSION, told));
        }
        let mut secret = None;
        if let Some(shared) = shared {
            secret = Some(self.goes_on_by(&shared)?);
        } else if !self.has_new_session() {
            self.sends_alert(alert::INTERNAL_ERROR);
            return Err(Halt::Fails);
        }
        self.link.session = None;
        self.begins_secrets(secret.as_deref());
        let secret = match password {
            Some(held) => self.hears_password(&held)?,
            None => self.opens_share(&share.expect("as looked at"))?,
        };
        self.next_secret(Some(&secret));
        self.hears(&message);
        self.has_handshake_secrets();
        self.sets_writes13(self.link.hs.client_secret.clone());
        self.sets_reads13(self.link.hs.server_secret.clone())?;
        self.next_message();
        self.to13(At::Extensions)
    }

    fn opens_share(&mut self, share: &[u8]) -> Result<Vec<u8>, Halt> {
        let Some((group, sent)) = group_and_share(share) else {
            return Err(self.fails(alert::DECODE_ERROR, told!("DECODE_ERROR", "extensions", 2561)));
        };
        let Some(own) = self.link.hs.shares.iter().find(|s| s.group() == group).cloned() else {
            return Err(self.fails(alert::ILLEGAL_PARAMETER, told!("WRONG_CURVE", "extensions", 2573)));
        };
        let secret = own.opens(&sent).map_err(|told| self.fails(alert::INTERNAL_ERROR, told))?;
        self.new_session().group = group;
        self.link.hs.shares = vec![];
        Ok(secret)
    }

    /// The offered session's secret, if the server may take it up.
    fn goes_on_by(&mut self, shared: &[u8]) -> Result<Vec<u8>, Halt> {
        let Some(at) = Bytes(shared).only(|r| r.two()) else {
            return Err(self.fails(alert::DECODE_ERROR, told!("DECODE_ERROR", "extensions", 2115)));
        };
        if at != 0 {
            let told = told!("PSK_IDENTITY_NOT_FOUND", "extensions", 2121);
            return Err(self.fails(alert::UNKNOWN_PSK_IDENTITY, told));
        }
        let session = self.session(self.link.session.expect("the one offered")).clone();
        let wrong = match () {
            _ if session.version != self.link.version => Some((388, "OLD_SESSION_VERSION_NOT_RETURNED")),
            _ if Some(session.sums()) != self.sums() => Some((394, "OLD_SESSION_PRF_HASH_MISMATCH")),
            _ if session.context != self.link.config.session_context => {
                Some((401, "ATTEMPT_TO_REUSE_SESSION_IN_DIFFERENT_CONTEXT"))
            }
            _ => None,
        };
        if let Some((line, reason)) = wrong {
            return Err(self.fails(alert::ILLEGAL_PARAMETER, told!(reason, "tls13_client", line)));
        }
        self.resumes13(&session);
        Ok(session.secret)
    }

    fn hears_extensions(&mut self) -> Result<(), Halt> {
        let message = self.message()?;
        self.is(&message, ENCRYPTED_EXTENSIONS)?;
        let Some(all) = Bytes(&message.body).only(|r| r.with2()) else {
            return Err(self.fails(alert::DECODE_ERROR, wrong_hello(678)));
        };
        if let Err(halt) = self.hears_answers(all.0) {
            self.adds(told!("PARSE_TLSEXT", "tls13_client", 684));
            return Err(halt);
        }
        self.new_session().protocol = self.link.protocol.clone();
        self.hears(&message);
        self.next_message();
        self.to13(At::Request)
    }

    fn hears_request13(&mut self) -> Result<(), Halt> {
        if self.link.is_reused || self.by_password() {
            return self.to13(At::Finished);
        }
        let message = self.message()?;
        if message.kind != CERTIFICATE_REQUEST {
            return self.to13(At::Certificate);
        }
        let all = Bytes(&message.body).only(|r| {
            r.with1().filter(Bytes::is_done)?;
            r.with2()
        });
        let mut issuers = None;
        let mut is_right = false;
        if let Some(all) = all {
            let picked = self.picks(all.0, [(WAYS, true), (ISSUERS, true)], true);
            let Ok([ways, found]) = picked else {
                self.adds(wrong_hello(786));
                return Err(Halt::Fails);
            };
            let ways = ways.as_deref().and_then(|w| Bytes(w).with2());
            (is_right, issuers) = (ways.and_then(|w| self.hears_ways(w)).is_some(), found);
        }
        if !is_right {
            return Err(self.fails(alert::DECODE_ERROR, wrong_hello(786)));
        }
        self.link.hs.issuers = vec![];
        if let Some(found) = issuers {
            let mut r = Bytes(&found);
            let names = credentials::names(&mut r, &mut self.link.errors);
            let Some(names) = names.filter(|n| !n.is_empty() && r.is_done()) else {
                let told = told!("ERROR_PARSING_EXTENSION", "tls13_client", 794);
                return Err(self.fails(alert::DECODE_ERROR, told));
            };
            self.link.hs.issuers = names;
        }
        self.link.hs.has_request = true;
        self.hears(&message);
        self.next_message();
        self.to13(At::Certificate)
    }

    fn hears_finished_of_server(&mut self) -> Result<(), Halt> {
        let message = self.message()?;
        self.checks_finished13(&message)?;
        self.hears(&message);
        self.next_secret(None);
        self.has_data_secrets();
        if self.link.records.has_more() {
            let told = told!("EXCESS_HANDSHAKE_DATA", "tls13_client", 900);
            return Err(self.fails(alert::UNEXPECTED_MESSAGE, told));
        }
        self.next_message();
        self.to13(At::OwnCertificate)
    }

    fn says_who13(&mut self) -> Result<(), Halt> {
        if !self.link.hs.has_request {
            return self.to13(At::OwnFinished);
        }
        self.chooses_certificate(told!("CERT_CB_ERROR", "tls13_client", 1004), |_| Ok(()))?;
        self.says_certificates13();
        self.to13(At::OwnVerify)
    }
}
