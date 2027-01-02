//! `java.lang.Character` on Android, which asks ICU of each character that isn't ASCII.

use crate::guest::stop;
use crate::jvm::link::{call, STATICALLY};
use crate::jvm::native::files::{label, Code};
use crate::jvm::slots::Slots;
use crate::jvm::{If, Ins, Jvm, Trouble};
use determino_base::icu::{kind, Characters, ALPHABETIC, FOLDER, IDEOGRAPHIC};
use serde::{Deserialize, Serialize};
use std::sync::Arc;
use Ins::*;

/// What is asked of the character on the stack.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Letter {
    Kind,
    /// Is it one of these kinds?
    IsOf(u32),
    /// Has it this?
    Is(u32),
    IsWhite,
    IsIgnorable,
    IsInNames,
    Lower,
    Upper,
    Title,
    /// With the radix above it.
    Digit,
    Number,
    Direction,
    IsMirrored,
}

fn is_ignorable(all: &Characters, c: u32) -> bool {
    match c {
        0..=8 | 0xe..=0x1b | 0x7f..=0x9f => true,
        0..=0x9f => false,
        _ => all.kind(c) == kind::FORMAT,
    }
}

impl Letter {
    pub(crate) fn done(self, jvm: &mut Jvm, slots: &mut Slots) -> Result<(), Trouble> {
        let Some(all) = jvm.letters_of_icu() else {
            return Ok(stop("a character that isn't ASCII, without ICU's data file of this Android")?);
        };
        let radix = if self == Letter::Digit { slots.pop().expect("its radix") as u32 } else { 0 };
        let c = slots.pop().expect("the character") as u32;
        slots.push(match self {
            Letter::Kind => all.kind(c) as i64,
            Letter::IsOf(kinds) => all.is_of(c, kinds) as i64,
            Letter::Is(what) => all.is(c, what) as i64,
            Letter::IsWhite => {
                let breaks = all.is_of(c, kind::SPACES) && !matches!(c, 0xa0 | 0x2007 | 0x202f);
                (breaks || matches!(c, 9..=13 | 0x1c..=0x1f)) as i64
            }
            Letter::IsIgnorable => is_ignorable(&all, c) as i64,
            Letter::IsInNames => {
                let digit = 1 << kind::DIGIT;
                let kinds = kind::LETTERS | kind::LETTER_NUMBER | digit | kind::CONNECTOR | kind::MARKS_IN_WORDS;
                (all.is_of(c, kinds) || is_ignorable(&all, c)) as i64
            }
            Letter::Lower => all.lower(c) as i32 as i64,
            Letter::Upper => all.upper(c) as i32 as i64,
            Letter::Title => all.title(c) as i32 as i64,
            Letter::Digit => all.digit(c, radix).map_or(-1, |d| d as i64),
            Letter::Number => match all.number(c) {
                None => -1,
                Some(n) if n < 0.0 || n.fract() != 0.0 => -2,
                // What x86's instruction gives for one that doesn't fit.
                Some(n) if n > i32::MAX as f64 => i32::MIN as i64,
                Some(n) => n as i64,
            },
            Letter::Direction => all.direction(c) as i64,
            Letter::IsMirrored => all.is_mirrored(c) as i64,
        });
        Ok(())
    }
}

impl Jvm {
    /// ICU's data file in the system.
    pub(crate) fn file_of_icu(&self) -> Option<&[u8]> {
        let library = self.library.as_ref()?;
        // Simple: the newest of them, if there are several.
        library.file(library.below(FOLDER).filter(|f| f.ends_with(".dat")).max()?)
    }

    /// What it says of them. None: there is no such file.
    pub(super) fn letters_of_icu(&mut self) -> Option<Arc<Characters>> {
        if self.characters.is_none() {
            self.characters = self.file_of_icu().and_then(Characters::read);
        }
        self.characters.clone()
    }

    pub(super) fn art_letters(&mut self, name: &str) -> Option<Vec<Ins>> {
        let one = |k: u32| Letter::IsOf(1 << k);
        let asks = match name {
            "getTypeImpl" => Letter::Kind,
            "isLowerCaseImpl" => one(kind::LOWER),
            "isUpperCaseImpl" => one(kind::UPPER),
            "isTitleCaseImpl" => one(kind::TITLE),
            "isDigitImpl" => one(kind::DIGIT),
            "isDefinedImpl" => Letter::IsOf(!1),
            "isLetterImpl" => Letter::IsOf(kind::LETTERS),
            "isLetterOrDigitImpl" => Letter::IsOf(kind::LETTERS | 1 << kind::DIGIT),
            "isAlphabeticImpl" => Letter::Is(ALPHABETIC),
            "isIdeographicImpl" => Letter::Is(IDEOGRAPHIC),
            "isUnicodeIdentifierStartImpl" => Letter::IsOf(kind::LETTERS | kind::LETTER_NUMBER),
            "isUnicodeIdentifierPartImpl" => Letter::IsInNames,
            "isIdentifierIgnorableImpl" => Letter::IsIgnorable,
            "isSpaceCharImpl" => Letter::IsOf(kind::SPACES),
            "isWhitespaceImpl" => Letter::IsWhite,
            "toLowerCaseImpl" => Letter::Lower,
            "toUpperCaseImpl" => Letter::Upper,
            "toTitleCaseImpl" => Letter::Title,
            "digitImpl" => return Some(vec![Local(0), Local(1), Ins::Letter(Letter::Digit), ReturnValue]),
            "getNumericValueImpl" => Letter::Number,
            "getDirectionalityImpl" => Letter::Direction,
            "isMirroredImpl" => Letter::IsMirrored,
            // Simple: by ICU's Java classes, which have the same names, and not at once.
            "getNameImpl" => {
                let mut of = |name: &str| {
                    let takes = format!("{name}(I)Ljava/lang/String;");
                    self.refer(call(STATICALLY, "android/icu/lang/UCharacter", &takes))
                };
                let (plain, extended) = (of("getName"), of("getExtendedName"));
                let mut code = Code::new(&[]);
                for (from, to, next) in [(0, 0x1f, 0), (0x7f, 0x9f, 1)] {
                    code.add(&[Local(0), Const(from), IfTwo(self::If::Lt, label(next))]);
                    code.add(&[Local(0), Const(to), IfTwo(self::If::Gt, label(next))]);
                    code.add(&[Local(0), extended, ReturnValue]).mark(next);
                }
                return Some(code.add(&[Local(0), plain, ReturnValue]).end());
            }
            _ => return None,
        };
        Some(vec![Local(0), Ins::Letter(asks), ReturnValue])
    }
}
