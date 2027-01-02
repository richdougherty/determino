//! Both sides of a connection, each against the other.

use super::groups::{P_256, X25519};
use super::hidden::{Hidden, Opener};
use super::records::{with1, with2};
use super::signatures::{Private, Public};
use super::suites::{listed, Agreed, By, Suite};
use super::*;
use crate::crypto::curves::{ed25519_public, x25519_public, Curve};
use crate::crypto::der::{item, name, number, BITS, BYTES, NULL, SEQUENCE};
use crate::crypto::rsa;
use errors::Errors;
use link::{outcome, FINE};

/// No more than what TLS looks at: a certificate for a key that may sign and encipher keys.
fn certificate(key: &Public) -> Vec<u8> {
    let (of, held) = match key {
        Public::Rsa(k) => ([name(&[1, 2, 840, 113549, 1, 1, 1]), item(NULL, &[])].concat(), k.written(false).unwrap()),
        Public::Ec(curve, point) => {
            ([name(&[1, 2, 840, 10045, 2, 1]), name(&[1, 2, 840, 10045, 3, 1, 7])].concat(), curve.written(point))
        }
        Public::Ed25519(k) => (name(&[1, 3, 101, 112]), k.to_vec()),
        Public::MlDsa(..) => unreachable!("not used here"),
    };
    let info = item(SEQUENCE, &[&item(SEQUENCE, &[&of]), &item(BITS, &[&[0], &held])]);
    let empty = item(SEQUENCE, &[]);
    let usage = item(SEQUENCE, &[&name(&[2, 5, 29, 15]), &item(BYTES, &[&item(BITS, &[&[5, 0xa0]])])]);
    let more = item(0xa3, &[&item(SEQUENCE, &[&usage])]);
    let inner = [&item(0xa0, &[&number(&[2])]), &number(&[1]), &empty, &empty, &empty, &empty, &info, &more];
    item(SEQUENCE, &[&item(SEQUENCE, &inner.map(|p| &p[..])), &empty, &item(BITS, &[&[0]])])
}

fn credential(private: Private) -> Credential {
    let public = match &private {
        Private::Rsa(k) => Public::Rsa(rsa::Key { n: k.n.clone(), e: k.e.clone(), ..Default::default() }),
        Private::Ec(curve, n) => Public::Ec(curve.clone(), curve.generated(n).unwrap()),
        Private::Ed25519(seed) => Public::Ed25519(ed25519_public(seed)),
        _ => unreachable!("not used here"),
    };
    let (mut made, mut errors) = (Credential::default(), Errors::default());
    assert!(made.sets(vec![certificate(&public)], private, &mut errors), "{errors:?}");
    made
}

fn with_rsa() -> Credential {
    credential(Private::Rsa(rsa::Key::new(1024, &[65537], &mut Stream::new(b"a key")).unwrap()))
}

fn with_ec() -> Credential {
    let curve = Curve::named("prime256v1").unwrap();
    let key = curve.drawn(&mut Stream::new(b"a key"));
    credential(Private::Ec(curve, key))
}

struct Pair {
    tls: Tls,
    random: Stream,
    last: i64,
    now: u64,
    context: i64,
    /// The client and the server, and the far ends of their wires.
    links: [i64; 2],
    wires: [i64; 2],
    asked: [Vec<Ask>; 2],
    psk: Vec<u8>,
}

impl Pair {
    fn new() -> Pair {
        let mut pair = Pair {
            tls: Tls::default(),
            random: Stream::new(b"a seed"),
            last: 0,
            now: 1_000_000,
            context: 0,
            links: [0; 2],
            wires: [0; 2],
            asked: [vec![], vec![]],
            psk: vec![5; 16],
        };
        let context = Context { options: options::LEGACY_SERVERS, mode: 0x83, ..Context::default() };
        pair.context = pair.goes(|tls, outside| tls.adds_context(outside, context));
        pair.connects();
        pair
    }

    fn goes<T>(&mut self, does: impl FnOnce(&mut Tls, &mut Outside) -> T) -> T {
        does(&mut self.tls, &mut Outside { now: self.now, random: &mut self.random, last: &mut self.last })
    }

    /// A new connection between them, and what each had set of the old one.
    fn connects(&mut self) {
        for n in 0..2 {
            let (context, before) = (self.context, self.links[n]);
            let old = self.tls.links.remove(&before).map(|l| l.config);
            let (link, wire) = self.goes(|tls, outside| {
                let link = tls.adds_link(outside, context);
                (link, tls.adds_wire(outside, link))
            });
            (self.links[n], self.wires[n]) = (link, wire);
            let link = self.link(n);
            link.side = Some(n == 1);
            link.config.last = TLS_1_3;
            link.config = old.unwrap_or(link.config.clone());
        }
        self.asked = [vec![], vec![]];
    }

    fn link(&mut self, n: usize) -> &mut Link {
        self.tls.links.get_mut(&self.links[n]).unwrap()
    }

    /// One call of a side, which has its answers; None as long as it waits for the other.
    fn calls<T>(&mut self, n: usize, does: impl Fn(&mut Step) -> Result<T, Halt>) -> Option<Result<T, Errors>> {
        loop {
            let link = self.links[n];
            let came = self.goes(|tls, outside| tls.with(link, outside, |step| does(step)).unwrap());
            let ask = match came {
                Ok(t) => return Some(Ok(t)),
                Err(Halt::Gives(gave)) => match outcome(self.link(n), gave) {
                    2 | 3 => return None,
                    _ => return Some(Err(self.link(n).errors.clone())),
                },
                Err(Halt::Asks(ask)) => *ask,
                Err(other) => panic!("{other:?}"),
            };
            let answer = match &ask {
                Ask::NewSession(s) => {
                    self.tls.sessions.get_mut(s).unwrap().outside += 1;
                    Answer::Yes
                }
                Ask::Session(_) => Answer::No,
                Ask::ClientPsk { .. } => Answer::Psk { identity: b"me".to_vec(), key: self.psk.clone() },
                Ask::ServerPsk { identity, .. } if identity == b"me" => Answer::Bytes(self.psk.clone()),
                _ => Answer::Yes,
            };
            self.asked[n].push(ask);
            self.link(n).answer = Some(answer);
        }
    }

    /// Carries over what each has written.
    fn carries(&mut self) -> bool {
        let mut any = false;
        for n in 0..2 {
            let goes = std::mem::take(&mut self.tls.wires.get_mut(&self.wires[n]).unwrap().goes);
            any |= !goes.is_empty();
            let other = self.tls.wires.get_mut(&self.wires[1 - n]).unwrap();
            assert_eq!(fits(&mut other.comes, &goes), goes.len());
        }
        any
    }

    fn shakes(&mut self) -> [Result<(), Errors>; 2] {
        let mut done = [None, None];
        loop {
            for (n, done) in done.iter_mut().enumerate() {
                if done.is_none() {
                    *done = self.calls(n, |step| step.handshakes());
                }
            }
            if !self.carries() || done.iter().all(Option::is_some) {
                let why = |n: usize| panic!("side {n} waits at {:?}", self.tls.links[&self.links[n]]);
                let [client, server] = done;
                return [client.unwrap_or_else(|| why(0)), server.unwrap_or_else(|| why(1))];
            }
        }
    }

    fn sends(&mut self, from: usize, text: &[u8]) {
        let wrote = self.calls(from, |step| step.puts_text(text)).unwrap().unwrap();
        assert_eq!(wrote, text.len());
        self.carries();
        assert_eq!(self.calls(1 - from, |step| step.reads(1000, false)).unwrap().unwrap(), text);
    }

    fn goes_both_ways(&mut self) {
        assert_eq!(self.shakes(), [Ok(()), Ok(())]);
        for text in ["one", "another"] {
            self.sends(0, text.as_bytes());
            self.sends(1, text.as_bytes());
        }
        // Where there are tickets, they came by now.
        let exported: Vec<_> = (0..2)
            .map(|n| self.calls(n, |step| Ok(step.exports(20, "a label", Some(b"and more")))).unwrap().unwrap())
            .collect();
        assert!(exported[0].is_some() && exported[0] == exported[1]);
        let version = self.link(0).version;
        assert_eq!(version, self.link(1).version);
    }

    fn only(&mut self, version: u16, suite: u16) {
        for n in 0..2 {
            let config = &mut self.link(n).config;
            (config.first, config.last) = (version, version);
            if version < TLS_1_3 {
                config.suites = vec![(suite, false)];
            }
            (config.has_client_psk, config.has_server_psk) = (true, true);
        }
    }
}

fn names_of(suites: &[(u16, bool)]) -> Vec<&'static str> {
    suites.iter().map(|s| Suite::known(s.0).name).collect()
}

#[test]
fn a_list_of_suites_is_read_as_the_library_does() {
    let all = |text: &str| listed(text.as_bytes(), true, &mut Errors::default()).0.unwrap();
    assert!(all("ALL").len() > 10 && !names_of(&all("ALL")).contains(&"DES-CBC3-SHA"));
    assert!(names_of(&all("DEFAULT:!aRSA")).iter().all(|n| !n.contains("RSA-AES") || n.contains("ECDSA")));
    let text = "[ECDHE-RSA-AES128-GCM-SHA256|ECDHE-RSA-CHACHA20-POLY1305]:AES128-SHA";
    assert_eq!(all(text).iter().map(|s| s.1).collect::<Vec<_>>(), [true, false, false]);
    let mut errors = Errors::default();
    assert_eq!(listed(b"ALL:what", true, &mut errors).0, None);
    assert_eq!(errors.0[0].text(), "error:1000009e:SSL routines:OPENSSL_internal:INVALID_COMMAND");
}

/// Every suite in every version that has it, with the certificate that it needs.
#[test]
fn both_sides_agree_by_every_suite() {
    let (rsa, ec) = (with_rsa(), with_ec());
    let all = listed(b"ALL:3DES", true, &mut Errors::default()).0.unwrap();
    for suite in all.into_iter().map(|s| Suite::known(s.0)) {
        for version in TLS_1..=TLS_1_2 {
            if !suite.is_for(version) {
                continue;
            }
            let mut pair = Pair::new();
            pair.only(version, suite.number);
            if suite.by != By::Shared {
                pair.link(1).config.credential = if suite.by == By::Ecdsa { ec.clone() } else { rsa.clone() };
            }
            pair.goes_both_ways();
            let session = pair.link(0).current_session().unwrap();
            let session = pair.tls.session(session).unwrap();
            assert_eq!((session.suite, session.version), (suite.number, version));
            assert_eq!(session.group == 0, suite.agreed != Agreed::Ecdhe, "{}", suite.name);
            let verified = pair.asked[0].iter().any(|a| matches!(a, Ask::Verify { .. }));
            assert_eq!(verified, suite.by != By::Shared);
        }
    }
}

#[test]
fn both_sides_agree_in_tls_1_3() {
    for (mine, client) in [(with_rsa(), None), (with_ec(), Some(with_rsa())), (with_rsa(), Some(with_ec()))] {
        let mut pair = Pair::new();
        pair.link(1).config.credential = mine;
        let is_asked = client.is_some();
        if let Some(client) = client {
            pair.link(0).config.credential = client;
            pair.link(1).config.verifies = 3;
        } else {
            pair.link(1).config.verifies = 0;
        }
        pair.goes_both_ways();
        assert_eq!(pair.link(0).version, TLS_1_3);
        let n = pair.link(1).established.unwrap();
        let session = pair.tls.session(n).unwrap();
        assert_eq!((session.suite, session.verified), (0x1301, FINE));
        assert_eq!(session.certificates.len(), is_asked as usize);
    }
}

/// Ed25519 isn't among the ways that the library takes by itself.
#[test]
fn a_key_that_the_other_takes_no_signature_of_is_refused() {
    let mut pair = Pair::new();
    pair.link(1).config.credential = with_ec();
    pair.link(1).config.verifies = 3;
    pair.link(0).config.credential = credential(Private::Ed25519([7; 32]));
    let [client, _] = pair.shakes();
    assert_eq!(client.unwrap_err().0[0].reason, "NO_COMMON_SIGNATURE_ALGORITHMS");
}

#[test]
fn a_client_may_be_asked_who_it_is() {
    let mut pair = Pair::new();
    pair.only(TLS_1_2, 0xc02f);
    pair.link(1).config.credential = with_rsa();
    pair.link(1).config.verifies = 3;
    pair.link(0).config.credential = with_ec();
    pair.goes_both_ways();
    assert!(pair.asked[1].iter().any(|a| matches!(a, Ask::Verify { .. })));
    // And one that has none is refused.
    pair.link(0).config.credential = Credential::default();
    pair.connects();
    let [_, server] = pair.shakes();
    assert_eq!(server.unwrap_err().0[0].reason, "PEER_DID_NOT_RETURN_A_CERTIFICATE");
}

/// By the server's own cache and by a ticket up to TLS 1.2, and by a ticket in 1.3.
#[test]
fn a_session_goes_on_in_the_next_connection() {
    for (version, tickets) in [(TLS_1_2, false), (TLS_1_2, true), (TLS_1_3, true)] {
        let mut pair = Pair::new();
        pair.only(version, 0xc02f);
        pair.link(1).config.credential = with_rsa();
        if !tickets {
            let context = pair.context;
            pair.tls.contexts.get_mut(&context).unwrap().of.options |= options::NO_TICKET;
            pair.connects();
        }
        pair.goes_both_ways();
        assert!(!pair.link(0).is_reused);
        let mut told = pair.asked[0].iter().filter_map(|a| if let Ask::NewSession(n) = a { Some(*n) } else { None });
        let session = told.next_back().expect("a session to keep");
        pair.now += 60;
        pair.connects();
        pair.link(0).session = Some(session);
        pair.goes_both_ways();
        assert!(pair.link(0).is_reused && pair.link(1).is_reused, "{version:x}");
    }
}

/// The server has no group that the client guessed, so the client has to say hello again.
#[test]
fn a_server_asks_for_another_group() {
    let mut pair = Pair::new();
    pair.link(1).config.credential = with_ec();
    pair.link(0).config.groups = vec![X25519, P_256];
    pair.link(1).config.groups = vec![P_256];
    pair.goes_both_ways();
    let n = pair.link(0).established.unwrap();
    assert_eq!(pair.tls.session(n).unwrap().group, P_256);
    // Each goes on with a session of before in the same way.
    let told = pair.asked[0].iter().rev().find_map(|a| if let Ask::NewSession(n) = a { Some(*n) } else { None });
    pair.connects();
    pair.link(0).session = told;
    pair.goes_both_ways();
    assert!(pair.link(0).is_reused && pair.link(1).is_reused);
}

#[test]
fn what_goes_wrong_is_told_to_both() {
    let mut pair = Pair::new();
    pair.link(1).config.credential = with_ec();
    pair.link(0).config.last = TLS_1_1;
    pair.link(1).config.first = TLS_1_2;
    let [client, server] = pair.shakes().map(|r| r.unwrap_err().0);
    assert_eq!(server[0].text(), "error:100000f0:SSL routines:OPENSSL_internal:UNSUPPORTED_PROTOCOL");
    assert_eq!(client[0].text(), "error:1000042e:SSL routines:OPENSSL_internal:TLSV1_ALERT_PROTOCOL_VERSION");
}

#[test]
fn a_protocol_is_chosen_and_the_end_is_told() {
    for version in [TLS_1_2, TLS_1_3] {
        let mut pair = Pair::new();
        pair.only(version, 0xc02b);
        pair.link(1).config.credential = with_ec();
        pair.link(0).config.protocols = b"\x08http/1.1\x02h2".to_vec();
        pair.link(1).config.serves = Some(b"\x02h2\x08http/1.1".to_vec());
        pair.link(0).name = Some(b"example.com".to_vec());
        pair.goes_both_ways();
        assert_eq!([0, 1].map(|n| pair.link(n).protocol.clone()), [b"h2"; 2]);
        assert_eq!(pair.link(1).asked_name.as_deref(), Some(&b"example.com"[..]));
        assert_eq!(pair.calls(0, |step| step.shuts()), Some(Ok(false)));
        pair.carries();
        assert_eq!(pair.calls(1, |step| step.reads(10, false)), Some(Err(Errors::default())));
        assert_eq!(pair.link(1).shut(), 2);
        assert_eq!(pair.calls(1, |step| step.shuts()), Some(Ok(true)));
        pair.carries();
        assert_eq!(pair.calls(0, |step| step.shuts()), Some(Ok(true)));
    }
}

/// What a server gives out to hide a name by, for a key of its own.
fn to_hide_by(secret: &[u8; 32], name: &str) -> Vec<u8> {
    let key = x25519_public(secret);
    let held =
        [&[7, 0, 0x20], &with2(&key)[..], &with2(&[0, 1, 0, 1, 0, 1, 0, 3]), &[40], &with1(name.as_bytes()), &[0, 0]];
    [&[0xfe, 0x0d], &with2(&held.concat())[..]].concat()
}

impl Pair {
    /// A client that hides a name by one key from a server that has that one or another.
    fn hiding(theirs: &[u8; 32], own: Option<[u8; 32]>) -> Pair {
        let mut pair = Pair::new();
        pair.link(1).config.credential = with_ec();
        let opener = own.map(|own| Opener::new(&own, &to_hide_by(&own, "front.example")).unwrap());
        pair.tls.contexts.get_mut(&pair.context).unwrap().of.opener = opener;
        pair.hides(theirs);
        pair
    }

    fn hides(&mut self, by: &[u8; 32]) {
        assert!(self.link(0).sets_ech(&with2(&to_hide_by(by, "front.example"))));
        assert!(self.link(0).sets_name(Some(b"secret.example")));
    }
}

const ITS: [u8; 32] = [3; 32];

#[test]
fn a_hidden_hello_is_read_by_who_has_the_key() {
    for (asks_again, in_session) in [(false, false), (true, false), (false, true), (true, true)] {
        let mut pair = Pair::hiding(&ITS, Some(ITS));
        if in_session {
            pair.goes_both_ways();
            let old = pair.asked[0].iter().rev().find_map(|a| match a {
                Ask::NewSession(n) => Some(*n),
                _ => None,
            });
            pair.connects();
            pair.hides(&ITS);
            pair.link(0).session = old;
        }
        if asks_again {
            pair.link(1).config.groups = vec![P_256];
        }
        assert!(pair.calls(0, |step| step.handshakes()).is_none());
        let wire = &pair.tls.wires[&pair.wires[0]].goes;
        let has = |name: &[u8]| wire.windows(name.len()).any(|w| w == name);
        assert!(has(b"front.example") && !has(b"secret.example"));
        pair.goes_both_ways();
        assert_eq!(pair.link(1).asked_name.as_deref(), Some(&b"secret.example"[..]));
        assert_eq!([0, 1].map(|n| pair.link(n).hidden), [Hidden::Read; 2]);
        assert_eq!([0, 1].map(|n| pair.link(n).is_reused), [in_session; 2]);
    }
}

#[test]
fn a_client_is_told_by_what_else_it_could_hide_its_hello() {
    let own = [4; 32];
    for (own, asks_again) in [(Some(own), false), (Some(own), true), (None, false), (None, true)] {
        let mut pair = Pair::hiding(&ITS, own);
        if asks_again {
            pair.link(1).config.groups = vec![P_256];
        }
        let [client, _] = pair.shakes();
        assert_eq!(client.unwrap_err().0[0].reason, "ECH_REJECTED");
        let configs = own.map_or(vec![], |own| with2(&to_hide_by(&own, "front.example")));
        assert_eq!(pair.link(0).retry_configs(), Some(&configs[..]));
        assert_eq!(pair.link(0).name_instead(), Some(&b"front.example"[..]));
        assert_eq!(pair.link(1).asked_name.as_deref(), Some(&b"front.example"[..]));
    }
}

#[test]
fn what_hides_nothing_may_look_as_if_it_did() {
    for (last, asks_again) in [(TLS_1_3, false), (TLS_1_3, true), (TLS_1_2, false)] {
        let mut pair = Pair::hiding(&ITS, Some(ITS));
        pair.link(0).config.ech = None;
        pair.link(0).config.greases_ech = true;
        pair.link(1).config.last = last;
        if asks_again {
            pair.link(1).config.groups = vec![P_256];
        }
        pair.goes_both_ways();
        assert_eq!([0, 1].map(|n| pair.link(n).hidden), [Hidden::Not, Hidden::Refused]);
    }
}

#[test]
fn a_server_that_speaks_no_new_version_reads_nothing_hidden() {
    let mut pair = Pair::hiding(&ITS, None);
    pair.link(1).config.last = TLS_1_2;
    let [client, _] = pair.shakes();
    assert_eq!(client.unwrap_err().0[0].reason, "ECH_REJECTED");
    assert_eq!(pair.link(0).retry_configs(), Some(&[][..]));
}

#[test]
fn what_a_server_gives_out_to_hide_by_is_looked_at() {
    let good = to_hide_by(&ITS, "front.example");
    let mut link = Pair::hiding(&ITS, None);
    let link = link.link(0);
    let mut other = good.clone();
    other[0] = 1;
    // One of another kind is passed over, but all have to be there, and there has to be one.
    assert!(link.sets_ech(&with2(&[other, good.clone()].concat())));
    for bad in [vec![], vec![0, 0], good.clone(), with2(&good[..good.len() - 1]), [with2(&good), vec![0]].concat()] {
        assert!(!link.sets_ech(&bad));
    }
    assert!(Opener::new(&ITS, &good).is_some() && Opener::new(&[4; 32], &good).is_none());
    for name in ["a..b", "-a", "a-", "1.2.3.4", "a.0x1f", "a_b", "a."] {
        assert!(Opener::new(&ITS, &to_hide_by(&ITS, name)).is_none(), "{name}");
    }
}

impl Pair {
    /// A client and a server that each have a password, and how often who doesn't know it may guess.
    fn with_passwords(of_client: &[u8], of_server: &[u8], left: [u32; 2]) -> Pair {
        let mut pair = Pair::new();
        let context = pair.context;
        for (n, word) in [of_client, of_server].into_iter().enumerate() {
            pair.tls.contexts.get_mut(&context).unwrap().of.passwords.clear();
            let password = Password::new(n == 0, word, [b"about", b"client", b"server"], left[n]);
            pair.goes(|tls, outside| tls.adds_password(outside, context, password));
            let all = pair.tls.contexts[&context].of.passwords.clone();
            pair.link(n).config.passwords = all;
            // Connections are all that holds the other's.
            pair.link(1 - n).config.verifies = 0;
        }
        pair
    }

    fn left(&self) -> [u32; 2] {
        self.links.map(|n| self.tls.passwords[&self.tls.links[&n].config.passwords[0]].left)
    }
}

#[test]
fn a_password_stands_for_certificates() {
    let mut pair = Pair::with_passwords(b"a word", b"a word", [1, 1]);
    pair.goes_both_ways();
    assert_eq!(pair.left(), [1, 1]);
    assert!(!pair.asked.iter().flatten().any(|a| matches!(a, Ask::Verify { .. } | Ask::NewSession(_))));
}

#[test]
fn guesses_of_a_password_are_counted() {
    let mut pair = Pair::with_passwords(b"a ward", b"a word", [5, 2]);
    for (n, (client, server)) in [
        // The server enciphers already, unlike the client with its alert.
        ("DECODE_ERROR", "BAD_PACKET_LENGTH"),
        ("DECODE_ERROR", "BAD_PACKET_LENGTH"),
        ("TLSV1_ALERT_INTERNAL_ERROR", "PAKE_EXHAUSTED"),
    ]
    .into_iter()
    .enumerate()
    {
        let told = pair.shakes().map(|r| r.unwrap_err().0[0].reason.clone());
        assert_eq!(told, [client, server]);
        assert_eq!(pair.left(), [[4, 1], [3, 0], [3, 0]][n]);
        pair.connects();
    }
}

#[test]
fn a_password_needs_someone_who_knows_of_it() {
    let mut pair = Pair::with_passwords(b"a word", b"a word", [1, 1]);
    pair.link(1).config.passwords.clear();
    pair.link(1).config.credential = with_ec();
    // It says nothing of signatures, so a server with a certificate has none to go on with.
    let [client, server] = pair.shakes().map(|r| r.unwrap_err().0[0].reason.clone());
    assert_eq!([&client[..], &server], ["SSLV3_ALERT_HANDSHAKE_FAILURE", "NO_COMMON_SIGNATURE_ALGORITHMS"]);
    let mut pair = Pair::with_passwords(b"a word", b"a word", [1, 1]);
    pair.link(1).config.last = TLS_1_2;
    pair.link(1).config.credential = with_ec();
    assert!(pair.shakes().iter().all(Result::is_err));
    let mut pair = Pair::with_passwords(b"a word", b"a word", [1, 1]);
    pair.link(0).config.passwords.clear();
    let [_, server] = pair.shakes().map(|r| r.unwrap_err().0[0].reason.clone());
    assert_eq!(server, "PEER_PAKE_MISMATCH");
}
