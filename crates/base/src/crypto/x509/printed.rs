//! Certificates, lists, names and extensions as text, as the library prints them: each write of its own, and all that was
//! written before it gave up.

use super::names::{is, known, Known};
use super::shapes::{self, Node, Shape};
use super::{characters, Algorithm, Certificate, Entry, Extension, List, Name, Revoked, Time, Value, Wrong};
use super::{BMP, GENERAL, UNIVERSAL, UNTOLD};
use crate::crypto::der::{name_read, Reader};

#[derive(Default, Debug)]
pub struct Out {
    /// None of them empty.
    pub writes: Vec<Vec<u8>>,
    /// What can't be told, because the library may have a name for it.
    pub untold: Option<String>,
}

/// How a name is printed.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Style {
    /// `XN_FLAG_ONELINE`.
    Spaced,
    /// `XN_FLAG_RFC2253`, its last part first, but with its characters as bytes of Latin-1.
    Rfc2253,
}

type Printed = Result<(), Wrong>;

/// As C's `%s`.
fn to_zero(all: &[u8]) -> &[u8] {
    all.split(|b| *b == 0).next().expect("the first")
}

fn hex(all: &[u8]) -> String {
    all.iter().map(|b| format!("{b:02X}")).collect::<Vec<_>>().join(":")
}

/// A whole number in an extension: in hexadecimal if it is large, and then without its sign.
fn number(n: &Value) -> String {
    let small = n.small().or_else(|| (n.data.len() <= 4).then(|| n.data.iter().fold(0, |n, b| n << 8 | *b as u64)));
    match small.filter(|n| *n < 1 << 31) {
        Some(m) => format!("{}{m}", if n.is_below_0 { "-" } else { "" }),
        None => {
            let digits: String = n.data.iter().map(|b| format!("{b:02x}")).collect();
            format!("{}0x{digits}", if n.is_below_0 { "-" } else { "" })
        }
    }
}

impl Out {
    fn bytes(&mut self, all: &[u8]) {
        if !all.is_empty() {
            self.writes.push(all.to_vec());
        }
    }

    fn text(&mut self, text: &str) {
        self.bytes(text.as_bytes());
    }

    fn spaces(&mut self, n: usize) {
        (0..n).for_each(|_| self.text(" "));
    }

    pub fn all(&self) -> Vec<u8> {
        self.writes.concat()
    }

    fn known(&mut self, name: &[u8]) -> Option<(&'static str, &'static str)> {
        match known(name) {
            Known::Named(short, long) => Some((short, long)),
            Known::Not => None,
            Known::Untold => {
                self.untold = name_read(name);
                None
            }
        }
    }

    /// What an object is called, or its numbers.
    pub fn object(&mut self, name: &[u8]) -> String {
        match self.known(name) {
            Some((_, long)) => long.into(),
            None => name_read(name).unwrap_or("<INVALID>".into()),
        }
    }

    fn short(&mut self, name: &[u8]) -> String {
        match self.known(name) {
            Some((short, _)) => short.into(),
            None => name_read(name).unwrap_or_default(),
        }
    }

    /// A name as OpenSSL once printed all: `most` is how much room there is.
    fn in_line(&mut self, name: &Name, most: Option<usize>) -> Vec<u8> {
        let mut all: Vec<u8> = vec![];
        for Entry { name, value, .. } in &name.0 {
            // Wide characters that aren't.
            let is_narrow = |v: &Value| {
                v.data.len().is_multiple_of(4) && v.data.iter().enumerate().all(|(i, b)| i % 4 == 3 || *b == 0)
            };
            let shows = |i: usize| value.kind != GENERAL || !is_narrow(value) || i % 4 == 3;
            let mut one = format!("/{}=", self.short(name)).into_bytes();
            for (_, b) in value.data.iter().enumerate().filter(|(i, _)| shows(*i)) {
                match b {
                    b' '..=b'~' => one.push(*b),
                    _ => one.extend(format!("\\x{b:02X}").bytes()),
                }
            }
            if most.is_some_and(|m| all.len() + one.len() > m - 1) {
                break;
            }
            all.extend(one);
        }
        all
    }

    fn name(&mut self, name: &Name) -> Printed {
        let all = self.in_line(name, None);
        if all.len() > 1 << 20 {
            return Err(("X509", "NAME_TOO_LONG"));
        }
        let Some(all) = all.get(1..) else { return Ok(()) };
        let is_large = |b: &u8| b.is_ascii_uppercase();
        let begins = |s: &[u8]| match s {
            [b'/', a, b'=', ..] => is_large(a),
            [b'/', a, b, b'=', ..] => is_large(a) && is_large(b),
            _ => false,
        };
        let mut from = 0;
        for i in 0..all.len() {
            if begins(&all[i..]) {
                self.bytes(&all[from..i]);
                self.text(", ");
                from = i + 1;
            }
        }
        self.bytes(&all[from..]);
        Ok(())
    }

    pub fn styled(&mut self, name: &Name, style: Style) {
        let (between, within, is) = match style {
            Style::Spaced => (", ", " + ", " = "),
            Style::Rfc2253 => (",", "+", "="),
        };
        let mut all: Vec<&Entry> = name.0.iter().collect();
        if style == Style::Rfc2253 {
            all.reverse();
        }
        let mut last = None;
        for entry in all {
            if let Some(last) = last {
                self.text(if last == entry.set { within } else { between });
            }
            last = Some(entry.set);
            let called = self.short(&entry.name);
            self.text(&called);
            self.text(is);
            let is_known = known(&entry.name) != Known::Not;
            self.escaped(&entry.value, style, style == Style::Rfc2253 && !is_known);
        }
    }

    fn escaped(&mut self, value: &Value, style: Style, as_bytes: bool) {
        if as_bytes || !matches!(value.kind, 12 | 18..=20 | 22..=24 | 26 | UNIVERSAL | BMP) {
            self.text("#");
            value.whole.iter().for_each(|b| self.text(&format!("{b:02X}")));
            return;
        }
        let all = characters(value.kind, &value.data).expect("read before");
        let (mut made, mut quotes): (Vec<Vec<u8>>, bool) = (vec![], false);
        let count = all.len();
        for (i, c) in all.into_iter().enumerate() {
            let mut utf8 = [0; 4];
            let own = [c as u8];
            let parts: Vec<u32> = match (style, char::from_u32(c)) {
                (Style::Spaced, Some(c)) => c.encode_utf8(&mut utf8).bytes().map(|b| b as u32).collect(),
                _ => vec![c],
            };
            for c in parts {
                made.push(match c {
                    0x10000.. => format!("\\W{c:08X}").into_bytes(),
                    0x100.. => format!("\\U{c:04X}").into_bytes(),
                    0x80.. if style == Style::Spaced => format!("\\{c:02X}").into_bytes(),
                    0x80.. => vec![c as u8],
                    0..0x20 | 0x7f => format!("\\{c:02X}").into_bytes(),
                    0x22 | 0x5c => [b"\\", &own[..]].concat(),
                    _ => {
                        let is_edge = i == 0 && matches!(c as u8, b' ' | b'#') || i + 1 == count && c as u8 == b' ';
                        match (is_edge || matches!(c as u8, b',' | b'+' | b'<' | b'>' | b';'), style) {
                            (false, _) => own.to_vec(),
                            (true, Style::Spaced) => {
                                quotes = true;
                                own.to_vec()
                            }
                            (true, _) => [b"\\", &own[..]].concat(),
                        }
                    }
                });
            }
        }
        let quote = if quotes { "\"" } else { "" };
        self.text(quote);
        made.iter().for_each(|m| self.bytes(m));
        self.text(quote);
    }

    fn time(&mut self, value: &Value) -> Printed {
        const MONTHS: [&str; 12] = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];
        let Some(Time { year, month, day, hour, minute, second }) = value.time(false) else {
            self.text("Bad time value");
            return Err(UNTOLD);
        };
        let month = MONTHS[month as usize - 1];
        self.text(&format!("{month} {day:2} {hour:02}:{minute:02}:{second:02} {year} GMT"));
        Ok(())
    }

    /// Only what can be shown, as it is.
    fn shown(&mut self, all: &[u8]) {
        let one = |b: &u8| if matches!(b, b' '..=b'~' | b'\n' | b'\r') { *b } else { b'.' };
        all.chunks(80).for_each(|c| self.bytes(&c.iter().map(one).collect::<Vec<u8>>()));
    }

    fn in_hex(&mut self, all: &[u8], indent: usize) {
        for (i, b) in all.iter().enumerate() {
            if i % 18 == 0 {
                self.text("\n");
                self.spaces(indent);
            }
            self.text(&format!("{b:02x}{}", if i + 1 == all.len() { "" } else { ":" }));
        }
        self.text("\n");
    }

    fn signature(&mut self, by: &Algorithm, bits: Option<&Value>) -> Printed {
        self.text("    Signature Algorithm: ");
        let called = self.object(&by.name);
        self.text(&called);
        if is(&by.name, "1.2.840.113549.1.1.10") {
            if let Some(digest) = by.pss() {
                let size = digest[3..].parse::<u32>().expect("its bits") / 8;
                self.text("\n");
                self.spaces(9);
                self.text(&format!("Hash Algorithm: {digest}\n"));
                self.spaces(9);
                self.text(&format!("Mask Algorithm: mgf1 with {digest}\n"));
                self.spaces(9);
                self.text(&format!("Salt Length: 0x{size:x}\n"));
                self.spaces(9);
                self.text("Trailer Field: 0xBC (default)\n");
            } else {
                self.text(" (INVALID PSS PARAMETERS)\n");
            }
        }
        match bits {
            Some(b) => self.in_hex(&b.data, 9),
            None => self.text("\n"),
        }
        Ok(())
    }

    /// One of the names that stand in extensions. None if it has a zero byte where there may be none.
    fn general(&mut self, node: &Node) -> Option<(&'static str, Vec<u8>)> {
        let Node::Either(kind, one) = node else { unreachable!("as described") };
        let value = one.value().map_or(&[][..], |v| &v.data);
        const UNSUPPORTED: &[u8] = b"<unsupported>";
        Some(match kind {
            0 => ("othername", UNSUPPORTED.into()),
            3 => ("X400Name", UNSUPPORTED.into()),
            5 => ("EdiPartyName", UNSUPPORTED.into()),
            1 | 2 | 6 => {
                let what = ["", "email", "DNS", "", "", "", "URI"][*kind];
                (what, Some(value).filter(|v| !v.contains(&0))?.into())
            }
            4 => {
                let Node::Name(name) = &**one else { unreachable!("as described") };
                ("DirName", self.in_line(name, Some(256)))
            }
            7 => ("IP Address", address(value).into_bytes()),
            _ => ("Registered ID", self.object(value).into_bytes()),
        })
    }

    /// The same as it stands among others.
    fn general_alone(&mut self, node: &Node) {
        let Node::Either(kind, one) = node else { unreachable!("as described") };
        let value = one.value().map_or(&[][..], |v| &v.data);
        match kind {
            1 | 2 | 6 => {
                self.text(["", "email:", "DNS:", "", "", "", "URI:"][*kind]);
                self.shown(value);
            }
            4 => {
                let Node::Name(name) = &**one else { unreachable!("as described") };
                self.text("DirName: ");
                self.styled(name, Style::Spaced);
            }
            7 if value.len() == 16 => {
                self.text("IP Address");
                value.chunks(2).for_each(|c| self.text(&format!(":{:X}", (c[0] as u32) << 8 | c[1] as u32)));
                self.text("\n");
            }
            8 => {
                self.text("Registered ID");
                let called = self.object(value);
                self.text(&called);
            }
            _ => {
                let (what, value) = self.general(node).expect("no text");
                self.bytes(&[what.as_bytes(), b":", &value].concat());
            }
        }
    }

    fn generals(&mut self, all: &Node, indent: usize) {
        for one in all.parts() {
            self.text(&" ".repeat(indent + 2));
            self.general_alone(one);
            self.text("\n");
        }
    }

    fn point(&mut self, node: &Node, indent: usize) {
        let pad = " ".repeat(indent);
        match node {
            Node::Either(0, names) => {
                self.text(&format!("{pad}Full Name:\n"));
                self.generals(names, indent);
            }
            Node::Either(_, parts) => {
                let entry = |n: &Node| if let Node::Entry(e) = n { Some(e.clone()) } else { None };
                self.text(&format!("{pad}Relative Name:\n{pad}  "));
                self.styled(&Name(parts.parts().iter().filter_map(entry).collect()), Style::Spaced);
                self.text("\n");
            }
            _ => {}
        }
    }

    fn reasons(&mut self, title: &str, node: &Node, indent: usize) {
        const REASONS: [&str; 9] = [
            "Unused",
            "Key Compromise",
            "CA Compromise",
            "Affiliation Changed",
            "Superseded",
            "Cessation Of Operation",
            "Certificate Hold",
            "Privilege Withdrawn",
            "AA Compromise",
        ];
        let Some(bits) = node.value() else { return };
        let pad = " ".repeat(indent);
        self.text(&format!("{pad}{title}:\n{pad}  "));
        let all: Vec<&str> = named(&REASONS, bits);
        for (i, one) in all.iter().enumerate() {
            self.text(if i == 0 { "" } else { ", " });
            self.text(one);
        }
        self.text(if all.is_empty() { "<EMPTY>\n" } else { "\n" });
    }

    fn policies(&mut self, all: &Node, indent: usize) {
        let pad = " ".repeat(indent);
        let line = |before: String, text: &Node| {
            let text = text.value().map_or(&[][..], |v| &v.data);
            [before.as_bytes(), to_zero(text), b"\n"].concat()
        };
        for one in all.parts() {
            let [Node::Value(name), qualifiers] = one.parts() else { unreachable!("as described") };
            self.text(&format!("{pad}Policy: "));
            let called = self.object(&name.data);
            self.text(&called);
            self.text("\n");
            for one in qualifiers.parts() {
                let [Node::Value(name), one] = one.parts() else { unreachable!("as described") };
                if is(&name.data, shapes::CPS) {
                    self.bytes(&line(format!("{pad}  CPS: "), one));
                } else if is(&name.data, shapes::USER_NOTICE) {
                    self.text(&format!("{pad}  User Notice:\n"));
                    let [reference, text] = one.parts() else { unreachable!("as described") };
                    if let [organization, numbers] = reference.parts() {
                        self.bytes(&line(format!("{pad}    Organization: "), organization));
                        let several = if numbers.parts().len() > 1 { "s" } else { "" };
                        self.text(&format!("{pad}    Number{several}: "));
                        for (i, n) in numbers.parts().iter().enumerate() {
                            self.text(if i == 0 { "" } else { ", " });
                            self.text(&number(n.value().expect("a number")));
                        }
                        self.text("\n");
                    }
                    if text.is_there() {
                        self.bytes(&line(format!("{pad}    Explicit Text: "), text));
                    }
                } else {
                    self.text(&format!("{pad}    Unknown Qualifier: "));
                    let called = self.object(&name.data);
                    self.text(&called);
                    self.text("\n");
                }
            }
        }
    }

    /// Whether the library prints it in a way of its own: else what has been written stays, and its bytes follow.
    fn extension(&mut self, e: &Extension, indent: usize) -> Option<()> {
        let numbers = name_read(&e.name)?;
        let kind = EXTENSIONS.iter().find(|k| k.0 == numbers)?;
        let node = kind.1.read(&mut Reader(&e.value)).ok()?;
        let pad = " ".repeat(indent);
        let data = || node.value().map_or(&[][..], |v| &v.data);
        let mut text = |t: &[u8]| {
            self.bytes(&[pad.as_bytes(), to_zero(t)].concat());
            Some(())
        };
        match kind.2 {
            As::Text => return if data().is_empty() { None } else { text(data()) },
            As::Hex => return text(hex(data()).as_bytes()),
            As::Number => return text(number(node.value()?).as_bytes()),
            As::Reason => {
                let n = node.value()?;
                let reason = REASONS.iter().find(|r| n.small() == Some(r.0)).map(|r| r.1.to_string());
                return text(reason.unwrap_or_else(|| number(n)).as_bytes());
            }
            As::Nothing => return Some(()),
            As::Time => {
                self.text(&pad);
                return self.time(node.value()?).ok();
            }
            As::Policies => {
                self.policies(&node, indent);
                return Some(());
            }
            As::Points => {
                for one in node.parts() {
                    self.text("\n");
                    let [point, reasons, issuer] = one.parts() else { unreachable!("as described") };
                    self.point(point, indent);
                    self.reasons("Reasons", reasons, indent);
                    if issuer.is_there() {
                        self.text(&format!("{pad}CRL Issuer:\n"));
                        self.generals(issuer, indent);
                    }
                }
                return Some(());
            }
            As::IssuingPoint => {
                let [point, user, authority, some, indirect, attributes] = node.parts() else {
                    unreachable!("as described")
                };
                self.point(point, indent);
                let mut says = |n: &Node, what: &str| {
                    self.text(&if n.is_set() { format!("{pad}{what}\n") } else { String::new() });
                };
                says(user, "Only User Certificates");
                says(authority, "Only CA Certificates");
                says(indirect, "Indirect CRL");
                self.reasons("Only Some Reasons", some, indent);
                self.text(&if attributes.is_set() {
                    format!("{pad}Only Attribute Certificates\n")
                } else {
                    String::new()
                });
                let is_set = [user, authority, indirect, attributes].iter().any(|n| n.is_set());
                if !point.is_there() && !some.is_there() && !is_set {
                    self.text(&format!("{pad}<EMPTY>\n"));
                }
                return Some(());
            }
            As::Names => {
                for (title, all) in ["Permitted", "Excluded"].iter().zip(node.parts()) {
                    if !all.parts().is_empty() {
                        self.text(&format!("{pad}{title}:\n"));
                    }
                    for one in all.parts() {
                        self.text(&format!("{pad}  "));
                        match &one.parts()[0] {
                            Node::Either(7, net) => {
                                let net = net.value().map_or(&[][..], |v| &v.data);
                                self.text("IP:");
                                self.text(&match net.len() {
                                    8 | 32 => net.chunks(net.len() / 2).map(address).collect::<Vec<_>>().join("/"),
                                    _ => "IP Address:<invalid>".into(),
                                });
                            }
                            name => self.general_alone(name),
                        }
                        self.text("\n");
                    }
                }
                return Some(());
            }
            _ => {}
        }
        // The others are pairs of a name and a value.
        let (mut all, mut in_lines): (Vec<Vec<u8>>, bool) = (vec![], false);
        let pair = |(name, value): (&str, Vec<u8>)| [name.as_bytes(), b":", to_zero(&value)].concat();
        match kind.2 {
            As::Bits(names) => {
                all.extend(named(names, node.value()?).iter().map(|n| n.as_bytes().to_vec()));
            }
            As::Generals => {
                for one in node.parts() {
                    all.push(pair(self.general(one)?));
                }
            }
            As::Constraints => {
                let [may, through] = node.parts() else { unreachable!("as described") };
                all.push(if may.is_set() { b"CA:TRUE".into() } else { b"CA:FALSE".into() });
                all.extend(through.value().map(|n| pair(("pathlen", number(n).into()))));
            }
            As::Purposes => {
                for one in node.parts() {
                    all.push(self.object(&one.value()?.data).into_bytes());
                }
            }
            As::KeyId => {
                let [key, names, serial] = node.parts() else { unreachable!("as described") };
                in_lines = true;
                all.extend(key.value().map(|k| pair(("keyid", hex(&k.data).into()))));
                for one in names.parts() {
                    all.push(pair(self.general(one)?));
                }
                all.extend(serial.value().map(|n| pair(("serial", hex(&n.data).into()))));
            }
            As::Access => {
                in_lines = true;
                for one in node.parts() {
                    let [Node::Value(way), name] = one.parts() else { unreachable!("as described") };
                    let (what, value) = self.general(name)?;
                    let called = self.object(&way.data);
                    all.push(pair((&format!("{called} - {what}"), value)));
                }
            }
            As::PolicyConstraints => {
                for (what, n) in ["Require Explicit Policy", "Inhibit Policy Mapping"].iter().zip(node.parts()) {
                    all.extend(n.value().map(|n| pair((what, number(n).into()))));
                }
            }
            As::Mappings => {
                for one in node.parts() {
                    let mut ends = vec![];
                    for name in one.parts() {
                        ends.push(self.object(&name.value()?.data));
                    }
                    all.push(ends.join(":").into_bytes());
                }
            }
            _ => unreachable!("all above"),
        }
        if all.is_empty() {
            // Only of names does the library say so. What is left of any other is its bytes.
            let has_names = match kind.2 {
                As::KeyId => node.parts()[1].is_there(),
                As::Generals | As::Access => true,
                _ => false,
            };
            if !has_names {
                return None;
            }
            self.text(&pad);
            self.text("<EMPTY>\n");
        }
        for (i, one) in all.iter().enumerate() {
            self.text(if in_lines || i == 0 { &pad } else { ", " });
            self.bytes(one);
            self.text(if in_lines { "\n" } else { "" });
        }
        Some(())
    }

    fn extensions(&mut self, title: &str, all: &Option<Vec<Extension>>, indent: usize) {
        let all = all.as_ref().map_or(&[][..], |a| a);
        if all.is_empty() {
            return;
        }
        self.text(&format!("{}{title}:\n", " ".repeat(indent)));
        for e in all {
            self.text(&" ".repeat(indent + 4));
            let called = self.object(&e.name);
            self.text(&called);
            self.text(if e.is_critical() { ": critical\n" } else { ":\n" });
            if self.extension(e, indent + 8).is_none() {
                self.text(&" ".repeat(indent + 8));
                self.shown(&e.value);
            }
            self.text("\n");
        }
    }

    /// `leaves`: a bit for each part that isn't asked for. `key`: what is said about the key, if it can be read.
    pub fn certificate(&mut self, c: &Certificate, leaves: i64, key: Option<&[String]>) -> Printed {
        let has = |bit: u32| leaves >> bit & 1 == 0;
        if has(0) {
            self.text("Certificate:\n");
            self.text("    Data:\n");
        }
        if has(1) {
            self.text(&format!("        Version: {} (0x{:x})\n", c.version + 1, c.version));
        }
        if has(2) {
            self.text("        Serial Number:");
            match c.serial.small() {
                Some(n) => self.text(&format!(" {n} (0x{n:x})\n")),
                None => {
                    self.text(&format!("\n{:12}{}", "", if c.serial.is_below_0 { " (Negative)" } else { "" }));
                    for (i, b) in c.serial.data.iter().enumerate() {
                        self.text(&format!("{b:02x}{}", if i + 1 == c.serial.data.len() { "\n" } else { ":" }));
                    }
                }
            }
        }
        if has(3) {
            self.signature(&c.algorithm_within, None)?;
        }
        if has(4) {
            self.text("        Issuer: ");
            self.name(&c.issuer)?;
            self.text("\n");
        }
        if has(5) {
            self.text("        Validity\n");
            self.text("            Not Before: ");
            self.time(&c.from)?;
            self.text("\n            Not After : ");
            self.time(&c.to)?;
            self.text("\n");
        }
        if has(6) {
            self.text("        Subject: ");
            self.name(&c.subject)?;
            self.text("\n");
        }
        if has(7) {
            self.text("        Subject Public Key Info:\n");
            self.text("            Public Key Algorithm: ");
            let called = self.object(&c.key_algorithm.name);
            self.text(&called);
            self.text("\n");
            match key {
                Some(lines) => lines.iter().for_each(|l| self.text(l)),
                None => self.text("            Unable to load Public Key\n"),
            }
        }
        if has(12) {
            for (who, id) in [("Issuer", &c.issuer_id), ("Subject", &c.subject_id)] {
                let Some(id) = id else { continue };
                self.text(&format!("        {who} Unique ID: "));
                self.in_hex(&id.data, 12);
            }
        }
        if has(8) {
            self.extensions("X509v3 extensions", &c.extensions, 8);
        }
        if has(9) {
            self.signature(&c.algorithm, Some(&c.signature))?;
        }
        Ok(())
    }

    pub fn list(&mut self, l: &List) -> Printed {
        self.text("Certificate Revocation List (CRL):\n");
        self.text(&format!("        Version {} (0x{:x})\n", l.version + 1, l.version));
        self.signature(&l.algorithm, None)?;
        let issuer = self.in_line(&l.issuer, None);
        if issuer.len() > 1 << 20 {
            return Err(("X509", "NAME_TOO_LONG"));
        }
        self.bytes(&[b"        Issuer: ", &issuer[..], b"\n"].concat());
        self.text("        Last Update: ");
        self.time(&l.last)?;
        self.text("\n        Next Update: ");
        match &l.next {
            Some(t) => self.time(t)?,
            None => self.text("NONE"),
        }
        self.text("\n");
        self.extensions("CRL extensions", &l.extensions, 8);
        let all = l.revoked.as_ref().map_or(&[][..], |r| r);
        self.text(if all.is_empty() { "No Revoked Certificates.\n" } else { "Revoked Certificates:\n" });
        for one in all {
            self.text("    Serial Number: ");
            self.serial(&one.serial);
            self.text("\n        Revocation Date: ");
            if self.time(&one.date).is_ok() {
                self.text("\n");
                self.extensions("CRL entry extensions", &one.extensions, 8);
            }
        }
        self.signature(&l.algorithm, Some(&l.signature))
    }

    pub fn revoked(&mut self, one: &Revoked) -> Printed {
        self.text("Serial Number: ");
        self.serial(&one.serial);
        self.text("\nRevocation Date: ");
        // The library isn't asked whether that went well.
        let _ = self.time(&one.date);
        self.text("\n");
        self.extensions("CRL entry extensions", &one.extensions, 0);
        Ok(())
    }

    fn serial(&mut self, n: &Value) {
        self.text(if n.is_below_0 { "-" } else { "" });
        if n.data.is_empty() {
            self.text("00");
        }
        for (i, b) in n.data.iter().enumerate() {
            if i != 0 && i % 35 == 0 {
                self.text("\\\n");
            }
            self.text(&format!("{b:02X}"));
        }
    }
}

fn named<'a>(names: &[&'a str], bits: &Value) -> Vec<&'a str> {
    (0..names.len()).filter(|i| bits.has_bit(*i)).map(|i| names[i]).collect()
}

fn address(all: &[u8]) -> String {
    match all.len() {
        4 => all.iter().map(|b| b.to_string()).collect::<Vec<_>>().join("."),
        16 => {
            let parts = all.chunks(2).map(|c| format!("{:X}", (c[0] as u32) << 8 | c[1] as u32));
            parts.collect::<Vec<_>>().join(":")
        }
        _ => "<invalid>".into(),
    }
}

/// How an extension is printed.
#[derive(Clone, Copy)]
enum As {
    Text,
    Hex,
    Number,
    Reason,
    Time,
    Nothing,
    Bits(&'static [&'static str]),
    Generals,
    Constraints,
    Purposes,
    KeyId,
    Access,
    PolicyConstraints,
    Mappings,
    Policies,
    Points,
    IssuingPoint,
    Names,
}

const REASONS: [(u64, &str); 10] = [
    (0, "Unspecified"),
    (1, "Key Compromise"),
    (2, "CA Compromise"),
    (3, "Affiliation Changed"),
    (4, "Superseded"),
    (5, "Cessation Of Operation"),
    (6, "Certificate Hold"),
    (8, "Remove From CRL"),
    (9, "Privilege Withdrawn"),
    (10, "AA Compromise"),
];

const USAGES: [&str; 9] = [
    "Digital Signature",
    "Non Repudiation",
    "Key Encipherment",
    "Data Encipherment",
    "Key Agreement",
    "Certificate Sign",
    "CRL Sign",
    "Encipher Only",
    "Decipher Only",
];

const NETSCAPE: [&str; 8] =
    ["SSL Client", "SSL Server", "S/MIME", "Object Signing", "Unused", "SSL CA", "S/MIME CA", "Object Signing CA"];

const EXTENSIONS: [(&str, &Shape, As); 31] = [
    ("2.16.840.1.113730.1.1", &shapes::BITS, As::Bits(&NETSCAPE)),
    ("2.16.840.1.113730.1.2", &shapes::IA5, As::Text),
    ("2.16.840.1.113730.1.3", &shapes::IA5, As::Text),
    ("2.16.840.1.113730.1.4", &shapes::IA5, As::Text),
    ("2.16.840.1.113730.1.7", &shapes::IA5, As::Text),
    ("2.16.840.1.113730.1.8", &shapes::IA5, As::Text),
    ("2.16.840.1.113730.1.12", &shapes::IA5, As::Text),
    ("2.16.840.1.113730.1.13", &shapes::IA5, As::Text),
    ("2.5.29.14", &shapes::OCTETS, As::Hex),
    ("2.5.29.15", &shapes::BITS, As::Bits(&USAGES)),
    ("2.5.29.17", &shapes::GENERAL_NAMES, As::Generals),
    ("2.5.29.18", &shapes::GENERAL_NAMES, As::Generals),
    ("2.5.29.19", &shapes::BASIC_CONSTRAINTS, As::Constraints),
    ("2.5.29.20", &shapes::INTEGER, As::Number),
    ("2.5.29.21", &shapes::ENUMERATED, As::Reason),
    ("2.5.29.24", &shapes::GENERALIZED_TIME, As::Time),
    ("2.5.29.27", &shapes::INTEGER, As::Number),
    ("2.5.29.28", &shapes::ISSUING_POINT, As::IssuingPoint),
    ("2.5.29.29", &shapes::GENERAL_NAMES, As::Generals),
    ("2.5.29.30", &shapes::NAME_CONSTRAINTS, As::Names),
    ("2.5.29.31", &shapes::POINTS, As::Points),
    ("2.5.29.32", &shapes::POLICIES, As::Policies),
    ("2.5.29.33", &shapes::POLICY_MAPPINGS, As::Mappings),
    ("2.5.29.35", &shapes::KEY_ID, As::KeyId),
    ("2.5.29.36", &shapes::POLICY_CONSTRAINTS, As::PolicyConstraints),
    ("2.5.29.37", &shapes::PURPOSES, As::Purposes),
    ("2.5.29.46", &shapes::POINTS, As::Points),
    ("2.5.29.54", &shapes::INTEGER, As::Number),
    ("1.3.6.1.5.5.7.1.1", &shapes::ACCESS, As::Access),
    ("1.3.6.1.5.5.7.1.11", &shapes::ACCESS, As::Access),
    ("1.3.6.1.5.5.7.48.1.5", &shapes::NOTHING, As::Nothing),
];
