//! The code of the methods that read and write streams, and that make objects of Java's.

use super::Papers;
use crate::jvm::link::{call, STATICALLY, VIRTUAL};
use crate::jvm::native::art::crypto::{Calls, Crypto as Step, Does};
use crate::jvm::native::files::{label, Code};
use crate::jvm::{Element, Handler, If, Ins, Jvm, Ref};
use Ins::*;

impl Jvm {
    /// Those methods of them that call Java in between.
    pub(crate) fn art_papers(&mut self, name: &str) -> Option<Vec<Ins>> {
        let does = |d: Does| Crypto(Step::Does(d));
        let goes = |p: Papers, operands: u8, arrays: u16| does(Does::Call(Calls::Papers(p), operands, arrays));
        let (reads, hands, frees) = (Crypto(Step::Reads { needs: false }), Crypto(Step::Hands), Crypto(Step::Frees));
        let mut code = Code::new(&[]);
        match name {
            "create_BIO_InputStream" => {
                return Some(vec![Local(0), Local(1), does(Does::NewStream), Const(0), ReturnWide])
            }
            "create_BIO_OutputStream" => {
                return Some(vec![Local(0), Const(1), does(Does::NewStream), Const(0), ReturnWide])
            }
            _ => {}
        }
        let method = Papers::named(name)?;
        let bytes = self.refer(Ref::NewArray("[B".into()));
        let (object, next) = (does(Does::StreamObject), does(Does::NextWrite));
        Some(match method {
            Papers::X509_print_ex | Papers::X509_CRL_print | Papers::X509_REVOKED_print | Papers::BIO_write => {
                let write = self.art_stream("java/io/OutputStream", "write([B)V");
                match method {
                    // A stream, a certificate, what keeps it, and two words of flags.
                    Papers::X509_print_ex => code.add(&[Local(0), Local(2), Local(5), Local(7), goes(method, 4, 0)]),
                    Papers::BIO_write => code.add(&[Local(0), Local(2), reads, Local(3), Local(4), goes(method, 4, 2)]),
                    _ => code.add(&[Local(0), Local(2), goes(method, 2, 0)]),
                };
                code.mark(0).add(&[Local(0), next, hands, SetLocal(9), Local(9), If(self::If::Eq, label(1))]);
                code.add(&[Local(0), object, Local(9), write, Goto(label(0))]);
                code.mark(1).add(&[Return]).end()
            }
            Papers::BIO_read => {
                let read = self.art_stream("java/io/InputStream", "read([B)I");
                let copy = "arraycopy(Ljava/lang/Object;ILjava/lang/Object;II)V";
                let copy = self.refer(call(STATICALLY, "java/lang/System", copy));
                let none = Call(self.thrower("java/io/IOException", Some("BIO_read".into())));
                code.add(&[Local(0), Local(2), reads, goes(method, 2, 2)]);
                code.add(&[Local(2), Length, If(self::If::Le, label(0)), Local(2), Length, bytes, SetLocal(3)]);
                code.add(&[Local(0), object, Local(3), read, SetLocal(4), Local(4), If(self::If::Gt, label(1))]);
                code.mark(0).add(&[none]).mark(1);
                code.add(&[Local(3), Const(0), Local(2), Const(0), Local(4), copy, Local(4), ReturnValue]).end()
            }
            Papers::ASN1_TIME_to_Calendar => {
                let set = self.refer(call(VIRTUAL, "java/util/Calendar", "set(IIIIII)V"));
                code.add(&[Local(0), goes(method, 1, 0), SetLocal(3), Local(2)]);
                for i in 0..6 {
                    code.add(&[Local(3), Const(i), does(Does::NumberAt)]);
                }
                code.add(&[Local(3), frees, set, Return]).end()
            }
            _ => {
                let of_lines = method.reads()?.is_ok();
                let read = match of_lines {
                    true => call(VIRTUAL, "com/android/org/conscrypt/OpenSSLBIOInputStream", "gets([B)I"),
                    false => call(VIRTUAL, "java/io/InputStream", "read([B)I"),
                };
                let read = self.refer(read);
                let of_bundles = matches!(method, Papers::d2i_PKCS7_bio | Papers::PEM_read_bio_PKCS7);
                let which = if of_bundles { Local(2) } else { Const(0) };
                // The array, and how much came into it.
                code.add(&[Local(0), which, does(Does::Begins(method))]).mark(0);
                code.add(&[Local(0), does(Does::Wants), SetLocal(3), Local(3), If(self::If::Eq, label(1))]);
                code.add(&[Local(3), bytes, SetLocal(4), Local(0), object, Local(4), read, SetLocal(5)]);
                code.add(&[Local(0), Local(4), reads, Local(5), does(Does::Takes), Goto(label(0))]).mark(1);
                code.add(&[Local(0), which, goes(method, 2, 0)]);
                if matches!(method, Papers::ASN1_seq_unpack_X509_bio) || of_bundles {
                    return Some(code.add(&[Crypto(Step::AsArray(Element::Wide)), ReturnValue]).end());
                }
                code.add(&[Const(0), ReturnWide]).end()
            }
        })
    }

    /// Hands an array to a stream. Where that throws the real process ends: Conscrypt then throws something of its own, with
    /// that still on its way.
    pub(crate) fn art_stream(&mut self, class: &str, method: &str) -> Ins {
        let calls = self.refer(call(if class.contains("Upcalls") { STATICALLY } else { VIRTUAL }, class, method));
        let of = class.rsplit('/').next().expect("its name");
        let stops = self.refuse(format!("what {of} throws into BoringSSL on Android, which ends the process"));
        let returns = if method.ends_with('V') { Return } else { ReturnValue };
        let code = vec![Local(0), Local(1), calls, returns, Pop(1), stops, Return];
        let m = self.made(&format!("BoringSSL's {} of {of} on Android", &method[..4]), 2, 2, code);
        self.methods[m as usize].handlers.push(Handler { from: 0, to: 3, at: 4, class: None });
        Call(m)
    }

    /// An array of texts, or of pairs of a number and a text or bytes, from the thing that is on the stack. `next`: the first
    /// local that is free.
    pub(crate) fn art_objects(&mut self, code: &mut Code, next: u16, are_pairs: bool) {
        let does = |d: Does| Crypto(Step::Does(d));
        let (hands, frees) = (Crypto(Step::Hands), Crypto(Step::Frees));
        let text = "newStringFromUtf8Bytes([BII)Ljava/lang/String;";
        let text = self.refer(call(STATICALLY, "java/lang/StringFactory", text));
        let [all, made, i, one, pair, way] = [0, 1, 2, 3, 4, 5].map(|n| next + n);
        let as_text = [Local(one), Const(0), Local(one), Length, text];
        let class = if are_pairs { "[[Ljava/lang/Object;" } else { "[Ljava/lang/String;" };
        let array = self.refer(Ref::NewArray(class.into()));
        let (put, half) = (PutElement(Element::Reference), Do(crate::jvm::Ty::Int, crate::jvm::Do::Shr));
        code.add(&[SetLocal(all), Local(all), If(self::If::Ne, label(80)), Const(0), ReturnValue]);
        code.mark(80).add(&[Local(all), does(Does::Count)]);
        if are_pairs {
            code.add(&[Const(1), half]);
        }
        code.add(&[array, SetLocal(made), Const(0), SetLocal(i)]).mark(81);
        code.add(&[Local(i), Local(made), Length, IfTwo(self::If::Ge, label(82))]);
        if are_pairs {
            let objects = self.refer(Ref::NewArray("[Ljava/lang/Object;".into()));
            let boxes = self.refer(call(STATICALLY, "java/lang/Integer", "valueOf(I)Ljava/lang/Integer;"));
            let twice = [Local(i), Local(i), Do(crate::jvm::Ty::Int, crate::jvm::Do::Add)];
            let second = [&twice[..], &[Const(1), Do(crate::jvm::Ty::Int, crate::jvm::Do::Add)]].concat();
            code.add(&[Const(2), objects, SetLocal(pair), Local(pair), Const(0), Local(all)]).add(&twice);
            code.add(&[Const(0), does(Does::ByteAt), boxes, put, Local(all)]).add(&second);
            code.add(&[does(Does::PartAt), SetLocal(one), Local(pair), Const(1), Local(all)]).add(&twice);
            // Bytes, a text in UTF-8, or one in UTF-16.
            code.add(&[Const(1), does(Does::ByteAt), SetLocal(way), Local(way), Const(2)]);
            code.add(&[IfTwo(self::If::Eq, label(83)), Local(one), hands, SetLocal(one)]);
            code.add(&[Local(way), If(self::If::Ne, label(84)), Local(one), Goto(label(85))]);
            code.mark(84).add(&as_text).add(&[Goto(label(85))]).mark(83);
            let (makes, chars) = ("newStringFromChars(II[C)Ljava/lang/String;", Crypto(Step::AsArray(Element::Char)));
            let makes = self.refer(call(STATICALLY, "java/lang/StringFactory", makes));
            code.add(&[Local(one), chars, SetLocal(one), Const(0), Local(one), Length, Local(one), makes]);
            code.mark(85).add(&[put, Local(made), Local(i), Local(pair)]);
        } else {
            code.add(&[Local(all), Local(i), does(Does::PartAt), hands, SetLocal(one), Local(made), Local(i)]);
            code.add(&as_text);
        }
        code.add(&[put, Inc(i, 1), Goto(label(81))]).mark(82);
        code.add(&[Local(all), frees, Local(made), ReturnValue]);
    }
}
