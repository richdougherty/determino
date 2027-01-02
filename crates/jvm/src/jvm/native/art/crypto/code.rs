//! The code of `NativeCrypto`'s methods, and of `NativeBN`'s: how arguments come to a step, and what comes of it to Java.

use super::keys::ForJava;
use super::{Calls, Crypto, Does, CRYPTO};
use crate::jvm::link::{call, types, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::sys::Sys as Asks;
use crate::jvm::{Element, If, Ins, Jvm, Ref, Ty};
use Ins::*;

impl Jvm {
    pub(crate) fn art_crypto(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let name = method.split_once('(')?.0;
        // What is given as an object goes by the address in that.
        let of =
            |jvm: &mut Jvm, n: u16| [Local(n), jvm.get("com/android/org/conscrypt/NativeRef", "address", "J"), Pop(1)];
        let mut code = Code::new(&[]);
        if class == "libcore/math/NativeBN" {
            // A long takes two locals, of which the first has it.
            return Some(match name {
                "BN_new" => vec![Crypto(Crypto::NewNumber), Const(0), ReturnWide],
                "BN_free" => vec![Local(0), Crypto(Crypto::Frees), Return],
                "litEndInts2bn" => vec![Local(3), Local(0), Local(1), Local(2), Crypto(Crypto::Sets), Return],
                "bn2litEndInts" => vec![Local(0), Crypto(Crypto::Tells), ReturnValue],
                "BN_mul" => vec![Local(0), Local(2), Local(4), Crypto(Crypto::Times), Return],
                "BN_div" => vec![Local(0), Local(2), Local(4), Local(6), Crypto(Crypto::Divided), Return],
                "BN_mod_exp" => vec![Local(0), Local(2), Local(4), Local(6), Crypto(Crypto::Power), Return],
                _ => return None,
            });
        }
        if class != CRYPTO {
            return None;
        }
        let sum = of(self, 0);
        let others = self.art_ciphers(name).or_else(|| self.art_papers(name)).or_else(|| self.art_engine(name));
        if let Some(code) = others.or_else(|| self.art_called(method)) {
            return Some(code);
        }
        Some(match name {
            // Its classes and methods are known here anyway.
            "clinit" => vec![Return],
            // Of one outside the heap; 0 of others.
            "getDirectBufferAddress" => {
                let is_direct = self.refer(call(VIRTUAL, "java/nio/Buffer", "isDirect()Z"));
                code.add(&[Local(0), is_direct, If(self::If::Eq, label(0)), Local(0)]);
                code.add(&[self.get("java/nio/Buffer", "address", "J"), ReturnWide]).mark(0);
                code.add(&[ConstWide(0), ReturnWide]).end()
            }
            "EVP_has_aes_hardware" => vec![Const(1), ReturnValue],
            "RAND_bytes" => vec![Local(0), Const(0), Local(0), Length, Sys(Asks::Random), Return],
            "EVP_MD_CTX_create" | "HMAC_CTX_new" => vec![Crypto(Crypto::New), Const(0), ReturnWide],
            "EVP_MD_CTX_destroy" | "HMAC_CTX_free" => vec![Local(0), Crypto(Crypto::Frees), Return],
            "EVP_get_digestbyname" => {
                let wrong = self.thrower("java/lang/RuntimeException", Some("Hash algorithm not found".into()));
                code.add(&[Local(0), Crypto(Crypto::Named), SetLocal(1), Local(1), If(self::If::Ge, label(0))]);
                code.add(&[Call(wrong)]).mark(0).add(&[Local(1), Const(0), ReturnWide]).end()
            }
            "EVP_MD_size" => vec![Local(0), Crypto(Crypto::Size), ReturnValue],
            "EVP_MD_CTX_cleanup" => code.add(&sum).add(&[Const(0), Crypto(Crypto::Begins), Return]).end(),
            "EVP_DigestInit_ex" => code.add(&sum).add(&[Local(1), Crypto(Crypto::Begins), Const(1), ReturnValue]).end(),
            "EVP_MD_CTX_copy_ex" => {
                code.add(&sum).add(&of(self, 1)).add(&[Crypto(Crypto::Copies), Const(1), ReturnValue]).end()
            }
            "EVP_DigestUpdate" | "HMAC_Update" => {
                let none = self.thrower("java/lang/NullPointerException", Some("inBytes".into()));
                let beside = self.thrower("java/lang/ArrayIndexOutOfBoundsException", Some("inBytes".into()));
                code.add(&[Local(1), If(self::If::Ne, label(0)), Call(none)]).mark(0);
                code.add(&[Local(2), Local(3), Do(Ty::Int, crate::jvm::Do::Or), If(self::If::Lt, label(1))]);
                code.add(&[Local(1), Length, Local(2), Do(Ty::Int, crate::jvm::Do::Sub), Local(3)]);
                code.add(&[IfTwo(self::If::Ge, label(2))]).mark(1).add(&[Call(beside)]).mark(2);
                code.add(&sum).add(&[Local(1), Local(2), Local(3), Crypto(Crypto::Adds), Return]).end()
            }
            "EVP_DigestUpdateDirect" | "HMAC_UpdateDirect" => {
                code.add(&sum).add(&[Const(0), Local(1), Local(3), Crypto(Crypto::Adds), Return]).end()
            }
            "EVP_DigestFinal_ex" => code.add(&sum).add(&[Local(1), Local(2), Crypto(Crypto::Ends), ReturnValue]).end(),
            "HMAC_Init_ex" => code.add(&sum).add(&[Local(2), Local(1), Crypto(Crypto::BeginsWithKey), Return]).end(),
            "HMAC_Reset" => code.add(&sum).add(&[Crypto(Crypto::BeginsAnew), Return]).end(),
            "HMAC_Final" => code.add(&sum).add(&[Crypto(Crypto::EndsWithKey), ReturnValue]).end(),
            _ => return None,
        })
    }
}

impl Jvm {
    /// What a method of `NativeCrypto` that isn't about bytes alone does: its arguments are read as they come, and what it made goes
    /// where its type says.
    fn art_called(&mut self, method: &str) -> Option<Vec<Ins>> {
        let (name, _) = method.split_once('(')?;
        if name == "EVP_HPKE_CTX_free" {
            let null = self.thrower("java/lang/NullPointerException", Some("ctx == null".into()));
            let mut code = Code::new(&[Local(0), If(self::If::Ne, label(0)), Call(null)]);
            return Some(code.mark(0).add(&[Local(0), Crypto(Crypto::Frees), Return]).end());
        }
        if matches!(name, "EVP_PKEY_free" | "EVP_PKEY_CTX_free") {
            return Some(vec![Local(0), Crypto(Crypto::Frees), Return]);
        }
        let is_direct = name.ends_with("UpdateDirect");
        let called = Calls::named(name.strip_suffix("Direct").filter(|_| is_direct).unwrap_or(name))?;
        let (arguments, back) = types(&method[name.len()..]);
        // What only keeps another alive meanwhile.
        let is_holder = |one: &str| {
            ["/OpenSSLX509C", "/NativeSsl;", "/AbstractSessionContext;"].iter().any(|holder| one.contains(holder))
        };
        let of_links = matches!(called, Calls::Links(_));
        let mut locals = Vec::new();
        let mut next = 0;
        for one in &arguments {
            locals.push(next);
            next += if *one == "J" { 2 } else { 1 };
        }
        let mut code = Code::new(&[]);
        if is_direct {
            let null = Call(self.thrower("java/lang/NullPointerException", None));
            code.add(&[Local(1), If(self::If::Ne, label(90)), null]).mark(90);
        }
        let address = self.get("com/android/org/conscrypt/NativeRef", "address", "J");
        let (mut pushes, mut arrays) = (Vec::new(), 0u16);
        for (i, (one, n)) in arguments.iter().zip(&locals).enumerate() {
            let is_address = is_direct && i == 1;
            if one.starts_with('[') || one.ends_with("String;") || is_address {
                arrays |= 1 << pushes.len();
            }
            match *one {
                one if is_holder(one) => {}
                // All of it, so from its first byte.
                "J" if is_address => {
                    pushes.push(vec![Local(*n), Const(0), Local(locals[2]), Crypto(Crypto::ReadsAt)]);
                    pushes.push(vec![Const(0)]);
                }
                "J" | "I" | "Z" | "Ljava/security/PrivateKey;" => pushes.push(vec![Local(*n)]),
                "[B" => pushes.push(vec![Local(*n), Crypto(Crypto::Reads { needs: false })]),
                "[[B" | "[Ljava/lang/String;" => {
                    self.art_parts(&mut code, *n, next, *one != "[[B", 100 + 10 * i as u32);
                    pushes.push(vec![Local(next)]);
                    next += 3;
                }
                "[I" if of_links => {
                    let (first, times) = (Const(self.first(Element::Int) as i64), Do(Ty::Int, crate::jvm::Do::Mul));
                    code.add(&[Const(0), SetLocal(next), Local(*n), If(self::If::Eq, label(i as u32))]);
                    code.add(&[Local(*n), first, Local(*n), Length, Const(4), times, first]);
                    code.add(&[Do(Ty::Int, crate::jvm::Do::Add), Crypto(Crypto::ReadsAt), SetLocal(next)]);
                    code.mark(i as u32);
                    pushes.push(vec![Local(next)]);
                    next += 1;
                }
                "[I" | "[J" => {
                    let (kind, size) = if *one == "[I" { (Element::Int, 4) } else { (Element::Wide, 8) };
                    let first = Const(self.first(kind) as i64);
                    let (times, plus) = (Do(Ty::Int, crate::jvm::Do::Mul), Do(Ty::Int, crate::jvm::Do::Add));
                    let end = [Local(*n), Length, Const(size), times, first, plus];
                    pushes.push([&[Local(*n), first][..], &end, &[Crypto(Crypto::ReadsAt)]].concat());
                }
                "Ljava/lang/String;" => {
                    code.add(&[Const(0), SetLocal(next), Local(*n), If(self::If::Eq, label(i as u32))]);
                    code.add(&[Local(*n), Crypto(Crypto::Text), SetLocal(next)]).mark(i as u32);
                    pushes.push(vec![Local(next)]);
                    next += 1;
                }
                // An object that has the address; -1 for null.
                _ => {
                    code.add(&[Const(-1), SetLocal(next), Local(*n), If(self::If::Eq, label(i as u32))]);
                    code.add(&[Local(*n), address, Pop(1), SetLocal(next)]).mark(i as u32);
                    pushes.push(vec![Local(next)]);
                    next += 1;
                }
            }
        }
        let bytes = self.refer(Ref::NewArray("[B".into()));
        let keys = if let Calls::Keys(k) = called { Some(k) } else { None };
        if called.draws() {
            code.add(&[Const(48), bytes, SetLocal(next), Local(next), Const(0), Const(48), Sys(Asks::Random)]);
            arrays |= 1 << pushes.len();
            pushes.push(vec![Local(next), Crypto(Crypto::Reads { needs: false })]);
        }
        code.add(&pushes.concat()).add(&[Crypto(Crypto::Does(Does::Call(called, pushes.len() as u8, arrays)))]);
        if keys.is_some_and(|k| k.asks()) {
            self.art_asks(&mut code, next);
        }
        if let Some((to, from)) = keys.and_then(|k| k.fills()) {
            let from = from.map_or(Const(0), Local);
            code.add(&[Local(to), from, Crypto(Crypto::Writes)]);
            // It went well: no more is told.
            if back == "Z" {
                code.add(&[Pop(1), Const(1)]);
            }
            return Some(code.add(&[ReturnValue]).end());
        }
        let hands = Crypto(Crypto::Hands);
        let is_pair = name.ends_with("_keypair") || name.ends_with("_generate_key");
        let part = |i: usize| [Local(next), Crypto(Crypto::Does(Does::Part(i as u8)))];
        Some(match back {
            "V" if is_pair => {
                code.add(&[SetLocal(next)]);
                for to in 0..2 {
                    code.add(&part(to)).add(&[Local(to as u16), Const(0), Crypto(Crypto::Writes), Pop(1)]);
                }
                code.add(&[Local(next), Crypto(Crypto::Frees), Return]).end()
            }
            "V" => code.add(&[Return]).end(),
            "Ljava/lang/Object;" | "[Ljava/lang/Object;" => {
                let side = "com/android/org/conscrypt/NativeRef$EVP_HPKE_CTX";
                let (new, init) = (self.refer(Ref::New(side.into())), self.refer(call(SPECIAL, side, "<init>(J)V")));
                code.add(&[SetLocal(next), new, Dup(1, 0), SetLocal(next + 1), Local(next), Const(0), init]);
                if back == "Ljava/lang/Object;" {
                    return Some(code.add(&[Local(next + 1), ReturnValue]).end());
                }
                let (array, put) =
                    (self.refer(Ref::NewArray("[Ljava/lang/Object;".into())), PutElement(Element::Reference));
                code.add(&[Const(2), array, SetLocal(next + 2), Local(next + 2), Const(0), Local(next + 1), put]);
                code.add(&part(0)).add(&[hands, SetLocal(next + 3), Local(next + 2), Const(1), Local(next + 3), put]);
                code.add(&[Local(next + 2), ReturnValue]).end()
            }
            "J" => code.add(&[Const(0), ReturnWide]).end(),
            "[B" => code.add(&[hands, ReturnValue]).end(),
            "[J" => code.add(&[Crypto(Crypto::AsArray(Element::Wide)), ReturnValue]).end(),
            "[Z" => code.add(&[Crypto(Crypto::AsArray(Element::Truth)), ReturnValue]).end(),
            "[Ljava/lang/String;" | "[[Ljava/lang/Object;" => {
                self.art_objects(&mut code, next, back.starts_with("[["));
                code.end()
            }
            "[[B" if of_links => {
                self.art_arrays(&mut code, next, 92);
                code.add(&[ReturnValue]).end()
            }
            "Ljava/lang/String;" if of_links => {
                self.art_text_of(&mut code, next, 92);
                code.add(&[ReturnValue]).end()
            }
            "[[B" => {
                let parts = keys.map_or(2, |k| k.parts());
                let all = self.refer(Ref::NewArray("[[B".into()));
                code.add(&[SetLocal(next), Const(parts as i64), all, SetLocal(next + 1)]);
                for i in 0..parts {
                    code.add(&part(i)).add(&[hands, SetLocal(next + 2), Local(next + 1), Const(i as i64)]);
                    code.add(&[Local(next + 2), PutElement(Element::Reference)]);
                }
                code.add(&[Local(next), Crypto(Crypto::Frees), Local(next + 1), ReturnValue]).end()
            }
            "Ljava/lang/String;" => {
                let makes = "newStringFromUtf8Bytes([BII)Ljava/lang/String;";
                let makes = self.refer(call_of_factory(makes));
                code.add(&[hands, SetLocal(next), Local(next), If(self::If::Ne, label(91))]);
                code.add(&[Const(0), ReturnValue]).mark(91);
                code.add(&[Local(next), Const(0), Local(next), Length, makes, ReturnValue]).end()
            }
            _ => code.add(&[ReturnValue]).end(),
        })
    }

    /// Asks a key of Java's for what the thing on the stack wants of it, if it wants something: then there stands what came of it.
    /// `next`: the first local that is free.
    pub(crate) fn art_asks(&mut self, code: &mut Code, next: u16) {
        let does = |d: Does| Crypto(Crypto::Does(d));
        let asked = |n: u8| [Local(next), does(Does::Asked(n))];
        let class = "com/android/org/conscrypt/CryptoUpcalls";
        code.add(&[SetLocal(next)]).add(&asked(0)).add(&[If(self::If::Eq, label(73))]);
        code.add(&[Const(0)]).add(&asked(0)).add(&[If(self::If::Lt, label(72)), Pop(1)]);
        for (i, method) in (1..).zip(ForJava::METHODS) {
            if i < 3 {
                code.add(&asked(0)).add(&[Const(i), IfTwo(self::If::Ne, label(69 + i as u32))]);
            }
            // What a key of an elliptic curve throws ends the process; what one of RSA throws goes on to whoever called.
            let calls = match i {
                1 => self.art_stream(class, method),
                _ => self.refer(call(STATICALLY, class, method)),
            };
            code.add(&asked(1));
            if i > 1 {
                code.add(&asked(2));
            }
            code.add(&asked(3)).add(&[Crypto(Crypto::Hands), calls, Goto(label(72))]);
            if i < 3 {
                code.mark(69 + i as u32);
            }
        }
        code.mark(72).add(&[SetLocal(next + 1), Local(next)]);
        code.add(&[Local(next + 1), Crypto(Crypto::Reads { needs: false }), does(Does::Answers), SetLocal(next)]);
        code.mark(73).add(&[Local(next)]);
    }

    fn art_ciphers(&mut self, name: &str) -> Option<Vec<Ins>> {
        const NULL: &str = "java/lang/NullPointerException";
        let does = |d: Does| Crypto(Crypto::Does(d));
        let (reads, needs) = (Crypto(Crypto::Reads { needs: false }), Crypto(Crypto::Reads { needs: true }));
        let (writes, hands) = (Crypto(Crypto::Writes), Crypto(Crypto::Hands));
        let it = [Local(0), self.get("com/android/org/conscrypt/NativeRef", "address", "J"), Pop(1)];
        let mut code = Code::new(&[]);
        if let Some(n) = super::ciphers::sealed_named(name) {
            return Some(vec![Const(n), Const(0), ReturnWide]);
        }
        Some(match name {
            "EVP_get_cipherbyname" => {
                let null = Call(self.thrower(NULL, Some("algorithm == null".into())));
                code.add(&[Local(0), If(self::If::Ne, label(0)), null]).mark(0);
                code.add(&[Local(0), Crypto(Crypto::Text), does(Does::CipherNamed), Const(0), ReturnWide]).end()
            }
            "EVP_CIPHER_iv_length" => {
                let null = Call(self.thrower(NULL, Some("evpCipher == null".into())));
                code.add(&[Local(0), If(self::If::Ne, label(0)), null]).mark(0);
                code.add(&[Local(0), does(Does::VectorSize), ReturnValue]).end()
            }
            "EVP_CIPHER_CTX_new" => vec![does(Does::NewCipher), Const(0), ReturnWide],
            "CMAC_CTX_new" => vec![does(Does::NewCmac), Const(0), ReturnWide],
            "EVP_CIPHER_CTX_free" | "CMAC_CTX_free" => vec![Local(0), Crypto(Crypto::Frees), Return],
            "EVP_CipherInit_ex" => {
                code.add(&it).add(&[
                    Local(1),
                    Local(3),
                    reads,
                    Local(4),
                    reads,
                    Local(5),
                    does(Does::CipherBegins),
                    Return,
                ]);
                code.end()
            }
            "EVP_CipherUpdate" => {
                code.add(&it).add(&[Local(3), needs, Local(4), Local(5), Local(1), Length, Local(2)]);
                code.add(&[does(Does::CipherTakes), Local(1), Local(2), writes, ReturnValue]).end()
            }
            "EVP_CipherFinal_ex" => {
                code.add(&it).add(&[Local(1), Length, Local(2), does(Does::CipherEnds)]);
                code.add(&[Local(1), Local(2), writes, ReturnValue]).end()
            }
            "EVP_CIPHER_CTX_block_size" => code.add(&it).add(&[does(Does::BlockSize), ReturnValue]).end(),
            "get_EVP_CIPHER_CTX_buf_len" => code.add(&it).add(&[does(Does::RestSize), ReturnValue]).end(),
            "get_EVP_CIPHER_CTX_final_used" => code.add(&it).add(&[does(Does::HasLast), ReturnValue]).end(),
            "EVP_CIPHER_CTX_set_padding" => code.add(&it).add(&[Local(1), does(Does::Padding), Return]).end(),
            "EVP_CIPHER_CTX_set_key_length" => code.add(&it).add(&[Local(1), does(Does::KeySize), Return]).end(),
            "EVP_AEAD_max_overhead" | "EVP_AEAD_nonce_length" => {
                let null = Call(self.thrower(NULL, Some("evpAead == null".into())));
                code.add(&[Local(0), If(self::If::Ne, label(0)), null]).mark(0);
                code.add(&[Const(if name == "EVP_AEAD_max_overhead" { 16 } else { 12 }), ReturnValue]).end()
            }
            "EVP_AEAD_CTX_seal" | "EVP_AEAD_CTX_open" => {
                let seals = does(Does::Seals { back: name == "EVP_AEAD_CTX_open" });
                code.add(&[Local(0), Local(2), needs, Local(3), Local(4), Length, Local(5), Local(6), needs]);
                code.add(&[Local(7), needs, Local(8), Local(9), Local(10), reads, seals]);
                code.add(&[Local(4), Local(5), writes, ReturnValue]).end()
            }
            "EVP_AEAD_CTX_seal_buf" | "EVP_AEAD_CTX_open_buf" => {
                const BUFFER: &str = "java/nio/Buffer";
                let seals = does(Does::Seals { back: name == "EVP_AEAD_CTX_open_buf" });
                let [is_direct, position, limit] =
                    ["isDirect()Z", "position()I", "limit()I"].map(|m| self.refer(call(VIRTUAL, BUFFER, m)));
                let address = self.get(BUFFER, "address", "J");
                for (i, n, what) in [(0, 6, "inBuffer"), (2, 4, "outBuffer")] {
                    let says = format!("{what} is not a direct ByteBuffer");
                    let wrong = Call(self.thrower("java/lang/IllegalArgumentException", Some(says)));
                    code.add(&[
                        Local(n),
                        If(self::If::Eq, label(i)),
                        Local(n),
                        is_direct,
                        If(self::If::Ne, label(i + 1)),
                    ]);
                    code.mark(i).add(&[wrong]).mark(i + 1);
                }
                code.add(&[Local(6), position, SetLocal(8), Local(6), limit, SetLocal(9)]);
                code.add(&[Local(4), position, SetLocal(10), Local(4), limit, SetLocal(11)]);
                code.add(&[Local(0), Local(2), needs, Local(3), Local(11), Local(10), Local(5), needs]);
                code.add(&[Local(6), address, Pop(1), Local(8), Local(9), Crypto(Crypto::ReadsAt), Const(0)]);
                code.add(&[Local(9), Local(8), Do(Ty::Int, crate::jvm::Do::Sub), Local(7), reads, seals]);
                code.add(&[Local(4), address, Pop(1), Local(10), Crypto(Crypto::WritesAt), ReturnValue]);
                code.end()
            }
            "CMAC_Init" => code.add(&it).add(&[Local(1), needs, does(Does::CmacBegins), Return]).end(),
            "CMAC_Update" => {
                code.add(&it).add(&[Local(1), needs, Local(2), Local(3), does(Does::CmacAdds), Return]).end()
            }
            "CMAC_UpdateDirect" => {
                let null = Call(self.thrower(NULL, None));
                code.add(&[Local(1), If(self::If::Ne, label(0)), null]).mark(0).add(&it);
                code.add(&[Local(1), Const(0), Local(3), Crypto(Crypto::ReadsAt), Const(0), Local(3)]);
                code.add(&[does(Does::CmacAdds), Return]).end()
            }
            "CMAC_Final" => code.add(&it).add(&[does(Does::CmacEnds), hands, ReturnValue]).end(),
            "CMAC_Reset" => code.add(&it).add(&[does(Does::CmacBeginsAnew), Return]).end(),
            "chacha20_encrypt_decrypt" => vec![
                Local(0),
                needs,
                Local(1),
                Local(4),
                Local(5),
                needs,
                Local(6),
                needs,
                Local(7),
                does(Does::ChaCha20),
                Local(2),
                Local(3),
                writes,
                Pop(1),
                Return,
            ],
            "Scrypt_generate_key" => {
                for (i, what) in [(0u16, "password"), (1, "salt")] {
                    let null = Call(self.thrower(NULL, Some(format!("{what} == null"))));
                    code.add(&[Local(i), If(self::If::Ne, label(i.into())), null]).mark(i.into());
                }
                code.add(&[Local(0), needs, Local(1), needs, Local(2), Local(3), Local(4), Local(5)]);
                code.add(&[does(Does::Scrypt), hands, ReturnValue]).end()
            }
            _ => return None,
        })
    }
}

fn call_of_factory(method: &str) -> Ref {
    call(STATICALLY, "java/lang/StringFactory", method)
}
