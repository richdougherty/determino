//! Which of the JDK's methods OpenJ9 has code of its own for. Its interpreter has none: it runs the JDK's Java code. Its
//! compiler puts its own in the place of a call in the method that it compiles, and which it has goes by the processor.
//!
//! Read in the sources of OpenJ9 0.63.1. What isn't a matter of its compiler isn't here: see `Intrinsic::is_everywhere`.
//! Which digests and ciphers OpenSSL does was seen on Semeru 21.0.13 and 25.0.5.

use crate::jvm::intrinsics::Intrinsic;

/// What OpenJ9's compiler makes of a call.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(crate) struct Has {
    /// It has code of its own for it.
    pub own: bool,
    /// Its inliner leaves the call. If not, a compile may take in the JDK's Java code.
    pub stays: bool,
}

const OWN: Has = Has { own: true, stays: true };
const OWN_OR_INLINED: Has = Has { own: true, stays: false };
/// It is the method itself whose loop becomes another when that is compiled.
const CALLED: Has = Has { own: false, stays: true };
const NOTHING: Has = Has { own: false, stays: false };

/// Methods that OpenJ9 has code for and HotSpot has not. HotSpot's begin one call further out.
pub(crate) const MORE: [(&str, Intrinsic); 3] = [
    ("java/lang/StringUTF16.indexOfCharUnsafe([BIII)I", Intrinsic::IndexOfChar),
    ("java/lang/StringUTF16.indexOfUnsafe([BI[BII)I", Intrinsic::IndexOfUtf16),
    ("java/lang/StringLatin1.compareTo([B[BII)I", Intrinsic::CompareLatin1),
];

/// `architecture`: as `os.arch` has it.
pub(crate) fn of(method: &str, architecture: &str) -> Has {
    let [x86, power, z] = ["amd64", "ppc64le", "s390x"].map(|a| a == architecture);
    let on = |is_there: bool| if is_there { OWN } else { NOTHING };
    match method {
        "jdk/internal/util/ArraysSupport.vectorizedMismatch(Ljava/lang/Object;JLjava/lang/Object;JII)I"
        | "java/lang/StringLatin1.indexOf([BI[BII)I"
        | "java/lang/StringLatin1.indexOfChar([BIII)I"
        | "java/lang/StringUTF16.indexOfCharUnsafe([BIII)I"
        | "java/lang/StringLatin1.compareTo([B[BII)I"
        | "java/lang/StringLatin1.inflate([BI[CII)V"
        | "java/lang/StringUTF16.toBytes([CII)[B"
        | "java/lang/StringUTF16.getChar([BI)C"
        | "java/lang/StringUTF16.putChar([BII)V" => OWN,
        "jdk/internal/util/ArraysSupport.vectorizedHashCode(Ljava/lang/Object;IIII)I" => on(x86 || power || z),
        "java/util/zip/CRC32C.updateBytes(I[BII)I" | "java/util/zip/CRC32C.updateDirectByteBuffer(IJII)I" => on(!x86),
        "java/lang/StringUTF16.indexOf([BI[BII)I"
        | "java/lang/StringUTF16.indexOfUnsafe([BI[BII)I"
        | "java/lang/StringLatin1.inflate([BI[BII)V" => on(!power),
        // On x86 its inliner isn't told of the code there is.
        "java/lang/StringCoding.countPositives([BII)I" if x86 => OWN_OR_INLINED,
        "java/lang/StringCoding.countPositives([BII)I" => OWN,
        "java/lang/StringCoding.implEncodeISOArray([BI[BII)I"
        | "java/lang/StringCoding.implEncodeAsciiArray([CI[BII)I" => CALLED,
        _ => NOTHING,
    }
}
