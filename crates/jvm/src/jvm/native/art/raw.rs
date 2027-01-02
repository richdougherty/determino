//! Memory as it is: `Unsafe`, and the library's own ways to copy bytes.

use super::INNER;
use crate::jvm::android::Letters as Of;
use crate::jvm::native::files::{label, Code};
use crate::jvm::{Do, Element, If, Ins, Jvm, Ref, Ty};
use Ins::*;

impl Jvm {
    /// Android's has fewer methods than OpenJDK's inner one, and some of them under older names.
    pub(super) fn art_unsafe(&mut self, method: &str) -> Option<Vec<Ins>> {
        let (name, takes) = method.split_once('(')?;
        let inner = match name {
            "getArrayBaseOffsetForComponentType" | "getArrayIndexScaleForComponentType" => {
                let first = name == "getArrayBaseOffsetForComponentType";
                return Some(vec![Local(0), Const(0), ArrayOfClass, ClassOf, Scale { first }, ReturnValue]);
            }
            "addressSize" => return Some(vec![Const(8), ReturnValue]),
            "pageSize" => return Some(vec![Const(4096), ReturnValue]),
            "allocateMemory" => {
                let m = self.as_elsewhere(INNER, "allocateMemory0(J)J", 3);
                let mut code =
                    Code::new(&[LocalWide(1), ConstWide(0), Compare(Ty::Long, 0), If(self::If::Ne, label(0))]);
                return Some(
                    code.add(&[ConstWide(0), ReturnWide]).mark(0).add(&[Local(0), LocalWide(1), m, ReturnWide]).end(),
                );
            }
            "freeMemory" => format!("{name}0"),
            "setMemory" => {
                let m = self.as_elsewhere(INNER, "setMemory0(Ljava/lang/Object;JJB)V", 7);
                return Some(vec![Local(0), Const(0), LocalWide(1), LocalWide(3), Local(5), m, Return]);
            }
            "copyMemory" | "copyMemoryToPrimitiveArray" | "copyMemoryFromPrimitiveArray" => {
                let m = self.as_elsewhere(INNER, "copyMemory0(Ljava/lang/Object;JLjava/lang/Object;JJ)V", 9);
                return Some(match name {
                    "copyMemory" => {
                        vec![Local(0), Const(0), LocalWide(1), Const(0), LocalWide(3), LocalWide(5), m, Return]
                    }
                    _ => self.copies_with_array(name == "copyMemoryToPrimitiveArray", m),
                });
            }
            // At an address: as with null for the object.
            _ if takes.starts_with('J') && (name.starts_with("get") || name.starts_with("put")) => {
                let wide = |d: &str| matches!(d, "J" | "D");
                let (value, gives) = takes[1..].split_once(')')?;
                let arguments = 4 + value.len() as u32 + wide(value) as u32;
                let inner = format!("{name}(Ljava/lang/Object;{takes}");
                let m = self.as_elsewhere(INNER, &inner, arguments);
                let mut code = vec![Local(0), Const(0), LocalWide(1)];
                code.extend((!value.is_empty()).then(|| if wide(value) { LocalWide(3) } else { Local(3) }));
                code.extend([
                    m,
                    if gives == "V" {
                        Return
                    } else if wide(gives) {
                        ReturnWide
                    } else {
                        ReturnValue
                    },
                ]);
                return Some(code);
            }
            "unpark" => return Some(self.art_unpark()),
            "loadFence" | "storeFence" | "fullFence" | "allocateInstance" | "park" => name.to_string(),
            "compareAndSwapObject" => "compareAndSetReference".into(),
            _ if name.starts_with("compareAndSwap") => name.replace("Swap", "Set"),
            _ if name.starts_with("putOrdered") => format!("put{}Release", &name["putOrdered".len()..]),
            _ => name.into(),
        };
        let inner = inner.replace("Object", "Reference");
        self.native_of(INNER, &format!("{inner}({takes}"))
    }

    /// Whole elements, and their offset in the array is counted from the first one.
    fn copies_with_array(&mut self, to: bool, copies: Ins) -> Vec<Ins> {
        let (array, offset) = if to { (3, 4) } else { (1, 2) };
        let whole = |from: u16| {
            let size = [Local(array), ClassOf, Scale { first: false }, Neg(Ty::Int), Convert(Ty::Int, Ty::Long)];
            [&[LocalWide(from)][..], &size, &[Do(Ty::Long, self::Do::And)]].concat()
        };
        let first =
            [Local(array), ClassOf, Scale { first: true }, Convert(Ty::Int, Ty::Long), Do(Ty::Long, self::Do::Add)];
        let inside = [&[Local(array)][..], &whole(offset), &first].concat();
        let mut code = Code::new(&[Local(0)]);
        if to {
            code.add(&[Const(0), LocalWide(1)]).add(&inside);
        } else {
            code.add(&inside).add(&[Const(0), LocalWide(4)]);
        }
        code.add(&whole(6)).add(&[copies, Return]).end()
    }

    /// Between Strings and bytes, without one of ICU's converters.
    pub(super) fn art_bytes(&mut self, method: &str) -> Option<Vec<Ins>> {
        let (name, _) = method.split_once('(')?;
        let plus = Do(Ty::Int, self::Do::Add);
        Some(match name {
            "toUtf8Bytes" => vec![Local(0), Local(1), Local(2), Letters(Of::ToUtf8), ReturnValue],
            "toAsciiBytes" | "toIsoLatin1Bytes" => {
                let most = if name == "toAsciiBytes" { 0x7f } else { 0xff };
                let mut code =
                    Code::new(&[Local(2), self.refer(Ref::NewArray("[B".into())), SetLocal(3), Const(0), SetLocal(4)]);
                code.mark(0).add(&[Local(4), Local(2), IfTwo(self::If::Ge, label(2)), Local(0), Local(1), Local(4)]);
                code.add(&[plus, self.character(), SetLocal(5), Local(5), Const(most), IfTwo(self::If::Le, label(1))]);
                code.add(&[Const('?' as i64), SetLocal(5)]).mark(1).add(&[Local(3), Local(4), Local(5)]);
                code.add(&[PutElement(Element::Byte), Inc(4, 1), Goto(label(0))]).mark(2);
                code.add(&[Local(3), ReturnValue]).end()
            }
            "asciiBytesToChars" | "isoLatin1BytesToChars" => {
                let mut code = Code::new(&[Const(0), SetLocal(4)]);
                code.mark(0).add(&[Local(4), Local(2), IfTwo(self::If::Ge, label(2)), Local(0), Local(1), Local(4)]);
                code.add(&[plus, GetElement(Element::Byte), SetLocal(5)]);
                if name == "asciiBytesToChars" {
                    code.add(&[Local(5), If(self::If::Ge, label(1)), Const(0xfffd), SetLocal(5)]);
                } else {
                    code.add(&[Local(5), Const(0xff), Do(Ty::Int, self::Do::And), SetLocal(5)]);
                }
                code.mark(1).add(&[Local(3), Local(4), Local(5), PutElement(Element::Char), Inc(4, 1), Goto(label(0))]);
                code.mark(2).add(&[Return]).end()
            }
            _ => return None,
        })
    }
}
