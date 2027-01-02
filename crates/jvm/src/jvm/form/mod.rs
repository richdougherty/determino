//! Whether the bytes of a class file have its form (JVMS 4.8): that everything is there and is as long as it says, and that
//! whatever names a constant names one of the right kind. The JVM looks at a program's bytes so before
//! [`super::classfile`] reads them, which then finds all that it looks for. HotSpot and OpenJ9 go over them in an order
//! of their own and have words of their own.

mod hotspot;
pub(crate) mod old_code;
mod openj9;
pub(crate) mod openj9_code;

use super::classfile;
use super::flavour::Flavour;
use super::thread::Trouble;
use super::Jvm;
use crate::guest::stop;

const FORMAT: &str = "java/lang/ClassFormatError";
const UNSUPPORTED: &str = "java/lang/UnsupportedClassVersionError";
const MAGIC: u32 = 0xcafe_babe;
/// The minor version of a class file that was compiled with previews.
const PREVIEW: u16 = 0xffff;
/// Versions of class files: Java 1.1's, and those from which on a file can have something, or has to keep to a rule.
const OLDEST: u16 = 45;
/// Until this one a text could have a character in more bytes than it needs.
const LOOSE_TEXTS: u16 = 47;
const JAVA_5: u16 = 49;
const JAVA_6: u16 = 50;
const JAVA_7: u16 = 51;
const JAVA_8: u16 = 52;
const JAVA_9: u16 = 53;
const JAVA_11: u16 = 55;
const JAVA_12: u16 = 56;
const JAVA_16: u16 = 60;
const JAVA_17: u16 = 61;

/// Tags of constants.
const TEXT: u8 = 1;
const INT: u8 = 3;
const FLOAT: u8 = 4;
const LONG: u8 = 5;
const DOUBLE: u8 = 6;
const CLASS: u8 = 7;
const STRING: u8 = 8;
const FIELD: u8 = 9;
const METHOD: u8 = 10;
const METHOD_OF_INTERFACE: u8 = 11;
const NAME_AND_TYPE: u8 = 12;
const HANDLE: u8 = 15;
const TYPE: u8 = 16;
const DYNAMIC: u8 = 17;
const DYNAMIC_CALL: u8 = 18;
const MODULE: u8 = 19;
const PACKAGE: u8 = 20;

/// What a flag says of a class or a method.
const STATIC: u16 = 8;
const FINAL: u16 = 0x10;
const NATIVE: u16 = 0x100;
const INTERFACE: u16 = 0x200;
const ABSTRACT: u16 = 0x400;
const IS_MODULE: u16 = 0x8000;

/// What is wrong.
enum Wrong {
    /// The bytes end too early.
    Short,
    Format(String),
    Throws(&'static str, String),
    /// What the JVM does then isn't modelled.
    Unknown(&'static str),
}

/// A place in the bytes, from which on they are read.
#[derive(Clone, Copy)]
struct Bytes<'a> {
    all: &'a [u8],
    at: usize,
}

impl<'a> Bytes<'a> {
    fn take(&mut self, n: usize) -> Result<&'a [u8], Wrong> {
        let taken = self.all.get(self.at..).and_then(|rest| rest.get(..n)).ok_or(Wrong::Short)?;
        self.at += n;
        Ok(taken)
    }

    fn u1(&mut self) -> Result<u8, Wrong> {
        Ok(self.take(1)?[0])
    }

    fn u2(&mut self) -> Result<u16, Wrong> {
        Ok(self.take(2)?.iter().fold(0, |n, b| n << 8 | *b as u16))
    }

    fn u4(&mut self) -> Result<u32, Wrong> {
        Ok(self.take(4)?.iter().fold(0, |n, b| n << 8 | *b as u32))
    }
}

/// One constant: what it names by number, or of a text where its bytes are.
#[derive(Clone, Copy, Default)]
struct Entry<'a> {
    /// 0: there is none, as behind a long.
    tag: u8,
    first: u16,
    second: u16,
    text: &'a [u8],
    /// Where its tag is.
    at: usize,
}

/// The constants by their number.
struct Pool<'a>(Vec<Entry<'a>>);

impl<'a> Pool<'a> {
    /// The constant of this number, if there is one.
    fn get(&self, i: u16) -> Option<&Entry<'a>> {
        self.0.get(i as usize).filter(|_| i != 0)
    }

    fn is(&self, i: u16, tag: u8) -> bool {
        self.get(i).is_some_and(|c| c.tag == tag)
    }

    fn has(&self, i: u16) -> bool {
        self.get(i).is_some()
    }

    /// The bytes of a text; none if there is no such.
    fn text(&self, i: u16) -> &'a [u8] {
        self.get(i).map_or(&[], |c| c.text)
    }

    /// Those of a class's name.
    fn class(&self, i: u16) -> &'a [u8] {
        self.get(i).map_or(&[], |c| self.text(c.first))
    }
}

/// What the JVM looks at.
#[derive(Clone, Copy)]
struct Given<'a> {
    bytes: &'a [u8],
    /// The name that it was asked for, or what the JVM says if there was none.
    class: &'a str,
    version: u16,
}

impl Jvm {
    /// The error for bytes that aren't of the form, or whose version this JVM doesn't take. `all`: it isn't only the version
    /// that it looks at.
    pub(crate) fn has_form(&self, bytes: &[u8], name: Option<&str>, all: bool) -> Result<(), Trouble> {
        let is_openj9 = match self.flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        };
        let class = name.unwrap_or(if is_openj9 { "" } else { "<Unknown>" });
        let goes_over = || {
            let mut r = Bytes { all: bytes, at: 0 };
            // Both want eight bytes before they look at any.
            r.take(8)?;
            r.at = 0;
            let (magic, minor, version) = (r.u4()?, r.u2()?, r.u2()?);
            if magic != MAGIC {
                return Err(Wrong::Throws(
                    FORMAT,
                    match is_openj9 {
                        true => format!("JVMCFRE076 bad magic number; class={class}, offset=0"),
                        false => format!("Incompatible magic value {magic} in class file {class}"),
                    },
                ));
            }
            self.has_known_version(class, version, minor)?;
            let given = Given { bytes, class, version };
            match all {
                false => Ok(()),
                true if is_openj9 => openj9::goes_over(given, self.choices.verifies),
                true => hotspot::goes_over(given),
            }
        };
        let throws = |class, what| Err(Trouble::Throw(class, Some(what)));
        match goes_over() {
            Ok(()) => Ok(()),
            Err(Wrong::Short) if is_openj9 => {
                throws(FORMAT, format!("JVMCFRE113 unexpected EOF; class={class}, offset={}", bytes.len()))
            }
            Err(Wrong::Short) => throws(FORMAT, "Truncated class file".into()),
            Err(Wrong::Throws(class, what)) => throws(class, what),
            Err(Wrong::Format(what)) if !self.choices.verifies && !is_openj9 => {
                stop(format!("with -Xverify:none this isn't modelled: {what}"))?
            }
            Err(Wrong::Format(what)) => throws(FORMAT, what),
            Err(Wrong::Unknown(what)) => stop(format!("{what} of the class file {class} isn't modelled"))?,
        }
    }

    /// That this JVM takes class files of this version.
    fn has_known_version(&self, class: &str, major: u16, minor: u16) -> Result<(), Wrong> {
        let newest = self.version.class_files();
        let has_previews = minor == PREVIEW && major >= JAVA_12;
        let is_known = (OLDEST..=newest).contains(&major);
        let fits = match () {
            _ if !is_known => false,
            _ if has_previews => major == newest && self.choices.previews,
            _ => minor == 0 || major < JAVA_12,
        };
        if fits {
            return Ok(());
        }
        let is = format!("{major}.{minor}");
        let of = class;
        Err(Wrong::Throws(
            UNSUPPORTED,
            match self.flavour {
                Flavour::OpenJ9 if !is_known => format!(
                    "JVMCFRE199E bad major version {is} of class={of}, the maximum supported major version is \
                     {newest}.0; offset=6"
                ),
                Flavour::OpenJ9 if !has_previews => format!(
                    "JVMCFRE200E bad minor version of class {of}. Got minor version .{minor}, but .0 is the only valid \
                     minor version for the major version {major}; offset=6"
                ),
                Flavour::OpenJ9 if major < newest => format!(
                    "JVMCFRE202E version {is} of class {of} is an unsupported preview major version, runtime only \
                     allows {newest}.65535, try re-compiling the code with the same version of the runtime; offset=6"
                ),
                Flavour::OpenJ9 => format!(
                    "JVMCFRE201E version {is} of class {of} is a preview version but preview is not enabled, please \
                     enable it with --enable-preview; offset=6"
                ),
                Flavour::HotSpot | Flavour::Art if major < OLDEST => {
                    format!("{of} (class file version {is}) was compiled with an invalid major version")
                }
                Flavour::HotSpot | Flavour::Art if !is_known && self.version.says_which_java_is_too_old => format!(
                    "{of} requires a newer Java runtime. The runtime in use, Java {}, supports class file versions up \
                     to {newest}.0, but the class file version of {of} is {is}.",
                    self.version.0
                ),
                Flavour::HotSpot | Flavour::Art if !is_known => format!(
                    "{of} has been compiled by a more recent version of the Java Runtime (class file version {is}), \
                     this version of the Java Runtime only recognizes class file versions up to {newest}.0"
                ),
                Flavour::HotSpot | Flavour::Art if !has_previews => {
                    format!("{of} (class file version {is}) was compiled with an invalid non-zero minor version")
                }
                Flavour::HotSpot | Flavour::Art if major < newest => format!(
                    "{of} (class file version {is}) was compiled with preview features that are unsupported. This \
                     version of the Java Runtime only recognizes preview features for class file version {newest}.65535"
                ),
                Flavour::HotSpot | Flavour::Art => format!(
                    "Preview features are not enabled for {of} (class file version {is}). Try running with \
                     '--enable-preview'"
                ),
            },
        ))
    }
}

/// Bytes as a text, for what an error says.
fn java_utf8(text: &[u8]) -> String {
    classfile::java_utf8(text).unwrap_or_default()
}

/// Whether the bytes are a text as class files have it: no byte is none, and no character takes more bytes than it needs, which
/// old files may do.
fn is_text(mut b: &[u8], is_loose: bool) -> bool {
    loop {
        let more = |b: &u8| b & 0xc0 == 0x80;
        b = match b {
            [] => return true,
            [0, ..] => return false,
            [0x01..=0x7f, rest @ ..] => rest,
            [first @ 0xc0..=0xdf, second, rest @ ..] if more(second) => {
                let c = (*first as u16 & 0x1f) << 6 | *second as u16 & 0x3f;
                if c != 0 && c < 0x80 && !is_loose {
                    return false;
                }
                rest
            }
            [first @ 0xe0..=0xef, second, third, rest @ ..] if more(second) && more(third) => {
                let c = (*first as u32 & 0xf) << 12 | (*second as u32 & 0x3f) << 6 | *third as u32 & 0x3f;
                if c < 0x800 && !is_loose {
                    return false;
                }
                rest
            }
            _ => return false,
        };
    }
}
