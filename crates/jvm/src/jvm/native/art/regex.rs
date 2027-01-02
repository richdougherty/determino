//! `com.android.icu.util.regex`: the patterns and matchers behind `java.util.regex` on Android.

use crate::guest::{stop, Request};
use crate::jvm::android::units_in;
use crate::jvm::link::{call, SPECIAL};
use crate::jvm::slots::Slots;
use crate::jvm::{Element, If, Ins, Jvm, Ref, Trouble};
use determino_base::icu::regex::{Matcher, Pattern, Wrong, WRONGS};
use determino_base::shared::Shared;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::sync::Arc;
use Ins::*;

use crate::jvm::native::files::{label, Code};

const ERROR: &str = "java/util/regex/PatternSyntaxException";

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Regex {
    /// A String and flags: a new pattern's number, or -1 and then what is wrong, as `Says` (a number of `WRONGS`) and `At`
    /// tell it.
    Compile,
    Says,
    At,
    /// Of a pattern: a new matcher's number.
    Opens,
    /// A matcher, a String, from and to.
    Sets,
    /// Of a matcher and an array: the search, and how it begins; then the array has the groups.
    Matches {
        whole: bool,
    },
    Finds,
    /// With a place above the matcher.
    FindsFrom,
    Count,
    /// A matcher and a number: that one of the begins and ends of its groups.
    Group,
    HitEnd,
    NeedsEnd,
    Anchors,
    SeesAll,
    /// Of a pattern and a name: the group's number, or -1.
    Named,
    /// One that nobody has any more.
    Frees {
        matcher: bool,
    },
}

/// One whose text is there, and, once it was used, what it became.
#[derive(Clone, Debug, Serialize, Deserialize)]
struct Written {
    text: Arc<Vec<u16>>,
    flags: u32,
    #[serde(skip)]
    pattern: Option<Arc<Pattern>>,
}

impl PartialEq for Written {
    fn eq(&self, other: &Self) -> bool {
        (&self.text, self.flags) == (&other.text, other.flags)
    }
}

impl Eq for Written {}

#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Patterns {
    all: Shared<Vec<Written>>,
    /// By number: the pattern and the search.
    matchers: Shared<BTreeMap<u32, (u32, Matcher)>>,
    opened: u32,
    /// Its number in `WRONGS`, and where.
    wrong: Option<(u32, i32)>,
}

impl Regex {
    pub(crate) fn request(self, jvm: &Jvm, slots: &[i64]) -> Result<Request, Trouble> {
        // How far below the top the String is.
        let below = match self {
            Regex::Named => 0,
            Regex::Compile => 1,
            Regex::Sets => 2,
            _ => return Ok(Request::Own),
        };
        match slots[slots.len() - 1 - below] {
            0 => Err(Trouble::Throw("java/lang/NullPointerException", None)),
            text => Ok(Request::Peek(jvm.text_in_object(text)?)),
        }
    }

    pub(crate) fn done(self, jvm: &mut Jvm, slots: &mut Slots, input: Vec<u8>) -> Result<(), Trouble> {
        let text = if input.is_empty() { vec![] } else { units_in(jvm.byte_order(), &input) };
        let mut pop = || slots.pop().expect("what it asks with");
        let answer = match self {
            Regex::Compile => {
                let (flags, _) = (pop() as u32, pop());
                let made = jvm.pattern_of(&text, flags)?;
                match made {
                    Ok(pattern) => {
                        let text = Arc::new(text);
                        jvm.patterns.all.push(Written { text, flags, pattern: Some(pattern) });
                        jvm.patterns.all.len() as i64
                    }
                    Err(wrong) => {
                        jvm.patterns.wrong = Some(wrong);
                        -1
                    }
                }
            }
            Regex::Says => jvm.patterns.wrong.expect("something wrong").0 as i64,
            Regex::At => jvm.patterns.wrong.take().expect("something wrong").1 as i64,
            Regex::Opens => {
                let of = pop() as u32;
                jvm.patterns.opened += 1;
                let n = jvm.patterns.opened;
                jvm.patterns.matchers.insert(n, (of, Matcher::new()));
                n as i64
            }
            Regex::Sets => {
                let (to, from, _, n) = (pop() as usize, pop() as usize, pop(), pop() as u32);
                jvm.matcher(n)?.1.set(text, from, to);
                return Ok(());
            }
            Regex::Named => {
                let (_, of) = (pop(), pop() as u32);
                let name = String::from_utf16_lossy(&text);
                let pattern = jvm.pattern(of)?;
                pattern.named(&name).map_or(-1, |g| g as i64)
            }
            Regex::Group => {
                let (i, n) = (pop() as usize, pop() as u32);
                jvm.matcher(n)?.1.groups[i] as i64
            }
            Regex::Frees { matcher } => {
                let n = pop() as u32;
                if matcher {
                    jvm.patterns.matchers.remove(&n);
                } else if let Some(gone) = jvm.patterns.all.get_mut((n as usize).wrapping_sub(1)) {
                    *gone = Written { text: Arc::default(), flags: 0, pattern: None };
                }
                return Ok(());
            }
            Regex::Anchors | Regex::SeesAll => {
                let (is, n) = (pop() != 0, pop() as u32);
                let m = &mut jvm.matcher(n)?.1;
                *if self == Regex::Anchors { &mut m.anchors } else { &mut m.sees_all } = is;
                return Ok(());
            }
            _ => {
                let from = if self == Regex::FindsFrom { pop() as usize } else { 0 };
                let n = pop() as u32;
                let of = jvm.matcher(n)?.0;
                let pattern = jvm.pattern(of)?;
                let m = &mut jvm.matcher(n)?.1;
                let found = match self {
                    Regex::Matches { whole } => m.matches(&pattern, whole),
                    Regex::Finds => m.find(&pattern),
                    Regex::FindsFrom => m.find_from(&pattern, from),
                    Regex::HitEnd => Ok(m.hit_end),
                    Regex::NeedsEnd => Ok(m.needs_end),
                    _ => {
                        slots.push(pattern.groups as i64);
                        return Ok(());
                    }
                };
                match found {
                    Ok(is) => is as i64,
                    Err(Wrong::Unmodelled(what)) => return Ok(stop(what)?),
                    Err(Wrong::Syntax { says, .. }) => return Ok(stop(says)?),
                }
            }
        };
        slots.push(answer);
        Ok(())
    }
}

impl Jvm {
    fn pattern_of(&mut self, text: &[u16], flags: u32) -> Result<Result<Arc<Pattern>, (u32, i32)>, Trouble> {
        let Some(all) = self.letters_of_icu() else {
            return Ok(stop("a regular expression, without ICU's data file of this Android")?);
        };
        Ok(match Pattern::new(text, flags, &all) {
            Ok(p) => Ok(Arc::new(p)),
            Err(Wrong::Syntax { says, at }) => {
                Err((WRONGS.iter().position(|w| *w == says).expect("one of them") as u32, at))
            }
            Err(Wrong::Unmodelled(what)) => return Ok(stop(what)?),
        })
    }

    /// The pattern with this number; of a saved run it is read again.
    fn pattern(&mut self, n: u32) -> Result<Arc<Pattern>, Trouble> {
        let Some(w) = self.patterns.all.get((n as usize).wrapping_sub(1)).cloned() else {
            return Ok(stop("a regular expression that there isn't")?);
        };
        if let Some(p) = w.pattern {
            return Ok(p);
        }
        let Ok(p) = self.pattern_of(&w.text, w.flags)? else { unreachable!("it was read before") };
        self.patterns.all[n as usize - 1].pattern = Some(p.clone());
        Ok(p)
    }

    fn matcher(&mut self, n: u32) -> Result<&mut (u32, Matcher), Trouble> {
        match self.patterns.matchers.get_mut(&n) {
            Some(m) => Ok(m),
            None => Ok(stop("a search of a regular expression that there isn't")?),
        }
    }

    pub(super) fn art_regex(&mut self, class: &str, name: &str) -> Option<Vec<Ins>> {
        let mut code = Code::new(&[]);
        // Of a matcher, the search, and the array in this local gets the groups.
        let mut finds = |asks: &[Ins], groups: u16| {
            code.add(asks).add(&[If(self::If::Ne, label(0)), Const(0), ReturnValue]).mark(0);
            code.add(&[Const(0), SetLocal(5)]).mark(1);
            code.add(&[
                Local(groups),
                Local(5),
                Local(0),
                Local(5),
                Ins::Regex(Regex::Group),
                PutElement(Element::Int),
            ]);
            code.add(&[Inc(5, 1), Local(5), Local(groups), Length, IfTwo(self::If::Lt, label(1))]);
            code.add(&[Const(1), ReturnValue]).end()
        };
        Some(match name {
            "getNativeFinalizer" => {
                let of_matcher = class.ends_with("/MatcherNative");
                vec![ConstWide(super::collect::FREED[1 + of_matcher as usize]), ReturnWide]
            }
            "compileImpl" => {
                let text = self.refer(call(SPECIAL, ERROR, "<init>(Ljava/lang/String;Ljava/lang/String;I)V"));
                code.add(&[Local(0), Local(1), Ins::Regex(Regex::Compile), SetLocal(2), Local(2), Const(-1)]);
                code.add(&[IfTwo(self::If::Ne, label(0)), Ins::Regex(Regex::Says), SetLocal(2)]);
                for (i, says) in WRONGS.iter().enumerate() {
                    let says = self.refer(Ref::Text((*says).into()));
                    let next = i as u32 + 1;
                    code.add(&[Local(2), Const(i as i64), IfTwo(self::If::Ne, label(next)), says, SetLocal(3)])
                        .mark(next);
                }
                code.add(&[self.refer(Ref::New(ERROR.into())), Dup(1, 0), Local(3), Local(0)]);
                code.add(&[Ins::Regex(Regex::At), text, Throw]).mark(0);
                code.add(&[Local(2), Const(0), ReturnWide]).end()
            }
            "getMatchedGroupIndexImpl" => vec![Local(0), Local(2), Ins::Regex(Regex::Named), ReturnValue],
            "openMatcherImpl" => vec![Local(0), Ins::Regex(Regex::Opens), Const(0), ReturnWide],
            "setInputImpl" => vec![Local(0), Local(2), Local(3), Local(4), Ins::Regex(Regex::Sets), Return],
            "findImpl" => finds(&[Local(0), Local(2), Ins::Regex(Regex::FindsFrom)], 3),
            "findNextImpl" => finds(&[Local(0), Ins::Regex(Regex::Finds)], 2),
            "lookingAtImpl" => finds(&[Local(0), Ins::Regex(Regex::Matches { whole: false })], 2),
            "matchesImpl" => finds(&[Local(0), Ins::Regex(Regex::Matches { whole: true })], 2),
            "groupCountImpl" => vec![Local(0), Ins::Regex(Regex::Count), ReturnValue],
            "hitEndImpl" => vec![Local(0), Ins::Regex(Regex::HitEnd), ReturnValue],
            "requireEndImpl" => vec![Local(0), Ins::Regex(Regex::NeedsEnd), ReturnValue],
            "useAnchoringBoundsImpl" => vec![Local(0), Local(2), Ins::Regex(Regex::Anchors), Return],
            "useTransparentBoundsImpl" => vec![Local(0), Local(2), Ins::Regex(Regex::SeesAll), Return],
            _ => return None,
        })
    }
}
