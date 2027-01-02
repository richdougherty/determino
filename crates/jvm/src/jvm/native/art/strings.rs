//! Native methods of `String` and of those that make one: its characters are in the object itself.

use super::TEXT;
use crate::jvm::android::Letters as Of;
use crate::jvm::android::{COUNT, LETTERS};
use crate::jvm::link::{call, SPECIAL, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::{Do, Element, If, Ins, Jvm, Ref, Ty};
use crate::memory::Order;
use Ins::*;

impl Jvm {
    pub(super) fn art_text(&mut self, method: &str) -> Option<Vec<Ins>> {
        let character = self.character();
        Some(match method {
            "charAt(I)C" => {
                const WRONG: &str = "java/lang/StringIndexOutOfBoundsException";
                let init = self.refer(call(SPECIAL, WRONG, "<init>(II)V"));
                let mut wrong = vec![self.refer(Ref::New(WRONG.into())), Dup(1, 0)];
                wrong.extend(self.letters_of(0));
                wrong.extend([Local(1), init, Throw]);
                let mut code = Code::new(&[Local(1), If(self::If::Lt, label(0))]);
                code.add(&[Local(1)]).add(&self.letters_of(0)).add(&[IfTwo(self::If::Ge, label(0))]);
                code.add(&[Local(0), Local(1), character, ReturnValue]).mark(0).add(&wrong).end()
            }
            "getCharsNoCheck(II[CI)V" => {
                let count = [Local(2), Local(1), Do(Ty::Int, self::Do::Sub)];
                let mut code = vec![Local(0), Local(1)];
                code.extend(count);
                code.extend([Local(3), Local(4), Letters(Of::Into), Return]);
                code
            }
            "fastSubstring(II)Ljava/lang/String;" => {
                vec![Local(0), Local(1), Local(2), Letters(Of::OfText), ReturnValue]
            }
            "toCharArray()[C" => {
                let new = self.refer(Ref::NewArray("[C".into()));
                let mut code = self.letters_of(0).to_vec();
                code.extend([SetLocal(2), Local(2), new, SetLocal(1)]);
                code.extend([
                    Local(0),
                    Const(0),
                    Local(2),
                    Local(1),
                    Const(0),
                    Letters(Of::Into),
                    Local(1),
                    ReturnValue,
                ]);
                code
            }
            // Simple: by way of an array.
            "concat(Ljava/lang/String;)Ljava/lang/String;" => {
                let new = self.refer(Ref::NewArray("[C".into()));
                let add = Do(Ty::Int, self::Do::Add);
                let mut code = Code::new(&self.letters_of(0));
                code.add(&[SetLocal(2)]).add(&self.letters_of(1)).add(&[
                    SetLocal(3),
                    Local(3),
                    If(self::If::Ne, label(0)),
                ]);
                code.add(&[Local(0), ReturnValue]).mark(0).add(&[Local(2), Local(3), add, new, SetLocal(4)]);
                code.add(&[Local(0), Const(0), Local(2), Local(4), Const(0), Letters(Of::Into)]);
                code.add(&[Local(1), Const(0), Local(3), Local(4), Local(2), Letters(Of::Into)]);
                code.add(&[Local(4), Const(0), Local(2), Local(3), add, Letters(Of::OfChars), ReturnValue]).end()
            }
            "doReplace(CC)Ljava/lang/String;" => {
                let all = self.refer(call(VIRTUAL, TEXT, "toCharArray()[C"));
                let mut code = Code::new(&[Local(0), all, SetLocal(3), Const(0), SetLocal(4)]);
                code.mark(0).add(&[Local(4), Local(3), Length, IfTwo(self::If::Ge, label(2))]);
                code.add(&[Local(3), Local(4), GetElement(Element::Char), Local(1), IfTwo(self::If::Ne, label(1))]);
                code.add(&[Local(3), Local(4), Local(2), PutElement(Element::Char)]);
                code.mark(1).add(&[Inc(4, 1), Goto(label(0))]);
                code.mark(2).add(&[Local(3), Const(0), Local(3), Length, Letters(Of::OfChars), ReturnValue]).end()
            }
            "compareTo(Ljava/lang/String;)I" => {
                let sub = Do(Ty::Int, self::Do::Sub);
                let mut code = Code::new(&self.letters_of(0));
                code.add(&[SetLocal(2)]).add(&self.letters_of(1)).add(&[SetLocal(3), Const(0), SetLocal(4)]).mark(0);
                for n in [2, 3] {
                    code.add(&[Local(4), Local(n), IfTwo(self::If::Ge, label(1))]);
                }
                code.add(&[Local(0), Local(4), character, Local(1), Local(4), character, sub, SetLocal(5)]);
                code.add(&[Inc(4, 1), Local(5), If(self::If::Eq, label(0)), Local(5), ReturnValue]);
                code.mark(1).add(&[Local(2), Local(3), sub, ReturnValue]).end()
            }
            "fillBytesLatin1([BI)V" | "fillBytesUTF16([BI)V" => {
                let wide = method.starts_with("fillBytesU");
                let mut code = vec![Local(0), Const(0)];
                code.extend(self.letters_of(0));
                code.extend([Local(1), Local(2), Letters(Of::IntoBytes { wide }), Return]);
                code
            }
            // Simple: by way of an array.
            "doRepeat(I)Ljava/lang/String;" => {
                let new = self.refer(Ref::NewArray("[C".into()));
                let (add, times) = (Do(Ty::Int, self::Do::Add), Do(Ty::Int, self::Do::Mul));
                let mut code = Code::new(&self.letters_of(0));
                code.add(&[SetLocal(2), Local(2), Local(1), times, new, SetLocal(3), Const(0), SetLocal(4)]).mark(0);
                code.add(&[Local(4), Local(3), Length, IfTwo(self::If::Ge, label(1))]);
                code.add(&[Local(0), Const(0), Local(2), Local(3), Local(4), Letters(Of::Into)]);
                code.add(&[Local(4), Local(2), add, SetLocal(4), Goto(label(0))]).mark(1);
                code.add(&[Local(3), Const(0), Local(3), Length, Letters(Of::OfChars), ReturnValue]).end()
            }
            "intern()Ljava/lang/String;" => vec![Local(0), Letters(Of::Interned), ReturnValue],
            _ => return None,
        })
    }

    /// The character at an index, as an int.
    pub(super) fn character(&mut self) -> Ins {
        let name = "a character of a String";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let plain = |e| GetAt(e, Order::Plain);
        let mut code =
            Code::new(&[Local(0), Const(COUNT as i64), plain(Element::Int), Const(1), Do(Ty::Int, self::Do::And)]);
        code.add(&[If(self::If::Ne, label(0)), Local(0), Local(1), Const(LETTERS as i64), Do(Ty::Int, self::Do::Add)]);
        code.add(&[plain(Element::Byte), ReturnValue]).mark(0).add(&[
            Local(0),
            Local(1),
            Const(1),
            Do(Ty::Int, self::Do::Shl),
        ]);
        let code =
            code.add(&[Const(LETTERS as i64), Do(Ty::Int, self::Do::Add), plain(Element::Char), ReturnValue]).end();
        Call(self.made(name, 2, 2, code))
    }

    /// So many characters of the String in this local.
    pub(super) fn letters_of(&self, text: u16) -> [Ins; 5] {
        let count = GetAt(Element::Int, Order::Plain);
        [Local(text), Const(COUNT as i64), count, Const(1), Do(Ty::Int, self::Do::Ushr)]
    }
}
