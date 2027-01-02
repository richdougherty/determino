//! What goes over the wire: records, alerts, and how messages of a handshake are gathered from them and put into them.

use super::errors::{Errors, Told};
use super::{alert, fits, options, told, unknown, Halt, Step, PAIR_SIZE, TLS_1, TLS_1_1, TLS_1_2, TLS_1_3};
use serde::{Deserialize, Serialize};

pub const CHANGE: u8 = 20;
const ALERT: u8 = 21;
pub const HANDSHAKE: u8 = 22;
pub const DATA: u8 = 23;

const HEAD: usize = 5;
/// The most text in a record, and the most of one that is enciphered.
pub const MOST: usize = 16384;
const MOST_ENCIPHERED: usize = MOST + 256 + 64;
const MOST_EMPTY: u32 = 32;
const MOST_WARNINGS: u32 = 4;
const MOST_SKIPPED: usize = 16384;
/// A chain of certificates may be longer than any other message.
const MOST_OF_CERTIFICATES: usize = 1024 * 100;

/// Bytes read one after another, by TLS's rules for sizes.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Bytes<'a>(pub &'a [u8]);

impl<'a> Bytes<'a> {
    pub fn is_done(&self) -> bool {
        self.0.is_empty()
    }

    pub fn takes(&mut self, size: usize) -> Option<&'a [u8]> {
        let (taken, rest) = self.0.split_at_checked(size)?;
        self.0 = rest;
        Some(taken)
    }

    fn number(&mut self, size: usize) -> Option<u32> {
        Some(self.takes(size)?.iter().fold(0, |n, b| n << 8 | *b as u32))
    }

    pub fn one(&mut self) -> Option<u8> {
        self.number(1).map(|n| n as u8)
    }

    pub fn two(&mut self) -> Option<u16> {
        self.number(2).map(|n| n as u16)
    }

    pub fn four(&mut self) -> Option<u32> {
        self.number(4)
    }

    /// With the size in front, in one, two or three bytes.
    pub fn with1(&mut self) -> Option<Bytes<'a>> {
        self.with(1)
    }

    pub fn with2(&mut self) -> Option<Bytes<'a>> {
        self.with(2)
    }

    pub fn with3(&mut self) -> Option<Bytes<'a>> {
        self.with(3)
    }

    fn with(&mut self, size: usize) -> Option<Bytes<'a>> {
        let mut after = *self;
        let size = after.number(size)?;
        let held = after.takes(size as usize)?;
        *self = after;
        Some(Bytes(held))
    }

    /// Nothing but it.
    pub fn only<T>(mut self, reads: impl FnOnce(&mut Self) -> Option<T>) -> Option<T> {
        reads(&mut self).filter(|_| self.is_done())
    }

    pub fn twos(self) -> Option<Vec<u16>> {
        let two = |b: &[u8]| u16::from_be_bytes([b[0], b[1]]);
        (self.0.len().is_multiple_of(2)).then(|| self.0.chunks(2).map(two).collect())
    }
}

fn with(size: usize, held: &[u8]) -> Vec<u8> {
    [&(held.len() as u32).to_be_bytes()[4 - size..], held].concat()
}

pub fn with1(held: &[u8]) -> Vec<u8> {
    with(1, held)
}

pub fn with2(held: &[u8]) -> Vec<u8> {
    with(2, held)
}

pub fn with3(held: &[u8]) -> Vec<u8> {
    with(3, held)
}

pub fn twos(all: &[u16]) -> Vec<u8> {
    all.iter().flat_map(|n| n.to_be_bytes()).collect()
}

/// Whether one way of a connection still goes.
#[derive(Clone, Copy, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Shut {
    #[default]
    Open,
    /// As it should be closed.
    Closed,
    Broken,
}

/// What a call came to a stop for.
#[derive(Clone, Copy, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Wants {
    #[default]
    Nothing,
    Read,
    Write,
    /// Nothing more comes: the other side has closed.
    Closed,
}

#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Records {
    /// What was read from the wire.
    input: Vec<u8>,
    /// What is to be written before anything else.
    output: Vec<u8>,
    /// Records of a handshake, and its messages that aren't in one yet.
    flight: Vec<u8>,
    messages: Vec<u8>,
    /// What the other sent of a handshake.
    pub(super) heard: Vec<u8>,
    /// Whether somebody has looked at the first message of it.
    is_seen: bool,
    /// Whether it came as SSL 2 has it, and whether that was looked for.
    is_v2: bool,
    is_v2_done: bool,
    pub(super) reads: Option<super::keys::Way>,
    pub(super) writes: Option<super::keys::Way>,
    pub read_shut: Shut,
    pub write_shut: Shut,
    /// Why nothing can be read any more.
    read_error: Errors,
    /// What is in the output but wasn't told: how much of a text, and the kind.
    unsaid: Option<(usize, u8)>,
    written: usize,
    /// One that isn't sent yet.
    alert: Option<[u8; 2]>,
    empty: u32,
    warnings: u32,
    pub(super) skips_early: bool,
    skipped: usize,
}

/// A message of a handshake.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Message {
    pub kind: u8,
    pub body: Vec<u8>,
    pub all: Vec<u8>,
    is_v2: bool,
}

impl Message {
    pub fn of(kind: u8, body: Vec<u8>) -> Message {
        Message { kind, all: [&[kind], &with3(&body)[..]].concat(), body, is_v2: false }
    }
}

/// What a record is looked at for.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum For {
    Handshake,
    Change,
    Data,
}

enum Opened {
    Held(u8, Vec<u8>),
    Nothing,
    /// So many bytes have to be there.
    Needs(usize),
    Closed,
    /// The alert to send, if any.
    Wrong(u8),
}

impl Records {
    /// How long the first message is, if it is whole; else how much there has to be.
    fn first(&self) -> Result<usize, usize> {
        let mut r = Bytes(&self.heard);
        let size = r.takes(4).ok_or(4usize)?;
        let size = 4 + u32::from_be_bytes([0, size[1], size[2], size[3]]) as usize;
        if self.heard.len() >= size {
            Ok(size)
        } else {
            Err(size)
        }
    }

    /// Whether more came of a handshake than what was looked at.
    pub fn has_more(&self) -> bool {
        let seen = if self.is_seen { self.first().unwrap_or(0) } else { 0 };
        self.heard.len() > seen
    }
}

impl Step<'_, '_> {
    pub fn adds(&mut self, told: Told) {
        self.link.errors.adds(told);
    }

    /// What is wrong, told to who uses it and to the other side.
    pub fn fails(&mut self, alert: u8, told: Told) -> Halt {
        self.sends_alert(alert);
        self.adds(told);
        Halt::Fails
    }

    /// The same, when the other side isn't told.
    pub fn stops(&mut self, told: Told) -> Halt {
        self.adds(told);
        Halt::Fails
    }

    fn wrong(&mut self, alert: u8, told: Told) -> Opened {
        self.adds(told);
        Opened::Wrong(alert)
    }

    /// The version that records have: 1.0 as long as there is none.
    fn wire_version(&self) -> u16 {
        match self.link.version {
            0 => TLS_1,
            v => v.min(TLS_1_2),
        }
    }

    fn most_of_message(&self) -> usize {
        let is_chain = !self.link.is_server() || self.link.config.verifies != 0;
        match () {
            _ if self.link.in_init && is_chain => MOST_OF_CERTIFICATES,
            _ if self.link.in_init => MOST,
            _ if self.link.version < TLS_1_3 => 0,
            _ if self.link.is_server() => 1,
            _ => MOST_OF_CERTIFICATES,
        }
    }

    /// How much of the input is done with, and what it was.
    fn opens_record(&mut self) -> (usize, Opened) {
        let most = self.most_of_message();
        let (r, version) = (&self.link.records, self.link.version);
        if r.read_shut == Shut::Closed {
            return (0, Opened::Closed);
        }
        match r.first() {
            Ok(_) => return (0, self.wrong(alert::INTERNAL_ERROR, told!("internal error", "s3_both", 427))),
            Err(needs) if needs > 4 + most => {
                return (0, self.wrong(alert::ILLEGAL_PARAMETER, told!("EXCESSIVE_MESSAGE_SIZE", "s3_both", 434)));
            }
            _ => {}
        }
        let Some(head) = r.input.get(..HEAD).map(<[u8]>::to_vec) else { return (0, Opened::Needs(HEAD)) };
        let (mut kind, wire) = (head[0], u16::from_be_bytes([head[1], head[2]]));
        let is_right = if r.reads.is_none() { head[1] == 3 } else { wire == self.wire_version() };
        if !is_right {
            return (0, self.wrong(alert::PROTOCOL_VERSION, told!("WRONG_VERSION_NUMBER", "tls_record", 127)));
        }
        let size = u16::from_be_bytes([head[3], head[4]]) as usize;
        if size > MOST_ENCIPHERED {
            return (0, self.wrong(alert::RECORD_OVERFLOW, told!("ENCRYPTED_LENGTH_TOO_LONG", "tls_record", 134)));
        }
        let all = HEAD + size;
        let Some(body) = r.input.get(HEAD..all).map(<[u8]>::to_vec) else { return (0, Opened::Needs(all)) };
        let (in_init, is_new) = (self.link.in_init, version >= TLS_1_3);
        let r = &mut self.link.records;
        if is_new && in_init && kind == CHANGE && body == [1] {
            r.empty += 1;
            if r.empty > MOST_EMPTY {
                let told = told!("TOO_MANY_EMPTY_FRAGMENTS", "tls_record", 159);
                return (all, self.wrong(alert::UNEXPECTED_MESSAGE, told));
            }
            return (all, Opened::Nothing);
        }
        if r.skips_early && r.reads.is_none() && kind == DATA {
            return (all, self.skips(all));
        }
        let has_way = r.reads.is_some();
        let mut text = match r.reads.as_mut().map_or(Ok(body.clone()), |w| w.opens(&head, &body)) {
            Ok(text) => text,
            Err(_) if r.skips_early => return (all, self.skips(all)),
            Err(told) => {
                self.adds(told);
                let told = told!("DECRYPTION_FAILED_OR_BAD_RECORD_MAC", "tls_record", 190);
                return (all, self.wrong(alert::BAD_RECORD_MAC, told));
            }
        };
        r.skips_early = false;
        let is_padded = has_way && is_new;
        if text.len() > MOST + is_padded as usize {
            return (all, self.wrong(alert::RECORD_OVERFLOW, told!("DATA_LENGTH_TOO_LONG", "tls_record", 207)));
        }
        if is_padded {
            if kind != DATA {
                let told = told!("INVALID_OUTER_RECORD_TYPE", "tls_record", 215);
                return (all, self.wrong(alert::DECODE_ERROR, told));
            }
            let Some(at) = text.iter().rposition(|b| *b != 0) else {
                let told = told!("DECRYPTION_FAILED_OR_BAD_RECORD_MAC", "tls_record", 222);
                return (all, self.wrong(alert::DECRYPT_ERROR, told));
            };
            kind = text[at];
            text.truncate(at);
        }
        let r = &mut self.link.records;
        if text.is_empty() {
            r.empty += 1;
            if r.empty > MOST_EMPTY {
                let told = told!("TOO_MANY_EMPTY_FRAGMENTS", "tls_record", 235);
                return (all, self.wrong(alert::UNEXPECTED_MESSAGE, told));
            }
        }
        if kind == ALERT {
            return (all, self.is_told(&text));
        }
        if kind != HANDSHAKE && r.has_more() {
            return (all, self.wrong(alert::UNEXPECTED_MESSAGE, told!("UNEXPECTED_RECORD", "tls_record", 250)));
        }
        if !text.is_empty() {
            (r.empty, r.warnings) = (0, 0);
        }
        (all, Opened::Held(kind, text))
    }

    /// What was sent early and can't be read.
    fn skips(&mut self, size: usize) -> Opened {
        self.link.records.skipped += size;
        if self.link.records.skipped > MOST_SKIPPED {
            return self.wrong(alert::UNEXPECTED_MESSAGE, told!("TOO_MUCH_SKIPPED_EARLY_DATA", "tls_record", 70));
        }
        Opened::Nothing
    }

    /// An alert of the other side's.
    fn is_told(&mut self, text: &[u8]) -> Opened {
        let &[level, what] = text else {
            return self.wrong(alert::DECODE_ERROR, told!("BAD_ALERT", "tls_record", 450));
        };
        match level {
            1 if what == 0 => {
                self.link.records.read_shut = Shut::Closed;
                Opened::Closed
            }
            1 if self.link.version >= TLS_1_3 && what != alert::USER_CANCELLED => {
                self.wrong(alert::DECODE_ERROR, told!("BAD_ALERT", "tls_record", 477))
            }
            1 => {
                self.link.records.warnings += 1;
                if self.link.records.warnings > MOST_WARNINGS {
                    let told = told!("TOO_MANY_WARNING_ALERTS", "tls_record", 484);
                    return self.wrong(alert::UNEXPECTED_MESSAGE, told);
                }
                Opened::Nothing
            }
            2 => self.wrong(0, Told::of_alert(what, 491)),
            _ => self.wrong(alert::ILLEGAL_PARAMETER, told!("UNKNOWN_ALERT_TYPE", "tls_record", 498)),
        }
    }

    fn opens(&mut self, what: For) -> (usize, Opened) {
        if what == For::Handshake && self.link.is_server() && !self.link.records.is_v2_done {
            let input = &self.link.records.input;
            if input.len() < HEAD {
                return (0, Opened::Needs(HEAD));
            }
            let begins = |with: &str| input.starts_with(with.as_bytes());
            if ["GET ", "POST ", "HEAD ", "PUT "].into_iter().any(begins) {
                return (0, self.wrong(0, told!("HTTP_REQUEST", "s3_both", 485)));
            }
            if begins("CONNE") {
                return (0, self.wrong(0, told!("HTTPS_PROXY_REQUEST", "s3_both", 490)));
            }
            if input[0] & 0x80 != 0 && input[2..4] == [1, 3] {
                return self.opens_v2();
            }
            self.link.records.is_v2_done = true;
        }
        let (used, opened) = self.opens_record();
        let Opened::Held(kind, text) = opened else { return (used, opened) };
        let old_server = self.link.is_server() && self.link.version < TLS_1_3;
        let unexpected = alert::UNEXPECTED_MESSAGE;
        let opened = match (what, kind) {
            (For::Handshake, HANDSHAKE) => {
                self.link.records.heard.extend(&text);
                Opened::Held(kind, vec![])
            }
            (For::Handshake, _) => self.wrong(unexpected, told!("UNEXPECTED_RECORD", "s3_both", 518)),
            (For::Change, CHANGE) if text == [1] => Opened::Held(kind, vec![]),
            (For::Change, CHANGE) => {
                self.wrong(alert::ILLEGAL_PARAMETER, told!("BAD_CHANGE_CIPHER_SPEC", "s3_pkt", 310))
            }
            (For::Change, _) => self.wrong(unexpected, told!("UNEXPECTED_RECORD", "s3_pkt", 304)),
            (For::Data, HANDSHAKE) if old_server => {
                self.wrong(alert::NO_RENEGOTIATION, told!("NO_RENEGOTIATION", "s3_pkt", 256))
            }
            (For::Data, HANDSHAKE) => {
                self.link.records.heard.extend(&text);
                Opened::Nothing
            }
            (For::Data, DATA) if text.is_empty() => Opened::Nothing,
            (For::Data, DATA) => Opened::Held(kind, text),
            (For::Data, _) => self.wrong(unexpected, told!("UNEXPECTED_RECORD", "s3_pkt", 269)),
        };
        (used, opened)
    }

    /// A hello as SSL 2 has it, made into one of today's.
    fn opens_v2(&mut self) -> (usize, Opened) {
        let input = &self.link.records.input;
        let size = (input[0] as usize & 0x7f) << 8 | input[1] as usize;
        if size > 4096 {
            return (0, self.wrong(0, told!("RECORD_TOO_LARGE", "s3_both", 266)));
        } else if size < 3 {
            return (0, self.wrong(0, told!("RECORD_LENGTH_MISMATCH", "s3_both", 273)));
        }
        let Some(all) = input.get(2..2 + size).map(<[u8]>::to_vec) else { return (0, Opened::Needs(2 + size)) };
        self.link.hs.said.all.extend(&all);
        let reads = |r: &mut Bytes| {
            r.one()?;
            let version = r.two()?;
            let sizes = [r.two()?, r.two()?, r.two()?];
            let suites = r.takes(sizes[0] as usize)?.to_vec();
            r.takes(sizes[1] as usize)?;
            Some((version, suites, r.takes(sizes[2] as usize)?.to_vec()))
        };
        let Some((version, suites, challenge)) = Bytes(&all).only(reads) else {
            return (0, self.wrong(0, told!("DECODE_ERROR", "s3_both", 306)));
        };
        if suites.len() % 3 != 0 {
            return (0, self.wrong(0, told!("DECODE_ERROR", "s3_both", 353)));
        }
        let random = [vec![0; 32 - challenge.len().min(32)], challenge[..challenge.len().min(32)].to_vec()].concat();
        let suites: Vec<u8> = suites.chunks(3).filter(|s| s[0] == 0).flat_map(|s| [s[1], s[2]]).collect();
        let body = [&version.to_be_bytes()[..], &random, &[0], &with2(&suites), &[1, 0]].concat();
        let r = &mut self.link.records;
        r.heard = [vec![super::link::CLIENT_HELLO], with3(&body)].concat();
        (r.is_v2, r.is_v2_done) = (true, true);
        (2 + size, Opened::Held(HANDSHAKE, vec![]))
    }

    /// Reads until there is one of these, and what it holds.
    pub fn takes_in(&mut self, what: For) -> Result<Vec<u8>, Halt> {
        loop {
            let is_broken = self.link.records.read_shut == Shut::Broken;
            let (used, opened) = if is_broken {
                self.link.errors = self.link.records.read_error.clone();
                (0, Opened::Wrong(0))
            } else {
                let (used, opened) = self.opens(what);
                if let Opened::Wrong(_) = opened {
                    self.breaks();
                }
                (used, opened)
            };
            self.link.records.input.drain(..used);
            match opened {
                Opened::Held(_, text) => return Ok(text),
                // A message may have come that is looked at first.
                Opened::Nothing if what == For::Data => return Ok(vec![]),
                Opened::Nothing => {}
                Opened::Needs(size) => self.reads_to(size)?,
                Opened::Closed => {
                    self.link.wants = Wants::Closed;
                    return Err(Halt::Gives(0));
                }
                Opened::Wrong(alert) => {
                    if alert != 0 {
                        self.sends_alert(alert);
                    }
                    return Err(Halt::Gives(-1));
                }
            }
        }
    }

    /// Nothing can be read from now on, for these reasons.
    pub fn breaks(&mut self) {
        self.link.records.read_shut = Shut::Broken;
        self.link.records.read_error = self.link.errors.clone();
    }

    /// Whether reading has failed before: then the same reasons are told again.
    pub fn is_broken(&mut self) -> bool {
        let is_it = self.link.records.read_shut == Shut::Broken;
        if is_it {
            self.link.errors = self.link.records.read_error.clone();
        }
        is_it
    }

    fn reads_to(&mut self, size: usize) -> Result<(), Halt> {
        let Some(number) = self.link.wire else {
            self.adds(told!("BIO_NOT_SET", "ssl_buffer", 185));
            return Err(Halt::Gives(-1));
        };
        let Some(wire) = self.tls.wires.get_mut(&number) else {
            return unknown("TLS over a buffer that is freed");
        };
        let input = &mut self.link.records.input;
        let more = (size - input.len()).min(wire.comes.len());
        input.extend(wire.comes.drain(..more));
        if input.len() < size {
            self.link.wants = Wants::Read;
            return Err(Halt::Gives(-1));
        }
        Ok(())
    }

    /// The first message of a handshake, once it is whole. It stays the first until it is done with.
    pub fn message(&mut self) -> Result<Message, Halt> {
        loop {
            let r = &mut self.link.records;
            if let Ok(size) = r.first() {
                r.is_seen = true;
                let all = r.heard[..size].to_vec();
                return Ok(Message { kind: all[0], body: all[4..].to_vec(), all, is_v2: r.is_v2 });
            }
            let heard = self.takes_in(For::Handshake);
            self.looks_at_refusal(&heard);
            heard?;
        }
    }

    /// A message that is there already.
    pub fn message_there(&mut self) -> Option<Message> {
        self.link.records.first().ok()?;
        self.message().ok()
    }

    /// A refusal in place of the server's first answer gets a reason of its own besides.
    fn looks_at_refusal(&mut self, heard: &Result<Vec<u8>, Halt>) {
        let is_first = self.link.errors.0.first().is_some_and(|e| e.reason == "SSLV3_ALERT_HANDSHAKE_FAILURE");
        if *heard == Err(Halt::Gives(-1)) && self.link.hs.awaits_server && is_first {
            self.adds(told!("HANDSHAKE_FAILURE_ON_CLIENT_HELLO", "handshake", 591));
        }
    }

    pub fn next_message(&mut self) {
        let r = &mut self.link.records;
        let size = r.first().expect("one that was looked at");
        r.heard.drain(..size);
        (r.is_v2, r.is_seen) = (false, false);
    }

    /// Takes it into what the sums are of.
    pub fn hears(&mut self, message: &Message) {
        if !message.is_v2 {
            self.link.hs.said.all.extend(&message.all);
        }
    }

    /// The rest of what was read belongs to another key.
    pub fn sets_reads(&mut self, way: super::keys::Way) -> Result<(), Halt> {
        if self.link.records.has_more() {
            return Err(self.fails(alert::UNEXPECTED_MESSAGE, told!("EXCESS_HANDSHAKE_DATA", "tls_method", 48)));
        }
        self.link.records.reads = Some(way);
        Ok(())
    }

    pub fn sets_writes(&mut self, way: super::keys::Way) {
        self.gathers();
        self.link.records.writes = Some(way);
    }

    fn splits(&self) -> bool {
        let is_old = self.link.version < TLS_1_1 && self.link.mode & options::SPLITS_RECORDS != 0;
        self.link.records.writes.as_ref().is_some_and(|w| is_old && super::suites::Suite::known(w.suite).mac.is_some())
    }

    /// How much longer than its text a record may be.
    pub fn most_more(&self) -> usize {
        let more = HEAD + self.link.records.writes.as_ref().map_or(0, |w| w.most_more());
        more * (1 + self.splits() as usize)
    }

    fn seals(&mut self, kind: u8, text: &[u8]) -> Vec<u8> {
        let (wire, splits) = (self.wire_version(), self.splits());
        let Some(way) = &mut self.link.records.writes else {
            return [&[kind][..], &wire.to_be_bytes(), &with2(text)].concat();
        };
        if kind == DATA && text.len() > 1 && splits {
            let first = way.seals(kind, wire, &text[..1], self.outside.random);
            return [first, way.seals(kind, wire, &text[1..], self.outside.random)].concat();
        }
        way.seals(kind, wire, text, self.outside.random)
    }

    /// Puts the messages that wait into a record.
    fn gathers(&mut self) {
        let waits = std::mem::take(&mut self.link.records.messages);
        if !waits.is_empty() {
            let record = self.seals(HANDSHAKE, &waits);
            self.link.records.flight.extend(record);
        }
    }

    /// Says a message of a handshake. It goes with the next flush, or the next text.
    pub fn says(&mut self, kind: u8, body: &[u8]) {
        self.says_all(&Message::of(kind, body.to_vec()).all);
    }

    pub fn says_all(&mut self, all: &[u8]) {
        if self.link.records.writes.is_none() {
            for part in all.chunks(MOST) {
                let record = self.seals(HANDSHAKE, part);
                self.link.records.flight.extend(record);
            }
        } else {
            let mut rest = all;
            while !rest.is_empty() {
                if self.link.records.messages.len() >= MOST {
                    self.gathers();
                }
                let waits = &mut self.link.records.messages;
                let size = rest.len().min(MOST - waits.len());
                waits.extend(&rest[..size]);
                rest = &rest[size..];
            }
        }
        if self.link.in_init {
            self.link.hs.said.all.extend(all);
        }
    }

    pub fn says_change(&mut self) {
        self.gathers();
        let record = self.seals(CHANGE, &[1]);
        self.link.records.flight.extend(record);
    }

    /// As much as goes, from the front.
    fn puts(&mut self, which: fn(&mut Records) -> &mut Vec<u8>) -> Result<(), Halt> {
        let all = which(&mut self.link.records);
        let Some(wire) = self.link.wire.and_then(|n| self.tls.wires.get_mut(&n)) else {
            return unknown("TLS over a buffer that is freed");
        };
        let went = fits(&mut wire.goes, all);
        all.drain(..went);
        if all.is_empty() {
            return Ok(());
        }
        self.link.wants = Wants::Write;
        Err(Halt::Gives(-1))
    }

    fn empties_output(&mut self, line: u32, file: &str) -> Result<(), Halt> {
        if self.link.wire.is_none() {
            self.adds(told!("BIO_NOT_SET", file, line));
            return Err(Halt::Gives(-1));
        }
        self.puts(|r| &mut r.output)
    }

    pub fn flush(&mut self) -> Result<(), Halt> {
        self.gathers();
        if self.link.records.flight.is_empty() {
            return Ok(());
        }
        if self.link.records.write_shut != Shut::Open {
            self.adds(told!("PROTOCOL_IS_SHUTDOWN", "s3_both", 209));
            return Err(Halt::Gives(-1));
        }
        if !self.link.records.output.is_empty() {
            self.empties_output(293, "ssl_buffer")?;
        }
        if self.link.wire.is_none() {
            return self.empties_output(229, "s3_both");
        }
        self.puts(|r| &mut r.flight)
    }

    /// Up to a record's text, with what waits of a handshake in front; gives how much of it went.
    fn writes(&mut self, kind: u8, text: &[u8]) -> Result<usize, Halt> {
        if self.link.records.unsaid.is_some_and(|(size, was)| size > text.len() || was != kind) {
            self.adds(told!("BAD_WRITE_RETRY", "s3_pkt", 138));
            return Err(Halt::Gives(-1));
        }
        self.empties_output(293, "ssl_buffer")?;
        if let Some((size, _)) = self.link.records.unsaid.take() {
            return Ok(size);
        }
        self.gathers();
        let mut all = std::mem::take(&mut self.link.records.flight);
        if !text.is_empty() {
            all.extend(self.seals(kind, text));
        }
        if all.is_empty() {
            return Ok(0);
        }
        self.link.records.output = all;
        self.link.updates_key = false;
        let went = self.empties_output(293, "ssl_buffer");
        if went.is_err() && !text.is_empty() {
            self.link.records.unsaid = Some((text.len(), kind));
        }
        went.map(|()| text.len())
    }

    /// Text of the program's. What went of it before, and wasn't told, is skipped.
    pub fn writes_text(&mut self, text: &[u8]) -> Result<usize, Halt> {
        if self.link.records.write_shut != Shut::Open {
            self.adds(told!("PROTOCOL_IS_SHUTDOWN", "s3_pkt", 46));
            return Err(Halt::Gives(-1));
        }
        let mut went = self.link.records.written;
        if text.len() < went {
            self.adds(told!("BAD_LENGTH", "s3_pkt", 58));
            return Err(Halt::Gives(-1));
        }
        loop {
            let size = (text.len() - went).min(MOST);
            match self.writes(DATA, &text[went..went + size]) {
                Ok(more) => went += more,
                Err(halt) => {
                    self.link.records.written = went;
                    return Err(halt);
                }
            }
            if went == text.len() || self.link.mode & options::PARTIAL_WRITE != 0 {
                self.link.records.written = 0;
                return Ok(went);
            }
        }
    }

    /// Tells the other side, and then no more. The reasons stay as they are.
    pub fn sends_alert(&mut self, what: u8) {
        let errors = self.link.errors.clone();
        let _ = self.tells(2, what);
        self.link.errors = errors;
    }

    /// An alert, whether or not it goes at once.
    pub fn tells(&mut self, level: u8, what: u8) -> Result<(), Halt> {
        if self.link.records.write_shut != Shut::Open {
            self.adds(told!("PROTOCOL_IS_SHUTDOWN", "s3_pkt", 339));
            return Err(Halt::Gives(-1));
        }
        self.link.records.write_shut = if level == 1 { Shut::Closed } else { Shut::Broken };
        self.link.records.alert = Some([level, what]);
        if self.link.records.output.is_empty() {
            return self.tells_again();
        }
        Err(Halt::Gives(-1))
    }

    pub fn has_alert(&self) -> bool {
        self.link.records.alert.is_some()
    }

    pub fn tells_again(&mut self) -> Result<(), Halt> {
        let what = self.link.records.alert.expect("one that waits");
        self.writes(ALERT, &what)?;
        self.link.records.alert = None;
        Ok(())
    }

    /// Whether nothing at all waits to be written.
    pub fn is_written(&self) -> bool {
        self.link.records.output.is_empty()
    }
}

const _: () = assert!(PAIR_SIZE > MOST);
