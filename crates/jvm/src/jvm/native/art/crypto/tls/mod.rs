//! TLS as Java's code knows it: what a connection is told to be like and what it tells of itself. What happens on it is in
//! `engine.rs`, and what can be learned of a certificate from a stapled answer (OCSP) in `ocsp.rs`.

mod code;
mod engine;
mod ocsp;

use super::errors::{gone, null, says, ARGUMENT, KEY};
use super::keys::Key;
use super::x509::text_of;
use super::{Objects, Thing};
use crate::jvm::Trouble;
use determino_base::crypto::digests::Stream;
use determino_base::crypto::tls::errors::{Errors, Told};
use determino_base::crypto::tls::hidden::{Hidden, Opener};
use determino_base::crypto::tls::signatures::{key_type, Private};
use determino_base::crypto::tls::suites::{listed, Suite};
use determino_base::crypto::tls::{
    groups, link, options, sessions, Context, Link, Outside, Password, Session, Step, TIMEOUT,
};
pub(super) use engine::{Engine, Running};
use serde::{Deserialize, Serialize};

const IO: &str = "java/io/IOException";
const SSL: &str = "javax/net/ssl/SSLException";

/// A suite's address is this and its number.
const SUITES: i64 = 0x1_0000;

/// What `%p` shows for an error that has no more to say about it: where the library has an empty text.
const NO_DATA: i64 = 0x7a_5c00_1234;

/// Each by its name in `NativeCrypto`.
#[allow(non_camel_case_types, clippy::upper_case_acronyms)]
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Links {
    SSL_CTX_new,
    SSL_CTX_free,
    SSL_CTX_set_session_id_context,
    SSL_CTX_set_timeout,
    SSL_CTX_ech_enable_server,
    SSL_CTX_set_spake_credential,
    SSL_new,
    SSL_free,
    SSL_interrupt,
    setLocalCertsAndPrivateKey,
    SSL_set_client_CA_list,
    SSL_set_mode,
    SSL_clear_mode,
    SSL_get_mode,
    SSL_set_options,
    SSL_clear_options,
    SSL_get_options,
    SSL_set_protocol_versions,
    SSL_enable_signed_cert_timestamps,
    SSL_get_signed_cert_timestamp_list,
    SSL_set_signed_cert_timestamp_list,
    SSL_enable_ocsp_stapling,
    SSL_get_ocsp_response,
    SSL_set_ocsp_response,
    SSL_get_tls_unique,
    SSL_export_keying_material,
    SSL_use_psk_identity_hint,
    set_SSL_psk_client_callback_enabled,
    set_SSL_psk_server_callback_enabled,
    SSL_set_cipher_lists,
    SSL_get_ciphers,
    SSL_set_accept_state,
    SSL_set_connect_state,
    SSL_set_verify,
    SSL_set_session,
    SSL_get1_session,
    SSL_set_session_creation_enabled,
    SSL_session_reused,
    SSL_accept_renegotiations,
    SSL_set_tlsext_host_name,
    SSL_get_servername,
    SSL_get_current_cipher,
    SSL_get_version,
    SSL_set1_groups,
    SSL_get_curve_name,
    SSL_get0_peer_certificates,
    SSL_get_shutdown,
    SSL_get_time,
    SSL_set_timeout,
    SSL_get_timeout,
    SSL_session_id,
    SSL_get_signature_algorithm_key_type,
    SSL_SESSION_session_id,
    SSL_SESSION_get_time,
    SSL_SESSION_get_timeout,
    SSL_SESSION_get_version,
    SSL_SESSION_cipher,
    SSL_SESSION_should_be_single_use,
    SSL_SESSION_up_ref,
    SSL_SESSION_free,
    i2d_SSL_SESSION,
    d2i_SSL_SESSION,
    SSL_CIPHER_get_kx_name,
    get_cipher_names,
    get_ocsp_single_extension,
    SSL_BIO_new,
    SSL_get_error,
    SSL_clear_error,
    SSL_pending_readable_bytes,
    SSL_pending_written_bytes_in_BIO,
    SSL_max_seal_overhead,
    setApplicationProtocols,
    setHasApplicationProtocolSelector,
    getApplicationProtocol,
    usesBoringSsl_FIPS_mode,
    SSL_set_enable_ech_grease,
    SSL_set1_ech_config_list,
    SSL_get0_ech_name_override,
    SSL_get0_ech_retry_configs,
    SSL_ech_accepted,
    SSL_ECH_KEYS_new,
    SSL_ECH_KEYS_up_ref,
    SSL_ECH_KEYS_free,
}

/// An error as Conscrypt tells it with all that the library had to say: `outcome` is what it gave for the call.
fn told(link: i64, outcome: i32, says: &str, class: &'static str, errors: &Errors) -> Trouble {
    let of_outcome = match outcome {
        0 if errors.0.is_empty() => "OK",
        0 => "",
        1 => "Failure in SSL library, usually a protocol error",
        // Nobody has set C's `errno`.
        5 => "I/O error during system call, Success",
        2 => "SSL_ERROR_WANT_READ occurred. You should never see this.",
        3 => "SSL_ERROR_WANT_WRITE occurred. You should never see this.",
        6 => "SSL_ERROR_ZERO_RETURN occurred. You should never see this.",
        _ => "Unknown SSL error",
    };
    let mut text = format!("{says}: ssl={link:#x}: {of_outcome}");
    if outcome < 2 {
        for e in &errors.0 {
            // That it is a text, and was allocated.
            let (at, flags) = (NO_DATA, if e.has_more { 3 } else { 0 });
            text += &format!("\n{} ({}:{} {at:#x}:{flags:#010x})", e.text(), e.file, e.line);
        }
    }
    let class = match outcome {
        1 if errors.0.first().is_some_and(|e| e.reason == "ECH_REJECTED") => {
            "com/android/org/conscrypt/EchRejectedException"
        }
        1 => "javax/net/ssl/SSLProtocolException",
        _ => class,
    };
    Trouble::Throw(class, Some(text))
}

/// The same with only the oldest of them, as most methods tell it.
fn first_of(errors: &[Told], class: &'static str) -> Trouble {
    says(class, &errors.first().map_or("Unknown BoringSSL error".into(), |e| e.text()))
}

fn stop<T>(what: &str) -> Result<T, Trouble> {
    Err(crate::guest::Stop(format!("{what} on Android isn't modelled")).into())
}

/// How the library's TLS gets at one of its keys.
fn private(key: Key) -> Result<Private, Trouble> {
    Ok(match key {
        Key::Rsa(k) if k.d.is_none() => return stop("TLS with an RSA key that has no private part"),
        Key::Rsa(k) => Private::Rsa(k),
        Key::Ec(k) => match k.parts() {
            (curve, Some(secret)) => Private::Ec(curve, secret),
            _ => return stop("TLS with a key of an elliptic curve that has no private part"),
        },
        Key::Ed25519(Some(secret), _) => Private::Ed25519(secret),
        Key::MlDsa(set, Some(seed), _) => Private::MlDsa(set, seed),
        Key::JavasRsa(k, object) => Private::ElsewhereRsa(object, k.size()),
        Key::JavasEc(curve, object) => Private::ElsewhereEc(object, curve),
        _ => return stop("TLS with a key that can't sign"),
    })
}

impl Objects {
    fn link(&mut self, n: i64) -> Result<&mut Link, Trouble> {
        if n == 0 {
            return Err(null(Some("ssl == null")));
        }
        self.tls.links.get_mut(&n).ok_or_else(|| gone("a connection"))
    }

    fn context_of(&mut self, n: i64) -> Result<&mut Context, Trouble> {
        if n == 0 {
            return Err(null(Some("ssl_ctx == null")));
        }
        self.tls.contexts.get_mut(&n).map(|c| &mut c.of).ok_or_else(|| gone("a context of connections"))
    }

    fn session(&mut self, n: i64) -> Result<&mut Session, Trouble> {
        if n == 0 {
            return Err(null(Some("ssl_session == null")));
        }
        self.tls.sessions.get_mut(&n).map(|s| &mut s.of).ok_or_else(|| gone("a session of TLS"))
    }

    fn session_of(&mut self, link: i64) -> Result<Option<&mut Session>, Trouble> {
        match self.link(link)?.current_session() {
            Some(n) => self.session(n).map(Some),
            None => Ok(None),
        }
    }

    /// One more, or one fewer, that holds a session.
    fn holds_session(&mut self, n: i64, more: bool) -> Result<(), Trouble> {
        self.session(n)?;
        let held = &mut self.tls.sessions.get_mut(&n).expect("looked at just before").outside;
        *held = if more { *held + 1 } else { held.checked_sub(1).ok_or_else(|| gone("a session of TLS"))? };
        self.tls.sweeps();
        Ok(())
    }

    /// Something that neither draws nor looks at the clock.
    fn with_link<T>(&mut self, n: i64, goes: impl FnOnce(&mut Step) -> T) -> Result<T, Trouble> {
        self.link(n)?;
        let mut outside = Outside { now: 0, random: &mut Stream::new(&[]), last: &mut self.last };
        Ok(self.tls.with(n, &mut outside, goes).expect("looked at just before"))
    }

    /// Of arrays: none of them may be null.
    fn all_of(&mut self, n: i64) -> Result<Option<Vec<Vec<u8>>>, Trouble> {
        let Some(Thing::Parts(all)) = self.things.remove(&n) else { return Ok(None) };
        let missing = || null(Some("array == null"));
        all.into_iter().map(|one| one.ok_or_else(missing)).collect::<Result<_, _>>().map(Some)
    }

    fn adds_java_text(&mut self, text: Option<Vec<u8>>) -> Result<Option<i64>, Trouble> {
        text.map_or(Ok(Some(0)), |t| self.adds_bytes(text_of(&t)))
    }

    /// Null for an empty one, too.
    fn adds_some(&mut self, bytes: Vec<u8>) -> Result<Option<i64>, Trouble> {
        if bytes.is_empty() {
            return Ok(Some(0));
        }
        self.adds_bytes(bytes)
    }
}

/// As the library cuts a number that Java has as a `long`.
fn word(n: i64) -> u32 {
    n as u32
}

impl Links {
    pub(super) fn named(name: &str) -> Option<Links> {
        use serde::de::value::{Error, StrDeserializer};
        Links::deserialize(StrDeserializer::<Error>::new(name)).ok()
    }

    /// An array that isn't there comes as 0.
    pub(super) fn goes(self, all: &mut Objects, a: &[i64]) -> Result<Option<i64>, Trouble> {
        use Links::*;
        let none = Ok(None);
        let yes = |is: bool| Ok(Some(is as i64));
        let number = |n: i64| Ok(Some(n));
        match self {
            SSL_CTX_new => {
                let options = options::LEGACY_SERVERS | options::NO_TICKET;
                let own = 8 | options::PARTIAL_WRITE | options::FALSE_START | options::MOVING_BUFFER;
                let context = Context { options, mode: own, ..Context::default() };
                let mut outside = Outside { now: 0, random: &mut Stream::new(&[]), last: &mut all.last };
                number(all.tls.adds_context(&mut outside, context))
            }
            SSL_CTX_free => {
                all.context_of(a[0])?;
                let held = &mut all.tls.contexts.get_mut(&a[0]).expect("looked at just before").outside;
                *held = held.checked_sub(1).ok_or_else(|| gone("a context of connections"))?;
                all.tls.sweeps();
                none
            }
            SSL_CTX_set_session_id_context => {
                all.context_of(a[0])?;
                let id = all.needed(a[1])?;
                if id.len() > sessions::ID_SIZE {
                    return Err(says(ARGUMENT, "length > SSL_MAX_SSL_SESSION_ID_LENGTH"));
                }
                all.context_of(a[0])?.session_context = id;
                none
            }
            SSL_CTX_set_timeout => {
                let to = if word(a[1]) == 0 { TIMEOUT } else { word(a[1]) };
                number(std::mem::replace(&mut all.context_of(a[0])?.timeout, to) as i64)
            }
            SSL_CTX_ech_enable_server => {
                all.context_of(a[0])?;
                for (n, what) in [(a[1], "key"), (a[2], "config")] {
                    if n == 0 {
                        return Err(null(Some(&format!("Null pointer, {what} bytes"))));
                    }
                }
                let (key, config) = (all.needed(a[1])?, all.needed(a[2])?);
                let Some(opener) = Opener::new(&key, &config) else { return Err(says(KEY, "Key config error")) };
                all.context_of(a[0])?.opener = Some(opener);
                number(1)
            }
            SSL_CTX_set_spake_credential => {
                if a[6] == 0 {
                    return stop("a password for no context, which ends Android's process");
                }
                all.context_of(a[6])?;
                if a[..4].contains(&0) {
                    return Err(null(Some("Input parameters cannot be null")));
                }
                let mut of = |n: usize| all.needed(a[n]);
                let (about, word_of, client, server) = (of(0)?, of(1)?, of(2)?, of(3)?);
                let password = Password::new(a[4] != 0, &word_of, [&about, &client, &server], word(a[5]));
                let mut outside = Outside { now: 0, random: &mut Stream::new(&[]), last: &mut all.last };
                all.tls.adds_password(&mut outside, a[6], password);
                none
            }
            SSL_new => {
                all.context_of(a[0])?;
                let mut outside = Outside { now: 0, random: &mut Stream::new(&[]), last: &mut all.last };
                number(all.tls.adds_link(&mut outside, a[0]))
            }
            SSL_free => {
                all.link(a[0])?;
                all.tls.links.remove(&a[0]);
                all.tls.sweeps();
                none
            }
            // Only who waits for a file's bytes is woken, and nobody does.
            SSL_interrupt => none,
            setLocalCertsAndPrivateKey => {
                all.link(a[0])?;
                let certificates = match &mut all.things.get(&a[1]) {
                    None => return Err(null(Some("certificates == null"))),
                    Some(Thing::Parts(p)) if p.is_empty() => return Err(says(ARGUMENT, "certificates.length == 0")),
                    _ if a[2] == -1 => return Err(null(Some("privateKey == null"))),
                    _ if a[2] == 0 => return Err(null(Some("ref == null"))),
                    _ => a[1],
                };
                let certificates = all.all_of(certificates)?.expect("looked at just before");
                let key = private(all.key(a[2])?)?;
                let link = all.link(a[0])?;
                let mut errors = Errors::default();
                if !link.config.credential.sets(certificates, key, &mut errors) {
                    return Err(told(a[0], 0, "Error configuring certificate", SSL, &errors));
                }
                none
            }
            SSL_set_client_CA_list => {
                all.link(a[0])?;
                let Some(names) = all.all_of(a[1])? else { return Err(null(Some("principals == null"))) };
                if names.is_empty() {
                    return Err(says(ARGUMENT, "principals.length == 0"));
                }
                all.link(a[0])?.config.issuers = names;
                none
            }
            SSL_set_mode | SSL_clear_mode | SSL_get_mode => {
                let mode = &mut all.link(a[0])?.mode;
                match self {
                    SSL_set_mode => *mode |= word(a[1]),
                    SSL_clear_mode => *mode &= !word(a[1]),
                    _ => {}
                }
                number(*mode as i64)
            }
            SSL_set_options | SSL_clear_options | SSL_get_options => {
                let options = &mut all.link(a[0])?.options;
                match self {
                    SSL_set_options => *options |= word(a[1]),
                    SSL_clear_options => *options &= !word(a[1]),
                    _ => {}
                }
                number(*options as i64)
            }
            SSL_set_protocol_versions => {
                let link = all.link(a[0])?;
                let (first, last) = (link.sets_version(false, a[1] as u16), link.sets_version(true, a[2] as u16));
                if !(first && last) {
                    link.errors = Errors::default();
                }
                yes(first && last)
            }
            SSL_enable_signed_cert_timestamps => {
                all.link(a[0])?.config.wants_scts = true;
                none
            }
            SSL_enable_ocsp_stapling => {
                all.link(a[0])?.config.wants_ocsp = true;
                none
            }
            SSL_get_signed_cert_timestamp_list | SSL_get_ocsp_response => {
                let by_client = !all.link(a[0])?.is_server();
                let bytes = all.session_of(a[0])?.filter(|_| by_client).and_then(|s| match self {
                    SSL_get_ocsp_response => s.ocsp.clone(),
                    _ => s.scts.clone(),
                });
                all.adds_some(bytes.unwrap_or_default())
            }
            SSL_set_signed_cert_timestamp_list => {
                all.link(a[0])?;
                let list = all.needed(a[1])?;
                let link = all.link(a[0])?;
                // Nobody is told.
                if !link.sets_scts(&list) {
                    link.errors = Errors::default();
                }
                none
            }
            SSL_set_ocsp_response => {
                all.link(a[0])?;
                let answer = all.needed(a[1])?;
                all.link(a[0])?.config.credential.ocsp = Some(answer);
                none
            }
            SSL_get_tls_unique => {
                all.link(a[0])?;
                let unique = all.tls.links[&a[0]].unique(&all.tls);
                let unique = unique[..unique.len().min(16)].to_vec();
                all.adds_some(unique)
            }
            SSL_export_keying_material => {
                all.link(a[0])?;
                let label = all.needed(a[1])?;
                let context = all.bytes(a[2]);
                let (Ok(size), Ok(label)) = (usize::try_from(a[3]), String::from_utf8(label)) else {
                    return stop("keys from TLS of a size below 0, or by a name that isn't UTF-8");
                };
                let made = all.with_link(a[0], |step| {
                    let made = step.exports(size, &label, context.as_deref());
                    made.ok_or_else(|| std::mem::take(&mut step.link.errors))
                })?;
                all.adds_bytes(made.map_err(|e| first_of(&e.0, SSL))?)
            }
            SSL_use_psk_identity_hint => {
                let hint = all.bytes(a[1]);
                let link = all.link(a[0])?;
                if link.sets_hint(hint.as_deref()) {
                    return none;
                }
                let errors = std::mem::take(&mut link.errors);
                Err(told(a[0], 1, "Failed to set PSK identity hint", SSL, &errors))
            }
            set_SSL_psk_client_callback_enabled => {
                all.link(a[0])?.config.has_client_psk = a[1] != 0;
                none
            }
            set_SSL_psk_server_callback_enabled => {
                all.link(a[0])?.config.has_server_psk = a[1] != 0;
                none
            }
            SSL_set_cipher_lists => {
                all.link(a[0])?;
                let Some(Thing::Parts(names)) = all.things.remove(&a[1]) else {
                    return Err(null(Some("cipherSuites == null")));
                };
                let names: Option<Vec<_>> = names.into_iter().collect();
                let names = names.ok_or_else(|| null(None))?;
                let text = match names.is_empty() {
                    true => vec![],
                    false => [b"!SSLv2:".to_vec(), names.join(&b':')].concat(),
                };
                let (suites, has_some) = listed(&text, false, &mut Errors::default());
                if let Some(suites) = suites {
                    all.link(a[0])?.config.suites = suites;
                }
                if !has_some && !names.is_empty() {
                    return Err(says(ARGUMENT, "Illegal cipher suite strings."));
                }
                none
            }
            SSL_get_ciphers => {
                let suites = all.link(a[0])?.config.suites.iter().map(|s| SUITES + s.0 as i64).collect();
                all.adds_numbers(suites)
            }
            SSL_set_accept_state | SSL_set_connect_state => {
                all.link(a[0])?.side = Some(self == SSL_set_accept_state);
                none
            }
            SSL_set_verify => {
                all.link(a[0])?.config.verifies = a[1] as u32;
                none
            }
            SSL_set_session => {
                if !all.link(a[0])?.is_fresh() {
                    return stop("a TLS session that is set after the handshake began, which ends the process");
                }
                if a[1] != 0 {
                    all.session(a[1])?;
                }
                all.link(a[0])?.session = Some(a[1]).filter(|n| *n != 0);
                all.tls.sweeps();
                none
            }
            SSL_get1_session => {
                let Some(n) = all.link(a[0])?.current_session() else { return number(0) };
                all.holds_session(n, true)?;
                number(n)
            }
            SSL_set_session_creation_enabled => {
                let mode = &mut all.link(a[0])?.mode;
                *mode = *mode & !options::NO_SESSIONS | if a[1] == 0 { options::NO_SESSIONS } else { 0 };
                none
            }
            SSL_session_reused => yes(all.link(a[0])?.is_reused),
            SSL_accept_renegotiations => {
                all.link(a[0])?.config.renegotiates = true;
                none
            }
            SSL_set_tlsext_host_name => {
                all.link(a[0])?;
                let name = all.needed(a[1])?;
                let link = all.link(a[0])?;
                if link.sets_name(Some(&name)) {
                    return none;
                }
                let errors = std::mem::take(&mut link.errors);
                Err(told(a[0], 0, "Error setting host name", SSL, &errors))
            }
            SSL_get_servername => {
                let link = all.link(a[0])?;
                let name = link.name.clone().or_else(|| link.asked_name.clone());
                all.adds_java_text(name)
            }
            SSL_get_current_cipher => {
                let name = all.session_of(a[0])?.and_then(|s| Suite::by_number(s.suite)).map(|s| s.standard);
                all.adds_java_text(name.map(|n| n.into()))
            }
            SSL_get_version => {
                let version = all.link(a[0])?.told_version();
                all.adds_java_text(Some(sessions::version_name(version).into()))
            }
            SSL_set1_groups => {
                all.link(a[0])?;
                let given = all.bytes(a[1]).ok_or_else(|| null(Some("groups == null")))?;
                let numbers = given.chunks_exact(4).map(|n| i32::from_le_bytes(n.try_into().expect("four")) as i64);
                let link = all.link(a[0])?;
                if !link.sets_groups(&numbers.collect::<Vec<_>>()) {
                    link.errors = Errors::default();
                    return Err(says(SSL, "Error parsing groups"));
                }
                none
            }
            SSL_get_curve_name => {
                let name = all.session_of(a[0])?.and_then(|s| groups::name(s.group));
                all.adds_java_text(name.map(|n| n.into()))
            }
            SSL_get0_peer_certificates => {
                let those = all.session_of(a[0])?.map(|s| s.certificates.clone()).unwrap_or_default();
                if those.is_empty() {
                    return number(0);
                }
                number(all.adds(Thing::Parts(those.into_iter().map(Some).collect())))
            }
            SSL_get_shutdown => number(all.link(a[0])?.shut() as i64),
            SSL_get_time => number(all.session_of(a[0])?.map_or(0, |s| s.time as i64 * 1000)),
            SSL_get_timeout => number(all.session_of(a[0])?.map_or(0, |s| s.timeout as i64 * 1000)),
            SSL_set_timeout => {
                let Some(session) = all.session_of(a[0])? else { return number(0) };
                let seconds = (a[1] / 1000).clamp(0, i32::MAX as i64) as u32;
                (session.timeout, session.most_timeout) = (seconds, seconds);
                number(1)
            }
            SSL_session_id => {
                let id = all.session_of(a[0])?.map(|s| s.id.clone());
                all.adds_some(id.unwrap_or_default())
            }
            SSL_get_signature_algorithm_key_type => number(key_type(a[0] as u16)),
            SSL_SESSION_session_id => {
                let id = all.session(a[0])?.id.clone();
                all.adds_some(id)
            }
            SSL_SESSION_get_time => number(all.session(a[0])?.time as i64 * 1000),
            SSL_SESSION_get_timeout => number(all.session(a[0])?.timeout as i64),
            SSL_SESSION_get_version => {
                let version = all.session(a[0])?.version;
                all.adds_java_text(Some(sessions::version_name(version).into()))
            }
            SSL_SESSION_cipher => {
                let name = all.session(a[0])?.suite().standard;
                all.adds_java_text(Some(name.into()))
            }
            SSL_SESSION_should_be_single_use => {
                yes(all.session(a[0])?.plain_version() >= determino_base::crypto::tls::TLS_1_3)
            }
            SSL_SESSION_up_ref | SSL_SESSION_free => {
                all.holds_session(a[0], self == SSL_SESSION_up_ref)?;
                none
            }
            i2d_SSL_SESSION => {
                let written = all.session(a[0])?.written();
                all.adds_bytes(written)
            }
            d2i_SSL_SESSION => {
                let bytes = all.needed(a[0])?;
                let session = Session::read(&bytes).map_err(|e| first_of(&e, IO))?;
                all.last += 1;
                let held = determino_base::crypto::tls::Held { outside: 1, of: session };
                all.tls.sessions.insert(all.last, held);
                number(all.last)
            }
            SSL_CIPHER_get_kx_name => {
                if a[0] == 0 {
                    return Err(null(Some("ssl_cipher == null")));
                }
                let suite = u16::try_from(a[0] - SUITES).ok().and_then(Suite::by_number);
                let name = suite.ok_or_else(|| gone("a cipher suite"))?.exchange();
                all.adds_java_text(Some(name.into()))
            }
            get_cipher_names => {
                let Some(text) = all.bytes(a[0]) else { return Err(says(ARGUMENT, "selector == null")) };
                let (Some(suites), true) = listed(&text, false, &mut Errors::default()) else {
                    return Err(says(ARGUMENT, "Unable to set SSL cipher list"));
                };
                let names = suites.iter().map(|s| Suite::known(s.0)).flat_map(|s| [s.standard, s.name]);
                number(all.adds(Thing::Parts(names.map(|n| Some(n.into())).collect())))
            }
            get_ocsp_single_extension => self::ocsp::extension(all, a),
            SSL_BIO_new => {
                all.link(a[0])?;
                let mut outside = Outside { now: 0, random: &mut Stream::new(&[]), last: &mut all.last };
                number(all.tls.adds_wire(&mut outside, a[0]))
            }
            SSL_get_error => number(link::outcome(all.link(a[0])?, a[1] as i32) as i64),
            // Each connection has its own here, and every call on one begins without.
            SSL_clear_error => none,
            SSL_pending_readable_bytes => number(all.link(a[0])?.has_read() as i64),
            SSL_pending_written_bytes_in_BIO => number(all.wire(a[0])?.goes.len() as i64),
            SSL_max_seal_overhead => number(all.with_link(a[0], |step| step.most_more())? as i64),
            setApplicationProtocols => {
                all.link(a[0])?;
                let Some(protocols) = all.bytes(a[2]) else { return none };
                let link = all.link(a[0])?;
                if a[1] == 0 {
                    link.config.serves = Some(protocols);
                } else if !link.sets_protocols(&protocols) {
                    link.errors = Errors::default();
                    return Err(says(SSL, "Unable to set ALPN protocols for client"));
                }
                none
            }
            setHasApplicationProtocolSelector => {
                all.link(a[0])?.config.asks_protocol = a[1] != 0;
                none
            }
            getApplicationProtocol => {
                let protocol = all.link(a[0])?.protocol.clone();
                all.adds_some(protocol)
            }
            usesBoringSsl_FIPS_mode => number(1),
            SSL_set_enable_ech_grease => {
                all.link(a[0])?.config.greases_ech = a[1] != 0;
                none
            }
            SSL_set1_ech_config_list => {
                all.link(a[0])?;
                let Some(list) = all.bytes(a[1]) else { return Err(null(Some("Null pointer, ech config"))) };
                let link = all.link(a[0])?;
                if link.sets_ech(&list) {
                    return number(1);
                }
                link.errors = Errors::default();
                Err(says(SSL, "Error parsing ECH config"))
            }
            // Both are only of a server that couldn't read a hidden name. To who asks for the second without need the
            // library gives what nobody can read.
            SSL_get0_ech_name_override => {
                let name = all.link(a[0])?.name_instead().map(<[u8]>::to_vec);
                all.adds_java_text(name)
            }
            SSL_get0_ech_retry_configs => {
                let configs = all.link(a[0])?.retry_configs().map(<[u8]>::to_vec);
                all.adds_some(configs.unwrap_or(vec![0xfe, 0x0d, 0xff, 0xff, 0xff]))
            }
            SSL_ech_accepted => yes(all.link(a[0])?.hidden == Hidden::Read),
            SSL_ECH_KEYS_new => number(all.adds(Thing::Openers(1))),
            SSL_ECH_KEYS_up_ref | SSL_ECH_KEYS_free => {
                if a[0] == 0 {
                    return Err(null(Some("ssl_ech_keys == null")));
                }
                let Some(Thing::Openers(held)) = all.things.get_mut(&a[0]) else {
                    return Err(gone("keys for hidden hellos"));
                };
                *held = if self == SSL_ECH_KEYS_up_ref { *held + 1 } else { *held - 1 };
                if *held == 0 {
                    all.things.remove(&a[0]);
                }
                none
            }
        }
    }
}
