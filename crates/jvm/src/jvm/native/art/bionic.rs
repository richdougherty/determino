//! What a program on Android asks of its C library and gets without the kernel: texts of numbers, and addresses as text.

use crate::guest::{Request, Stop};
use crate::jvm::android::{units_in, Next};
use crate::jvm::slots::Slots;
use crate::jvm::{Jvm, Trouble};
use determino_base::ip::Ip;
use serde::{Deserialize, Serialize};

/// Of errors, signals, what a search for a name came to, and the numbers of `sysconf`: as Android 17's library says
/// them, each behind a letter and its number.
const TEXTS: &str = include_str!("errors.txt");

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Bionic {
    /// A number: a text.
    Error,
    Signal,
    Search,
    /// A number: what `sysconf` has for it, a long, or the smallest long if there is no such number.
    Config,
    /// An address in four numbers, and the number of the interface that it is of, or 0: as text.
    Address,
    /// A text: an `int[]` of the four numbers of the address that it is, and then whether it is one of IPv4; or null.
    Parse,
    /// The same where one of IPv6 may name its interface (`fe80::1%lo`), whose number is then the last, or 0.
    ParseScoped,
    /// The same of a name that Android's own file of names has.
    Hosts,
    /// A family, a kind and a protocol: which of the sockets in `SOCKETS` that is, or the kernel's error below 0.
    KindOfSocket,
    /// A user's number: the name, or null if nobody has it. And a name: the number, or -1.
    User,
    NumberOfUser,
    /// What a byte says of the kind of a file's owner: as text.
    KindOfOwner,
    /// A file's number: who has it, a long.
    Owner,
    /// A file's number, who has it, and who has it from now on, two longs.
    ExchangeOwner,
    /// A name: the value of that variable of the environment, or null.
    Variable,
    /// How long the name is, or -1 if the variable is to go; whether it may be there already; and `NAME=value`, or the name:
    /// 0, or an error below that.
    SetVariable,
    /// How many variables there are. And the one at this place, `NAME=value`.
    Variables,
    VariableAt,
}

impl Bionic {
    fn needs(self) -> usize {
        match self {
            Bionic::Address => 5,
            Bionic::ExchangeOwner => 5,
            Bionic::SetVariable | Bionic::KindOfSocket => 3,
            Bionic::Variables => 0,
            _ => 1,
        }
    }

    pub(crate) fn request(self, jvm: &Jvm, slots: &[i64]) -> Result<Request, Trouble> {
        let of = slots.last().copied().unwrap_or(0);
        Ok(match self {
            Bionic::Parse | Bionic::ParseScoped | Bionic::Hosts | Bionic::Variable if of == 0 => {
                return Err(Trouble::Throw("java/lang/NullPointerException", None))
            }
            Bionic::Parse
            | Bionic::ParseScoped
            | Bionic::Hosts
            | Bionic::NumberOfUser
            | Bionic::Variable
            | Bionic::SetVariable => Request::Peek(jvm.text_in_object(of)?),
            _ => Request::Own,
        })
    }

    pub(crate) fn done(self, jvm: &mut Jvm, slots: &mut Slots, input: Vec<u8>) -> Result<Next, Trouble> {
        let o = slots.split_off(slots.len() - self.needs());
        let given = || String::from_utf16_lossy(&units_in(jvm.byte_order(), &input));
        let text = match self {
            Bionic::NumberOfUser => {
                slots.push(number_of_user(&given()).unwrap_or(-1));
                return Ok(Next::Nothing);
            }
            Bionic::Owner => {
                slots.extend([jvm.owners_of_files.get(&o[0]).copied().unwrap_or(0), 0]);
                return Ok(Next::Nothing);
            }
            Bionic::ExchangeOwner => {
                if o[0] < 0 {
                    return Ok(Next::Nothing);
                }
                let (has, is, to) = (jvm.owners_of_files.get(&o[0]).copied().unwrap_or(0), o[1], o[3]);
                if has != is {
                    let says =
                        |o: i64| if o == 0 { "nobody".into() } else { format!("a {}", kind_of_owner(o >> 56 & 0xff)) };
                    let (has, is) = (says(has), says(is));
                    let what =
                        format!("the end of Android's process: file {} belongs to {has}, not to {is} (fdsan)", o[0]);
                    return Err(Stop(what).into());
                }
                match to {
                    0 => jvm.owners_of_files.remove(&o[0]),
                    _ => jvm.owners_of_files.insert(o[0], to),
                };
                return Ok(Next::Nothing);
            }
            Bionic::SetVariable => {
                let text = given();
                let (length, name) = match o[0] {
                    -1 => (text.len() as i64, text.as_str()),
                    n => (n, text.get(..n as usize).unwrap_or("=")),
                };
                let is_wrong = length == 0 || name.contains('=');
                if !is_wrong {
                    let there = jvm.environment.iter().position(|e| e.split_once('=').is_some_and(|e| e.0 == name));
                    match (there, o[0]) {
                        (None, -1) => {}
                        (Some(i), -1) => _ = jvm.environment.remove(i),
                        (Some(i), _) if o[1] != 0 => jvm.environment[i] = text,
                        (Some(_), _) => {}
                        (None, _) => jvm.environment.push(text),
                    }
                }
                const EINVAL: i64 = 22;
                slots.push(if is_wrong { -EINVAL } else { 0 });
                return Ok(Next::Nothing);
            }
            Bionic::Variables => {
                slots.push(jvm.environment.len() as i64);
                return Ok(Next::Nothing);
            }
            Bionic::Variable | Bionic::User => {
                let found = match self {
                    Bionic::User => user(o[0]),
                    _ => {
                        let name = given();
                        let all = jvm.environment.iter().filter_map(|e| e.split_once('='));
                        all.into_iter().find(|e| e.0 == name).map(|e| e.1.to_string())
                    }
                };
                let Some(text) = found else {
                    slots.push(0);
                    return Ok(Next::Nothing);
                };
                text
            }
            Bionic::VariableAt => jvm.environment[o[0] as usize].clone(),
            Bionic::KindOfOwner => kind_of_owner(o[0] & 0xff).into(),
            Bionic::Config => {
                slots.extend([told('C', o[0]).and_then(|t| t.parse().ok()).unwrap_or(i64::MIN), 0]);
                return Ok(Next::Nothing);
            }
            Bionic::KindOfSocket => {
                slots.push(socket_of(o[0], o[1], o[2])?);
                return Ok(Next::Nothing);
            }
            Bionic::Parse | Bionic::ParseScoped | Bionic::Hosts => {
                let text = given();
                let (text, scope) = match text.split_once('%') {
                    Some((ip, name)) if self == Bionic::ParseScoped => (ip.to_string(), Some(name.to_string())),
                    _ => (text, None),
                };
                let text = match self {
                    // `/system/etc/hosts`.
                    Bionic::Hosts if text.eq_ignore_ascii_case("localhost") => "127.0.0.1",
                    Bionic::Hosts if text.eq_ignore_ascii_case("ip6-localhost") => "::1",
                    Bionic::Hosts => "",
                    _ => &text,
                };
                let found = numbers_of(text)
                    .and_then(|n| Some([n, vec![scope.map_or(Some(0), |s| number_of_scope(text, &s))?]].concat()));
                let Some(numbers) = found else {
                    slots.push(0);
                    return Ok(Next::Nothing);
                };
                let order = jvm.byte_order();
                let at = jvm.make_array(jvm.class_names["[I"], numbers.len() as u32);
                slots.push(at);
                let bytes = numbers.iter().flat_map(|w| order.bytes(*w, 4)).collect();
                return Ok(Next::Store(at as u64 + jvm.first(crate::jvm::Element::Int), bytes));
            }
            Bionic::Address => {
                let text = shown(&o[..4]);
                match INTERFACES.iter().find(|i| i.0 == o[4]) {
                    _ if o[4] == 0 => text,
                    Some((_, name)) if is_near_by(&text) => format!("{text}%{name}"),
                    _ => format!("{text}%{}", o[4]),
                }
            }
            Bionic::Error => told('E', o[0]).map_or(format!("Unknown error {}", o[0]), String::from),
            Bionic::Signal => told('S', o[0]).map_or(format!("Unknown signal {}", o[0]), String::from),
            Bionic::Search => told('G', o[0]).unwrap_or("Unknown error").into(),
        };
        let (at, all) = jvm.android_text_of(&text)?;
        slots.push(at);
        Ok(Next::Fill(at, all))
    }
}

/// The sockets that there are here: Linux's numbers of their family and kind.
pub(super) const SOCKETS: [(i64, i64); 5] = [(10, 1), (10, 2), (2, 1), (2, 2), (1, 1)];

/// Which of them it is, or the error, in the order in which Linux looks.
fn socket_of(family: i64, kind: i64, protocol: i64) -> Result<i64, Stop> {
    const FLAGS: i64 = 0x80800;
    const EINVAL: i64 = 22;
    const EPROTONOSUPPORT: i64 = 93;
    const ESOCKTNOSUPPORT: i64 = 94;
    const EAFNOSUPPORT: i64 = 97;
    let bare = kind & 0xf;
    let error = match (family, bare) {
        _ if kind & !0xf & !FLAGS != 0 => EINVAL,
        (1, _) if !matches!(protocol, 0 | 1) => EPROTONOSUPPORT,
        (1 | 2 | 10, 0) => ESOCKTNOSUPPORT,
        (2 | 10, 1) if !matches!(protocol, 0 | 6) => EPROTONOSUPPORT,
        (2 | 10, 2) if !matches!(protocol, 0 | 17) => EPROTONOSUPPORT,
        (1, 1) | (2 | 10, 1 | 2) => {
            return Ok(SOCKETS.iter().position(|s| *s == (family, bare)).expect("one of them") as i64)
        }
        (1 | 2 | 10 | 16 | 17, _) => {
            return Err(Stop(format!("a socket of family {family} and kind {bare} isn't modelled")))
        }
        _ => EAFNOSUPPORT,
    };
    Ok(-error)
}

/// The users that Android's system has, and their numbers.
const USERS: &str = include_str!("users.txt");

/// What the library calls a user: those of the system, those that belong to who makes the device, and for each app a name
/// of who uses the device and of the app.
fn user(number: i64) -> Option<String> {
    let of_system = |n: i64| {
        let found = USERS.lines().filter_map(|l| l.split_once('=')).find(|l| l.0 == n.to_string());
        found.map(|l| l.1.to_string())
    };
    let (person, app) = (number.div_euclid(100_000), number.rem_euclid(100_000));
    match (person, app) {
        (0, 2900..=2999 | 5000..=5999) => Some(format!("oem_{app}")),
        (0, 0..=9999) => of_system(app),
        (0.., 10_000..=19_999) => Some(format!("u{person}_a{}", app - 10_000)),
        (0.., 90_000..=99_999) => Some(format!("u{person}_i{}", app - 90_000)),
        (1.., 1..=9999) => of_system(app).map(|name| format!("u{person}_{name}")),
        _ => None,
    }
}

fn number_of_user(name: &str) -> Option<i64> {
    if let Some((number, _)) = USERS.lines().filter_map(|l| l.split_once('=')).find(|l| l.1 == name) {
        return number.parse().ok();
    }
    if let Some(n) = name.strip_prefix("oem_").and_then(|n| n.parse().ok()) {
        return matches!(n, 2900..=2999 | 5000..=5999).then_some(n);
    }
    let (person, app) = name.strip_prefix('u')?.split_once('_')?;
    let person: i64 = person.parse().ok()?;
    let of = |letter, from| app.strip_prefix(letter).and_then(|n: &str| n.parse().ok()).map(|n: i64| (n, from));
    let app = match of('a', 10_000).or(of('i', 90_000)) {
        Some((n, from)) => (0..10_000).contains(&n).then_some(from + n)?,
        // Of the first person the system's have plain names.
        None => number_of_user(app).filter(|n| person > 0 && (1..10_000).contains(n))?,
    };
    (0..=20_000).contains(&person).then_some(person * 100_000 + app)
}

fn kind_of_owner(kind: i64) -> &'static str {
    const KINDS: [&str; 15] = [
        "native object of unknown type",
        "FILE*",
        "DIR*",
        "unique_fd",
        "sqlite",
        "FileInputStream",
        "FileOutputStream",
        "RandomAccessFile",
        "ParcelFileDescriptor",
        "ART FdFile",
        "DatagramSocketImpl",
        "SocketImpl",
        "ZipArchive",
        "native_handle_t",
        "Parcel",
    ];
    if kind == 255 {
        return "Java object of unknown type";
    }
    KINDS.get(kind as usize).copied().unwrap_or(KINDS[0])
}

fn told(kind: char, number: i64) -> Option<&'static str> {
    let is =
        |l: &&str| l.strip_prefix(kind).is_some_and(|l| l.split_once('=').is_some_and(|n| n.0 == number.to_string()));
    TEXTS.lines().find(is).and_then(|l| l.split_once('=')).map(|l| l.1)
}

fn shown(numbers: &[i64]) -> String {
    let bytes: Vec<u8> = numbers.iter().flat_map(|n| (*n as u32).to_be_bytes()).collect();
    match numbers {
        [0, 0, 0xffff, _] => bytes[12..].iter().map(u8::to_string).collect::<Vec<_>>().join("."),
        _ => std::net::Ipv6Addr::from(<[u8; 16]>::try_from(&bytes[..]).expect("four numbers")).to_string(),
    }
}

/// The cards that each machine has, and their numbers.
pub(super) const INTERFACES: [(i64, &str); 2] = [(1, "lo"), (2, "eth0")];

/// One that is known only on the network that a card leads to.
fn is_near_by(text: &str) -> bool {
    text.parse().ok().and_then(|ip: std::net::Ipv6Addr| Ip::of_bytes(&ip.octets())).is_some_and(Ip::needs_scope)
}

/// The number of the card that is named behind an address, if it may be: by its name only where no other network has the
/// same address.
fn number_of_scope(ip: &str, name: &str) -> Option<i64> {
    let by_name = INTERFACES.iter().find(|i| i.1 == name).filter(|_| is_near_by(ip)).map(|i| i.0);
    let is_number = !name.is_empty() && name.bytes().all(|b| b.is_ascii_digit());
    by_name.or_else(|| name.parse::<u32>().ok().filter(|_| is_number).map(|n| n as i32 as i64))
}

fn numbers_of(text: &str) -> Option<Vec<i64>> {
    use std::net::{Ipv4Addr, Ipv6Addr};
    let (bytes, four) = match (text.parse::<Ipv4Addr>(), text.parse::<Ipv6Addr>()) {
        (Ok(ip), _) => (ip.to_ipv6_mapped().octets(), 1),
        (_, Ok(ip)) => (ip.octets(), 0),
        _ => return None,
    };
    let all = bytes.chunks_exact(4).map(|b| u32::from_be_bytes(b.try_into().expect("four")) as i32 as i64);
    Some(all.chain([four]).collect())
}
