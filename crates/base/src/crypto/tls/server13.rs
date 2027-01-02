//! The server's side of a handshake in TLS 1.3, from the client's first hello on.

use super::both13::RETRY;
use super::extensions::{self, said, Hello};
use super::groups::{self, Share};
use super::link::{
    State, CERTIFICATE, CERTIFICATE_REQUEST, CLIENT_HELLO, ENCRYPTED_EXTENSIONS, FINE, MUST_TELL, SERVER_HELLO,
    VERIFIES,
};
use super::records::{twos, with1, with2, Bytes, Message};
use super::signatures::TAKEN;
use super::{alert, credentials, server, told, unknown, Halt, Session, Step, TLS_1_2};
use crate::crypto::tls::errors::Errors;
use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum At {
    Parameters,
    Session,
    SecondHello,
    OwnHello,
    OwnVerify,
    OwnFinished,
    Certificate,
    Verify,
    Finished,
}

/// By the client's preference, and what a machine is good at that does AES itself.
const SUITES: [u16; 3] = [0x1301, 0x1302, 0x1303];

/// What a client offers of sessions it has: their tickets and ages, what shows that it has their secrets, and how many
/// bytes the latter are.
struct Offered {
    sessions: Vec<(Vec<u8>, u32)>,
    binders: Vec<Vec<u8>>,
    size: usize,
}

impl Step<'_, '_> {
    fn goes_on_to13(&mut self, at: At) -> Result<(), Halt> {
        self.goes(State::Server13(at))
    }

    pub fn server13(&mut self, at: At) -> Result<(), Halt> {
        match at {
            At::Parameters => self.chooses_parameters13(),
            At::Session => self.chooses_session(),
            At::SecondHello => self.hears_second_hello(),
            At::OwnHello => self.says_server_hello13(),
            At::OwnVerify => {
                self.says_verify13()?;
                self.goes_on_to13(At::OwnFinished)
            }
            At::OwnFinished => {
                self.says_finished13();
                self.next_secret(None);
                self.has_data_secrets();
                self.sets_writes13(self.link.hs.server_data.clone());
                self.link.hs.flushes = true;
                self.goes_on_to13(At::Certificate)
            }
            At::Certificate => self.hears_client_certificate13(),
            At::Verify => {
                if self.link.hs.peer.is_some() {
                    self.hears_verify13()?;
                }
                self.goes_on_to13(At::Finished)
            }
            At::Finished => {
                let message = self.message()?;
                self.checks_finished13(&message)?;
                self.hears(&message);
                self.has_resumption_secret();
                self.sets_reads13(self.link.hs.client_data.clone())?;
                self.next_message();
                if !self.by_password() {
                    self.says_tickets13();
                }
                self.restores_guess();
                self.goes(State::Server(server::At::Done))
            }
        }
    }

    fn offered(&mut self, hello: &Hello) -> Result<Option<Offered>, Halt> {
        let Some(held) = hello.extension(extensions::PSK) else { return Ok(None) };
        if hello.extensions.last().is_some_and(|(kind, _)| *kind != extensions::PSK) {
            let told = told!("PRE_SHARED_KEY_MUST_BE_LAST", "extensions", 2152);
            return Err(self.fails(alert::ILLEGAL_PARAMETER, told));
        }
        let bad = |line| told!("DECODE_ERROR", "extensions", line);
        let both = Bytes(held).only(|r| Some((r.with2()?, r.with2()?))).filter(|(a, b)| !a.is_done() && !b.is_done());
        let Some((mut names, mut binders)) = both else { return Err(self.fails(alert::DECODE_ERROR, bad(2163))) };
        let mut all = Offered { sessions: vec![], binders: vec![], size: 2 + binders.0.len() };
        while !names.is_done() && !binders.is_done() {
            let mut one = || {
                let name = names.with2().filter(|n| !n.is_done())?;
                let age = names.four()?;
                Some((name.0.to_vec(), age, binders.with1().filter(|b| !b.is_done())?.0.to_vec()))
            };
            let Some((name, age, binder)) = one() else { return Err(self.fails(alert::DECODE_ERROR, bad(2172))) };
            all.sessions.push((name, age));
            all.binders.push(binder);
        }
        if !names.is_done() || !binders.is_done() {
            let told = told!("PSK_IDENTITY_BINDER_COUNT_MISMATCH", "extensions", 2180);
            return Err(self.fails(alert::ILLEGAL_PARAMETER, told));
        }
        Ok(Some(all))
    }

    fn chooses_parameters13(&mut self) -> Result<(), Halt> {
        let (_, hello) = self.its_hello()?;
        self.offered(&hello)?;
        self.link.hs.session_id = hello.session_id.clone();
        let Some(suite) = hello.suites.iter().find(|n| SUITES.contains(n)) else {
            let told = told!("NO_SHARED_CIPHER", "tls13_server", 396);
            return Err(self.fails(alert::HANDSHAKE_FAILURE, told));
        };
        self.link.hs.suite = *suite;
        let passwords = self.link.config.passwords.clone();
        let has_certificate = self.link.config.credential.is_whole();
        if passwords.is_empty() && !has_certificate {
            let told = told!("NO_CERTIFICATE_SET", "tls13_server", 407);
            return Err(self.fails(alert::INTERNAL_ERROR, told));
        }
        self.checks_kinds_of_certificates(&hello, false)?;
        if self.link.answer.is_none() {
            self.link.errors = Errors::default();
        }
        let mut last = Ok(());
        for number in passwords {
            last = self.takes_password(number);
            if last.is_ok() {
                break;
            }
        }
        if !self.by_password() {
            let way = if has_certificate { self.way().map(Some) } else { last.map(|()| None) };
            let way = way.map_err(|told| self.fails(alert::HANDSHAKE_FAILURE, told))?;
            (self.link.hs.way, self.link.hs.shows_certificate) = (way, true);
        }
        self.chooses_protocol(&hello)?;
        self.goes_on_to13(At::Session)
    }

    /// An old session that the client wants to go on with, if that goes.
    fn old_session(&mut self, hello: &Hello) -> Result<Option<Session>, Halt> {
        if hello.extension(extensions::PSK).is_none() {
            return Ok(None);
        }
        if hello.extension(extensions::PSK_MODES).is_none() {
            return Err(self.fails(alert::MISSING_EXTENSION, told!("MISSING_EXTENSION", "tls13_server", 501)));
        }
        let all = self.offered(hello)?.expect("there, as looked at");
        if !self.link.hs.accepts_psk || self.by_password() {
            return Ok(None);
        }
        let session = self.opens_ticket(&all.sessions[0].0, true);
        Ok(session.filter(|s| self.goes_on_with(s) && s.ticket_add.is_some()))
    }

    fn chooses_session(&mut self) -> Result<(), Halt> {
        let (message, hello) = self.its_hello()?;
        let old = self.old_session(&hello)?;
        if let Some(old) = &old {
            self.resumes13(old);
            self.link.hs.shows_certificate = false;
        } else if !self.has_new_session() {
            self.sends_alert(alert::INTERNAL_ERROR);
            return Err(Halt::Fails);
        } else if !self.by_password() {
            self.link.hs.has_request = self.link.config.verifies & VERIFIES != 0;
            self.checks_kinds_of_certificates(&hello, true)?;
        }
        if self.by_password() {
            self.new_session().protocol = self.link.protocol.clone();
            self.begins_secrets(None);
            self.hears(&message);
            self.link.records.skips_early = self.link.hs.offers_early;
            self.answers_password()?;
            self.next_message();
            self.answered_hidden();
            return self.goes_on_to13(At::OwnHello);
        }
        let Some(group) = self.shared_group() else {
            let is_silent = self.link.hs.groups.is_empty();
            let what = if is_silent { alert::MISSING_EXTENSION } else { alert::HANDSHAKE_FAILURE };
            return Err(self.fails(what, told!("NO_SHARED_GROUP", "tls13_server", 674)));
        };
        if group == groups::X25519_KYBER {
            return unknown("the group X25519Kyber768Draft00");
        }
        self.new_session().group = group;
        let share = self.its_share(&hello)?;
        self.new_session().protocol = self.link.protocol.clone();
        if let Some(old) = &old {
            self.checks_binder(&message, &hello, old)?;
        }
        self.begins_secrets(old.as_ref().map(|s| &s.secret[..]));
        self.hears(&message);
        self.link.records.skips_early = self.link.hs.offers_early;
        let Some(share) = share else {
            self.next_message();
            self.answered_hidden();
            let sums = self.sums();
            self.link.hs.said.begins_again(sums);
            self.link.hs.old = old;
            self.asks_again();
            return self.goes_on_to13(At::SecondHello);
        };
        self.answers_share(&share)?;
        self.next_message();
        self.answered_hidden();
        self.goes_on_to13(At::OwnHello)
    }

    /// The client's part for the group that was chosen.
    fn its_share(&mut self, hello: &Hello) -> Result<Option<Vec<u8>>, Halt> {
        let bad = |line| told!("DECODE_ERROR", "extensions", line);
        let Some(held) = hello.extension(extensions::SHARES) else {
            return Err(self.fails(alert::MISSING_EXTENSION, told!("MISSING_KEY_SHARE", "extensions", 2595)));
        };
        let Some(mut all) = Bytes(held).only(|r| r.with2()) else {
            return Err(self.fails(alert::DECODE_ERROR, bad(2603)));
        };
        let (group, mut found) = (self.its_session().group, None);
        while !all.is_done() {
            let one = all.two().and_then(|group| Some((group, all.with2()?))).filter(|(_, key)| !key.is_done());
            let Some((of, key)) = one else { return Err(self.fails(alert::DECODE_ERROR, bad(2617))) };
            if of == group && found.replace(key.0.to_vec()).is_some() {
                let told = told!("DUPLICATE_KEY_SHARE", "extensions", 2623);
                return Err(self.fails(alert::ILLEGAL_PARAMETER, told));
            }
        }
        Ok(found)
    }

    fn checks_binder(&mut self, message: &Message, hello: &Hello, old: &Session) -> Result<(), Halt> {
        let Some(all) = self.offered(hello)? else {
            return Err(self.fails(alert::MISSING_EXTENSION, told!("MISSING_EXTENSION", "extensions", 2194)));
        };
        let Some(at) = all.sessions.iter().position(|(name, _)| *name == old.ticket) else {
            let told = told!("PSK_IDENTITY_NOT_FOUND", "extensions", 2212);
            return Err(self.fails(alert::ILLEGAL_PARAMETER, told));
        };
        self.link.hs.psk_index = Some(at as u16);
        let (body, heard) = (&message.body, &self.link.hs.said.all);
        let made = self.binder(&old.secret, old.sums(), heard, body.len(), &body[..body.len() - all.size]);
        if made != all.binders[at] {
            return Err(self.fails(alert::DECRYPT_ERROR, told!("DIGEST_CHECK_FAILED", "extensions", 2239)));
        }
        Ok(())
    }

    /// For a part of another group.
    fn asks_again(&mut self) {
        let (session, suite) = (self.its_session(), self.link.hs.suite.to_be_bytes());
        let (version, group) = (session.version.to_be_bytes(), session.group.to_be_bytes());
        let beside =
            [said(extensions::VERSIONS, &version), said(extensions::SHARES, &group), self.place_of_sign()].concat();
        let old = TLS_1_2.to_be_bytes();
        let id = with1(&self.link.hs.session_id);
        let mut body = [&old[..], &RETRY, &id, &suite, &[0], &with2(&beside)].concat();
        self.signs_hidden(&mut body, true);
        self.says(SERVER_HELLO, &body);
        self.says_change();
        (self.link.hs.is_second, self.link.hs.flushes) = (true, true);
    }

    fn hears_second_hello(&mut self) -> Result<(), Halt> {
        let message = self.message()?;
        self.is(&message, CLIENT_HELLO)?;
        let (_, hello) = self.its_hello()?;
        self.finds_hidden_again(&message, &hello)?;
        let (message, hello) = self.its_hello()?;
        if let Some(old) = self.link.hs.old.take() {
            self.checks_binder(&message, &hello, &old)?;
        }
        let Some(share) = self.its_share(&hello)? else {
            return Err(self.fails(alert::ILLEGAL_PARAMETER, told!("WRONG_CURVE", "tls13_server", 87)));
        };
        self.answers_share(&share)?;
        self.hears(&message);
        if self.link.records.has_more() {
            let told = told!("EXCESS_HANDSHAKE_DATA", "tls13_server", 990);
            return Err(self.fails(alert::UNEXPECTED_MESSAGE, told));
        }
        self.next_message();
        self.answered_hidden();
        self.goes_on_to13(At::OwnHello)
    }

    fn answers_share(&mut self, other: &[u8]) -> Result<(), Halt> {
        let made = Share::answers(self.its_session().group, other, self.outside.random);
        let (sent, secret) = made.map_err(|told| self.fails(alert::ILLEGAL_PARAMETER, told))?;
        self.link.hs.share_bytes = sent;
        self.next_secret(Some(&secret));
        Ok(())
    }

    fn says_server_hello13(&mut self) -> Result<(), Halt> {
        self.link.server_random = self.outside.random.takes(32);
        let session = self.its_session();
        let group = session.group.to_be_bytes().to_vec();
        let share = said(extensions::SHARES, &[group, with2(&std::mem::take(&mut self.link.hs.share_bytes))].concat());
        let share = self.says_password().unwrap_or(share);
        let version = self.link.version.to_be_bytes();
        let index = self.link.hs.psk_index.map(|n| said(extensions::PSK, &n.to_be_bytes()));
        let beside = [index.unwrap_or_default(), share, said(extensions::VERSIONS, &version)].concat();
        let (old, suite) = (TLS_1_2.to_be_bytes(), self.link.hs.suite.to_be_bytes());
        let id = with1(&self.link.hs.session_id);
        let mut body = [&old[..], &self.link.server_random, &id, &suite, &[0], &with2(&beside)].concat();
        self.signs_hidden(&mut body, false);
        self.says(SERVER_HELLO, &body);
        if !self.link.hs.is_second {
            self.says_change();
        }
        self.has_handshake_secrets();
        self.sets_writes13(self.link.hs.server_secret.clone());
        let offers = self.answers_offers();
        self.says(ENCRYPTED_EXTENSIONS, &offers);
        if self.link.hs.has_request {
            let mut beside = said(extensions::WAYS, &with2(&twos(&TAKEN)));
            if !self.link.config.issuers.is_empty() {
                let names = credentials::names_written(&self.link.config.issuers);
                beside.extend(said(extensions::ISSUERS, &names));
            }
            self.says(CERTIFICATE_REQUEST, &[&[0], &with2(&beside)[..]].concat());
        }
        if self.link.hs.shows_certificate {
            self.says_certificates13();
            return self.goes_on_to13(At::OwnVerify);
        }
        self.goes_on_to13(At::OwnFinished)
    }

    fn hears_client_certificate13(&mut self) -> Result<(), Halt> {
        if self.link.reads_secret != self.link.hs.client_secret {
            self.sets_reads13(self.link.hs.client_secret.clone())?;
        }
        if !self.link.hs.has_request {
            if !self.link.is_reused {
                self.new_session().verified = FINE;
            }
            return self.goes_on_to13(At::Verify);
        }
        let message = self.message()?;
        self.is(&message, CERTIFICATE)?;
        self.hears_certificates13(&message, self.link.config.verifies & MUST_TELL == 0)?;
        self.hears(&message);
        self.next_message();
        self.goes_on_to13(At::Verify)
    }
}
