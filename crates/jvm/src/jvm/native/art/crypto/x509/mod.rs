//! Certificates, revocation lists and bundles of them behind Android's `java.security.cert`, and the streams that BoringSSL
//! reads them from and prints them to.
//!
//! Of each the library's bytes are kept, and read anew for each question. What it gives the address of inside another (a
//! certificate's times, a list's entries) has a number of its own, which goes with the other.
//!
//! Streams are objects of Java's. So reading goes in turns: what the library wants next, a call of Java's, what came of it.
//! Printing is done at once, and then each write is a call.

mod code;
mod paper;
mod stream;
mod texts;

use super::asn1::numbers_of;
use super::errors::{gone, null, says, wrong, Why, ARGUMENT, ELSE, KEY, PARSING};
use super::keys::{self, Key};
use super::{Objects, Thing};
use crate::jvm::Trouble;
use determino_base::crypto::der::{item, Reader, SEQUENCE};
use determino_base::crypto::digests::Kind;
use determino_base::crypto::x509::pem::{bundled, unbundled, Block, Bundled, Element as Whole, Wants};
use determino_base::crypto::x509::printed::{Out, Style};
use determino_base::crypto::x509::shapes::{self, Node};
use determino_base::crypto::x509::{self, Certificate, Extension, Found, List, Revoked, Value};
use paper::{key_of, verified};
pub(super) use paper::{Of, Paper};
use serde::{Deserialize, Serialize};
pub(super) use stream::Stream;
use stream::Taking;
pub(super) use texts::text_of;
use texts::{address, flags, oid, told};

/// Named as in `NativeCrypto`.
#[allow(non_camel_case_types, clippy::upper_case_acronyms)]
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Papers {
    d2i_X509,
    d2i_X509_bio,
    PEM_read_bio_X509,
    i2d_X509,
    i2d_X509_PUBKEY,
    ASN1_seq_pack_X509,
    ASN1_seq_unpack_X509_bio,
    X509_free,
    X509_cmp,
    X509_print_ex,
    X509_get_issuer_name,
    X509_get_subject_name,
    get_X509_sig_alg_oid,
    get_X509_sig_alg_parameter,
    get_X509_issuerUID,
    get_X509_subjectUID,
    X509_get_pubkey,
    get_X509_pubkey_oid,
    X509_get_ext_oid,
    get_X509_ext_oids,
    get_X509_GENERAL_NAME_stack,
    get_X509_ex_kusage,
    get_X509_ex_xkusage,
    get_X509_ex_pathlen,
    X509_get_notBefore,
    X509_get_notAfter,
    X509_get_version,
    X509_get_serialNumber,
    X509_verify,
    get_X509_tbs_cert,
    get_X509_tbs_cert_without_ext,
    get_X509_signature,
    get_X509_ex_flags,
    X509_check_issued,
    d2i_PKCS7_bio,
    i2d_PKCS7,
    PEM_read_bio_PKCS7,
    d2i_X509_CRL_bio,
    PEM_read_bio_X509_CRL,
    i2d_X509_CRL,
    X509_CRL_free,
    X509_CRL_print,
    get_X509_CRL_sig_alg_oid,
    get_X509_CRL_sig_alg_parameter,
    X509_CRL_get_issuer_name,
    X509_CRL_get0_by_cert,
    X509_CRL_get0_by_serial,
    X509_CRL_get_REVOKED,
    get_X509_CRL_ext_oids,
    X509_CRL_get_ext_oid,
    X509_CRL_get_version,
    X509_CRL_get_ext,
    get_X509_CRL_signature,
    X509_CRL_verify,
    get_X509_CRL_crl_enc,
    X509_CRL_get_lastUpdate,
    X509_CRL_get_nextUpdate,
    X509_REVOKED_dup,
    i2d_X509_REVOKED,
    get_X509_REVOKED_ext_oids,
    X509_REVOKED_get_ext_oid,
    X509_REVOKED_get_serialNumber,
    X509_REVOKED_get_ext,
    get_X509_REVOKED_revocationDate,
    X509_REVOKED_print,
    X509_REVOKED_free,
    X509_supported_extension,
    ASN1_TIME_to_Calendar,
    PEM_read_bio_PUBKEY,
    PEM_read_bio_PrivateKey,
    BIO_free_all,
    BIO_read,
    BIO_write,
}

/// Where a certificate's or a list's times are, its extensions and its entries.
const FIRST_TIME: i64 = 0;
const SECOND_TIME: i64 = 1;
const EXTENSIONS: i64 = 2;
const ENTRIES: i64 = 1 << 32;

impl Objects {
    /// A certificate or something else like it. `name`: what the library calls it where it is null.
    fn paper(&mut self, n: i64, of: Of, name: &str) -> Result<&mut Paper, Trouble> {
        if n == 0 {
            return Err(null(Some(&format!("{name} == null"))));
        }
        match self.things.get_mut(&n) {
            Some(Thing::Paper(p)) if p.of == of => Ok(p),
            _ => Err(gone("a certificate or a list")),
        }
    }

    pub(super) fn certificate(&mut self, n: i64) -> Result<Certificate, Trouble> {
        self.paper(n, Of::Certificate, "x509").map(|p| p.certificate())
    }

    fn list(&mut self, n: i64) -> Result<List, Trouble> {
        self.paper(n, Of::List, "crl").map(|p| p.list())
    }

    fn revoked(&mut self, n: i64) -> Result<Revoked, Trouble> {
        self.paper(n, Of::Revoked, "revoked").map(|p| p.revoked())
    }

    /// The number of what is there inside of it: the same each time.
    fn inside(&mut self, n: i64, place: i64, thing: impl FnOnce() -> Thing) -> Result<Option<i64>, Trouble> {
        let Some(Thing::Paper(p)) = self.things.get(&n) else { unreachable!("looked at before") };
        if let Some(there) = p.inner.get(&place) {
            return Ok(Some(*there));
        }
        let made = self.adds(thing());
        if let Some(Thing::Paper(p)) = self.things.get_mut(&n) {
            p.inner.insert(place, made);
        }
        Ok(Some(made))
    }

    /// With all that has a number inside.
    fn frees_paper(&mut self, n: i64) {
        if let Some(Thing::Paper(p)) = self.things.remove(&n) {
            p.inner.values().for_each(|i| self.frees_paper(*i));
        }
    }

    fn adds_papers(&mut self, all: Vec<(Of, Vec<u8>)>) -> Result<Option<i64>, Trouble> {
        let all = all.into_iter().map(|(of, bytes)| self.adds(Paper::thing(of, bytes))).collect();
        self.adds_numbers(all)
    }

    pub(super) fn adds_numbers(&mut self, all: Vec<i64>) -> Result<Option<i64>, Trouble> {
        Ok(Some(self.adds(Thing::Numbers(all))))
    }

    fn adds_certificate(
        &mut self,
        read: Result<Certificate, Why>,
        class: &'static str,
    ) -> Result<Option<i64>, Trouble> {
        let bytes = read.map_err(|e| wrong(e.0, e.1, class))?.written();
        Ok(Some(self.adds(Paper::thing(Of::Certificate, bytes))))
    }

    fn adds_list(&mut self, read: Result<List, Why>) -> Result<Option<i64>, Trouble> {
        let bytes = read.map_err(|e| wrong(e.0, e.1, ELSE))?.whole;
        Ok(Some(self.adds(Paper::thing(Of::List, bytes))))
    }

    /// The place of the first extension of this name, and what it is. Nothing for a text that is no name.
    fn extension(&mut self, n: i64, of: Of, text: i64) -> Result<Option<(usize, Extension)>, Trouble> {
        let all = self.paper(n, of, "x509")?.extensions();
        let text = self.needed(text)?;
        let Some(name) = std::str::from_utf8(&text).ok().and_then(numbers_of) else { return Ok(None) };
        Ok(all.into_iter().enumerate().find(|(_, e)| e.name == name))
    }

    fn adds_names(&mut self, names: Vec<Vec<u8>>) -> Result<Option<i64>, Trouble> {
        let all: Result<Vec<_>, _> = names.iter().map(|n| oid(n).map(|t| Some(t.into_bytes()))).collect();
        self.adds_parts(all?)
    }
}

impl Papers {
    pub(super) fn named(name: &str) -> Option<Papers> {
        use serde::de::value::{Error, StrDeserializer};
        Papers::deserialize(StrDeserializer::<Error>::new(name)).ok()
    }

    /// What it reads from a stream before it does the rest: a block of lines, or one element of at most so many bytes.
    fn reads(self) -> Option<Result<Wants, u64>> {
        Some(match self {
            Papers::PEM_read_bio_X509 => Ok(Wants::Certificate),
            Papers::PEM_read_bio_X509_CRL => Ok(Wants::List),
            Papers::PEM_read_bio_PKCS7 => Ok(Wants::Bundle),
            Papers::PEM_read_bio_PUBKEY => Ok(Wants::PublicKey),
            Papers::PEM_read_bio_PrivateKey => Ok(Wants::PrivateKey),
            Papers::d2i_X509_bio | Papers::d2i_X509_CRL_bio => Err(i32::MAX as u64),
            Papers::ASN1_seq_unpack_X509_bio | Papers::d2i_PKCS7_bio => Err(256 << 20),
            _ => return None,
        })
    }

    /// A stream, and what of a bundle is asked for.
    pub(super) fn begins(self, all: &mut Objects, n: i64, which: i64) -> Result<(), Trouble> {
        let stream = all.stream(n)?;
        if self == Papers::PEM_read_bio_PKCS7 && !matches!(which, 1 | 2) {
            return Err(says(ELSE, "unknown PKCS7 field"));
        }
        stream.taking = Some(match self.reads().expect("only of those") {
            Ok(wants) => Taking::Lines(Block::new(wants)),
            Err(most) => Taking::Bytes(Whole::new(most, stream.ends)),
        });
        Ok(())
    }

    pub(super) fn goes(self, all: &mut Objects, a: &[i64]) -> Result<Option<i64>, Trouble> {
        use Papers::*;
        const SUBJECT: i64 = 1;
        match self {
            d2i_X509 => {
                let bytes = all.needed(a[0])?;
                all.adds_certificate(Certificate::read(&mut Reader(&bytes)), PARSING)
            }
            d2i_X509_bio | PEM_read_bio_X509 => {
                let bytes = all.taken(a[0], ELSE)?.1;
                all.adds_certificate(Certificate::read(&mut Reader(&bytes)), ELSE)
            }
            d2i_X509_CRL_bio | PEM_read_bio_X509_CRL => {
                let bytes = all.taken(a[0], ELSE)?.1;
                all.adds_list(List::read(&mut Reader(&bytes)))
            }
            PEM_read_bio_PUBKEY => {
                let bytes = all.taken(a[0], ELSE)?.1;
                let key = Key::read_public(&mut Reader(&bytes), &|_| true);
                all.adds_key(key.map_err(|e| wrong(e.0, e.1, ELSE))?)
            }
            PEM_read_bio_PrivateKey => {
                let (name, bytes) = all.taken(a[0], ELSE)?;
                let mut r = Reader(&bytes);
                let key = match &*name {
                    "PRIVATE KEY" => {
                        shapes::SECRET_KEY.read(&mut Reader(&bytes)).and_then(|_| Key::read_secret(&mut r, &|_| true))
                    }
                    "ENCRYPTED PRIVATE KEY" => shapes::HIDDEN_KEY.read(&mut r).and(Err(("PEM", "BAD_PASSWORD_READ"))),
                    "RSA PRIVATE KEY" => Key::read_old(keys::RSA, &bytes),
                    "EC PRIVATE KEY" => Key::read_old(keys::EC, &bytes),
                    "DSA PRIVATE KEY" => Key::read_old(keys::DSA, &bytes),
                    _ => unreachable!("a name that a key may have"),
                };
                all.adds_key(key.map_err(|e| wrong(e.0, e.1, ELSE))?)
            }
            d2i_PKCS7_bio | PEM_read_bio_PKCS7 => {
                let class = if self == d2i_PKCS7_bio { PARSING } else { ELSE };
                let bytes = all.taken(a[0], class)?.1;
                if !matches!(a[1], 1 | 2) {
                    return Err(says(ELSE, "unknown PKCS7 field"));
                }
                match unbundled(&bytes, a[1] == 2).map_err(|e| wrong(e.0, e.1, class))? {
                    Bundled::Certificates(c) => {
                        all.adds_papers(c.iter().map(|c| (Of::Certificate, c.written())).collect())
                    }
                    Bundled::Lists(l) => all.adds_papers(l.into_iter().map(|l| (Of::List, l.whole)).collect()),
                }
            }
            ASN1_seq_unpack_X509_bio => {
                let bytes = all.taken(a[0], PARSING)?.1;
                let bad = || says(PARSING, "Error reading X.509 data");
                let mut inside = Reader(&bytes).takes(SEQUENCE).ok_or_else(bad)?;
                let mut made = vec![];
                while !inside.is_done() {
                    let one = inside.is_next(SEQUENCE).then(|| inside.any()).flatten().ok_or_else(bad)?.2;
                    let mut r = Reader(one);
                    let one = Certificate::read(&mut r).ok().filter(|_| r.is_done()).ok_or_else(bad)?;
                    made.push((Of::Certificate, one.written()));
                }
                all.adds_papers(made)
            }
            ASN1_seq_pack_X509 | i2d_PKCS7 => {
                if self == i2d_PKCS7 && a[0] == 0 {
                    return Err(gone("an array of certificates"));
                }
                let given = all.needed(a[0])?;
                let given = given.chunks_exact(8).map(|n| i64::from_le_bytes(n.try_into().expect("eight")));
                let mut each = vec![];
                for n in given.collect::<Vec<_>>() {
                    if n == 0 {
                        return Err(gone("a certificate"));
                    }
                    each.push(all.certificate(n)?.written());
                }
                all.adds_bytes(if self == i2d_PKCS7 { bundled(&each) } else { item(SEQUENCE, &[&each.concat()]) })
            }
            X509_free | X509_CRL_free | X509_REVOKED_free => {
                let (of, name) = match self {
                    X509_free => (Of::Certificate, "x509"),
                    X509_CRL_free => (Of::List, "crl"),
                    _ => (Of::Revoked, "revoked"),
                };
                all.paper(a[0], of, name)?;
                all.frees_paper(a[0]);
                Ok(None)
            }
            i2d_X509 => {
                let bytes = all.certificate(a[0])?.written();
                all.adds_bytes(bytes)
            }
            i2d_X509_PUBKEY => {
                let bytes = all.certificate(a[0])?.key_written();
                all.adds_bytes(bytes)
            }
            X509_cmp => {
                let one = all.paper(a[0], Of::Certificate, "x509_1")?.bytes.clone();
                let other = all.paper(a[1], Of::Certificate, "x509_2")?.bytes.clone();
                let (one, other) = (Kind::Sha256.of(&one), Kind::Sha256.of(&other));
                // As bionic compares: by the first byte that differs.
                let first = one.iter().zip(&other).find(|(a, b)| a != b);
                Ok(Some(first.map_or(0, |(a, b)| *a as i64 - *b as i64)))
            }
            X509_print_ex => {
                all.stream(a[0])?;
                let c = all.certificate(a[1])?;
                if a[2] != 0 || a[3] >> 13 != 0 {
                    let says = "another way to print a certificate by BoringSSL on Android isn't modelled";
                    return Err(crate::guest::Stop(says.into()).into());
                }
                let key = match a[3] >> 7 & 1 {
                    0 => key_of(&c).map(|k| k.printed(false, 16)),
                    _ => None,
                };
                if key.is_none() && a[3] >> 7 & 1 == 0 {
                    let says = "printing a certificate whose key can't be read by BoringSSL on Android isn't modelled";
                    return Err(crate::guest::Stop(says.into()).into());
                }
                let mut out = Out::default();
                let made = out.certificate(&c, a[3], key.as_deref());
                all.prints(a[0], out, made)
            }
            X509_CRL_print => {
                all.stream(a[0])?;
                let list = all.list(a[1])?;
                let mut out = Out::default();
                let made = out.list(&list);
                all.prints(a[0], out, made)
            }
            X509_REVOKED_print => {
                all.stream(a[0])?;
                let one = all.revoked(a[1])?;
                let mut out = Out::default();
                let made = out.revoked(&one);
                all.prints(a[0], out, made)
            }
            X509_get_issuer_name | X509_get_subject_name => {
                let c = all.certificate(a[0])?;
                all.adds_bytes(if self == X509_get_issuer_name { c.issuer } else { c.subject }.written())
            }
            X509_CRL_get_issuer_name => {
                let bytes = all.list(a[0])?.issuer.written();
                all.adds_bytes(bytes)
            }
            get_X509_sig_alg_oid => {
                let c = all.paper(a[0], Of::Certificate, "x509 == null || x509->sig_alg")?.certificate();
                all.adds_bytes(oid(&c.algorithm.name)?.into_bytes())
            }
            get_X509_CRL_sig_alg_oid => {
                let list = all.list(a[0])?;
                all.adds_bytes(oid(&list.algorithm.name)?.into_bytes())
            }
            get_X509_pubkey_oid => {
                let c = all.certificate(a[0])?;
                all.adds_bytes(oid(&c.key_algorithm.name)?.into_bytes())
            }
            get_X509_sig_alg_parameter | get_X509_CRL_sig_alg_parameter => {
                let algorithm = match self {
                    get_X509_sig_alg_parameter => all.certificate(a[0])?.algorithm,
                    _ => all.list(a[0])?.algorithm,
                };
                algorithm.parameter.map_or(Ok(Some(0)), |p| all.adds_bytes(p.whole))
            }
            get_X509_issuerUID | get_X509_subjectUID | get_X509_ex_kusage => {
                let c = all.certificate(a[0])?;
                let bits = match self {
                    get_X509_issuerUID => c.issuer_id,
                    get_X509_subjectUID => c.subject_id,
                    _ => c.usage(),
                };
                bits.map_or(Ok(Some(0)), |b| all.adds_numbers(flags(&b)))
            }
            X509_get_pubkey => {
                let c = all.certificate(a[0])?;
                let key = key_of(&c);
                all.adds_key(key.ok_or_else(|| wrong("X509", "PUBLIC_KEY_DECODE_ERROR", KEY))?)
            }
            X509_get_ext_oid | X509_CRL_get_ext_oid | X509_REVOKED_get_ext_oid => {
                let of = match self {
                    X509_get_ext_oid => Of::Certificate,
                    X509_CRL_get_ext_oid => all.paper(a[0], Of::List, "crl").map(|_| Of::List)?,
                    _ => all.paper(a[0], Of::Revoked, "revoked").map(|_| Of::Revoked)?,
                };
                match all.extension(a[0], of, a[1])? {
                    Some((_, e)) => all.adds_bytes(e.value_written()),
                    None => Ok(Some(0)),
                }
            }
            X509_CRL_get_ext | X509_REVOKED_get_ext => {
                let of = match self {
                    X509_CRL_get_ext => all.paper(a[0], Of::List, "crl").map(|_| Of::List)?,
                    _ => Of::Revoked,
                };
                match all.extension(a[0], of, a[1])? {
                    Some((i, e)) => all.inside(a[0], EXTENSIONS + i as i64, || Thing::Extension(e.written())),
                    None => Ok(Some(0)),
                }
            }
            X509_supported_extension => {
                if a[0] == 0 {
                    return Err(null(Some("ext == null")));
                }
                let Some(Thing::Extension(e)) = all.things.get(&a[0]) else { return Err(gone("an extension")) };
                Ok(Some(Extension::read(e).expect("written here").is_supported() as i64))
            }
            get_X509_ext_oids | get_X509_CRL_ext_oids | get_X509_REVOKED_ext_oids => {
                let of = match self {
                    get_X509_ext_oids => Of::Certificate,
                    get_X509_CRL_ext_oids => Of::List,
                    _ => Of::Revoked,
                };
                let those = all.paper(a[0], of, "x509")?.extensions();
                let those = those.into_iter().filter(|e| e.is_critical() == (a[1] != 0));
                all.adds_names(those.map(|e| e.name).collect())
            }
            get_X509_ex_xkusage => {
                let purposes = all.certificate(a[0])?.purposes();
                purposes.map_or(Ok(Some(0)), |p| all.adds_names(p))
            }
            get_X509_GENERAL_NAME_stack => {
                let c = all.certificate(a[0])?;
                let numbers = match a[1] {
                    SUBJECT => "2.5.29.17",
                    2 => "2.5.29.18",
                    _ => return Ok(Some(0)),
                };
                let Found::One(names) = c.found(numbers, &shapes::GENERAL_NAMES) else { return Ok(Some(0)) };
                let held = c.extensions.iter().flatten().find(|e| x509::names::is(&e.name, numbers)).expect("found");
                let mut each = Reader(&held.value).takes(SEQUENCE).expect("read before");
                let mut made = vec![];
                for name in names.parts() {
                    let whole = each.any().expect("read before").2;
                    let Node::Either(kind, name) = name else { unreachable!("as described") };
                    let (way, value) = match (kind, &**name) {
                        (1 | 2 | 6, Node::Value(v)) if v.data.iter().any(|b| !(1..0x80).contains(b)) => continue,
                        (1 | 2 | 6, Node::Value(v)) => (1, v.data.clone()),
                        (4, Node::Name(n)) => {
                            let mut out = Out::default();
                            out.styled(n, Style::Rfc2253);
                            if let Some(name) = out.untold {
                                let says = format!("what BoringSSL on Android calls {name} isn't modelled");
                                return Err(crate::guest::Stop(says).into());
                            }
                            (2, text_of(&out.all()))
                        }
                        (7, Node::Value(v)) => match address(&v.data) {
                            Some(text) => (1, text.into_bytes()),
                            None => continue,
                        },
                        (8, Node::Value(v)) => (1, oid(&v.data)?.into_bytes()),
                        _ => (0, whole.to_vec()),
                    };
                    made.extend([Some(vec![*kind as u8, way]), Some(value)]);
                }
                if made.is_empty() {
                    Ok(Some(0))
                } else {
                    all.adds_parts(made)
                }
            }
            get_X509_ex_pathlen => all.certificate(a[0]).map(|c| Some(c.depth())),
            get_X509_ex_flags => all.certificate(a[0]).map(|c| Some(c.flags())),
            X509_get_version => all.certificate(a[0]).map(|c| Some(c.version as i64)),
            X509_CRL_get_version => all.list(a[0]).map(|l| Some(l.version as i64)),
            X509_get_notBefore | X509_get_notAfter => {
                let c = all.certificate(a[0])?;
                let (place, time) = if self == X509_get_notBefore { (FIRST_TIME, c.from) } else { (SECOND_TIME, c.to) };
                all.inside(a[0], place, || Thing::Time(time.kind, time.data))
            }
            X509_CRL_get_lastUpdate | X509_CRL_get_nextUpdate => {
                let list = all.list(a[0])?;
                let (place, time) = match self {
                    X509_CRL_get_lastUpdate => (FIRST_TIME, Some(list.last)),
                    _ => (SECOND_TIME, list.next),
                };
                let Some(time) = time else { return Ok(Some(0)) };
                all.inside(a[0], place, || Thing::Time(time.kind, time.data))
            }
            get_X509_REVOKED_revocationDate => {
                let time = all.revoked(a[0])?.date;
                all.inside(a[0], FIRST_TIME, || Thing::Time(time.kind, time.data))
            }
            ASN1_TIME_to_Calendar => {
                if a[0] == 0 {
                    return Err(null(Some("asn1Time == null")));
                }
                let Some(Thing::Time(kind, bytes)) = all.things.get(&a[0]) else { return Err(gone("a time")) };
                let held = Value { kind: *kind, data: bytes.clone(), left: 0, is_below_0: false, whole: vec![] };
                let t = held.digits().ok_or_else(|| says(PARSING, "Invalid date format"))?;
                all.adds_numbers(vec![t.year, t.month - 1, t.day, t.hour, t.minute, t.second])
            }
            X509_get_serialNumber => {
                let bytes = told(&all.certificate(a[0])?.serial);
                all.adds_bytes(bytes)
            }
            X509_REVOKED_get_serialNumber => {
                let bytes = told(&all.revoked(a[0])?.serial);
                all.adds_bytes(bytes)
            }
            X509_verify | X509_CRL_verify => {
                let key = all.key(a[1])?.clone();
                let made = match self {
                    X509_verify => {
                        let c = all.certificate(a[0])?;
                        verified(&c.algorithm_within, &c.algorithm, &c.signature, &c.signed, &key)
                    }
                    _ => {
                        let l = all.list(a[0])?;
                        verified(&l.algorithm_within, &l.algorithm, &l.signature, &l.signed, &key)
                    }
                };
                let class = if self == X509_verify { "java/security/cert/CertificateException" } else { ELSE };
                made.map(|()| None).map_err(|e| wrong(e.0, e.1, class))
            }
            get_X509_tbs_cert => {
                let bytes = all.paper(a[0], Of::Certificate, "ASN1 input")?.certificate().signed;
                all.adds_bytes(bytes)
            }
            get_X509_CRL_crl_enc => {
                let bytes = all.list(a[0])?.signed;
                all.adds_bytes(bytes)
            }
            get_X509_tbs_cert_without_ext => {
                let c = all.certificate(a[0])?;
                let text = all.needed(a[1])?;
                let name = std::str::from_utf8(&text).ok().and_then(numbers_of);
                let name = name.ok_or_else(|| says(ARGUMENT, "Invalid OID."))?;
                let bytes = c.signed_without(&name).ok_or_else(|| says(ARGUMENT, "Extension not found."))?;
                all.adds_bytes(bytes)
            }
            get_X509_signature => {
                let bytes = all.certificate(a[0])?.signature.data;
                all.adds_bytes(bytes)
            }
            get_X509_CRL_signature => {
                let bytes = all.list(a[0])?.signature.data;
                all.adds_bytes(bytes)
            }
            X509_check_issued => {
                let one = all.paper(a[0], Of::Certificate, "x509Ref1")?.certificate();
                let other = all.paper(a[1], Of::Certificate, "x509Ref2")?.certificate();
                Ok(Some(one.issued(&other)))
            }
            i2d_X509_CRL => {
                let bytes = all.list(a[0])?.whole;
                all.adds_bytes(bytes)
            }
            X509_CRL_get0_by_cert | X509_CRL_get0_by_serial => {
                all.paper(a[0], Of::List, "x509crl")?;
                let serial = match self {
                    X509_CRL_get0_by_cert => {
                        let c = all.certificate(a[1])?;
                        if !c.issuer.is_same(&all.list(a[0])?.issuer) {
                            return Ok(Some(0));
                        }
                        c.serial
                    }
                    _ => x509::number_of(&all.bytes(a[1]).ok_or_else(|| null(None))?),
                };
                let paper = all.paper(a[0], Of::List, "crl")?;
                if !paper.list().sorts_plainly() {
                    let what = "a long revocation list with a serial twice, sorted on Android, isn't modelled";
                    return Err(crate::guest::Stop(what.into()).into());
                }
                paper.is_sorted = true;
                let list = paper.list();
                let Some(i) = list.place_of(&serial) else { return Ok(Some(0)) };
                let one = list.revoked.expect("one of them")[i].written();
                all.inside(a[0], ENTRIES + i as i64, || Paper::thing(Of::Revoked, one))
            }
            X509_CRL_get_REVOKED => {
                let Some(those) = all.list(a[0])?.revoked else { return Ok(Some(0)) };
                all.adds_papers(those.iter().map(|r| (Of::Revoked, r.written())).collect())
            }
            X509_REVOKED_dup => {
                let bytes = all.revoked(a[0])?.written();
                Ok(Some(all.adds(Paper::thing(Of::Revoked, bytes))))
            }
            i2d_X509_REVOKED => {
                let bytes = all.paper(a[0], Of::Revoked, "ASN1 input")?.revoked().written();
                all.adds_bytes(bytes)
            }
            // The far end of a connection's buffers.
            BIO_free_all if all.tls.wires.remove(&a[0]).is_some() => Ok(None),
            BIO_read | BIO_write if all.tls.wires.contains_key(&a[0]) => {
                let says = "arrays from and to the buffers of TLS on Android aren't modelled";
                Err(crate::guest::Stop(says.into()).into())
            }
            BIO_free_all => {
                all.stream(a[0])?;
                all.things.remove(&a[0]);
                Ok(None)
            }
            BIO_read => {
                all.stream(a[0])?;
                // An array that is there is a thing, even an empty one.
                all.bytes(a[1]).map(|_| None).ok_or_else(|| null(Some("output == null")))
            }
            BIO_write => {
                all.stream(a[0])?;
                let bytes = all.bytes(a[1]).ok_or_else(|| null(Some("input == null")))?;
                let bytes = super::part(&bytes, a[2], a[3], "inputJavaBytes")?;
                if !bytes.is_empty() {
                    all.stream(a[0])?.writes.push_back(bytes.to_vec());
                }
                Ok(None)
            }
        }
    }
}
