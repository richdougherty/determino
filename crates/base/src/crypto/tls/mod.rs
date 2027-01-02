//! TLS 1.0 to 1.3 as BoringSSL has it: both sides of a connection, which say what goes over the wire and never touch
//! anything else. What they have to ask of who uses them, they ask by stopping with the question; once there is an
//! answer, the same call goes on from there.

mod both13;
mod client;
mod client13;
mod credentials;
pub mod errors;
mod extensions;
pub mod groups;
pub mod hidden;
pub mod keys;
pub mod link;
mod password;
mod records;
mod server;
mod server13;
pub mod sessions;
pub mod signatures;
pub mod suites;
#[cfg(test)]
mod tests;

use crate::crypto::digests::Stream;
pub use crate::told;
pub use credentials::Credential;
pub use link::Link;
pub use password::Password;
use serde::{Deserialize, Serialize};
pub use sessions::Session;
use sessions::TicketKeys;
use std::collections::BTreeMap;

pub const TLS_1: u16 = 0x0301;
pub const TLS_1_1: u16 = 0x0302;
pub const TLS_1_2: u16 = 0x0303;
pub const TLS_1_3: u16 = 0x0304;

/// The library's options and modes by their bits.
pub mod options {
    pub const LEGACY_SERVERS: u32 = 4;
    pub const NO_TICKET: u32 = 0x4000;
    pub const SERVER_CHOOSES: u32 = 0x40_0000;
    /// By version, from 1.0 on.
    pub const NO_VERSION: [u32; 4] = [0x0400_0000, 0x1000_0000, 0x0800_0000, 0x2000_0000];

    pub const PARTIAL_WRITE: u32 = 1;
    pub const MOVING_BUFFER: u32 = 2;
    pub const FALSE_START: u32 = 0x80;
    pub const SPLITS_RECORDS: u32 = 0x100;
    pub const NO_SESSIONS: u32 = 0x200;
    pub const FALLBACK: u32 = 0x400;
}

/// What one side tells the other before it gives up.
pub mod alert {
    pub const UNEXPECTED_MESSAGE: u8 = 10;
    pub const BAD_RECORD_MAC: u8 = 20;
    pub const RECORD_OVERFLOW: u8 = 22;
    pub const HANDSHAKE_FAILURE: u8 = 40;
    pub const UNSUPPORTED_CERTIFICATE: u8 = 43;
    pub const CERTIFICATE_UNKNOWN: u8 = 46;
    pub const ILLEGAL_PARAMETER: u8 = 47;
    pub const DECODE_ERROR: u8 = 50;
    pub const DECRYPT_ERROR: u8 = 51;
    pub const PROTOCOL_VERSION: u8 = 70;
    pub const INTERNAL_ERROR: u8 = 80;
    pub const INAPPROPRIATE_FALLBACK: u8 = 86;
    pub const USER_CANCELLED: u8 = 90;
    pub const NO_RENEGOTIATION: u8 = 100;
    pub const MISSING_EXTENSION: u8 = 109;
    pub const UNSUPPORTED_EXTENSION: u8 = 110;
    pub const UNRECOGNIZED_NAME: u8 = 112;
    pub const UNKNOWN_PSK_IDENTITY: u8 = 115;
    pub const CERTIFICATE_REQUIRED: u8 = 116;
    pub const NO_APPLICATION_PROTOCOL: u8 = 120;
    pub const ECH_REQUIRED: u8 = 121;
}

/// One that several may hold: how many of them are outside of here.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Held<T> {
    pub outside: u32,
    pub of: T,
}

/// How much fits on its way from one side to the other, as the library has it.
pub const PAIR_SIZE: usize = 17 * 1024;

/// The wire: what was put in at its far end and not read, and what is to be taken out there.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Wire {
    pub comes: Vec<u8>,
    pub goes: Vec<u8>,
}

/// As much as there is room for, and how much that was.
pub fn fits(wire: &mut Vec<u8>, bytes: &[u8]) -> usize {
    let size = bytes.len().min(PAIR_SIZE - wire.len());
    wire.extend(&bytes[..size]);
    size
}

/// What connections are made by, and share.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Context {
    pub options: u32,
    pub mode: u32,
    /// How long a session lasts, in seconds.
    pub timeout: u32,
    /// Sessions are used again only where this is the same.
    pub session_context: Vec<u8>,
    /// Those that a server keeps, the newest last.
    pub cache: Vec<i64>,
    /// How many were added since the old ones were last thrown out.
    pub since_flush: u32,
    pub ticket_keys: TicketKeys,
    /// What a server opens hidden hellos with.
    pub opener: Option<hidden::Opener>,
    /// What both sides know in place of certificates, by their numbers.
    pub passwords: Vec<i64>,
}

pub const TIMEOUT: u32 = 2 * 60 * 60;

impl Default for Context {
    fn default() -> Context {
        Context {
            options: 0,
            mode: 0,
            timeout: TIMEOUT,
            session_context: vec![],
            cache: vec![],
            since_flush: 0,
            ticket_keys: TicketKeys::default(),
            opener: None,
            passwords: vec![],
        }
    }
}

/// All there is of it, by number.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Tls {
    pub contexts: BTreeMap<i64, Held<Context>>,
    pub links: BTreeMap<i64, Link>,
    pub sessions: BTreeMap<i64, Held<Session>>,
    pub passwords: BTreeMap<i64, Password>,
    /// By the number of its far end.
    pub wires: BTreeMap<i64, Wire>,
}

/// What a call needs from outside.
pub struct Outside<'a> {
    /// In seconds since 1970.
    pub now: u64,
    pub random: &'a mut Stream,
    /// The last number that was given to anything.
    pub last: &'a mut i64,
}

impl Outside<'_> {
    pub fn number(&mut self) -> i64 {
        *self.last += 1;
        *self.last
    }
}

/// What only who uses it can tell or do.
#[derive(Clone, PartialEq, Eq, Debug)]
pub enum Ask {
    /// Only told: that a handshake begins or is done.
    Begins,
    Ends,
    /// Whether the other is who it should be, by its certificates; how the keys are agreed on.
    Verify {
        certificates: Vec<Vec<u8>>,
        exchange: String,
    },
    /// To choose a certificate: kinds of them, ways to sign, and who may have signed them.
    ClientCertificate {
        kinds: Vec<u8>,
        ways: Vec<u16>,
        issuers: Vec<Vec<u8>>,
    },
    /// Before anything but the name is read of what the client wrote.
    ServerCertificate,
    /// An identity and a key, for what the server hinted.
    ClientPsk {
        hint: Option<Vec<u8>>,
    },
    ServerPsk {
        hint: Option<Vec<u8>>,
        identity: Vec<u8>,
    },
    /// Only told: a session that may be used again.
    NewSession(i64),
    /// The session of this identity, if it is kept elsewhere.
    Session(Vec<u8>),
    /// The place in the client's list of the protocol chosen.
    Protocol(Vec<u8>),
    Signs(signatures::Elsewhere),
    /// By a key that isn't here, without taking the padding off.
    Deciphers {
        key: i64,
        text: Vec<u8>,
    },
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Answer {
    No,
    Yes,
    Number(i64),
    Bytes(Vec<u8>),
    Psk { identity: Vec<u8>, key: Vec<u8> },
}

/// Why a call didn't get to its end.
#[derive(Clone, PartialEq, Eq, Debug)]
pub enum Halt {
    /// The handshake is broken for good; the reasons are with the connection's errors.
    Fails,
    /// What the library gives back then: below 0, or 0 if the other side has closed.
    Gives(i32),
    Asks(Box<Ask>),
    /// That it isn't modelled.
    Unknown(String),
}

pub fn asks<T>(ask: Ask) -> Result<T, Halt> {
    Err(Halt::Asks(Box::new(ask)))
}

pub fn unknown<T>(what: &str) -> Result<T, Halt> {
    Err(Halt::Unknown(what.into()))
}

/// A connection in the middle of a call, taken out of the others.
pub struct Step<'a, 'b> {
    pub tls: &'a mut Tls,
    pub link: Link,
    pub outside: &'a mut Outside<'b>,
}

impl Tls {
    /// Something to make connections by, held once.
    pub fn adds_context(&mut self, outside: &mut Outside, of: Context) -> i64 {
        let number = outside.number();
        self.contexts.insert(number, Held { outside: 1, of });
        number
    }

    pub fn adds_link(&mut self, outside: &mut Outside, context: i64) -> i64 {
        let number = outside.number();
        self.links.insert(number, Link::new(context, &self.contexts[&context].of));
        number
    }

    /// The far end of a connection's wire.
    pub fn adds_wire(&mut self, outside: &mut Outside, link: i64) -> i64 {
        let number = outside.number();
        self.wires.insert(number, Wire::default());
        self.links.get_mut(&link).expect("a connection").wire = Some(number);
        number
    }

    /// A call for one connection. Nothing is left of what it began with if there is none of this number.
    pub fn with<T>(&mut self, number: i64, outside: &mut Outside, goes: impl FnOnce(&mut Step) -> T) -> Option<T> {
        let link = self.links.remove(&number)?;
        let mut step = Step { tls: self, link, outside };
        let gives = goes(&mut step);
        let link = step.link;
        self.links.insert(number, link);
        self.sweeps();
        Some(gives)
    }

    /// Throws away what nobody holds any more.
    pub fn sweeps(&mut self) {
        let in_use: Vec<i64> = self.links.values().map(|l| l.context).collect();
        self.contexts.retain(|n, c| c.outside != 0 || in_use.contains(n));
        let of_links = self.links.values().flat_map(Link::sessions);
        let kept: Vec<i64> = of_links.chain(self.contexts.values().flat_map(|c| c.of.cache.iter().copied())).collect();
        self.sessions.retain(|n, s| s.outside != 0 || kept.contains(n));
        let of_links = self.links.values().flat_map(|l| &l.config.passwords);
        let kept: Vec<i64> = of_links.chain(self.contexts.values().flat_map(|c| &c.of.passwords)).copied().collect();
        self.passwords.retain(|n, _| kept.contains(n));
    }

    /// For every connection that is made by this context from now on.
    pub fn adds_password(&mut self, outside: &mut Outside, context: i64, password: Password) {
        let number = outside.number();
        self.passwords.insert(number, password);
        self.contexts.get_mut(&context).expect("a context").of.passwords.push(number);
    }

    pub fn session(&self, number: i64) -> Option<&Session> {
        Some(&self.sessions.get(&number)?.of)
    }
}
