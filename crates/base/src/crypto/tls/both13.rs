//! What both sides do alike in TLS 1.3: secrets, certificates, and what shows that one has the key.

use super::credentials::{is_sct_list, may_be_used, public_of, SIGNS};
use super::errors::Told;
use super::extensions::{said, EARLY_DATA, FLAGS, SCTS, STATUS};
use super::keys::{expanded, extracted, Way};
use super::link::{CERTIFICATE, CERTIFICATE_VERIFY, FINE, FINISHED};
use super::records::{with1, with2, with3, Bytes, Message, Shut};
use super::{alert, client, told, Halt, Step, TLS_1_3};
use crate::crypto::digests::Kind;

/// Its type, for one that is compressed.
pub const COMPRESSED_CERTIFICATE: u8 = 25;
const MOST_OF_CERTIFICATES: u32 = 100 * 1024;

/// In place of a server's random bytes: that the client has to say its hello again.
pub const RETRY: [u8; 32] = [
    0xcf, 0x21, 0xad, 0x74, 0xe5, 0x9a, 0x61, 0x11, 0xbe, 0x1d, 0x8c, 0x02, 0x1e, 0x65, 0xb8, 0x91, 0xc2, 0xa2, 0x11,
    0x16, 0x7a, 0xbb, 0x8c, 0x5e, 0x07, 0x9e, 0x09, 0xe2, 0xc8, 0xa8, 0x33, 0x9c,
];

impl Step<'_, '_> {
    fn kind13(&self) -> Kind {
        self.sums().expect("TLS 1.3 has one")
    }

    fn way13(&self, secret: &[u8]) -> Way {
        let n = self.link.hs.session.or(self.link.established).expect("a session");
        let session = self.session(n);
        Way::of_secret(session.suite, session.sums(), secret)
    }

    pub fn sets_reads13(&mut self, secret: Vec<u8>) -> Result<(), Halt> {
        let way = self.way13(&secret);
        self.sets_reads(way)?;
        self.link.reads_secret = secret;
        Ok(())
    }

    pub fn sets_writes13(&mut self, secret: Vec<u8>) {
        let way = self.way13(&secret);
        self.sets_writes(way);
        self.link.writes_secret = secret;
    }

    /// The first secret, from one that both had before, if they did.
    pub fn begins_secrets(&mut self, shared: Option<&[u8]>) {
        let kind = self.kind13();
        let nothing = vec![0; kind.size()];
        self.link.hs.secret = extracted(kind, &[], shared.unwrap_or(&nothing));
    }

    /// The next one, with what came of the key exchange.
    pub fn next_secret(&mut self, with: Option<&[u8]>) {
        let kind = self.kind13();
        let nothing = vec![0; kind.size()];
        let salt = expanded(kind, &self.link.hs.secret, "derived", &kind.of(&[]), kind.size());
        self.link.hs.secret = extracted(kind, &salt, with.unwrap_or(&nothing));
    }

    fn secret_of(&self, label: &str) -> Vec<u8> {
        let kind = self.kind13();
        expanded(kind, &self.link.hs.secret, label, &self.link.hs.said.hash(Some(kind)), kind.size())
    }

    pub fn has_handshake_secrets(&mut self) {
        self.link.hs.client_secret = self.secret_of("c hs traffic");
        self.link.hs.server_secret = self.secret_of("s hs traffic");
    }

    pub fn has_data_secrets(&mut self) {
        self.link.hs.client_data = self.secret_of("c ap traffic");
        self.link.hs.server_data = self.secret_of("s ap traffic");
        self.link.exporter = self.secret_of("exp master");
    }

    /// What tickets of this session come from.
    pub fn has_resumption_secret(&mut self) {
        let secret = self.secret_of("res master");
        self.new_session().secret = secret;
    }

    pub fn says_finished13(&mut self) {
        let secret = if self.by_client() { &self.link.hs.client_secret } else { &self.link.hs.server_secret };
        let made = self.finished13(&secret.clone());
        self.says(FINISHED, &made);
    }

    pub fn checks_finished13(&mut self, message: &Message) -> Result<(), Halt> {
        self.is(message, FINISHED)?;
        let secret = if self.by_client() { &self.link.hs.server_secret } else { &self.link.hs.client_secret };
        if message.body != self.finished13(secret) {
            return Err(self.fails(alert::DECRYPT_ERROR, told!("DIGEST_CHECK_FAILED", "tls13_both", 432)));
        }
        Ok(())
    }

    /// Its certificates, or that it has none.
    pub fn says_certificates13(&mut self) {
        let mut all = vec![];
        if self.link.hs.shows_certificate {
            let (hs, credential) = (&self.link.hs, &self.link.config.credential);
            let mut beside = vec![];
            if let Some(scts) = credential.scts.as_ref().filter(|_| hs.wants_scts) {
                beside.extend(said(SCTS, scts));
            }
            if let Some(ocsp) = credential.ocsp.as_ref().filter(|_| hs.wants_ocsp) {
                beside.extend(said(STATUS, &[&[1], &with3(ocsp)[..]].concat()));
            }
            for certificate in &credential.certificates {
                all.extend(with3(certificate));
                all.extend(with2(&std::mem::take(&mut beside)));
            }
        }
        self.says(CERTIFICATE, &[&[0], &with3(&all)[..]].concat());
    }

    pub fn hears_certificates13(&mut self, message: &Message, may_have_none: bool) -> Result<(), Halt> {
        let bad = |line| told!("DECODE_ERROR", "tls13_both", line);
        if message.kind == COMPRESSED_CERTIFICATE {
            let parts = Bytes(&message.body).only(|r| Some((r.two()?, r.takes(3)?, r.with3()?)));
            let Some((_, size, _)) = parts else { return Err(self.fails(alert::DECODE_ERROR, bad(121))) };
            let is_long = u32::from_be_bytes([0, size[0], size[1], size[2]]) > MOST_OF_CERTIFICATES;
            let told = match is_long {
                true => told!("UNCOMPRESSED_CERT_TOO_LARGE", "tls13_both", 127),
                false => told!("UNKNOWN_CERT_COMPRESSION_ALG", "tls13_both", 143),
            };
            return Err(self.fails(alert::ILLEGAL_PARAMETER, told.more()));
        }
        let all = Bytes(&message.body).only(|r| {
            r.with1().filter(Bytes::is_done)?;
            r.with3()
        });
        let Some(mut all) = all else { return Err(self.fails(alert::DECODE_ERROR, bad(180))) };
        let (mut certificates, mut key) = (vec![], None);
        while !all.is_done() {
            let one = all.with3().and_then(|one| Some((one, all.with2()?))).filter(|(one, _)| !one.is_done());
            let Some((certificate, beside)) = one else {
                return Err(self.fails(alert::DECODE_ERROR, told!("CERT_LENGTH_MISMATCH", "tls13_both", 201)));
            };
            let is_first = certificates.is_empty();
            if is_first {
                match public_of(certificate.0, &mut self.link.errors) {
                    Ok(found) => key = Some(found),
                    Err(told) => {
                        self.adds(told);
                        return Err(self.fails(alert::DECODE_ERROR, bad(226)));
                    }
                }
                may_be_used(certificate.0, SIGNS).map_err(|told| self.fails(alert::ILLEGAL_PARAMETER, told))?;
            }
            certificates.push(certificate.0.to_vec());
            let (wants_ocsp, wants_scts) = (self.link.config.wants_ocsp, self.link.config.wants_scts);
            let kinds = [(STATUS, self.by_client() && wants_ocsp), (SCTS, self.by_client() && wants_scts)];
            let [status, scts] = self.picks(beside.0, kinds, false)?;
            if let Some(status) = status {
                let Some(found) = client::status_of(&status) else {
                    return Err(self.fails(alert::DECODE_ERROR, bad(287)));
                };
                if is_first {
                    self.new_session().ocsp = Some(found);
                }
            }
            if let Some(scts) = scts {
                if !is_sct_list(&scts) {
                    let told = told!("ERROR_PARSING_EXTENSION", "tls13_both", 304);
                    return Err(self.fails(alert::DECODE_ERROR, told));
                }
                if is_first {
                    self.new_session().scts = Some(scts);
                }
            }
        }
        if certificates.is_empty() {
            if !may_have_none {
                let told = told!("PEER_DID_NOT_RETURN_A_CERTIFICATE", "tls13_both", 348);
                return Err(self.fails(alert::CERTIFICATE_REQUIRED, told));
            }
            self.new_session().verified = FINE;
            return Ok(());
        }
        self.link.hs.peer = key;
        self.new_session().certificates = certificates;
        Ok(())
    }

    /// What a side signs to show that the certificate is its own.
    fn signed_text(&self, by_client: bool) -> Vec<u8> {
        let who = if by_client { "client" } else { "server" };
        let hash = self.link.hs.said.hash(self.sums());
        [&[0x20; 64], format!("TLS 1.3, {who} CertificateVerify").as_bytes(), &[0], &hash].concat()
    }

    pub fn says_verify13(&mut self) -> Result<(), Halt> {
        let text = self.signed_text(self.by_client());
        let signed = self.signs(&text)?;
        let way = self.link.hs.way.expect("a way").to_be_bytes();
        self.says(CERTIFICATE_VERIFY, &[&way[..], &with2(&signed)].concat());
        Ok(())
    }

    /// First who uses this is asked about the certificates, once there is a message after them.
    pub fn hears_verify13(&mut self) -> Result<(), Halt> {
        let message = self.message()?;
        self.verifies_peer()?;
        self.is(&message, CERTIFICATE_VERIFY)?;
        let Some((way, signature)) = Bytes(&message.body).only(|r| Some((r.two()?, r.with2()?))) else {
            return Err(self.fails(alert::DECODE_ERROR, told!("DECODE_ERROR", "tls13_both", 378)));
        };
        self.takes_way(way)?;
        self.new_session().signed_by = way;
        let text = self.signed_text(!self.by_client());
        if !self.has_signed(way, &text, signature.0) {
            return Err(self.fails(alert::DECRYPT_ERROR, told!("BAD_SIGNATURE", "tls13_both", 401)));
        }
        self.hears(&message);
        self.next_message();
        Ok(())
    }

    /// A client gets a ticket for another connection.
    pub fn hears_ticket13(&mut self, message: &Message) -> Result<(), Halt> {
        if self.link.records.write_shut != Shut::Open {
            return Ok(());
        }
        let established = self.link.established.expect("a session");
        let mut session = self.session(established).without_ticket();
        session.counts_from(self.outside.now);
        let parts = Bytes(&message.body)
            .only(|r| Some((r.four()?, r.four()?, r.with1()?, r.with2().filter(|t| !t.is_done())?, r.with2()?)));
        let Some((timeout, add, nonce, ticket, beside)) = parts else {
            return Err(self.fails(alert::DECODE_ERROR, told!("DECODE_ERROR", "tls13_client", 1263)));
        };
        session.timeout = session.timeout.min(timeout);
        session.secret = expanded(session.sums(), &session.secret, "resumption", nonce.0, session.sums().size());
        let [early, flags] = self.picks(beside.0, [(EARLY_DATA, true), (FLAGS, true)], true)?;
        if let Some(early) = early {
            let Some(most) = Bytes(&early).only(|r| r.four()) else {
                return Err(self.fails(alert::DECODE_ERROR, told!("DECODE_ERROR", "tls13_client", 1291)));
            };
            session.early_data = most;
        }
        if let Some(flags) = flags {
            let Some(held) = Bytes(&flags).only(|r| r.with1()).filter(|h| !h.is_done()) else {
                return Err(self.fails(alert::DECODE_ERROR, told!("DECODE_ERROR", "extensions", 404)));
            };
            if held.0.last() == Some(&0) {
                return Err(self.fails(alert::ILLEGAL_PARAMETER, told!("DECODE_ERROR", "extensions", 411)));
            }
            session.is_across_names = held.0.get(ACROSS_NAMES / 8).is_some_and(|b| b >> (ACROSS_NAMES % 8) & 1 != 0);
        }
        session.id = Kind::Sha256.of(ticket.0);
        (session.ticket, session.ticket_add, session.is_only_once) = (ticket.0.to_vec(), Some(add), false);
        self.tells_fresh(session);
        Ok(())
    }

    /// What a server gives out for the next connections, once this one is agreed on.
    pub fn says_tickets13(&mut self) {
        const TICKETS: u8 = 2;
        if !self.link.hs.accepts_psk || self.link.options & super::options::NO_TICKET != 0 {
            return;
        }
        let now = self.outside.now;
        self.new_session().counts_from(now);
        for n in 0..TICKETS {
            let mut session = self.its_session().without_ticket();
            let add = self.outside.random.takes(4).try_into().expect("4");
            // As the machine has it in memory, the lowest byte first.
            let add = u32::from_le_bytes(add);
            (session.ticket_add, session.is_only_once) = (Some(add), false);
            let kind = session.sums();
            session.secret = expanded(kind, &session.secret, "resumption", &[n], kind.size());
            let ticket = self.seals_ticket(&session);
            if ticket.is_empty() {
                continue;
            }
            let body = [
                &session.timeout.to_be_bytes()[..],
                &add.to_be_bytes(),
                &with1(&[n]),
                &with2(&ticket),
                &with2(&said(NO_MEANING, &[])),
            ];
            self.says(super::link::NEW_SESSION_TICKET, &body.concat());
        }
    }

    pub fn seals_ticket(&mut self, session: &super::Session) -> Vec<u8> {
        let now = self.outside.now;
        let context = &mut self.tls.contexts.get_mut(&self.link.context).expect("its context").of;
        context.ticket_keys.seals(session, now, self.outside.random)
    }

    /// The session in a ticket, if it is one of its own.
    pub fn opens_ticket(&mut self, ticket: &[u8], keeps: bool) -> Option<super::Session> {
        if self.link.options & super::options::NO_TICKET != 0 {
            return None;
        }
        let now = self.outside.now;
        let context = &mut self.tls.contexts.get_mut(&self.link.context).expect("its context").of;
        let mut session = context.ticket_keys.opens(ticket, now, self.outside.random)?;
        if keeps {
            session.ticket = ticket.to_vec();
        }
        session.id = Kind::Sha256.of(ticket);
        Some(session)
    }

    /// Whether an old one goes with what was agreed on now.
    pub fn goes_on_with(&self, session: &super::Session) -> bool {
        session.context == self.link.config.session_context
            && session.is_server == self.link.is_server()
            && session.is_in_time(self.outside.now)
            && session.version == self.link.version
            && session.suite == self.link.hs.suite
            && session.sha256.is_none()
            && !session.is_quic
    }

    /// The same one goes on, with a new ending.
    pub fn resumes13(&mut self, session: &super::Session) {
        let mut session = session.only_who();
        session.goes_on(self.outside.now, super::link::PSK_TIMEOUT);
        session.suite = self.link.hs.suite;
        debug_assert_eq!(session.version, TLS_1_3);
        self.link.is_reused = true;
        self.link.hs.session = Some(self.adds_session(session));
    }
}

/// The flag that says so, by its place.
const ACROSS_NAMES: usize = 8;
/// One that a client has to let pass.
const NO_MEANING: u16 = 0x0a0a;

/// Of an extension's parser, whose reason the caller tells.
pub fn group_and_share(held: &[u8]) -> Option<(u16, Vec<u8>)> {
    Bytes(held).only(|r| Some((r.two()?, r.with2()?.0.to_vec())))
}

pub fn wrong_hello(line: u32) -> Told {
    told!("DECODE_ERROR", "tls13_client", line)
}
