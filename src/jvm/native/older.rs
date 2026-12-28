//! Names of JDK 17: many of its native methods do what those of 21 do that have another name. Those that do something else
//! stand with the others.

/// The class and the method that 21 has for one of 17's.
pub(super) fn name_in_21(class: &str, method: &str) -> Option<(String, String)> {
    let (name, types) = method.split_once('(')?;
    let numbered = || Some((class.into(), format!("{name}0({types}")));
    let of = |other: &str| Some((other.into(), method.into()));
    match (class, name) {
        ("java/lang/Object", "wait")
        | ("java/lang/Thread", "yield")
        | ("java/io/FileDescriptor", "sync")
        | ("java/io/RandomAccessFile", "length" | "readBytes" | "setLength" | "writeBytes")
        | ("sun/nio/ch/NativeThread", "current" | "signal")
        | ("jdk/internal/perf/Perf", "attach") => numbered(),
        ("java/io/UnixFileSystem" | "java/io/WinNTFileSystem", _) if !name.ends_with('0') => numbered(),
        (
            "sun/nio/fs/UnixNativeDispatcher",
            "fchmod" | "fchown" | "fstat" | "futimens" | "futimes" | "read" | "readdir" | "write",
        ) => numbered(),
        ("sun/nio/ch/FileDispatcherImpl", "close0" | "preClose0" | "init") => of("sun/nio/ch/UnixDispatcher"),
        ("sun/nio/ch/FileChannelImpl", "unmap0" | "maxDirectTransferSize0") => of("sun/nio/ch/FileDispatcherImpl"),
        ("java/net/InetAddressImplFactory", "isIPv6Supported") => of("java/net/InetAddress"),
        ("java/net/AbstractPlainDatagramSocketImpl" | "java/net/AbstractPlainSocketImpl", "isReusePortAvailable0") => {
            of("sun/nio/ch/Net")
        }
        ("java/io/Console", "echo") => of("jdk/internal/io/JdkConsoleImpl"),
        _ => None,
    }
}
