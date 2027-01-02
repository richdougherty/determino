//! The JDK's methods that HotSpot puts code of its own in the place of, where that is written here too. [`INTRINSICS`] has
//! them, each by the name that HotSpot's option has. Whoever drives says by it how the method is done: see [`Way`].
//!
//! Only the calculation is done at once, by an instruction that asks nothing of the machine. The loads before it and the
//! stores after it are ordinary ones, each a step, so that the memory model says what they see. The JDK's Java code is what
//! each is tested against.
//!
//! HotSpot stops no thread inside such code: no collection comes there.
//!
//! OpenJ9 has code of its own for fewer of them, and only in what it has compiled: see `openj9`. The JDK's Java code does the
//! rest there, unless whoever drives says otherwise.

pub(crate) mod arithmetic;
pub(crate) mod array_loops;
pub(crate) mod big_numbers;
pub(crate) mod checksums;
pub(crate) mod ciphers;
pub(crate) mod digests;
pub(crate) mod numbers;
pub(crate) mod openj9;
pub(crate) mod rows;
pub(crate) mod string_parts;
pub(crate) mod strings;
pub(crate) mod text_copies;

use crate::jvm::flavour::Flavour;
use crate::jvm::intrinsics::big_numbers::Number;
use crate::jvm::intrinsics::checksums::Kind;
use crate::jvm::intrinsics::ciphers::Cipher;
use crate::jvm::intrinsics::digests::Digest;
use crate::jvm::intrinsics::numbers::{Calculation, CALCULATIONS};
use crate::jvm::intrinsics::strings::{char_in_chars, compared_mixed, HERE};
use crate::jvm::link::{NATIVE, STATIC};
use crate::jvm::{Element, Ins, Jvm, Width};
use serde::{Deserialize, Serialize};
use Ins::*;

#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Debug, Serialize, Deserialize)]
pub enum Intrinsic {
    Md5,
    Sha1,
    Sha256,
    Sha512,
    Sha3,
    Crc32,
    Crc32c,
    Adler32,
    ArrayHash,
    ArrayMismatch,
    ArrayEquals,
    CountPositives,
    /// What JDK 17 has for it.
    HasNegatives,
    StringEquals,
    StringIndexOf,
    Aes,
    Ghash,
    ChaCha20,
    Poly1305,
    Base64,
    MultiplyToLen,
    SquareToLen,
    MulAdd,
    MontgomeryMultiply,
    MontgomerySquare,
    ShiftLeft,
    ShiftRight,
    IntPoly,
    EncodeISOArray,
    CompressChars,
    CompressBytes,
    InflateChars,
    InflateBytes,
    GetChars,
    ToBytes,
    /// Whole only for arrays of primitives: all its loads are one step, all its stores another.
    ArrayCopy,
    /// What it writes: element by element or all of a call at once.
    Zlib,
    StringEqualsUtf16,
    IndexOfUtf16,
    IndexOfLatin1InUtf16,
    IndexOfChar,
    CompareMixed,
    CompareLatin1,
    CompareUtf16,
    GetChar,
    PutChar,
    /// `String.equals` as a whole. HotSpot has none for it: it is the JDK's code with its loads alone as steps.
    WholeStringEquals,
    /// `String.charAt` and `String.length`, in the same way.
    WholeCharAt,
    WholeLength,
    /// What only calculates, and HotSpot has no code of its own for: the JDK's Java code unless somebody asks for whole ones.
    Arithmetic,
    Calculation(Calculation),
}

/// How an intrinsic's method is done.
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug, Default, Serialize, Deserialize)]
pub enum Way {
    /// HotSpot's code, from the first call on. Each element of an array that it reads or writes is a step.
    #[default]
    Element,
    /// The same, but as many bytes as HotSpot's code takes with one instruction are one step where processors do that at once:
    /// at a multiple of their number.
    Word,
    /// All in one step, which sees the newest that there is: fewer results than there can be.
    Whole,
    /// The JDK's Java code. What has none there is C's in HotSpot, and here the same as [`Way::Element`].
    Java,
    /// By the processors' vector instructions: 32 bytes are loaded and then stored, and the elements among them in any order.
    /// The rest as with [`Way::Element`].
    Vector,
    /// OpenJ9's: as [`Way::Element`] where a compiled method calls it, and the JDK's Java code where the interpreter does.
    Compiled,
}

const WAYS: [(&str, Way); 6] = [
    ("element", Way::Element),
    ("word", Way::Word),
    ("whole", Way::Whole),
    ("vector", Way::Vector),
    ("off", Way::Java),
    ("compiled", Way::Compiled),
];
/// Those of all intrinsics.
const COMMON: [Way; 2] = [Way::Element, Way::Java];

impl Way {
    pub fn name(self) -> &'static str {
        WAYS.iter().find(|w| w.1 == self).expect("each has a name").0
    }

    pub fn named(name: &str) -> Result<Way, String> {
        WAYS.iter().find(|w| w.0 == name).map(|w| w.1).ok_or_else(|| {
            let all: Vec<_> = WAYS.iter().map(|w| w.0).collect();
            format!("an intrinsic can't be {name}, but {}", all.join(", "))
        })
    }
}

pub struct About {
    pub intrinsic: Intrinsic,
    /// HotSpot's option for it, or if it has none, the name that `-XX:DisableIntrinsic=` takes.
    pub name: &'static str,
    /// Class.name(descriptor).
    methods: &'static [&'static str],
    /// The ways that it can be done in but for [`COMMON`].
    more: &'static [Way],
    /// For one of the methods. None: a native method's, which stands with the others in `native` and asks which way.
    code: Option<fn(&mut Jvm, &str) -> Vec<Ins>>,
}

/// Those that are ours, and not HotSpot's: the JDK's code with its loads alone as steps. Each has its method's name.
const OURS: [(Intrinsic, &str, &[&str]); 3] = [
    (Intrinsic::WholeStringEquals, "java.lang.String.equals", &["java/lang/String.equals(Ljava/lang/Object;)Z"]),
    (Intrinsic::WholeCharAt, "java.lang.String.charAt", &["java/lang/String.charAt(I)C"]),
    (Intrinsic::WholeLength, "java.lang.String.length", &["java/lang/String.length()I"]),
];

pub const INTRINSICS: [About; 46] = [
    About {
        intrinsic: Intrinsic::Md5,
        name: "UseMD5Intrinsics",
        methods: &["sun/security/provider/MD5.implCompress0([BI)V"],
        more: &[Way::Whole],
        code: Some(|jvm, _| jvm.digest(Digest::Md5)),
    },
    About {
        intrinsic: Intrinsic::Sha1,
        name: "UseSHA1Intrinsics",
        methods: &["sun/security/provider/SHA.implCompress0([BI)V"],
        more: &[Way::Whole],
        code: Some(|jvm, _| jvm.digest(Digest::Sha1)),
    },
    About {
        intrinsic: Intrinsic::Sha256,
        name: "UseSHA256Intrinsics",
        methods: &["sun/security/provider/SHA2.implCompress0([BI)V"],
        more: &[Way::Whole],
        code: Some(|jvm, _| jvm.digest(Digest::Sha256)),
    },
    About {
        intrinsic: Intrinsic::Sha512,
        name: "UseSHA512Intrinsics",
        methods: &["sun/security/provider/SHA5.implCompress0([BI)V"],
        more: &[Way::Whole],
        code: Some(|jvm, _| jvm.digest(Digest::Sha512)),
    },
    About {
        intrinsic: Intrinsic::Sha3,
        name: "UseSHA3Intrinsics",
        methods: &["sun/security/provider/SHA3.implCompress0([BI)V"],
        more: &[Way::Whole],
        code: Some(|jvm, _| jvm.digest(Digest::Sha3)),
    },
    About {
        intrinsic: Intrinsic::Crc32,
        name: "UseCRC32Intrinsics",
        methods: &["java/util/zip/CRC32.updateBytes0(I[BII)I", "java/util/zip/CRC32.updateByteBuffer0(IJII)I"],
        more: &[Way::Word, Way::Whole],
        code: Some(|jvm, method| jvm.sum(Kind::Crc32, Intrinsic::Crc32, method)),
    },
    About {
        intrinsic: Intrinsic::Crc32c,
        name: "UseCRC32CIntrinsics",
        methods: &["java/util/zip/CRC32C.updateBytes(I[BII)I", "java/util/zip/CRC32C.updateDirectByteBuffer(IJII)I"],
        more: &[Way::Word, Way::Whole],
        code: Some(|jvm, method| jvm.sum(Kind::Crc32c, Intrinsic::Crc32c, method)),
    },
    About {
        intrinsic: Intrinsic::Adler32,
        name: "UseAdler32Intrinsics",
        methods: &["java/util/zip/Adler32.updateBytes(I[BII)I", "java/util/zip/Adler32.updateByteBuffer(IJII)I"],
        more: &[Way::Word, Way::Whole],
        code: Some(|jvm, method| jvm.sum(Kind::Adler32, Intrinsic::Adler32, method)),
    },
    About {
        intrinsic: Intrinsic::ArrayHash,
        name: "UseVectorizedHashCodeIntrinsic",
        methods: &["jdk/internal/util/ArraysSupport.vectorizedHashCode(Ljava/lang/Object;IIII)I"],
        more: &[],
        code: Some(|jvm, _| jvm.hash_of_array()),
    },
    About {
        intrinsic: Intrinsic::ArrayMismatch,
        name: "UseVectorizedMismatchIntrinsic",
        methods: &["jdk/internal/util/ArraysSupport.vectorizedMismatch(Ljava/lang/Object;JLjava/lang/Object;JII)I"],
        more: &[],
        code: Some(|jvm, _| jvm.first_that_differs()),
    },
    About {
        intrinsic: Intrinsic::ArrayEquals,
        name: "SpecialArraysEquals",
        methods: &["java/util/Arrays.equals([B[B)Z", "java/util/Arrays.equals([C[C)Z"],
        more: &[],
        code: Some(|jvm, method| jvm.same_arrays(if method.contains("([B") { Element::Byte } else { Element::Char })),
    },
    About {
        intrinsic: Intrinsic::CountPositives,
        name: "_countPositives",
        methods: &["java/lang/StringCoding.countPositives([BII)I"],
        more: &[],
        code: Some(|jvm, _| jvm.count_positives()),
    },
    About {
        intrinsic: Intrinsic::HasNegatives,
        name: "_hasNegatives",
        methods: &["java/lang/StringCoding.hasNegatives([BII)Z"],
        more: &[],
        code: Some(|jvm, _| jvm.has_negatives()),
    },
    About {
        intrinsic: Intrinsic::StringEquals,
        name: "SpecialStringEquals",
        methods: &["java/lang/StringLatin1.equals([B[B)Z"],
        more: &[],
        code: Some(|jvm, _| jvm.same_bytes()),
    },
    About {
        intrinsic: Intrinsic::StringIndexOf,
        name: "SpecialStringIndexOf",
        methods: &["java/lang/StringLatin1.indexOf([BI[BII)I", "java/lang/StringLatin1.indexOfChar([BIII)I"],
        more: &[],
        code: Some(|jvm, method| jvm.index_of(method)),
    },
    About {
        intrinsic: Intrinsic::IndexOfUtf16,
        name: "_indexOfIU",
        methods: &["java/lang/StringUTF16.indexOf([BI[BII)I", "java/lang/StringUTF16.indexOf([B[B)I"],
        more: &[],
        code: Some(|jvm, method| jvm.index_in_chars(method)),
    },
    About {
        intrinsic: Intrinsic::IndexOfLatin1InUtf16,
        name: "_indexOfIUL",
        methods: &["java/lang/StringUTF16.indexOfLatin1([BI[BII)I", "java/lang/StringUTF16.indexOfLatin1([B[B)I"],
        more: &[],
        code: Some(|jvm, method| jvm.index_in_chars(method)),
    },
    About {
        intrinsic: Intrinsic::IndexOfChar,
        name: "_indexOfU_char",
        methods: &["java/lang/StringUTF16.indexOfChar([BIII)I"],
        more: &[],
        code: Some(|_, _| char_in_chars()),
    },
    About {
        intrinsic: Intrinsic::CompareMixed,
        name: "_compareToLU",
        methods: &["java/lang/StringLatin1.compareToUTF16([B[B)I", "java/lang/StringUTF16.compareToLatin1([B[B)I"],
        more: &[],
        code: Some(|_, method| compared_mixed(method)),
    },
    About {
        intrinsic: Intrinsic::Aes,
        name: "UseAESIntrinsics",
        methods: &[
            "com/sun/crypto/provider/AESCrypt.implEncryptBlock([BI[BI)V",
            "com/sun/crypto/provider/AESCrypt.implDecryptBlock([BI[BI)V",
        ],
        more: &[Way::Whole],
        code: Some(|jvm, method| jvm.aes_block(method)),
    },
    About {
        intrinsic: Intrinsic::Ghash,
        name: "UseGHASHIntrinsics",
        methods: &["com/sun/crypto/provider/GHASH.processBlocks([BII[J[J)V"],
        more: &[Way::Whole],
        code: Some(|jvm, _| jvm.blocks_into_a_state(Cipher::Ghash)),
    },
    About {
        intrinsic: Intrinsic::ChaCha20,
        name: "UseChaCha20Intrinsics",
        methods: &["com/sun/crypto/provider/ChaCha20Cipher.implChaCha20Block([I[B)I"],
        more: &[Way::Whole],
        code: Some(|jvm, _| jvm.chacha20_block()),
    },
    About {
        intrinsic: Intrinsic::Poly1305,
        name: "UsePoly1305Intrinsics",
        methods: &["com/sun/crypto/provider/Poly1305.processMultipleBlocks([BII[J[J)V"],
        more: &[Way::Whole],
        code: Some(|jvm, _| jvm.blocks_into_a_state(Cipher::Poly1305)),
    },
    About {
        intrinsic: Intrinsic::Base64,
        name: "UseBASE64Intrinsics",
        methods: &[
            "java/util/Base64$Encoder.encodeBlock([BII[BIZ)V",
            "java/util/Base64$Decoder.decodeBlock([BII[BIZZ)I",
        ],
        more: &[Way::Whole],
        code: Some(|jvm, method| if method.contains("encode") { jvm.encoded() } else { jvm.decoded() }),
    },
    About {
        intrinsic: Intrinsic::MultiplyToLen,
        name: "UseMultiplyToLenIntrinsic",
        methods: &["java/math/BigInteger.implMultiplyToLen([II[II[I)[I"],
        more: &[Way::Whole],
        code: Some(|jvm, _| jvm.times()),
    },
    About {
        intrinsic: Intrinsic::SquareToLen,
        name: "UseSquareToLenIntrinsic",
        methods: &["java/math/BigInteger.implSquareToLen([II[II)[I"],
        more: &[Way::Whole],
        code: Some(|jvm, _| jvm.square()),
    },
    About {
        intrinsic: Intrinsic::MulAdd,
        name: "UseMulAddIntrinsic",
        methods: &["java/math/BigInteger.implMulAdd([I[IIII)I"],
        more: &[Way::Whole],
        code: Some(|jvm, _| jvm.times_and_added()),
    },
    About {
        intrinsic: Intrinsic::MontgomeryMultiply,
        name: "UseMontgomeryMultiplyIntrinsic",
        methods: &["java/math/BigInteger.implMontgomeryMultiply([I[I[IIJ[I)[I"],
        more: &[Way::Whole],
        code: Some(|jvm, _| jvm.by_montgomery(false)),
    },
    About {
        intrinsic: Intrinsic::MontgomerySquare,
        name: "UseMontgomerySquareIntrinsic",
        methods: &["java/math/BigInteger.implMontgomerySquare([I[IIJ[I)[I"],
        more: &[Way::Whole],
        code: Some(|jvm, _| jvm.by_montgomery(true)),
    },
    About {
        intrinsic: Intrinsic::ShiftLeft,
        name: "_bigIntegerLeftShiftWorker",
        methods: &["java/math/BigInteger.shiftLeftImplWorker([I[IIII)V"],
        more: &[Way::Whole],
        code: Some(|jvm, _| jvm.shift(Number::Left)),
    },
    About {
        intrinsic: Intrinsic::ShiftRight,
        name: "_bigIntegerRightShiftWorker",
        methods: &["java/math/BigInteger.shiftRightImplWorker([I[IIII)V"],
        more: &[Way::Whole],
        code: Some(|jvm, _| jvm.shift(Number::Right)),
    },
    About {
        intrinsic: Intrinsic::IntPoly,
        name: "UseIntPolyIntrinsics",
        methods: &[
            "sun/security/util/math/intpoly/MontgomeryIntegerPolynomialP256.mult([J[J[J)V",
            "sun/security/util/math/intpoly/IntegerPolynomial.conditionalAssign(I[J[J)V",
        ],
        more: &[Way::Whole],
        code: Some(|jvm, method| if method.contains("mult") { jvm.times_on_p256() } else { jvm.chosen() }),
    },
    About {
        intrinsic: Intrinsic::EncodeISOArray,
        name: "SpecialEncodeISOArray",
        methods: &[
            "java/lang/StringCoding.implEncodeISOArray([BI[BII)I",
            "java/lang/StringCoding.implEncodeAsciiArray([CI[BII)I",
            "sun/nio/cs/ISO_8859_1$Encoder.implEncodeISOArray([CI[BII)I",
        ],
        more: &[],
        code: Some(|jvm, method| jvm.copied_text(method)),
    },
    About {
        intrinsic: Intrinsic::CompressChars,
        name: "_compressStringC",
        methods: &["java/lang/StringUTF16.compress([CI[BII)I"],
        more: &[],
        code: Some(|jvm, method| jvm.copied_text(method)),
    },
    About {
        intrinsic: Intrinsic::CompressBytes,
        name: "_compressStringB",
        methods: &["java/lang/StringUTF16.compress([BI[BII)I"],
        more: &[],
        code: Some(|jvm, method| jvm.copied_text(method)),
    },
    About {
        intrinsic: Intrinsic::InflateChars,
        name: "_inflateStringC",
        methods: &["java/lang/StringLatin1.inflate([BI[CII)V"],
        more: &[],
        code: Some(|jvm, method| jvm.copied_text(method)),
    },
    About {
        intrinsic: Intrinsic::InflateBytes,
        name: "_inflateStringB",
        methods: &["java/lang/StringLatin1.inflate([BI[BII)V"],
        more: &[],
        code: Some(|jvm, method| jvm.copied_text(method)),
    },
    About {
        intrinsic: Intrinsic::GetChars,
        name: "_getCharsStringU",
        methods: &["java/lang/StringUTF16.getChars([BII[CI)V"],
        more: &[],
        code: Some(|jvm, _| jvm.text_as_chars()),
    },
    About {
        intrinsic: Intrinsic::ToBytes,
        name: "_toBytesStringU",
        methods: &["java/lang/StringUTF16.toBytes([CII)[B"],
        more: &[],
        code: Some(|jvm, _| jvm.chars_as_text()),
    },
    About {
        intrinsic: Intrinsic::StringEqualsUtf16,
        name: "_equalsU",
        methods: &["java/lang/StringUTF16.equals([B[B)Z"],
        more: &[],
        code: Some(|jvm, _| jvm.same_bytes()),
    },
    About {
        intrinsic: Intrinsic::CompareLatin1,
        name: "_compareToL",
        methods: &["java/lang/StringLatin1.compareTo([B[B)I"],
        more: &[],
        code: Some(|jvm, method| jvm.compared_text(Element::Byte, method.ends_with("([B[BII)I"))),
    },
    About {
        intrinsic: Intrinsic::CompareUtf16,
        name: "_compareToU",
        methods: &["java/lang/StringUTF16.compareTo([B[B)I"],
        more: &[],
        code: Some(|jvm, _| jvm.compared_text(Element::Char, false)),
    },
    About {
        intrinsic: Intrinsic::GetChar,
        name: "_getCharStringU",
        methods: &["java/lang/StringUTF16.getChar([BI)C"],
        more: &[],
        code: Some(|jvm, method| jvm.one_char(method)),
    },
    About {
        intrinsic: Intrinsic::PutChar,
        name: "_putCharStringU",
        methods: &["java/lang/StringUTF16.putChar([BII)V"],
        more: &[],
        code: Some(|jvm, method| jvm.one_char(method)),
    },
    // The two that follow are C's or an assembler's everywhere, and have no Java code.
    About {
        intrinsic: Intrinsic::ArrayCopy,
        name: "_arraycopy",
        methods: &["java/lang/System.arraycopy(Ljava/lang/Object;ILjava/lang/Object;II)V"],
        more: &[Way::Whole, Way::Vector],
        code: None,
    },
    About {
        intrinsic: Intrinsic::Zlib,
        name: "zlib",
        methods: &["java/util/zip/Inflater.inflateBytesBytes(J[BII[BII)J"],
        more: &[Way::Whole],
        code: None,
    },
];

/// All there are: each with its name and its methods.
fn all() -> impl Iterator<Item = (Intrinsic, &'static str, &'static [&'static str])> {
    let calculations =
        CALCULATIONS.iter().map(|(c, name, method)| (Intrinsic::Calculation(*c), *name, std::slice::from_ref(method)));
    let arithmetic = (Intrinsic::Arithmetic, "bignum", arithmetic::METHODS);
    INTRINSICS.iter().map(|a| (a.intrinsic, a.name, a.methods)).chain(calculations).chain(OURS).chain([arithmetic])
}

impl Intrinsic {
    /// Whether it can be done in this way.
    pub fn has(self, way: Way) -> bool {
        if self == Intrinsic::Arithmetic {
            return matches!(way, Way::Java | Way::Whole);
        }
        COMMON.contains(&way)
            || way == Way::Compiled && !self.is_everywhere()
            || INTRINSICS.iter().any(|a| a.intrinsic == self && a.more.contains(&way))
    }

    /// Whether OpenJ9 has it whoever calls, or nobody can tell: a library in C does it, OpenSSL for most of what is secret
    /// in an IBM Semeru; or it only calculates, with numbers that no other thread can change.
    fn is_everywhere(self) -> bool {
        use Intrinsic::*;
        let by_c = matches!(self, ArrayCopy | Zlib | Crc32 | Adler32);
        let by_openssl = matches!(self, Md5 | Sha1 | Sha256 | Sha512 | Aes | Ghash | ChaCha20 | Poly1305);
        let of_large_numbers = matches!(
            self,
            MultiplyToLen
                | SquareToLen
                | MulAdd
                | MontgomeryMultiply
                | MontgomerySquare
                | ShiftLeft
                | ShiftRight
                | IntPoly
        );
        by_c || by_openssl || of_large_numbers || matches!(self, Calculation(_))
    }

    pub fn name(self) -> &'static str {
        all().find(|a| a.0 == self).expect("each has a row").1
    }

    /// By HotSpot's option for it, or by one of its methods, as in `sun.security.provider.SHA2.implCompress0`. Of several
    /// methods with one name, as `Math.abs` has, the first: the others go by HotSpot's names.
    pub fn named(name: &str) -> Result<Intrinsic, String> {
        let is_method = |m: &&str| m.split('(').next().is_some_and(|m| m.replace('/', ".") == name);
        all().find(|a| a.1 == name || a.2.iter().any(is_method)).map(|a| a.0).ok_or_else(|| {
            let all: Vec<_> = all().map(|a| a.1).collect();
            format!("there is no intrinsic {name}: {}", all.join(", "))
        })
    }

    /// From an option, `-XX:-UseSHA256Intrinsics` or `-XX:DisableIntrinsic=_countPositives`.
    pub(crate) fn of_option(text: &str) -> Option<(Intrinsic, Way)> {
        let text = text.strip_prefix("-XX:")?;
        let (way, name) = match (text.strip_prefix("DisableIntrinsic="), text.split_at_checked(1)?) {
            (Some(name), _) => (Way::Java, name),
            (_, ("+", name)) => (Way::default(), name),
            (_, ("-", name)) => (Way::Java, name),
            _ => return None,
        };
        let has_option = !text.starts_with("DisableIntrinsic=");
        let found = all().find(|a| a.1 == name && !a.0.is_ours() && a.1.starts_with('_') != has_option)?.0;
        (!matches!(found, Intrinsic::ArrayCopy | Intrinsic::Zlib)).then_some((found, way))
    }

    /// Whether compiled code has it in place, or what comes to the same: the compiler looks at the JDK's Java code then.
    pub(crate) fn is_seen_through(self) -> bool {
        matches!(self, Intrinsic::Calculation(_) | Intrinsic::GetChar | Intrinsic::PutChar) || self.is_ours()
    }

    /// Whether HotSpot has none for it.
    fn is_ours(self) -> bool {
        OURS.iter().any(|o| o.0 == self)
    }
}

/// What a JVM has in the place of a method's Java code.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Instead {
    pub(crate) intrinsic: Intrinsic,
    /// Its number as a method.
    pub(crate) code: u32,
    /// How it is done unless somebody has said so.
    way: Way,
    /// The compiler doesn't look into the method: a call stays a call.
    stays: bool,
}

impl Jvm {
    /// Says how one is done, or all of them that can be done so: with fewer steps only those that aren't off. It counts from the next call on: who is in such a method goes on as it began.
    pub fn has_intrinsic(&mut self, which: Option<Intrinsic>, way: Way) {
        if way == Way::Compiled {
            // As it was before anybody said something.
            return self.ways.retain(|i, _| which.is_some_and(|w| w != *i));
        }
        let on = |i: Intrinsic| COMMON.contains(&way) || self.ways.get(&i) != Some(&Way::Java);
        let can = |i: &Intrinsic| which.map_or_else(|| on(*i), |w| w == *i) && self.can_have(*i, way);
        let these: Vec<_> = all().map(|a| a.0).filter(can).collect();
        for i in these {
            match self.own_way(i) == way {
                true => self.ways.remove(&i),
                false => self.ways.insert(i, way),
            };
        }
    }

    /// Whether this JVM can have it done in this way.
    pub fn can_have(&self, i: Intrinsic, way: Way) -> bool {
        match way {
            Way::Compiled => self.own_way(i) == Way::Compiled,
            _ => {
                // OpenJ9 has what is ours only as the JDK's Java code.
                let any = match self.flavour {
                    Flavour::HotSpot | Flavour::Art => true,
                    Flavour::OpenJ9 => false,
                };
                i.has(way) && (!i.is_ours() || any || way == Way::Java)
            }
        }
    }

    /// How the JVM does it unless somebody has said so.
    fn own_way(&self, i: Intrinsic) -> Way {
        if i == Intrinsic::Arithmetic {
            return Way::Java;
        }
        match self.flavour {
            // Android's as `own_code_for` gives them: its runtime has no code of the interpreter's and the compiler's apart.
            Flavour::HotSpot | Flavour::Art => return Way::default(),
            Flavour::OpenJ9 if i.is_everywhere() => return Way::default(),
            Flavour::OpenJ9 => {}
        }
        let methods = all().find(|a| a.0 == i).map_or(&[][..], |a| a.2).iter().copied();
        let more = openj9::MORE.iter().filter(|m| m.1 == i).map(|m| m.0);
        let is_own = methods.chain(more).any(|m| openj9::of(m, &self.architecture).own);
        if is_own {
            Way::Compiled
        } else {
            Way::Java
        }
    }

    /// The code that a call runs in the place of the method's own. `compiled`: whether a compiled method calls it.
    pub(crate) fn instead_of(&self, method: u32, compiled: impl FnOnce() -> bool) -> Option<u32> {
        let instead = self.methods[method as usize].instead?;
        let runs = match self.ways.get(&instead.intrinsic).copied().unwrap_or(instead.way) {
            Way::Java => false,
            // Of its methods OpenJ9 may have code for some only.
            Way::Compiled => instead.way == Way::Compiled && compiled(),
            _ => true,
        };
        runs.then_some(instead.code)
    }

    /// Whether a call of the method stays one in compiled code, since the JVM has something of its own for it.
    pub(crate) fn call_stays(&self, method: u32) -> bool {
        self.methods[method as usize].instead.is_some_and(|i| {
            let said = self.ways.get(&i.intrinsic).is_some_and(|w| !matches!(w, Way::Java | Way::Compiled));
            !i.intrinsic.is_seen_through() && (i.stays || said)
        })
    }

    /// Each by its name, and how it is done.
    pub fn intrinsics(&self) -> Vec<(&'static str, &'static str)> {
        all().map(|a| (a.1, self.way_of(a.0).name())).collect()
    }

    /// Whether the code that the JVM has in the place of a method takes its arrays whole.
    pub(crate) fn takes_whole(&self, method: u32) -> bool {
        self.methods[method as usize].own.is_some_and(|i| self.way_of(i) == Way::Whole)
    }

    pub(crate) fn way_of(&self, i: Intrinsic) -> Way {
        self.ways.get(&i).copied().unwrap_or_else(|| self.own_way(i))
    }

    /// Whether this is code that the JVM has in the place of a method: it stops no thread there.
    pub fn is_in_own_code(&self, method: u32) -> bool {
        self.methods[method as usize].own.is_some()
    }

    /// For a method of the JDK's that gets its code now: the JVM's in its place, if that is here. `marked`: whether the JDK
    /// says of it that a JVM may have one.
    pub(crate) fn own_code_for(&mut self, id: u32, marked: bool) {
        let m = &self.methods[id as usize];
        let name = (self.version.intrinsics)(&m.name).map_or(m.name.clone(), Into::into);
        let is_openj9 = match self.flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        };
        let more = openj9::MORE.iter().find(|a| is_openj9 && a.0 == &*name).map(|a| a.1);
        // Those that are ours are no methods that a JVM may have code for, and the others are.
        let is_ours = |i: Intrinsic| i.is_ours() || i == Intrinsic::Arithmetic;
        let found = || all().find(|a| marked != is_ours(a.0) && a.2.contains(&&*name)).map(|a| a.0);
        let Some(which) = more.or_else(found) else { return };
        if !self.is_jdks(m.class) || which == Intrinsic::Arithmetic && self.width == Width::Bits32 {
            return;
        }
        let is_static = m.flags & STATIC != 0;
        let (way, stays) = match (openj9::of(&name, &self.architecture), which) {
            (_, Intrinsic::Arithmetic) => (Way::Java, false),
            // HotSpot's clears a NaN's sign, which the Java code of 17 doesn't; `rint` takes the absolute value first.
            (_, Intrinsic::Calculation(Calculation::AbsDouble | Calculation::AbsFloat | Calculation::Rint))
                if is_openj9 && self.version.compares_for_abs =>
            {
                return
            }
            _ if !is_openj9 || which.is_everywhere() => (Way::default(), true),
            (has, _) => (if has.own { Way::Compiled } else { Way::Java }, has.stays),
        };
        let code = match which {
            Intrinsic::Calculation(c) => Some(c.code(self, id)),
            // Another JVM's class library compares in another way.
            i if i.is_ours() && is_openj9 => None,
            Intrinsic::WholeStringEquals => self.same_text(id),
            Intrinsic::WholeCharAt | Intrinsic::WholeLength => self.part_of_string(id, which == Intrinsic::WholeCharAt),
            Intrinsic::Arithmetic => Some(self.calculated_alone(&name, is_static)),
            i => INTRINSICS.iter().find(|a| a.intrinsic == i).and_then(|a| a.code).map(|code| code(self, &name)),
        };
        let Some(code) = code else { return };
        let mut own = self.methods[id as usize].clone();
        (own.member, own.own) = (None, Some(which));
        own.code = code;
        for i in &mut own.code {
            match i {
                InJava(m) | RunsAlone(m) if *m == HERE => *m = id,
                _ => {}
            }
        }
        let set = own.code.iter().filter_map(|i| match i {
            SetLocal(l) => Some(*l as u32 + 1),
            SetLocalWide(l) => Some(*l as u32 + 2),
            _ => None,
        });
        own.locals = set.fold(own.arguments, u32::max);
        let n = self.methods.len() as u32;
        self.methods.push(own);
        self.methods[id as usize].instead = Some(Instead { intrinsic: which, code: n, way, stays });
    }

    /// The code of a native method that HotSpot has some of its own for, if this is one: there is no other here.
    pub(crate) fn own_native(&mut self, id: u32) -> bool {
        let m = &self.methods[id as usize];
        let about = INTRINSICS.iter().find(|a| m.flags & NATIVE != 0 && a.methods.contains(&&*m.name));
        let about = about.filter(|_| self.is_jdks(m.class));
        let Some((which, code)) = about.and_then(|a| Some((a.intrinsic, a.code?))) else { return false };
        let name = m.name.clone();
        let code = code(self, &name);
        let to = &mut self.methods[id as usize];
        (to.code, to.own) = (code, Some(which));
        true
    }
}
