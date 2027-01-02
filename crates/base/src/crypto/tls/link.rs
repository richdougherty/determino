//! A connection: what it was told to be like, and what can be done with it.

use super::credentials::Credential;
use super::errors::{Errors, Told};
use super::groups::{self, Share};
use super::hidden::{Hidden, Hides, Opens};
use super::keys::{expanded, from_secret, Said, Sums, Way};
use super::password::{Sent, Used};
use super::records::{Bytes, For, Message, Records, Shut, Wants};
use super::sessions::Found;
use super::signatures::{Private, Public, Signed};
use super::suites::{listed, Suite};
use super::{
    alert, client, client13, options, server, server13, told, Answer, Ask, Context, Halt, Session, Step, Tls, TLS_1,
    TLS_1_2, TLS_1_3,
};
use crate::crypto::digests::hmac;
use serde::{Deserialize, Serialize};

/// Kinds of messages.
pub const HELLO_REQUEST: u8 = 0;
pub const CLIENT_HELLO: u8 = 1;
pub const SERVER_HELLO: u8 = 2;
pub const NEW_SESSION_TICKET: u8 = 4;
pub const ENCRYPTED_EXTENSIONS: u8 = 8;
pub const CERTIFICATE: u8 = 11;
pub const SERVER_KEY_EXCHANGE: u8 = 12;
pub const CERTIFICATE_REQUEST: u8 = 13;
pub const SERVER_HELLO_DONE: u8 = 14;
pub const CERTIFICATE_VERIFY: u8 = 15;
pub const CLIENT_KEY_EXCHANGE: u8 = 16;
pub const FINISHED: u8 = 20;
pub const CERTIFICATE_STATUS: u8 = 22;
pub const KEY_UPDATE: u8 = 24;

/// Whether the other side is asked who it is, and whether it has to tell.
pub const VERIFIES: u32 = 1;
pub const MUST_TELL: u32 = 2;

/// As certificates are found: fine, refused by who uses this, and never looked at.
pub const FINE: i64 = 0;
pub const REFUSED: i64 = 50;
pub const NOT_LOOKED_AT: i64 = 65;

/// For how long a session of TLS 1.3 stands, and who somebody is.
pub const PSK_TIMEOUT: u32 = 2 * 24 * 60 * 60;
const WHO_TIMEOUT: u32 = 7 * 24 * 60 * 60;

/// The longest name of a key that both share.
pub const IDENTITY_SIZE: usize = 128;
pub const PSK_SIZE: usize = 256;

const MOST_KEY_UPDATES: u32 = 32;
const SESSIONS_KEPT: usize = 1024 * 20;

/// What may be told before a handshake begins.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Config {
    pub first: u16,
    pub last: u16,
    pub verifies: u32,
    /// With whether the next is as good.
    pub suites: Vec<(u16, bool)>,
    pub groups: Vec<u16>,
    /// What a client offers, each with its size in front.
    pub protocols: Vec<u8>,
    /// What a server has, and whether it asks who uses it instead.
    pub serves: Option<Vec<u8>>,
    pub asks_protocol: bool,
    pub wants_ocsp: bool,
    pub wants_scts: bool,
    pub has_client_psk: bool,
    pub has_server_psk: bool,
    pub psk_hint: Option<Vec<u8>>,
    /// Names of who may have signed what a client shows.
    pub issuers: Vec<Vec<u8>>,
    pub credential: Credential,
    /// Passwords in place of it, by their numbers.
    pub passwords: Vec<i64>,
    pub session_context: Vec<u8>,
    pub renegotiates: bool,
    /// For a hello that hides the name: what the server gave out for it, and whether to send something alike without.
    pub ech: Option<Vec<u8>>,
    pub greases_ech: bool,
}

#[derive(Clone, Copy, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum State {
    #[default]
    Idle,
    Begins,
    Client(client::At),
    Client13(client13::At),
    Server(server::At),
    Server13(server13::At),
    /// All is agreed on; who uses it is told of the session, and then of the end.
    NewSession,
    Ends,
}

/// What lasts only as long as a handshake.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Hs {
    pub state: State,
    /// Why it is broken.
    pub failed: Option<Errors>,
    /// What comes before the next state.
    pub flushes: bool,
    pub reads_change: bool,
    /// Who uses this may go on, before the other side is done.
    pub stops_early: bool,
    pub can_write: bool,
    /// Nothing was heard of the server yet.
    pub awaits_server: bool,
    pub first: u16,
    pub last: u16,
    pub client_version: u16,
    pub session_id: Vec<u8>,
    pub said: Said,
    pub suite: u16,
    pub session: Option<i64>,
    pub shares: Vec<Share>,
    pub share_bytes: Vec<u8>,
    pub offers_session: bool,
    pub cookie: Vec<u8>,
    pub is_second: bool,
    /// Extensions, by their numbers.
    pub sent: Vec<u16>,
    pub received: Vec<u16>,
    /// What the other side has: groups, ways to sign, kinds of certificates, and who signs them.
    pub groups: Vec<u16>,
    pub ways: Vec<u16>,
    pub kinds: Vec<u8>,
    pub issuers: Vec<Vec<u8>>,
    pub peer: Option<Public>,
    pub peer_key: Vec<u8>,
    pub hint: Option<Vec<u8>>,
    pub has_request: bool,
    pub is_extended: bool,
    pub ticket_expected: bool,
    pub status_expected: bool,
    pub wants_scts: bool,
    pub wants_ocsp: bool,
    pub accepts_psk: bool,
    pub offers_early: bool,
    /// A client says that its hello was hidden, be it from this server or another one.
    pub is_inner: bool,
    pub hides: Hides,
    pub opens: Opens,
    /// The password that this goes by, and what a client sent for one.
    pub password: Option<Used>,
    pub sent_password: Option<Sent>,
    /// What a server says of the key exchange, before it is signed.
    pub params: Vec<u8>,
    /// The session that goes on, until its client has said hello again.
    pub old: Option<Session>,
    pub psk_index: Option<u16>,
    /// Whether its own certificate is shown, and the way that it is used by, if it is.
    pub shows_certificate: bool,
    pub way: Option<u16>,
    /// Of TLS 1.3: what the next secrets come from, and those of both ways.
    pub secret: Vec<u8>,
    pub client_secret: Vec<u8>,
    pub server_secret: Vec<u8>,
    pub client_data: Vec<u8>,
    pub server_data: Vec<u8>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Link {
    pub context: i64,
    /// By the number of its far end.
    pub wire: Option<i64>,
    pub side: Option<bool>,
    pub config: Config,
    pub options: u32,
    pub mode: u32,
    /// The server's name, and the one that a client asked for.
    pub name: Option<Vec<u8>>,
    pub asked_name: Option<Vec<u8>>,
    pub errors: Errors,
    pub wants: Wants,
    pub(super) records: Records,
    /// 0 as long as none is agreed on.
    pub version: u16,
    pub in_init: bool,
    pub(super) hs: Hs,
    /// One to be used again, and the one in use.
    pub session: Option<i64>,
    pub established: Option<i64>,
    pub is_reused: bool,
    pub(super) was_done: bool,
    pub(super) client_random: Vec<u8>,
    pub(super) server_random: Vec<u8>,
    pub(super) client_finished: Vec<u8>,
    pub(super) server_finished: Vec<u8>,
    pub protocol: Vec<u8>,
    /// Whether both know how to tell one handshake from the next.
    pub(super) is_bound: bool,
    pub hidden: Hidden,
    pub(super) exporter: Vec<u8>,
    pub(super) reads_secret: Vec<u8>,
    pub(super) writes_secret: Vec<u8>,
    pub(super) updates_key: bool,
    key_updates: u32,
    /// What came and wasn't read.
    text: Vec<u8>,
    /// One that who uses this isn't told of yet.
    fresh: Option<i64>,
    pub answer: Option<Answer>,
}

impl Link {
    pub fn new(context: i64, of: &Context) -> Link {
        let (suites, _) = listed(b"ALL", true, &mut Errors::default());
        Link {
            context,
            wire: None,
            side: None,
            config: Config {
                first: TLS_1,
                last: TLS_1_2,
                verifies: VERIFIES,
                suites: suites.expect("a list"),
                groups: groups::DEFAULT.to_vec(),
                protocols: vec![],
                serves: None,
                asks_protocol: false,
                wants_ocsp: false,
                wants_scts: false,
                has_client_psk: false,
                has_server_psk: false,
                psk_hint: None,
                issuers: vec![],
                credential: Credential::default(),
                passwords: of.passwords.clone(),
                session_context: of.session_context.clone(),
                renegotiates: false,
                ech: None,
                greases_ech: false,
            },
            options: of.options,
            mode: of.mode,
            name: None,
            asked_name: None,
            errors: Errors::default(),
            wants: Wants::Nothing,
            records: Records::default(),
            version: 0,
            in_init: true,
            hs: Hs { state: State::Begins, ..Hs::default() },
            session: None,
            established: None,
            is_reused: false,
            was_done: false,
            client_random: vec![],
            server_random: vec![],
            client_finished: vec![],
            server_finished: vec![],
            protocol: vec![],
            is_bound: false,
            hidden: Hidden::Not,
            exporter: vec![],
            reads_secret: vec![],
            writes_secret: vec![],
            updates_key: false,
            key_updates: 0,
            text: vec![],
            fresh: None,
            answer: None,
        }
    }

    pub fn is_server(&self) -> bool {
        self.side == Some(true)
    }

    pub fn sessions(&self) -> impl Iterator<Item = i64> {
        [self.session, self.established, self.hs.session, self.fresh].into_iter().flatten()
    }

    /// The session in use, or the one that is being agreed on.
    pub fn current_session(&self) -> Option<i64> {
        self.established.or(self.hs.session).or(self.session)
    }

    /// The suite that is being agreed on.
    pub fn pending_suite(&self) -> Option<&'static Suite> {
        Suite::by_number(self.hs.suite)
    }

    /// What is read, but wasn't asked for.
    pub fn has_read(&self) -> usize {
        self.text.len()
    }

    /// 1 once it told the other side that nothing more comes, and 2 once it was told so.
    pub fn shut(&self) -> i32 {
        let told = (self.records.write_shut == Shut::Closed) as i32;
        told | ((self.records.read_shut != Shut::Open) as i32) << 1
    }

    /// As the library tells it, also before one is agreed on.
    pub fn told_version(&self) -> u16 {
        if self.version == 0 {
            TLS_1_2
        } else {
            self.version
        }
    }

    /// What binds this connection to what goes over it (RFC 5929).
    pub fn unique(&self, tls: &Tls) -> &[u8] {
        if !self.was_done || self.version >= TLS_1_3 {
            return &[];
        }
        match self.session.and_then(|n| tls.session(n)) {
            Some(session) if !session.is_extended => &[],
            Some(_) => &self.server_finished,
            None => &self.client_finished,
        }
    }

    /// Whether a name was set.
    pub fn sets_name(&mut self, name: Option<&[u8]>) -> bool {
        self.name = None;
        if name.is_some_and(|n| n.is_empty() || n.len() > 255) {
            self.errors.adds(told!("SSL3_EXT_INVALID_SERVERNAME", "ssl_lib", 2353));
            return false;
        }
        self.name = name.map(<[u8]>::to_vec);
        true
    }

    /// The first or the last version that may be agreed on; 0 for the library's own choice. False if there is none such.
    pub fn sets_version(&mut self, is_last: bool, version: u16) -> bool {
        let to = match version {
            0 if is_last => TLS_1_3,
            0 => TLS_1_2,
            TLS_1..=TLS_1_3 => version,
            _ => {
                self.errors.adds(told!("UNKNOWN_SSL_VERSION", "ssl_versions", 133));
                return false;
            }
        };
        *if is_last { &mut self.config.last } else { &mut self.config.first } = to;
        true
    }

    /// Whether nothing of a handshake has happened yet.
    pub fn is_fresh(&self) -> bool {
        !self.was_done && self.hs.state == State::Begins
    }

    /// What a server shows of who has logged its certificate; false if it isn't a list of that.
    pub fn sets_scts(&mut self, list: &[u8]) -> bool {
        let is_list = super::credentials::is_sct_list(list);
        if is_list {
            self.config.credential.scts = Some(list.to_vec());
        } else {
            self.errors.adds(told!("INVALID_SCT_LIST", "ssl_credential", 587));
        }
        is_list
    }

    /// What its server gave out to hide a hello by; false if it isn't that.
    pub fn sets_ech(&mut self, list: &[u8]) -> bool {
        let is_list = super::hidden::is_list(list, &mut |told| self.errors.adds(told));
        if is_list {
            self.config.ech = Some(list.to_vec());
        } else {
            self.errors.adds(told!("INVALID_ECH_CONFIG_LIST", "encrypted_client_hello", 930));
        }
        is_list
    }

    /// The name that a server has to show its right to, if it couldn't read the hidden one.
    pub fn name_instead(&self) -> Option<&[u8]> {
        let (config, _) = self.hs.hides.by.as_ref().filter(|_| self.hidden == Hidden::Refused)?;
        Some(&config.name)
    }

    /// What to hide the next one by, from a server that showed who it is.
    pub fn retry_configs(&self) -> Option<&[u8]> {
        self.hs.hides.is_told.then_some(&self.hs.hides.retry[..])
    }

    /// By the library's numbers for the names of curves.
    pub fn sets_groups(&mut self, numbers: &[i64]) -> bool {
        let mut all = vec![];
        for n in numbers {
            let Some(group) = groups::by_name_number(*n) else {
                self.errors.adds(told!("UNSUPPORTED_ELLIPTIC_CURVE", "ssl_lib", 2019));
                return false;
            };
            all.push(group);
        }
        if (1..all.len()).any(|n| all[..n].contains(&all[n])) {
            self.errors.adds(told!("DUPLICATE_GROUP", "ssl_lib", 1891));
            return false;
        }
        self.config.groups = if all.is_empty() { groups::DEFAULT.to_vec() } else { all };
        true
    }

    /// What a client offers; false if it isn't a list.
    pub fn sets_protocols(&mut self, all: &[u8]) -> bool {
        if !all.is_empty() && !is_protocols(all) {
            self.errors.adds(told!("INVALID_ALPN_PROTOCOL_LIST", "ssl_lib", 2470));
            return false;
        }
        self.config.protocols = all.to_vec();
        true
    }

    pub fn sets_hint(&mut self, hint: Option<&[u8]>) -> bool {
        if hint.is_some_and(|h| h.len() > IDENTITY_SIZE) {
            self.errors.adds(told!("DATA_LENGTH_TOO_LONG", "ssl_lib", 2859));
            return false;
        }
        self.config.psk_hint = hint.filter(|h| !h.is_empty()).map(<[u8]>::to_vec);
        true
    }
}

/// Whether all of it are names that aren't empty, each with its size in front.
pub fn is_protocols(all: &[u8]) -> bool {
    let mut r = Bytes(all);
    while !r.is_done() {
        if r.with1().is_none_or(|one| one.is_done()) {
            return false;
        }
    }
    !all.is_empty()
}

pub fn protocols(all: &[u8]) -> Vec<&[u8]> {
    let mut r = Bytes(all);
    std::iter::from_fn(|| r.with1().map(|one| one.0)).collect()
}

/// As the library tells what came of a call: 0 if all is well, 1 for a reason, 2 and 3 to read or write, 5 if the other
/// side is gone, and 6 if it has closed.
pub fn outcome(link: &Link, gave: i32) -> i32 {
    match link.wants {
        _ if gave > 0 => 0,
        _ if !link.errors.0.is_empty() => 1,
        Wants::Closed if gave == 0 => 6,
        _ if gave == 0 => 5,
        Wants::Read => 2,
        Wants::Write => 3,
        Wants::Nothing | Wants::Closed => 5,
    }
}

impl Step<'_, '_> {
    /// A call begins, unless it only goes on after an answer.
    fn begins(&mut self) {
        if self.link.answer.is_none() {
            self.link.errors = Errors::default();
        }
        self.link.wants = Wants::Nothing;
    }

    fn gives<T>(&mut self, told: Told) -> Result<T, Halt> {
        self.adds(told);
        Err(Halt::Gives(-1))
    }

    pub fn asks(&mut self, ask: Ask) -> Result<Answer, Halt> {
        self.link.answer.take().ok_or_else(|| Halt::Asks(Box::new(ask)))
    }

    pub fn by_client(&self) -> bool {
        !self.link.is_server()
    }

    pub fn suite(&self) -> &'static Suite {
        Suite::known(self.link.hs.suite)
    }

    /// What this handshake is summed with.
    pub fn sums(&self) -> Sums {
        self.suite().sums(self.link.version)
    }

    pub fn goes(&mut self, state: State) -> Result<(), Halt> {
        self.link.hs.state = state;
        Ok(())
    }

    pub fn handshakes(&mut self) -> Result<(), Halt> {
        self.begins();
        if self.link.side.is_none() {
            return self.gives(told!("CONNECTION_TYPE_NOT_SET", "ssl_lib", 741));
        }
        self.shakes()
    }

    /// Goes on with a handshake until it is done, or who uses this may go on.
    fn shakes(&mut self) -> Result<(), Halt> {
        while self.link.hs.state != State::Idle {
            if let Some(errors) = &self.link.hs.failed {
                self.link.errors = errors.clone();
                return Err(Halt::Gives(-1));
            }
            if self.link.hs.flushes {
                self.flush()?;
                self.link.hs.flushes = false;
            }
            if self.link.hs.reads_change {
                self.takes_in(For::Change)?;
                self.link.hs.reads_change = false;
            }
            let went = match self.link.hs.state {
                State::Idle => unreachable!("looked at above"),
                State::Begins => self.starts(),
                State::Client(at) => self.client(at),
                State::Client13(at) => self.client13(at),
                State::Server(at) => self.server(at),
                State::Server13(at) => self.server13(at),
                State::NewSession => self.tells_session(),
                State::Ends => self.ends(),
            };
            if went == Err(Halt::Fails) {
                self.link.hs.failed = Some(self.link.errors.clone());
                return Err(Halt::Gives(-1));
            }
            went?;
            if std::mem::take(&mut self.link.hs.stops_early) {
                break;
            }
        }
        Ok(())
    }

    fn starts(&mut self) -> Result<(), Halt> {
        self.asks(Ask::Begins)?;
        self.goes(match self.link.is_server() {
            true => State::Server(server::At::ClientHello),
            false => State::Client(client::At::Start),
        })
    }

    fn tells_session(&mut self) -> Result<(), Halt> {
        if let Some(n) = self.link.established.filter(|n| self.session(*n).found() != Found::Never) {
            self.asks(Ask::NewSession(n))?;
        }
        self.goes(State::Ends)
    }

    fn ends(&mut self) -> Result<(), Halt> {
        self.asks(Ask::Ends)?;
        self.link.hs = Hs::default();
        Ok(())
    }

    /// Everything is agreed on: a server keeps the session, and both tell of it.
    pub fn is_agreed(&mut self, is_new: bool) -> Result<(), Halt> {
        (self.link.in_init, self.link.was_done) = (false, true);
        if !is_new {
            return self.goes(State::Ends);
        }
        let n = self.link.established.expect("the new one");
        if self.link.is_server() && self.session(n).found() != Found::Never {
            self.keeps(n);
            let now = self.outside.now;
            let context = &mut self.tls.contexts.get_mut(&self.link.context).expect("its context").of;
            context.since_flush += 1;
            if context.since_flush >= 255 {
                context.since_flush = 0;
                let sessions = &self.tls.sessions;
                context.cache.retain(|n| sessions.get(n).is_some_and(|s| now <= s.of.time + s.of.timeout as u64));
            }
        }
        self.goes(State::NewSession)
    }

    /// In the context, for who comes back.
    pub fn keeps(&mut self, n: i64) {
        let id = self.session(n).id.clone();
        let context = &mut self.tls.contexts.get_mut(&self.link.context).expect("its context").of;
        if context.cache.contains(&n) {
            return;
        }
        let sessions = &self.tls.sessions;
        context.cache.retain(|m| sessions.get(m).is_some_and(|s| s.of.id != id));
        context.cache.push(n);
        let more = context.cache.len().saturating_sub(SESSIONS_KEPT);
        context.cache.drain(..more);
    }

    pub fn context(&mut self) -> &mut Context {
        &mut self.tls.contexts.get_mut(&self.link.context).expect("its context").of
    }

    pub fn session(&self, n: i64) -> &Session {
        self.tls.session(n).expect("one that is held")
    }

    /// The one that is being agreed on.
    pub fn new_session(&mut self) -> &mut Session {
        let n = self.link.hs.session.expect("a session");
        &mut self.tls.sessions.get_mut(&n).expect("one that is held").of
    }

    /// The one that this handshake's secrets are of.
    pub fn its_session(&self) -> &Session {
        self.session(self.link.hs.session.or(self.link.session).expect("a session"))
    }

    pub fn adds_session(&mut self, session: Session) -> i64 {
        let n = self.outside.number();
        self.tls.sessions.insert(n, super::Held { outside: 0, of: session });
        n
    }

    /// A session from nothing; false if there may be none.
    pub fn has_new_session(&mut self) -> bool {
        if self.link.mode & options::NO_SESSIONS != 0 {
            self.adds(told!("SESSION_MAY_NOT_BE_CREATED", "ssl_session", 224));
            return false;
        }
        let timeout = self.context().timeout;
        let is_new = self.link.version >= TLS_1_3;
        let session = Session {
            is_server: self.link.is_server(),
            version: self.link.version,
            suite: self.link.hs.suite,
            time: self.outside.now,
            timeout: if is_new { PSK_TIMEOUT } else { timeout },
            most_timeout: if is_new { WHO_TIMEOUT } else { timeout },
            context: self.link.config.session_context.clone(),
            verified: NOT_LOOKED_AT,
            is_only_once: true,
            ..Session::default()
        };
        self.link.hs.session = Some(self.adds_session(session));
        self.link.session = None;
        true
    }

    /// The versions that are on, the first run of them.
    pub fn sets_range(&mut self) -> Result<(), Halt> {
        let (options, config) = (self.link.options, &self.link.config);
        let is_on = |v: &u16| options & options::NO_VERSION[(v - TLS_1) as usize] == 0;
        let on: Vec<u16> = (config.first..=config.last).skip_while(|v| !is_on(v)).take_while(is_on).collect();
        let (Some(first), Some(last)) = (on.first(), on.last()) else {
            self.adds(told!("NO_SUPPORTED_VERSIONS_ENABLED", "ssl_versions", 237));
            return Err(Halt::Fails);
        };
        (self.link.hs.first, self.link.hs.last) = (*first, *last);
        Ok(())
    }

    pub fn has_version(&self, version: u16) -> bool {
        (self.link.hs.first..=self.link.hs.last).contains(&version)
    }

    pub fn is(&mut self, message: &Message, kind: u8) -> Result<(), Halt> {
        if message.kind == kind {
            return Ok(());
        }
        let told = told!("UNEXPECTED_MESSAGE", "handshake", 118).more();
        Err(self.fails(alert::UNEXPECTED_MESSAGE, told))
    }

    pub fn has_group(&self, group: u16) -> bool {
        let is_known = !groups::is_post_quantum(group) || self.link.version >= TLS_1_3;
        group != 0 && is_known && self.link.config.groups.contains(&group)
    }

    /// Whether the other may sign so.
    pub fn takes_way(&mut self, way: u16) -> Result<(), Halt> {
        let peer = self.link.hs.peer.as_ref().expect("the other's key");
        let is_it = peer.has_way(way, self.link.version, self.link.is_server());
        if !is_it || !super::signatures::TAKEN.contains(&way) {
            return Err(self.fails(alert::ILLEGAL_PARAMETER, told!("WRONG_SIGNATURE_TYPE", "extensions", 364)));
        }
        Ok(())
    }

    /// What its own certificate signs by.
    pub fn way(&self) -> Result<u16, Told> {
        use super::signatures::{EC, ECDSA_SHA1, MD5_AND_SHA1, RSA, RSA_SHA1, SIGNED};
        let key = self.link.config.credential.public.as_ref().expect("a whole one");
        let none = |line| told!("NO_COMMON_SIGNATURE_ALGORITHMS", "extensions", line);
        if self.link.version < TLS_1_2 {
            return match key.number() {
                RSA => Ok(MD5_AND_SHA1),
                EC => Ok(ECDSA_SHA1),
                _ => Err(none(5174)),
            };
        }
        const OLD: &[u16] = &[RSA_SHA1, ECDSA_SHA1];
        let others = match &self.link.hs.ways[..] {
            [] if self.link.version == TLS_1_2 => OLD,
            others => others,
        };
        let goes = |w: &&u16| key.has_way(**w, self.link.version, self.by_client()) && others.contains(w);
        SIGNED.iter().find(goes).copied().ok_or_else(|| none(5211))
    }

    /// Signs by its own certificate's key, here or elsewhere.
    pub fn signs(&mut self, text: &[u8]) -> Result<Vec<u8>, Halt> {
        let way = self.link.hs.way.expect("a way");
        if let Some(answer) = self.link.answer.take() {
            // Whoever couldn't has said why.
            return match answer {
                Answer::Bytes(signed) => Ok(signed),
                Answer::No | Answer::Yes | Answer::Number(_) | Answer::Psk { .. } => Err(Halt::Fails),
            };
        }
        let key = self.link.config.credential.private.as_ref().expect("a whole one");
        match key.signs(way, text, self.outside.random) {
            Ok(Signed::Here(signed)) => Ok(signed),
            Ok(Signed::Elsewhere(what)) => Err(Halt::Asks(Box::new(Ask::Signs(what)))),
            Err(told) => Err(self.stops(told)),
        }
    }

    /// What was enciphered for its own key, with the padding.
    pub fn deciphers(&mut self, text: &[u8]) -> Result<Vec<u8>, Halt> {
        if let Some(answer) = self.link.answer.take() {
            return match answer {
                Answer::Bytes(all) => Ok(all),
                Answer::No | Answer::Yes | Answer::Number(_) | Answer::Psk { .. } => Err(Halt::Fails),
            };
        }
        match self.link.config.credential.private.as_ref().expect("a whole one") {
            Private::Rsa(key) => key.deciphers(text, crate::crypto::rsa::Padding::None).map_err(|reason| {
                let (number, file, line) = match reason {
                    "DATA_TOO_LARGE_FOR_MODULUS" => (115, "fipsmodule/rsa/rsa_impl.cc.inc", 419),
                    _ => (112, "rsa/rsa_crypt.cc", 452),
                };
                self.stops(Told::of((4, "RSA routines"), (number, reason), file, line))
            }),
            Private::ElsewhereRsa(key, _) => {
                let ask = Ask::Deciphers { key: *key, text: text.to_vec() };
                Err(Halt::Asks(Box::new(ask)))
            }
            Private::Ec(..) | Private::Ed25519(_) | Private::MlDsa(..) | Private::ElsewhereEc(..) => {
                Err(self.stops(told!("internal error", "ssl_privkey", 357)))
            }
        }
    }

    /// Whether the other side is who it should be.
    pub fn verifies_peer(&mut self) -> Result<(), Halt> {
        let n = self.link.hs.session.expect("a session");
        if let Some(before) = self.link.established {
            let before = self.session(before).clone();
            if before.certificates != self.session(n).certificates {
                return Err(self.fails(alert::ILLEGAL_PARAMETER, told!("SERVER_CERT_CHANGED", "handshake", 277)));
            }
            let now = self.new_session();
            (now.ocsp, now.scts, now.verified) = (before.ocsp, before.scts, before.verified);
            return Ok(());
        }
        let exchange = self.suite().exchange().to_string();
        let ask = Ask::Verify { certificates: self.session(n).certificates.clone(), exchange };
        let is_fine = self.asks(ask)? != Answer::No;
        self.new_session().verified = if is_fine { FINE } else { REFUSED };
        if is_fine {
            return Ok(());
        }
        if self.link.config.verifies == 0 {
            self.link.errors = Errors::default();
            return Ok(());
        }
        Err(self.fails(alert::CERTIFICATE_UNKNOWN, told!("CERTIFICATE_VERIFY_FAILED", "handshake", 320)))
    }

    /// The keys of both ways up to TLS 1.2; which of them is set.
    pub fn changes_keys(&mut self, reads: bool) -> Result<(), Halt> {
        let (session, version) = (self.its_session(), self.link.version);
        let suite = session.suite();
        let (mac, key, iv) = super::keys::sizes(suite, version);
        let seeds = [&self.link.server_random[..], &self.link.client_random];
        let size = 2 * (mac + key + iv);
        let block = from_secret(suite.sums(version), size, &session.secret, "key expansion", &seeds);
        // The client's come first.
        let second = (reads == self.by_client()) as usize;
        let part = |from: usize, size: usize| &block[from + second * size..][..size];
        let way = Way::new(suite.number, version, part(0, mac), part(2 * mac, key), part(2 * (mac + key), iv));
        if reads {
            return self.sets_reads(way);
        }
        self.sets_writes(way);
        Ok(())
    }

    /// The secret that all keys up to TLS 1.2 come from.
    pub fn sets_master_secret(&mut self, secret: &[u8]) {
        let sums = self.sums();
        let made = if self.link.hs.is_extended {
            let hash = self.link.hs.said.hash(sums);
            from_secret(sums, 48, secret, "extended master secret", &[&hash])
        } else {
            let seeds = [&self.link.client_random[..], &self.link.server_random];
            from_secret(sums, 48, secret, "master secret", &seeds)
        };
        let is_extended = self.link.hs.is_extended;
        let session = self.new_session();
        (session.secret, session.is_extended) = (made, is_extended);
    }

    fn finished(&self, of_server: bool) -> Vec<u8> {
        let (sums, label) = (self.sums(), if of_server { "server finished" } else { "client finished" });
        from_secret(sums, 12, &self.its_session().secret, label, &[&self.link.hs.said.hash(sums)])
    }

    pub fn says_finished(&mut self) {
        let is_server = self.link.is_server();
        let made = self.finished(is_server);
        self.says(FINISHED, &made);
        *if is_server { &mut self.link.server_finished } else { &mut self.link.client_finished } = made;
    }

    pub fn hears_finished(&mut self) -> Result<(), Halt> {
        let message = self.message()?;
        self.is(&message, FINISHED)?;
        let is_server = self.link.is_server();
        let made = self.finished(!is_server);
        self.hears(&message);
        if message.body != made {
            return Err(self.fails(alert::DECRYPT_ERROR, told!("DIGEST_CHECK_FAILED", "handshake", 420)));
        }
        *if is_server { &mut self.link.client_finished } else { &mut self.link.server_finished } = made;
        if self.link.records.has_more() {
            return Err(self.fails(alert::UNEXPECTED_MESSAGE, told!("EXCESS_HANDSHAKE_DATA", "handshake", 440)));
        }
        self.next_message();
        Ok(())
    }

    /// Its certificates as they are sent up to TLS 1.2.
    pub fn says_certificates(&mut self) {
        let all: &[Vec<u8>] =
            if self.link.hs.shows_certificate { &self.link.config.credential.certificates } else { &[] };
        let all: Vec<u8> = all.iter().flat_map(|c| super::records::with3(c)).collect();
        self.says(CERTIFICATE, &super::records::with3(&all));
    }

    /// Reads until there is something, if there isn't.
    fn fills(&mut self) -> Result<(), Halt> {
        self.begins();
        if self.link.side.is_none() {
            return self.gives(told!("UNINITIALIZED", "ssl_lib", 856));
        }
        loop {
            if let Some(n) = self.link.fresh {
                self.asks(Ask::NewSession(n))?;
                self.link.fresh = None;
                self.next_message();
            }
            if !self.link.text.is_empty() {
                return Ok(());
            }
            if self.link.hs.state != State::Idle {
                self.shakes()?;
                continue;
            }
            if let Some(message) = self.message_there() {
                if self.hears_after(&message) == Err(Halt::Fails) {
                    self.breaks();
                    return Err(Halt::Gives(-1));
                }
                if self.link.fresh.is_none() {
                    self.next_message();
                }
                continue;
            }
            let text = self.takes_in(For::Data)?;
            if !text.is_empty() {
                (self.link.text, self.link.key_updates) = (text, 0);
            }
        }
    }

    /// Up to so much text. Who only looks gets it again.
    pub fn reads(&mut self, most: usize, only_looks: bool) -> Result<Vec<u8>, Halt> {
        self.fills()?;
        let size = most.min(self.link.text.len());
        let text = self.link.text[..size].to_vec();
        if !only_looks {
            self.link.text.drain(..size);
        }
        Ok(text)
    }

    pub fn puts_text(&mut self, text: &[u8]) -> Result<usize, Halt> {
        self.begins();
        if self.link.side.is_none() {
            return self.gives(told!("UNINITIALIZED", "ssl_lib", 977));
        }
        while self.link.hs.state != State::Idle && !self.link.hs.can_write {
            self.shakes()?;
        }
        self.writes_text(text)
    }

    /// Whether the other side has closed too.
    pub fn shuts(&mut self) -> Result<bool, Halt> {
        self.begins();
        if self.link.side.is_none() {
            return self.gives(told!("UNINITIALIZED", "ssl_lib", 1040));
        }
        if self.link.in_init {
            return Ok(true);
        }
        if self.link.records.write_shut != Shut::Closed {
            self.tells(1, 0)?;
        } else if self.has_alert() {
            self.tells_again()?;
        } else if self.link.records.read_shut != Shut::Closed {
            match self.fills() {
                Ok(()) => return self.gives(told!("APPLICATION_DATA_ON_SHUTDOWN", "ssl_lib", 1088)),
                Err(Halt::Gives(_)) if self.link.records.read_shut == Shut::Closed => {}
                Err(Halt::Gives(_)) => return Err(Halt::Gives(-1)),
                Err(other) => return Err(other),
            }
        }
        Ok(self.link.records.read_shut == Shut::Closed)
    }

    /// A message when no handshake goes on.
    fn hears_after(&mut self, message: &Message) -> Result<(), Halt> {
        if self.link.version >= TLS_1_3 {
            return self.hears_after13(message);
        }
        if self.link.is_server() {
            return Err(self.fails(alert::NO_RENEGOTIATION, told!("NO_RENEGOTIATION", "ssl_lib", 796)));
        }
        if message.kind != HELLO_REQUEST || !message.body.is_empty() {
            return Err(self.fails(alert::DECODE_ERROR, told!("BAD_HELLO_REQUEST", "ssl_lib", 803)));
        }
        if !self.link.config.renegotiates {
            return Err(self.fails(alert::NO_RENEGOTIATION, told!("NO_RENEGOTIATION", "ssl_lib", 1701)));
        }
        if !self.is_written() || self.link.records.write_shut != Shut::Open {
            return Err(self.fails(alert::NO_RENEGOTIATION, told!("NO_RENEGOTIATION", "ssl_lib", 1714)));
        }
        self.link.hs = Hs { state: State::Begins, ..Hs::default() };
        self.link.in_init = true;
        Ok(())
    }

    fn hears_after13(&mut self, message: &Message) -> Result<(), Halt> {
        if message.kind == NEW_SESSION_TICKET && self.by_client() {
            return self.hears_ticket13(message);
        }
        if message.kind != KEY_UPDATE {
            self.link.key_updates = 0;
            return Err(self.fails(alert::UNEXPECTED_MESSAGE, told!("UNEXPECTED_MESSAGE", "tls13_both", 760)));
        }
        self.link.key_updates += 1;
        if self.link.key_updates > MOST_KEY_UPDATES {
            return Err(self.fails(alert::UNEXPECTED_MESSAGE, told!("TOO_MANY_KEY_UPDATES", "tls13_both", 749)));
        }
        let &[wants @ 0..=1] = &message.body[..] else {
            return Err(self.fails(alert::DECODE_ERROR, told!("DECODE_ERROR", "tls13_both", 723)));
        };
        let kind = self.session(self.link.established.expect("a session")).sums();
        let next = |secret: &[u8]| expanded(kind, secret, "traffic upd", &[], kind.size());
        let secret = next(&self.link.reads_secret);
        self.sets_reads13(secret)?;
        if wants == 1 && !self.link.updates_key {
            self.says(KEY_UPDATE, &[0]);
            let secret = next(&self.link.writes_secret);
            self.sets_writes13(secret);
            self.link.updates_key = true;
        }
        Ok(())
    }

    /// Goes on with a session that was told, once who uses this has heard of it.
    pub fn tells_fresh(&mut self, session: Session) {
        self.link.fresh = Some(self.adds_session(session));
    }

    /// Bytes that only both sides know, for other uses (RFC 5705 and 8446, 7.5).
    pub fn exports(&mut self, size: usize, label: &str, context: Option<&[u8]>) -> Option<Vec<u8>> {
        if self.link.version >= TLS_1_3 {
            if self.link.exporter.is_empty() {
                self.adds(told!("HANDSHAKE_NOT_COMPLETE", "t1_enc", 221));
                return None;
            }
            let kind = self.session(self.link.current_session()?).sums();
            let secret = expanded(kind, &self.link.exporter, label, &kind.of(&[]), kind.size());
            return Some(expanded(kind, &secret, "exporter", &kind.of(context.unwrap_or_default()), size));
        }
        if self.link.in_init && !self.link.hs.can_write {
            self.adds(told!("HANDSHAKE_NOT_COMPLETE", "t1_enc", 236));
            return None;
        }
        let beside = match context {
            Some(all) if all.len() >= 1 << 16 => {
                self.adds(told!("overflow", "t1_enc", 243));
                return None;
            }
            Some(all) => super::records::with2(all),
            None => vec![],
        };
        let session = self.session(self.link.current_session()?);
        let seeds = [&self.link.client_random[..], &self.link.server_random, &beside];
        Some(from_secret(session.suite().sums(self.link.version), size, &session.secret, label, &seeds))
    }

    /// What a secret makes of all that was said so far.
    pub fn finished13(&self, secret: &[u8]) -> Vec<u8> {
        let kind = self.sums().expect("one of them");
        let key = expanded(kind, secret, "finished", &[], kind.size());
        hmac(kind, &key, &[&self.link.hs.said.hash(Some(kind))])
    }
}
