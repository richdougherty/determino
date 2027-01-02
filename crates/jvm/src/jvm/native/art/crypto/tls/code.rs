//! The code of the methods that let something happen on a connection, and call Java in between.

use super::engine::{Engine, CALLBACKS, CLIENT_PSK, SERVER_PSK};
use crate::jvm::link::{call, types, INTERFACE, STATICALLY};
use crate::jvm::native::art::crypto::keys::ForJava;
use crate::jvm::native::art::crypto::{Crypto as Step, Does};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::sys::Sys as Asks;
use crate::jvm::{Element, Handler, If, Ins, Jvm, Ref};
use Ins::*;

const HEARERS: &str = "com/android/org/conscrypt/NativeCrypto$SSLHandshakeCallbacks";
const UPCALLS: &str = "com/android/org/conscrypt/CryptoUpcalls";

fn does(d: Does) -> Ins {
    Crypto(Step::Does(d))
}

impl Jvm {
    pub(crate) fn art_engine(&mut self, name: &str) -> Option<Vec<Ins>> {
        let (reads_at, writes_at) = (Crypto(Step::ReadsAt), Crypto(Step::WritesAt));
        // What keeps the connection alive stands after its number, which takes two locals.
        let (what, callbacks, address, size) = match name {
            "ENGINE_SSL_do_handshake" => (Engine::Handshakes, 3, None, None),
            "ENGINE_SSL_shutdown" => (Engine::Shuts, 3, None, None),
            "ENGINE_SSL_force_read" => (Engine::Looks, 3, None, None),
            "ENGINE_SSL_read_direct" => (Engine::Reads, 6, Some(3), Some(5)),
            "ENGINE_SSL_write_direct" => (Engine::Writes, 6, Some(3), Some(5)),
            "ENGINE_SSL_write_BIO_direct" => {
                let bytes = [Local(5), Const(0), Local(7), reads_at];
                let all =
                    [&[Local(0), Local(8), Local(3)][..], &bytes, &[Local(7), does(Does::WireTakes), ReturnValue]];
                return Some(all.concat());
            }
            "ENGINE_SSL_read_BIO_direct" => {
                let gives = [Local(0), Local(8), Local(3), Local(5), Local(7), does(Does::WireGives)];
                return Some([&gives[..], &[Local(5), Const(0), writes_at, ReturnValue]].concat());
            }
            _ => return None,
        };
        let arguments = callbacks + 1;
        let [run, kept, which, got] = [0, 1, 2, 3].map(|n| arguments + n);
        let bytes = self.refer(Ref::NewArray("[B".into()));
        let mut code =
            Code::new(&[Const(48), bytes, SetLocal(run), Local(run), Const(0), Const(48), Sys(Asks::Random)]);
        code.add(&[Local(0), Local(callbacks), size.map_or(Const(1), Local)]);
        match address.filter(|_| what == Engine::Writes) {
            Some(at) => code.add(&[Local(at), Const(0), Local(size.expect("with its size")), reads_at]),
            None => code.add(&[Const(0)]),
        };
        code.add(&[Local(run), Crypto(Step::Reads { needs: true }), Now(crate::jvm::Now::Millis)]);
        code.add(&[does(Does::EngineBegins(what)), SetLocal(run), Const(0), SetLocal(kept)]).mark(0);
        code.add(&[Local(run), does(Does::EngineSteps), SetLocal(which), Local(which), If(self::If::Eq, label(1))]);
        let from = code.len();
        let methods: Vec<&str> = CALLBACKS.into_iter().chain(ForJava::METHODS).collect();
        for (i, method) in (1u8..).zip(methods) {
            code.add(&[Local(which), Const(i as i64), IfTwo(self::If::Ne, label(10 + i as u32))]);
            self.art_asks_hearer(&mut code, i, method, (run, callbacks, got));
            code.add(&[Goto(label(0))]).mark(10 + i as u32);
        }
        let to = code.len();
        code.add(&[SetLocal(got), Local(run), does(Does::EngineThrew), If(self::If::Eq, label(0))]);
        code.add(&[Local(got), SetLocal(kept), Goto(label(0))]).mark(1);
        code.add(&[Local(run), does(Does::EngineEnds), SetLocal(got), Local(kept), If(self::If::Eq, label(2))]);
        code.add(&[Local(kept), Throw]).mark(2).add(&[Local(got)]);
        if what == Engine::Reads {
            code.add(&[Local(address.expect("where it goes")), Const(0), writes_at]);
        }
        let returns = if matches!(what, Engine::Shuts | Engine::Looks) { None } else { Some(ReturnValue) };
        code.add(&returns.map_or(vec![Pop(1), Return], |r| vec![r]));
        let code = code.end();
        let m = self.made(&format!("{name} on Android"), arguments as u32, got as u32 + 12, code);
        self.methods[m as usize].handlers.push(Handler { from, to, at: to, class: None });
        let mut code: Vec<Ins> = (0..arguments).map(Local).collect();
        code.extend([Call(m), returns.unwrap_or(Return)]);
        Some(code)
    }

    /// Asks one of Java's methods with what the library wants to know, and tells the library what came of it.
    fn art_asks_hearer(&mut self, code: &mut Code, i: u8, method: &str, (run, callbacks, got): (u16, u16, u16)) {
        let (arguments, back) = types(&method[method.find('(').expect("its types")..]);
        let first = got + 1;
        let free = first + arguments.len() as u16;
        let bytes = self.refer(Ref::NewArray("[B".into()));
        for (n, one) in arguments.iter().enumerate() {
            let to = first + n as u16;
            let has_room = matches!(i, CLIENT_PSK | SERVER_PSK) && *one == "[B";
            code.add(&[Local(run), does(Does::EngineArgument(n as u8))]);
            match *one {
                "[B" if has_room => drop(code.add(&[bytes])),
                "[B" => drop(code.add(&[Crypto(Step::Hands)])),
                "[I" => drop(code.add(&[Crypto(Step::AsArray(Element::Int))])),
                "[[B" => self.art_arrays(code, free, 20 + 10 * i as u32),
                "Ljava/lang/String;" => self.art_text_of(code, free, 25 + 10 * i as u32 + n as u32),
                _ => {}
            }
            code.add(&[SetLocal(to)]);
        }
        let is_of_hearer = i as usize <= CALLBACKS.len();
        let calls = match method {
            _ if is_of_hearer => {
                code.add(&[Local(callbacks)]);
                self.refer(call(INTERFACE, HEARERS, method))
            }
            // What a key of an elliptic curve throws ends the process.
            _ if method.starts_with("ec") => self.art_stream(UPCALLS, method),
            _ => self.refer(call(STATICALLY, UPCALLS, method)),
        };
        for (n, one) in arguments.iter().enumerate() {
            code.add(&[Local(first + n as u16)]);
            if *one == "J" {
                code.add(&[Const(0)]);
            }
        }
        code.add(&[calls]);
        let reads = |n: u16| [Local(n), Crypto(Step::Reads { needs: false })];
        match back {
            "V" => code.add(&[Const(0)]),
            "J" => code.add(&[Pop(1)]),
            _ => code,
        }
        .add(&[SetLocal(got)]);
        let (number, arrays) = match i {
            _ if back == "[B" => (Const(0), [reads(got).to_vec(), vec![Const(0)]].concat()),
            CLIENT_PSK => (Local(got), [reads(first + 1), reads(first + 2)].concat()),
            SERVER_PSK => (Local(got), [vec![Const(0)], reads(first + 2).to_vec()].concat()),
            _ => (Local(got), vec![Const(0), Const(0)]),
        };
        code.add(&[Local(run), number]).add(&arrays).add(&[does(Does::EngineHears)]);
    }

    /// An array of arrays of bytes, or null, in place of the thing on the stack. `next`: the first local that is free, of four; it
    /// takes three labels from `l` on.
    pub(crate) fn art_arrays(&mut self, code: &mut Code, next: u16, l: u32) {
        let [all, made, i, one] = [0, 1, 2, 3].map(|n| next + n);
        let array = self.refer(Ref::NewArray("[[B".into()));
        code.add(&[Const(0), SetLocal(made), SetLocal(all), Local(all), If(self::If::Eq, label(l))]);
        code.add(&[Local(all), does(Does::Count), array, SetLocal(made), Const(0), SetLocal(i)]).mark(l + 1);
        code.add(&[Local(i), Local(made), Length, IfTwo(self::If::Ge, label(l + 2)), Local(all), Local(i)]);
        code.add(&[does(Does::PartAt), Crypto(Step::Hands), SetLocal(one), Local(made), Local(i), Local(one)]);
        code.add(&[PutElement(Element::Reference), Inc(i, 1), Goto(label(l + 1))]).mark(l + 2);
        code.add(&[Local(all), Crypto(Step::Frees)]).mark(l).add(&[Local(made)]);
    }

    /// A text, or null, in place of the thing of UTF-16 on the stack. It takes one local and one label.
    pub(crate) fn art_text_of(&mut self, code: &mut Code, next: u16, l: u32) {
        let makes = "newStringFromChars(II[C)Ljava/lang/String;";
        let makes = self.refer(call(STATICALLY, "java/lang/StringFactory", makes));
        code.add(&[Crypto(Step::AsArray(Element::Char)), SetLocal(next), Local(next), If(self::If::Eq, label(l))]);
        code.add(&[Const(0), Local(next), Length, Local(next), makes, SetLocal(next)]).mark(l).add(&[Local(next)]);
    }

    /// A thing of arrays from Java's array of arrays or texts in this local, or 0 for null. `next`: the first local that is
    /// free, of two; it takes five labels.
    pub(crate) fn art_parts(&mut self, code: &mut Code, from: u16, next: u16, of_texts: bool, l: u32) {
        let (all, i, one) = (next, next + 1, next + 2);
        code.add(&[Const(0), SetLocal(all), Local(from), If(self::If::Eq, label(l))]);
        code.add(&[does(Does::NewParts), SetLocal(all), Const(0), SetLocal(i)]).mark(l + 1);
        code.add(&[Local(i), Local(from), Length, IfTwo(self::If::Ge, label(l))]);
        code.add(&[Local(from), Local(i), GetElement(Element::Reference), SetLocal(one)]);
        if of_texts {
            code.add(&[Local(one), If(self::If::Eq, label(l + 2)), Local(one), Crypto(Step::Text), SetLocal(one)]);
            code.mark(l + 2).add(&[Local(all), Local(one)]);
        } else {
            code.add(&[Local(all), Local(one), Crypto(Step::Reads { needs: false })]);
        }
        code.add(&[does(Does::AddsPart), Inc(i, 1), Goto(label(l + 1))]).mark(l);
    }
}
