//! Which operating system a machine runs. That follows from its JDK, whose class files and native methods are those of
//! one system (`jvm::image::Jdk::system`).
//!
//! The kernel's parts here use Linux's numbers among themselves, for errors, options and flags. What Java sees of them is
//! translated where it comes in or goes out: Java has the numbers of its system from its own class files. What else
//! differs is asked for where it matters: names in this crate, room and queues in `net/sockets/mod.rs`, what a selector waits
//! with in `os/kqueue.rs`, time in `os/clock.rs` and `jvm/native/mod.rs`.
//!
//! macOS is that of 2025, on Apple's processors. What it does is known from its kernel's source as Apple gives it out
//! (XNU 12377), from the JDK's, and from what Macs were seen to do; of its file system there is no source.

use crate::Error;
use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, PartialEq, Eq, Default, Debug, Serialize, Deserialize)]
pub enum System {
    #[default]
    Linux,
    Mac,
    Windows,
}

/// macOS's numbers for errors where Linux has others, and its words where those are others.
const MAC_NUMBERS: [(&str, i64); 33] = [
    ("ENOLCK", 77),
    ("ENOSYS", 78),
    ("EPROTO", 100),
    ("EOVERFLOW", 84),
    ("ENETDOWN", 50),
    ("ENOBUFS", 55),
    ("EHOSTDOWN", 64),
    ("ESTALE", 70),
    ("EDQUOT", 69),
    ("EAFNOSUPPORT", 47),
    ("EDEADLK", 11),
    ("EAGAIN", 35),
    ("EINPROGRESS", 36),
    ("EALREADY", 37),
    ("ENOTSOCK", 38),
    ("EDESTADDRREQ", 39),
    ("EMSGSIZE", 40),
    ("ENOPROTOOPT", 42),
    ("EOPNOTSUPP", 45),
    ("EADDRINUSE", 48),
    ("EADDRNOTAVAIL", 49),
    ("ENETUNREACH", 51),
    ("ECONNABORTED", 53),
    ("ECONNRESET", 54),
    ("EISCONN", 56),
    ("ENOTCONN", 57),
    ("ETIMEDOUT", 60),
    ("ECONNREFUSED", 61),
    ("ELOOP", 62),
    ("ENAMETOOLONG", 63),
    ("EHOSTUNREACH", 65),
    ("ENODATA", 96),
    ("ENOTEMPTY", 66),
];
const MAC_WORDS: [(&str, &str); 9] = [
    ("EAFNOSUPPORT", "Address family not supported by protocol family"),
    ("EXDEV", "Cross-device link"),
    ("ENODEV", "Operation not supported by device"),
    ("EBUSY", "Resource busy"),
    ("ENXIO", "Device not configured"),
    ("EADDRNOTAVAIL", "Can't assign requested address"),
    ("EISCONN", "Socket is already connected"),
    ("ENOTCONN", "Socket is not connected"),
    ("ETIMEDOUT", "Operation timed out"),
];

/// Windows's numbers and words; those of sockets are Winsock's.
const WINDOWS_ERRORS: [(&str, i64, &str); 50] = [
    ("EAFNOSUPPORT", 10047, "Address family not supported by protocol family"),
    ("ENOENT", 2, "The system cannot find the file specified"),
    ("ENOTDIR", 3, "The system cannot find the path specified"),
    ("EMFILE", 4, "The system cannot open the file"),
    ("EACCES", 5, "Access is denied"),
    ("EISDIR", 5, "Access is denied"),
    ("EPERM", 5, "Access is denied"),
    ("EROFS", 5, "Access is denied"),
    ("EBUSY", 5, "Access is denied"),
    ("EBADF", 6, "The handle is invalid"),
    ("ENOMEM", 8, "Not enough memory resources are available to process this command"),
    ("EXDEV", 17, "The system cannot move the file to a different disk drive"),
    ("ESHARED", 32, "The process cannot access the file because it is being used by another process"),
    ("ELOCKED", 33, LOCKED),
    ("ENOSHARE", 53, "The network path was not found"),
    ("ENOPRIVILEGE", 1314, "A required privilege is not held by the client"),
    ("ENODIRECTORY", 267, "The directory name is invalid"),
    ("ENOEXEC", 193, "%1 is not a valid Win32 application"),
    ("EINVAL", 87, "The parameter is incorrect"),
    ("EPIPE", 109, "The pipe has been ended"),
    ("ENOSPC", 112, "There is not enough space on the disk"),
    ("ENONAME", 123, "The filename, directory name, or volume label syntax is incorrect"),
    ("ENAMETOOLONG", 123, "The filename, directory name, or volume label syntax is incorrect"),
    ("ESPIPE", 131, "An attempt was made to move the file pointer before the beginning of the file"),
    ("ENOTEMPTY", 145, "The directory is not empty"),
    ("ENOLOCK", 158, "The segment is already unlocked"),
    ("EEXIST", 183, "Cannot create a file when that file already exists"),
    ("EMAPPED", 1224, "The requested operation cannot be performed on a file with a user-mapped section open"),
    ("ELOOP", 1921, "The name of the file cannot be resolved by the system"),
    ("ENOLINK", 4390, "The file or directory is not a reparse point"),
    ("WSAEMFILE", 10024, "Too many open sockets"),
    ("EINTR", 10004, "A blocking operation was interrupted by a call to WSACancelBlockingCall"),
    ("EAGAIN", 10035, "A non-blocking socket operation could not be completed immediately"),
    (
        "EALREADY",
        10037,
        "An operation was attempted on a non-blocking socket that already had an operation in progress",
    ),
    ("ENOTSOCK", 10038, "An operation was attempted on something that is not a socket"),
    ("EDESTADDRREQ", 10039, "A required address was omitted from an operation on a socket"),
    ("EMSGSIZE", 10040, TOO_LONG),
    (
        "ENOPROTOOPT",
        10042,
        "An unknown, invalid, or unsupported option or level was specified in a getsockopt or setsockopt call",
    ),
    ("EOPNOTSUPP", 10045, "The attempted operation is not supported for the type of object referenced"),
    (
        "EADDRINUSE",
        10048,
        "Only one usage of each socket address (protocol/network address/port) is normally permitted",
    ),
    ("EADDRNOTAVAIL", 10049, "The requested address is not valid in its context"),
    ("ENETUNREACH", 10051, "A socket operation was attempted to an unreachable network"),
    ("ECONNABORTED", 10053, "An established connection was aborted by the software in your host machine"),
    ("ECONNRESET", 10054, "An existing connection was forcibly closed by the remote host"),
    ("EISCONN", 10056, "A connect request was made on an already connected socket"),
    ("ENOTCONN", 10057, NOT_CONNECTED),
    ("ESHUTDOWN", 10058, SHUT),
    ("ETIMEDOUT", 10060, NO_ANSWER),
    ("ECONNREFUSED", 10061, "No connection could be made because the target machine actively refused it"),
    ("EHOSTUNREACH", 10065, "A socket operation was attempted to an unreachable host"),
];

const TOO_LONG: &str = "A message sent on a datagram socket was larger than the internal message buffer or some other \
                        network limit, or the buffer used to receive a datagram into was smaller than the datagram itself";
const NOT_CONNECTED: &str = "A request to send or receive data was disallowed because the socket is not connected and \
                             (when sending on a datagram socket using a sendto call) no address was supplied";
const SHUT: &str = "A request to send or receive data was disallowed because the socket had already been shut down in \
                    that direction with a previous shutdown call";
const NO_ANSWER: &str =
    "A connection attempt failed because the connected party did not properly respond after a period \
                         of time, or established connection failed because connected host has failed to respond";

/// For those of sockets the JDK has words of its own there, in most places.
const WINDOWS_NET_WORDS: [(&str, &str); 9] = [
    ("EINTR", "Interrupted function call"),
    ("EMSGSIZE", "The message is larger than the maximum supported by the underlying transport"),
    ("EISCONN", "Socket is already connected"),
    ("ENOTCONN", "Socket is not connected"),
    ("ESHUTDOWN", "Cannot send after socket shutdown"),
    ("ENOTSOCK", "Socket operation on nonsocket"),
    ("ENOPROTOOPT", "Bad protocol option"),
    ("EPIPE", "Cannot send after socket shutdown"),
    ("EACCES", "Permission denied"),
];

/// Bits that `open` takes: macOS's, and Linux's for the same. The lowest two are alike.
const MAC_FLAGS: [(i64, i64); 9] = [
    (0x4, 0o4000),
    (0x8, 0o2000),
    (0x80, 0o4010000),
    (0x200, 0o100),
    (0x400, 0o1000),
    (0x800, 0o200),
    (0x40_0000, 0o10000),
    (0x10_0000, 0o200000),
    (0x100, 0o400000),
];

/// Options of sockets, the level over the name in the same way.
const MAC_OPTIONS: [((i64, i64), (i64, i64)); 20] = [
    ((0xffff, 0x4), (1, 2)),
    ((0xffff, 0x8), (1, 9)),
    ((0xffff, 0x20), (1, 6)),
    // In hundredths of a second, or in seconds.
    ((0xffff, 0x80), (1, 13)),
    ((0xffff, 0x1080), (1, 13)),
    ((0xffff, 0x100), (1, 10)),
    ((0xffff, 0x200), (1, 15)),
    ((0xffff, 0x1001), (1, 7)),
    ((0xffff, 0x1002), (1, 8)),
    ((0xffff, 0x1007), (1, 4)),
    ((0, 3), (0, 1)),
    ((0, 4), (0, 2)),
    ((0, 9), (0, 32)),
    ((0, 10), (0, 33)),
    ((0, 11), (0, 34)),
    ((0, 28), (0, 10)),
    ((6, 1), (6, 1)),
    ((6, 0x10), (6, 4)),
    ((6, 0x101), (6, 5)),
    ((6, 0x102), (6, 6)),
];

/// Each user has a folder of their own for that.
pub const MAC_TEMPORARY: &str = "/var/folders/us/er/T/";

/// A number of a file that Java has closed. No error of the kernel's.
pub const CLOSED: i64 = 10_000;

/// Linux's numbers, and the C library's words.
pub const ERRORS: [(&str, i64, &str); 76] = [
    ("EPERM", 1, "Operation not permitted"),
    ("ENOENT", 2, "No such file or directory"),
    ("EIO", 5, "Input/output error"),
    ("ENOEXEC", 8, "Exec format error"),
    ("EBADF", 9, "Bad file descriptor"),
    ("EACCES", 13, "Permission denied"),
    ("EBUSY", 16, "Device or resource busy"),
    ("EEXIST", 17, "File exists"),
    ("EXDEV", 18, "Invalid cross-device link"),
    ("ENOTDIR", 20, "Not a directory"),
    ("EISDIR", 21, "Is a directory"),
    ("EINVAL", 22, "Invalid argument"),
    ("ENODEV", 19, "No such device"),
    ("ENOTTY", 25, "Inappropriate ioctl for device"),
    ("ENOMEM", 12, "Cannot allocate memory"),
    ("EMFILE", 24, "Too many open files"),
    ("EFBIG", 27, "File too large"),
    ("ENOSPC", 28, "No space left on device"),
    ("ESPIPE", 29, "Illegal seek"),
    ("EROFS", 30, "Read-only file system"),
    ("ENAMETOOLONG", 36, "File name too long"),
    ("ENODATA", 61, "No data available"),
    ("ENOTEMPTY", 39, "Directory not empty"),
    ("E2BIG", 7, "Argument list too long"),
    ("ERANGE", 34, "Numerical result out of range"),
    // Only macOS's, by its number there.
    ("ENOATTR", 93, "Attribute not found"),
    ("ELOOP", 40, "Too many levels of symbolic links"),
    ("EINTR", 4, "Interrupted system call"),
    ("EAGAIN", 11, "Resource temporarily unavailable"),
    ("EPIPE", 32, "Broken pipe"),
    ("ENOTSOCK", 88, "Socket operation on non-socket"),
    ("EDESTADDRREQ", 89, "Destination address required"),
    ("EMSGSIZE", 90, "Message too long"),
    ("ENOPROTOOPT", 92, "Protocol not available"),
    ("EOPNOTSUPP", 95, "Operation not supported"),
    ("EADDRINUSE", 98, "Address already in use"),
    ("EADDRNOTAVAIL", 99, "Cannot assign requested address"),
    ("EAFNOSUPPORT", 97, "Address family not supported by protocol"),
    ("ENETUNREACH", 101, "Network is unreachable"),
    ("ECONNABORTED", 103, "Software caused connection abort"),
    ("ECONNRESET", 104, "Connection reset by peer"),
    ("EISCONN", 106, "Transport endpoint is already connected"),
    ("ENOTCONN", 107, "Transport endpoint is not connected"),
    ("ETIMEDOUT", 110, "Connection timed out"),
    ("ESHUTDOWN", 108, "Cannot send after transport endpoint shutdown"),
    ("ECONNREFUSED", 111, "Connection refused"),
    ("EHOSTUNREACH", 113, "No route to host"),
    ("EALREADY", 114, "Operation already in progress"),
    ("EINPROGRESS", 115, "Operation now in progress"),
    ("EMLINK", 31, "Too many links"),
    ("ENXIO", 6, "No such device or address"),
    ("EFAULT", 14, "Bad address"),
    ("EDEADLK", 35, "Resource deadlock avoided"),
    ("ESRCH", 3, "No such process"),
    ("ENFILE", 23, "Too many open files in system"),
    ("ETXTBSY", 26, "Text file busy"),
    ("ENOLCK", 37, "No locks available"),
    ("ENOSYS", 38, "Function not implemented"),
    ("EPROTO", 71, "Protocol error"),
    ("EOVERFLOW", 75, "Value too large for defined data type"),
    ("ENETDOWN", 100, "Network is down"),
    ("ENOBUFS", 105, "No buffer space available"),
    ("EHOSTDOWN", 112, "Host is down"),
    ("ESTALE", 116, "Stale file handle"),
    ("EDQUOT", 122, "Disk quota exceeded"),
    // Windows's own.
    ("WSAEMFILE", 10_024, "Too many open files"),
    ("ESHARED", 10_032, "The process cannot access the file because it is being used by another process"),
    ("EMAPPED", 11_224, "The requested operation cannot be performed on a file with a user-mapped section open"),
    ("ELOCKED", 10_033, LOCKED),
    ("ENOLOCK", 10_158, "The segment is already unlocked"),
    ("ENONAME", 10_123, "The filename, directory name, or volume label syntax is incorrect"),
    ("ENOSHARE", 10_053, "The network path was not found"),
    ("ENOPRIVILEGE", 11_314, "A required privilege is not held by the client"),
    ("ENOLINK", 14_390, "The file or directory is not a reparse point"),
    ("ENODIRECTORY", 10_267, "The directory name is invalid"),
    ("", CLOSED, "Stream Closed"),
];

pub const LOCKED: &str = "The process cannot access the file because another process has locked a portion of the file";

/// Of an error by its name.
pub fn number_of(error: &str) -> i64 {
    ERRORS.iter().find(|e| e.0 == error).map_or(0, |e| e.1)
}

/// The error that has this name.
pub fn error_named(name: &str) -> Option<Error> {
    ERRORS.iter().map(|e| e.0).find(|e| *e == name)
}

impl System {
    pub fn is_mac(self) -> bool {
        self == System::Mac
    }

    pub fn is_windows(self) -> bool {
        self == System::Windows
    }

    /// The number that Java knows an error by, and its words; by the number that it has here.
    pub fn errors(self) -> impl Iterator<Item = (i64, i64, &'static str)> {
        ERRORS.iter().map(move |(name, here, words)| match self {
            System::Linux => (*here, *here, *words),
            System::Mac => {
                let number = MAC_NUMBERS.iter().find(|n| n.0 == *name).map_or(*here, |n| n.1);
                (*here, number, MAC_WORDS.iter().find(|w| w.0 == *name).map_or(*words, |w| w.1))
            }
            System::Windows => {
                let known = WINDOWS_ERRORS.iter().find(|e| e.0 == *name);
                known.map_or((*here, *here, *words), |e| (*here, e.1, e.2))
            }
        })
    }

    /// The name of an error that a real system of this kind has told by its own number.
    pub fn error_of(self, number: i64) -> Option<Error> {
        // Simple: macOS has two for what isn't supported.
        let number = if self == System::Mac && number == 102 { 45 } else { number };
        self.errors().zip(&ERRORS).find(|(e, _)| e.1 == number).map(|(_, e)| e.0)
    }

    /// The same with the words that `java.net` has for them.
    pub fn net_errors(self) -> impl Iterator<Item = (i64, i64, &'static str)> {
        self.errors().zip(&ERRORS).map(move |((here, number, words), (name, _, usual))| {
            let own = WINDOWS_NET_WORDS.iter().find(|w| w.0 == *name).map_or(*usual, |w| w.1);
            (here, number, if self.is_windows() { own } else { words })
        })
    }

    /// Those whose number is another in Java.
    pub fn renumbered(self) -> impl Iterator<Item = (i64, i64)> {
        self.errors().filter(|e| e.0 != e.1).map(|e| (e.0, e.1))
    }

    /// What a program's flags for `open` are here.
    pub fn flags(self, given: i64) -> i64 {
        match self {
            System::Linux | System::Windows => given,
            System::Mac => {
                let bits = MAC_FLAGS.iter().filter(|f| given & f.0 != 0);
                bits.fold(given & 3, |all, f| all | f.1)
            }
        }
    }

    /// An option that Java's classes ask for. What the native methods here ask for themselves has Linux's numbers, and on
    /// macOS nothing else has their levels. Those that Windows has are numbered as there.
    /// Simple: what IPv6 has beside IPv4, how many routers and what kind of service, is one with it.
    pub fn option(self, level: i64, name: i64) -> (i64, i64) {
        if level == 41 {
            return match (self, name) {
                (System::Linux, 18) | (System::Mac | System::Windows, 10) => (0, 33),
                (System::Linux, 19) | (System::Mac | System::Windows, 11) => (0, 34),
                (System::Linux, 67) | (System::Mac, 36) => (0, 1),
                _ => (level, name),
            };
        }
        let known = MAC_OPTIONS.iter().find(|o| self != System::Linux && o.0 == (level, name));
        known.map_or((level, name), |o| o.1)
    }

    /// The number of IPv6 where an address has its family.
    pub fn family_of_ipv6(self) -> u8 {
        match self {
            System::Linux => 10,
            System::Mac => 30,
            System::Windows => 23,
        }
    }

    /// The ports that the kernel gives out.
    pub fn ports(self) -> (u16, u16) {
        match self {
            System::Linux => (32_768, 60_999),
            System::Mac | System::Windows => (49_152, 65_535),
        }
    }

    /// The longest path in bytes, and the noughts that end it.
    pub fn longest_path(self) -> usize {
        match self {
            System::Linux => 4096,
            System::Mac => 1024,
            // Letters, with the way around the old limit that the JDK takes by itself.
            System::Windows => 32_767,
        }
    }

    /// A page of memory.
    pub fn page(self, architecture: &str) -> i64 {
        if self.is_mac() && architecture == "aarch64" {
            16_384
        } else {
            4096
        }
    }

    /// What a library's file is called.
    pub fn library_begins(self) -> &'static str {
        if self.is_windows() {
            ""
        } else {
            "lib"
        }
    }

    pub fn library_ends(self) -> &'static str {
        match self {
            System::Linux => ".so",
            System::Mac => ".dylib",
            System::Windows => ".dll",
        }
    }

    /// The machine's own interface to itself, and the one to the others.
    pub fn interfaces(self) -> (&'static str, &'static str) {
        match self {
            System::Linux => ("lo", "eth0"),
            System::Mac => ("lo0", "en0"),
            System::Windows => ("loopback_0", "ethernet_32769"),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn an_error_keeps_its_name_from_here_to_java() {
        let of = |name| System::Mac.errors().find(|e| e.0 == number_of(name)).unwrap();
        assert_eq!((of("ENOTEMPTY").1, of("ENOENT").1, of("EAGAIN").1), (66, 2, 35));
        assert_eq!(of("ENOTCONN").2, "Socket is not connected");
        let mut numbers: Vec<_> = System::Mac.errors().map(|e| e.1).collect();
        numbers.sort_unstable();
        numbers.dedup();
        assert_eq!(numbers.len(), ERRORS.len(), "no two have one number");
    }
}
