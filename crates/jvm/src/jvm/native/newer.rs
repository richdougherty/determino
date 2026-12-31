//! Names of the JDKs after 25: what these methods do is what those of 25 do that have another name or other arguments.
//! Those that do something else stand with the others.

/// The class and the method that 25 has for one of 28's.
pub(crate) fn name_in_25(class: &str, method: &str) -> Option<(String, String)> {
    let (name, types) = method.split_once('(')?;
    let of = |class: &str, method: &str| Some((class.into(), method.into()));
    match (class, name) {
        ("java/lang/Class", "forName0") => {
            of(class, "forName0(Ljava/lang/String;ZLjava/lang/ClassLoader;Ljava/lang/Class;)Ljava/lang/Class;")
        }
        ("java/lang/VirtualThread", "endFirstTransition") => of(class, "notifyJvmtiStart()V"),
        ("java/lang/VirtualThread", "startFinalTransition") => of(class, "notifyJvmtiEnd()V"),
        ("java/lang/VirtualThread", "startTransition") => of(class, "notifyJvmtiMount(Z)V"),
        ("java/lang/VirtualThread", "endTransition") => of(class, "notifyJvmtiUnmount(Z)V"),
        ("java/lang/Class", "getClassFileAccessFlags") => of(class, "getClassAccessFlagsRaw0()I"),
        ("jdk/internal/misc/Unsafe", "knownObjectFieldOffset0") => of(class, &format!("objectFieldOffset1({types}")),
        _ => None,
    }
}

/// The methods that a JVM may have code for lost it to others in 26: those check nothing, and have their old name with
/// a zero, or another beginning.
pub(crate) fn intrinsic_in_25(method: &str) -> Option<String> {
    let (class, name) = method.split_once('.')?;
    let (name, types) = name.split_once('(')?;
    let now = match (class, name) {
        ("com/sun/crypto/provider/AES_Crypt", _) => {
            return Some(format!("com/sun/crypto/provider/AESCrypt.{name}({types}"))
        }
        ("java/lang/StringCoding", "encodeAsciiArray0") => "implEncodeAsciiArray",
        ("java/lang/StringCoding" | "sun/nio/cs/ISO_8859_1$Encoder", "encodeISOArray0") => "implEncodeISOArray",
        ("jdk/internal/util/ArraysSupport", "vectorizedMismatchInternal") => "vectorizedMismatch",
        ("java/lang/StringLatin1" | "java/lang/StringUTF16", _) => {
            let without = name.strip_suffix('0')?;
            without.strip_suffix('_').unwrap_or(without)
        }
        ("java/lang/StringCoding", _) => name.strip_suffix('0')?,
        _ => return None,
    };
    Some(format!("{class}.{now}({types}"))
}
