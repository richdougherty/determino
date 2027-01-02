//! What the JDK's native methods about the network do, for JDK 21 and 25 on Linux, macOS and Windows: those under `java.net`'s sockets
//! and under the channels and selectors of `java.nio`.

use crate::disk::system::number_of;
use crate::disk::system::System;
use crate::guest::calls::PORT_ERRORS;
use crate::jvm::flavour::Flavour;
use crate::jvm::link::{call, SPECIAL, VIRTUAL};
use crate::jvm::native::files::{label, Code, DESCRIPTOR, IO_EXCEPTION};
use crate::jvm::native::sys::{event_layout, Begins, Sys, What, QUEUED};
use crate::jvm::{Do, Element, If, Ins, Jvm, Ref, Ty, Until};
use crate::memory::Order;
use crate::net::sockets::{events, options, LONGEST};
use Ins::*;

const INET: &str = "java/net/InetAddress";
const HOLDER: &str = "java/net/InetAddress$InetAddressHolder";
const INET4: &str = "java/net/Inet4Address";
const INET6: &str = "java/net/Inet6Address";
/// Who looks up names if there is IPv6.
const IMPLEMENTATION: &str = "java/net/Inet6AddressImpl";
const HOLDER6: &str = "java/net/Inet6Address$Inet6AddressHolder";
const INTERFACE: &str = "java/net/NetworkInterface";
const BINDING: &str = "java/net/InterfaceAddress";
const UNREACHABLE: &str = "java/net/PortUnreachableException";
const LOOPBACK: i64 = 127 << 24 | 1;

/// The JDK's IOStatus: there is nothing for it now, and a signal came.
const UNAVAILABLE: i64 = -2;
const INTERRUPTED: i64 = -3;

/// What `select` is asked for on Windows, and tells: that there is something to read, or room to write.
const READS: i64 = 0x300;
const WRITES: i64 = 0x10;
/// The most that is read from a socket, or written to it, by one call there.
const MOST: i64 = 128 * 1024 - 1;

/// What an address is in memory, as the kernel has it: how long, and where the family, the port and the address stand.
const ADDRESS_SIZE: i64 = 16;

/// The address that this local's array of four bytes is.
fn ip_of_bytes(local: u16) -> Vec<Ins> {
    number_of_bytes(local, 0)
}

/// The four numbers of the address that this local's array of 16 bytes is, or of 4.
pub(super) fn numbers_of_bytes(local: u16, six: bool) -> Vec<Ins> {
    if six {
        return [0, 4, 8, 12].into_iter().flat_map(|i| number_of_bytes(local, i)).collect();
    }
    [Const(0), Const(0), Const(0xffff)].into_iter().chain(ip_of_bytes(local)).collect()
}

fn number_of_bytes(local: u16, from: i64) -> Vec<Ins> {
    let (shift, and, or) = (Do(Ty::Int, self::Do::Shl), Do(Ty::Int, self::Do::And), Do(Ty::Int, self::Do::Or));
    let byte = |i| [Const(8), shift, Local(local), Const(i), GetElement(Element::Byte), Const(255), and, or];
    [Const(0)].into_iter().chain((from..from + 4).flat_map(byte)).collect()
}

/// What is said before and after a name that nobody has.
fn unknown_words(system: System) -> (&'static str, &'static str) {
    match system {
        System::Linux => ("", ": Name or service not known"),
        System::Mac => ("", ": nodename nor servname provided, or not known"),
        System::Windows => ("No such host is known (", ")"),
    }
}

impl Jvm {
    pub(crate) fn net_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        match class {
            "sun/nio/ch/Net" => self.net(method),
            "sun/nio/ch/IOUtil" => self.io_util(method),
            "sun/nio/ch/SocketDispatcher" | "sun/nio/ch/DatagramDispatcher" => self.moves(class, method),
            "sun/nio/ch/DatagramChannelImpl" => self.datagrams(method),
            "sun/nio/ch/UnixDomainSockets" => self.path_sockets(method),
            "sun/nio/ch/EPoll" | "sun/nio/ch/EventFD" => self.watches(method),
            "sun/nio/ch/KQueue" => self.queues(method),
            "java/net/NetworkInterface" => self.interfaces(method),
            "sun/nio/ch/WEPoll" => self.windows_watches(method),
            "sun/nio/ch/Iocp" => self.ports(method),
            "sun/nio/ch/WindowsAsynchronousSocketChannelImpl"
            | "sun/nio/ch/WindowsAsynchronousServerSocketChannelImpl"
            | "sun/nio/ch/WindowsAsynchronousFileChannelImpl" => self.begins(method),
            "jdk/net/LinuxSocketOptions" | "jdk/net/MacOSXSocketOptions" | "jdk/net/WindowsSocketOptions" => {
                self.more_options(method)
            }
            "sun/nio/ch/NativeSocketAddress" => {
                let (name, _) = method.split_once('(')?;
                let number = match name {
                    // There the first byte is how long it is, and the second the family.
                    "sizeofFamily" | "offsetFamily" if self.system.is_mac() => 1,
                    "AFINET6" if self.system.is_mac() => 30,
                    "AFINET" | "sizeofFamily" | "offsetSin4Port" | "offsetSin6Port" => 2,
                    "AFINET6" if self.system.is_windows() => 23,
                    "AFINET6" => 10,
                    "sizeofSockAddr4" => ADDRESS_SIZE,
                    "sizeofSockAddr6" => 28,
                    "offsetFamily" => 0,
                    "offsetSin4Addr" | "offsetSin6FlowInfo" => 4,
                    "offsetSin6Addr" => 8,
                    "offsetSin6ScopeId" => 24,
                    _ => return None,
                };
                Some(vec![Const(number), ReturnValue])
            }
            _ => Some(match (class, method) {
                ("sun/nio/ch/UnixDispatcher", "init()V") => {
                    let io = self.throw_io(IO_EXCEPTION);
                    Code::new(&[Sys(Sys::Make(What::Dead))]).or(io, &[]).add(&[Pop(1), Return]).end()
                }
                ("sun/nio/ch/UnixDispatcher", "close0(Ljava/io/FileDescriptor;)V") => {
                    let io = self.throw_io(IO_EXCEPTION);
                    let mut code = Code::new(&self.fd(0));
                    code.add(&[Const(-1), IfTwo(self::If::Eq, label(0))]).add(&self.fd(0));
                    // It answers if it isn't over yet.
                    code.add(&[Sys(Sys::Close)]).or(io, &[]).add(&[SetLocal(1), Local(1), If(self::If::Eq, label(0))]);
                    code.add(&[Local(1), Local(1), Sys(Sys::LingersUntil), Sys(Sys::Lingers), Pop(1)]);
                    code.mark(0).add(&[Return]).end()
                }
                // The number leads to a dead socket from now on: whoever uses it finds the end, and nobody else gets it.
                ("sun/nio/ch/UnixDispatcher", "preClose0(Ljava/io/FileDescriptor;)V") => {
                    let io = self.throw_io(IO_EXCEPTION);
                    Code::new(&self.fd(0)).add(&[Sys(Sys::Kill)]).or(io, &[]).add(&[Pop(1), Return]).end()
                }
                // One more than the thread's number in the process, as 0 means none.
                ("sun/nio/ch/NativeThread", "current0()J") => vec![CurrentCarrier, ThreadNumber, Const(0), ReturnWide],
                ("sun/nio/ch/NativeThread", "signal0(J)V") => {
                    let io = self.throw_io(IO_EXCEPTION);
                    Code::new(&[Local(0), Sys(Sys::Signal)]).or(io, &[]).add(&[Pop(1), Return]).end()
                }
                ("sun/nio/ch/UnixAsynchronousSocketChannelImpl", "checkConnect(I)V") => {
                    let (io, net) = (self.throw_io(IO_EXCEPTION), self.throw_net());
                    let mut code = Code::new(&[Local(0), Const(1), Const((options::ERROR & 0xffff) as i64)]);
                    code.add(&[Sys(Sys::Option)]).or(io, &[]).add(&[Pop(1), SetLocal(1)]);
                    code.add(&[Local(1), If(self::If::Eq, label(0)), Const(0), Local(1), Do(Ty::Int, self::Do::Sub)]);
                    code.add(&[Call(net)]).mark(0).add(&[Return]).end()
                }
                // The kernel tells the ports that it gives.
                ("sun/net/PortConfig", "getLower0()I") => vec![Const(self.system.ports().0 as i64), ReturnValue],
                ("sun/net/PortConfig", "getUpper0()I") => vec![Const(self.system.ports().1 as i64), ReturnValue],
                ("sun/net/dns/ResolverConfigurationImpl", "localDomain0()Ljava/lang/String;") => {
                    vec![Const(0), ReturnValue]
                }
                // What stands behind the first dot of the machine's name.
                ("sun/net/dns/ResolverConfigurationImpl", "fallbackDomain0()Ljava/lang/String;") => {
                    let string = "java/lang/String";
                    let init = self.refer(call(SPECIAL, string, "<init>([B)V"));
                    let find = self.refer(call(VIRTUAL, string, "indexOf(I)I"));
                    let behind = self.refer(call(VIRTUAL, string, "substring(I)Ljava/lang/String;"));
                    let mut code = Code::new(&[Sys(Sys::Host), SetLocal(0), self.refer(Ref::New(string.into()))]);
                    code.add(&[Dup(1, 0), Local(0), init, SetLocal(0), Local(0), Const('.' as i64), find, Const(1)]);
                    code.add(&[Do(Ty::Int, self::Do::Add), SetLocal(1), Local(1), If(self::If::Eq, label(0))]);
                    code.add(&[Local(0), Local(1), behind, ReturnValue]).mark(0).add(&[Const(0), ReturnValue]).end()
                }
                // Nobody has a desktop here that knows of proxies.
                ("sun/net/spi/DefaultProxySelector", "init()Z") => vec![Const(0), ReturnValue],
                (IMPLEMENTATION, m) => return self.inet6(m),
                ("java/net/Inet4AddressImpl", "lookupAllHostAddr(Ljava/lang/String;)[Ljava/net/InetAddress;") => {
                    vec![Local(1), Const(1), self.look_up(), ReturnValue]
                }
                ("java/net/Inet4AddressImpl", "getHostByAddr([B)Ljava/lang/String;") => {
                    let none = self.thrower("java/net/UnknownHostException", None);
                    let mut code = Code::new(&numbers_of_bytes(1, false));
                    code.add(&[Sys(Sys::NameOf), If(self::If::Lt, label(0)), SetLocal(2)]);
                    code.add(&self.text_of(2)).add(&[ReturnValue]).mark(0).add(&[Call(none)]).end()
                }
                ("java/net/Inet4AddressImpl", "isReachable0([BI[BI)Z") => {
                    vec![Local(1), Local(2), Local(3), Call(self.reaches(false)), ReturnValue]
                }
                _ => return None,
            }),
        }
    }

    /// Of an address in bytes, and the time for it, and an address of this machine's or none. As for a user who may send no
    /// other packets: is there an answer from port 7, if only that nobody listens? Simple: on Windows too, and however many
    /// hops it may take.
    fn reaches(&mut self, six: bool) -> u32 {
        let name = if six { "whether an address of IPv6 answers" } else { "whether an address answers" };
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        let net = self.throw_net();
        let mut code = Code::new(&[Sys(Sys::Make(if six { What::StreamOfSix } else { What::Stream }))]);
        code.or(net, &[]).add(&[SetLocal(3), Local(3), Const(0), Sys(Sys::Waits), Pop(1)]);
        code.add(&[Local(2), If(self::If::Eq, label(0)), Local(3)]).add(&numbers_of_bytes(2, six));
        code.add(&[Const(0), Sys(Sys::Bind), If(self::If::Lt, label(2))]).mark(0).add(&[Local(3)]);
        code.add(&numbers_of_bytes(0, six)).add(&[Const(7), Sys(Sys::Connect), SetLocal(4)]);
        code.add(&[Local(4), Const(-number_of("EINPROGRESS")), IfTwo(self::If::Ne, label(1))]);
        code.add(&[Local(3), Const(events::OUT as i64), Local(1), Until(self::Until::Poll)]);
        code.add(&[Sys(Sys::Poll), If(self::If::Le, label(2)), Local(3)]);
        code.add(&[Const((options::ERROR >> 16) as i64), Const((options::ERROR & 0xffff) as i64)]);
        code.add(&[Sys(Sys::Option), Pop(1), SetLocal(4), Const(0), Local(4)]);
        code.add(&[Do(Ty::Int, self::Do::Sub), SetLocal(4)]).mark(1).add(&[Local(4)]);
        code.add(&[If(self::If::Ge, label(3)), Local(4), Const(-number_of("ECONNREFUSED"))]);
        code.add(&[IfTwo(self::If::Eq, label(3))]).mark(2);
        code.add(&[Local(3), Sys(Sys::Close), Pop(1), Const(0), ReturnValue]).mark(3);
        code.add(&[Local(3), Sys(Sys::Close), Pop(1), Const(1), ReturnValue]);
        let code = code.end();
        self.made(name, 3, 6, code)
    }

    /// Of a JDK that speaks IPv6.
    fn inet6(&mut self, method: &str) -> Option<Vec<Ins>> {
        let mut code = Code::new(&[]);
        Some(match method {
            "lookupAllHostAddr(Ljava/lang/String;I)[Ljava/net/InetAddress;" => {
                vec![Local(1), Local(2), self.look_up(), ReturnValue]
            }
            // Of 17, which puts them in order itself: both kinds, those of IPv4 first.
            "lookupAllHostAddr(Ljava/lang/String;)[Ljava/net/InetAddress;" => {
                vec![Local(1), Const(1 | 2 | 4), self.look_up(), ReturnValue]
            }
            "getHostByAddr([B)Ljava/lang/String;" => {
                let none = self.thrower("java/net/UnknownHostException", None);
                code.add(&[Local(1), Length, Const(4), IfTwo(self::If::Eq, label(1))]).add(&numbers_of_bytes(1, true));
                code.add(&[Goto(label(2))]).mark(1).add(&numbers_of_bytes(1, false)).mark(2);
                code.add(&[Sys(Sys::NameOf), If(self::If::Lt, label(0)), SetLocal(2)]);
                code.add(&self.text_of(2)).add(&[ReturnValue]).mark(0).add(&[Call(none)]).end()
            }
            "isReachable0([BII[BII)Z" => {
                code.add(&[Local(1), Length, Const(4), IfTwo(self::If::Eq, label(0))]);
                code.add(&[Local(1), Local(3), Local(4), Call(self.reaches(true)), ReturnValue]).mark(0);
                code.add(&[Local(1), Local(3), Local(4), Call(self.reaches(false)), ReturnValue]).end()
            }
            _ => return None,
        })
    }

    /// Throws that a name, which is given, isn't known.
    fn unknown_host(&mut self, (before, after): (&str, &str)) -> u32 {
        let name = format!("throw that a host is unknown: {before}{after}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let concat = self.refer(call(VIRTUAL, "java/lang/String", "concat(Ljava/lang/String;)Ljava/lang/String;"));
        let class = "java/net/UnknownHostException";
        let init = self.refer(call(SPECIAL, class, "<init>(Ljava/lang/String;)V"));
        let mut code = Code::new(&[self.refer(Ref::New(class.into())), Dup(1, 0)]);
        code.add(&[self.refer(Ref::Text(before.into())), Local(0), concat, self.refer(Ref::Text(after.into()))]);
        let code = code.add(&[concat, init, Throw]).end();
        self.made(&name, 1, 1, code)
    }

    /// The four numbers of the InetAddress in this local, for a socket of IPv6 if the local `six` says so. With such a socket
    /// all of the machine's addresses are all of both kinds. Labels from 90 on.
    fn address(&mut self, code: &mut Code, local: u16, six: u16, scratch: u16) {
        if !self.ipv6 {
            code.add(&self.only_ipv4(local)).add(&[Const(0), Const(0), Const(0xffff)]).add(&self.ip(local));
            return;
        }
        let throw = self.thrower("java/net/SocketException", Some(self.version.no_ipv6.into()));
        code.add(&self.family(local)).add(&[self.of_ipv6(), IfTwo(self::If::Eq, label(90)), Const(0), Const(0)]);
        code.add(&[Local(six), If(self::If::Eq, label(91))]).add(&self.ip(local)).add(&[If(self::If::Ne, label(91))]);
        code.add(&[Const(0), Const(0), Goto(label(92))]).mark(91).add(&[Const(0xffff)]).add(&self.ip(local));
        code.add(&[Goto(label(92))]).mark(90).add(&[Local(six), If(self::If::Ne, label(93)), Call(throw)]).mark(93);
        let holder = self.get(INET6, "holder6", &format!("L{HOLDER6};"));
        code.add(&[Local(local), holder, self.get(HOLDER6, "ipaddress", "[B"), SetLocal(scratch)]);
        code.add(&numbers_of_bytes(scratch, true)).mark(92);
    }

    /// The family of an InetAddress of IPv6: the JDK's own number, or the system's AF_INET6.
    fn of_ipv6(&self) -> Ins {
        Const(if self.flavour == Flavour::Art { 10 } else { 2 })
    }

    /// Of the address in this local: see above, and another for IPv4.
    fn family(&mut self, local: u16) -> [Ins; 3] {
        [Local(local), self.get(INET, "holder", &format!("L{HOLDER};")), self.get(HOLDER, "family", "I")]
    }

    /// An InetAddress of the four numbers on top.
    fn inet_of(&mut self) -> Ins {
        let name = "an address of four numbers";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let mut code = Code::new(&[]);
        for (local, want) in [(0, 0), (1, 0), (2, 0xffff)] {
            code.add(&[Local(local), Const(want), IfTwo(self::If::Ne, label(0))]);
        }
        code.add(&[Local(3), self.inet(), ReturnValue]).mark(0);
        code.add(&[Const(16), self.refer(Ref::NewArray("[B".into())), SetLocal(4)]);
        for i in 0..16 {
            code.add(&[Local(4), Const(i), Local(i as u16 / 4), Const(24 - i % 4 * 8), Do(Ty::Int, self::Do::Shr)]);
            code.add(&[PutElement(Element::Byte)]);
        }
        code.add(&[self.refer(Ref::New(INET6.into())), Dup(1, 0), self.refer(call(SPECIAL, INET6, "<init>()V"))]);
        code.add(&[SetLocal(5), Local(5), self.get(INET6, "holder6", &format!("L{HOLDER6};"))]);
        code.add(&[Local(4), self.put(HOLDER6, "ipaddress", "[B"), Local(5), ReturnValue]);
        let code = code.end();
        Call(self.made(name, 4, 6, code))
    }

    /// Whether the JDK speaks IPv6: a property that it reads when it begins with the network may forbid that.
    fn speaks_ipv6(&mut self) -> Ins {
        let name = "whether IPv6 is spoken";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let which = self.field_of(0xb2, INET, "impl", "Ljava/net/InetAddressImpl;");
        let is_six = self.refer(Ref::InstanceOf(IMPLEMENTATION.into()));
        let code = if self.ipv6 { vec![which, is_six, ReturnValue] } else { vec![Const(0), ReturnValue] };
        Call(self.made(name, 0, 0, code))
    }

    /// The number that the FileDescriptor in this local has.
    fn fd(&mut self, local: u16) -> [Ins; 2] {
        [Local(local), self.get(DESCRIPTOR, "fd", "I")]
    }

    /// Throws the exception that `java.net` has for the error, with its words.
    pub(super) fn throw_net(&mut self) -> u32 {
        self.throw_net_with("")
    }

    /// Windows's tells which of the system's calls it was.
    fn throw_net_for(&mut self, what: &str) -> u32 {
        self.throw_net_with(&if self.system.is_windows() { format!(": {what}") } else { String::new() })
    }

    fn throw_net_with(&mut self, after: &str) -> u32 {
        let name = format!("throw what java.net has for an error{after}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let mut code = Code::new(&[]);
        // On Windows the last of the three isn't one of them.
        let n = if self.system.is_windows() { 2 } else { 3 };
        let classes = [
            ("java/net/ConnectException", &["ECONNREFUSED", "ETIMEDOUT", "ENOTCONN"][..n]),
            ("java/net/NoRouteToHostException", &["EHOSTUNREACH"]),
            ("java/net/BindException", &["EADDRINUSE", "EADDRNOTAVAIL", "EACCES"][..n]),
        ];
        for (i, (class, errors)) in (0..).zip(classes) {
            for e in errors {
                code.add(&[Local(0), Const(-number_of(e)), IfTwo(self::If::Eq, label(i))]);
            }
            let (on, thrower) = (10 + i, self.throw_words(class, after, true));
            code.add(&[Goto(label(on))]).mark(i).add(&[Local(0), Call(thrower)]).mark(on);
        }
        let other = self.throw_words("java/net/SocketException", after, true);
        let code = code.add(&[Local(0), Call(other)]).end();
        self.made(&name, 1, 1, code)
    }

    /// Of what a call answered: the same, or the JDK's word for "nothing now" or "a signal came", or it throws. Of
    /// reading, nought is the end.
    pub(super) fn outcome(&mut self, thrower: u32, reads: bool) -> Ins {
        let name = format!("the status of an answer, {thrower} {reads}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Call(*m);
        }
        let mut code = Code::new(&[Local(0), If(self::If::Lt, label(0))]);
        if reads {
            code.add(&[Local(0), If(self::If::Ne, label(1)), Const(-1), ReturnValue]).mark(1);
        }
        code.add(&[Local(0), ReturnValue]).mark(0);
        for (i, (error, status)) in (2..).zip([("EAGAIN", UNAVAILABLE), ("EINTR", INTERRUPTED)]) {
            code.add(&[Local(0), Const(-number_of(error)), IfTwo(self::If::Ne, label(i))]);
            code.add(&[Const(status), ReturnValue]).mark(i);
        }
        let code = code.add(&[Local(0), Call(thrower)]).end();
        Call(self.made(&name, 1, 1, code))
    }

    /// An Inet4Address of the number on top.
    fn inet(&mut self) -> Ins {
        let name = "an address of a number";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let init = self.refer(call(SPECIAL, INET4, "<init>()V"));
        let holder = self.get(INET, "holder", &format!("L{HOLDER};"));
        let make = [self.refer(Ref::New(INET4.into())), Dup(1, 0), init, SetLocal(1)];
        let code = [&make[..], &[Local(1), holder, Local(0), self.put(HOLDER, "address", "I"), Local(1), ReturnValue]];
        Call(self.made(name, 1, 2, code.concat()))
    }

    /// The number of the address in this local.
    fn ip(&mut self, local: u16) -> [Ins; 3] {
        [Local(local), self.get(INET, "holder", &format!("L{HOLDER};")), self.get(HOLDER, "address", "I")]
    }

    /// The machine is one without IPv6: an address of that in this local isn't for its sockets.
    fn only_ipv4(&mut self, local: u16) -> [Ins; 2] {
        let name = "that an address is one of IPv4";
        let checks = self.method_names.get(name).copied().unwrap_or_else(|| {
            let throw = self.thrower("java/net/SocketException", Some(self.version.no_ipv6.into()));
            let (holder, family) = (self.get(INET, "holder", &format!("L{HOLDER};")), self.get(HOLDER, "family", "I"));
            let mut code =
                Code::new(&[Local(0), holder, family, self.of_ipv6(), IfTwo(self::If::Ne, label(0)), Call(throw)]);
            self.made(name, 1, 1, code.mark(0).add(&[Return]).end())
        });
        [Local(local), Call(checks)]
    }

    fn net(&mut self, method: &str) -> Option<Vec<Ins>> {
        let (name, _) = method.split_once('(')?;
        let is_windows = self.system.is_windows();
        let net = self.throw_net_for(match name {
            "socket0" => "socket",
            "bind0" => "bind",
            "connect0" => "connect",
            "localPort" | "localInetAddress" => "getsockname",
            "remotePort" | "remoteInetAddress" => "getpeername",
            "getIntOption0" => "getsockopt",
            "setIntOption0" => "setsocketopt",
            "poll" | "pollConnect" => "select",
            "available" => "ioctlsocket",
            _ => name,
        });
        let fd = self.fd(0);
        let mut code = Code::new(&[]);
        let is = |n: i64| Some(vec![Const(n), ReturnValue]);
        // The JDK's list of what it may do on this system.
        match name {
            "isIPv6Available0" => return Some(vec![self.speaks_ipv6(), ReturnValue]),
            "shouldSetBothIPv4AndIPv6Options0" => return is(!self.system.is_mac() as i64),
            "canUseIPv6OptionsWithIPv4LocalAddress0" => return is(!is_windows as i64),
            "canJoin6WithIPv4Group0" => return is(self.system.is_mac() as i64),
            "isReusePortAvailable0" if is_windows => return is(0),
            "isExclusiveBindAvailable" | "shouldShutdownWriteBeforeClose0" if is_windows => return is(1),
            "pollinValue" if is_windows => return is(READS),
            "polloutValue" | "pollconnValue" if is_windows => return is(WRITES),
            "pollerrValue" if is_windows => return is(1),
            "pollhupValue" if is_windows => return is(2),
            "pollnvalValue" if is_windows => return is(4),
            "shouldShutdownWriteBeforeClose0" => return is(0),
            "isReusePortAvailable0" | "canIPv6SocketJoinIPv4Group0" => return is(1),
            "isExclusiveBindAvailable" => return is(-1),
            "pollinValue" => return is(events::IN as i64),
            "polloutValue" | "pollconnValue" => return is(events::OUT as i64),
            "pollerrValue" => return is(events::ERROR as i64),
            "pollhupValue" => return is(events::GONE as i64),
            "pollnvalValue" => return is(events::NO_NUMBER as i64),
            _ => {}
        }
        let option = |of: u32| [Const((of >> 16) as i64), Const((of & 0xffff) as i64)];
        Some(match name {
            "socket0" => {
                if self.ipv6 {
                    code.add(&[Local(0), If(self::If::Eq, label(3)), Local(1), If(self::If::Eq, label(4))]);
                    code.add(&[Sys(Sys::Make(What::StreamOfSix)), Goto(label(1))]).mark(4);
                    code.add(&[Sys(Sys::Make(What::DatagramOfSix)), Goto(label(1))]).mark(3);
                }
                code.add(&[Local(1), If(self::If::Eq, label(0)), Sys(Sys::Make(What::Stream)), Goto(label(1))]);
                code.mark(0).add(&[Sys(Sys::Make(What::Datagram))]).mark(1).or(net, &[]).add(&[SetLocal(4)]);
                if !is_windows {
                    code.add(&[Local(2), If(self::If::Eq, label(2)), Local(4)]).add(&option(options::REUSE));
                    code.add(&[Const(1), Sys(Sys::SetOption)]).or(net, &[]).add(&[Pop(1)]);
                }
                code.mark(2).add(&[Local(4), ReturnValue]).end()
            }
            "bind0" => {
                code.add(&fd);
                self.address(&mut code, 3, 1, 5);
                code.add(&[Local(4), Sys(Sys::Bind)]).or(net, &[]);
                code.add(&[Pop(1), Return]).end()
            }
            "listen" => code.add(&fd).add(&[Local(1), Sys(Sys::Listen)]).or(net, &[]).add(&[Pop(1), Return]).end(),
            "connect0" => {
                code.add(&self.fd(1));
                self.address(&mut code, 2, 0, 6);
                self.connects(net, code.add(&[Local(3), Sys(Sys::Connect)]))
            }
            "accept" => {
                // One that was called off before it was taken doesn't count.
                let mut code = self.accepts(&fd, "ECONNABORTED");
                let make = self.refer(Ref::New("java/net/InetSocketAddress".into()));
                let init = self.refer(call(SPECIAL, "java/net/InetSocketAddress", "<init>(Ljava/net/InetAddress;I)V"));
                code.add(&[self.inet_of(), SetLocal(4), SetLocal(5), Local(2), Const(0), make, Dup(1, 0), Local(4)]);
                code.add(&[Local(5), init, PutElement(Element::Reference), Const(1), ReturnValue]).end()
            }
            "shutdown" => {
                // Who isn't connected any more has nothing to shut.
                code.add(&fd).add(&[Local(1), Sys(Sys::Shutdown), SetLocal(2), Local(2)]);
                code.add(&[Const(-number_of("ENOTCONN")), IfTwo(self::If::Eq, label(0)), Local(2)]).or(net, &[]);
                code.add(&[Pop(1)]).mark(0).add(&[Return]).end()
            }
            "localPort" | "remotePort" => {
                let name = Sys::Name { other: name == "remotePort" };
                code.add(&fd).add(&[Sys(name)]).or(net, &[]).add(&[Pop(5), ReturnValue]).end()
            }
            "localInetAddress" | "remoteInetAddress" => {
                let name = Sys::Name { other: name == "remoteInetAddress" };
                code.add(&fd).add(&[Sys(name)]).or(net, &[]).add(&[Pop(1), self.inet_of(), ReturnValue]).end()
            }
            "getIntOption0" => {
                let bad = if is_windows { net } else { self.throw_io("java/net/SocketException") };
                code.add(&fd).add(&[Local(2), Local(3), Sys(Sys::Option)]).or(bad, &[]).add(&[Pop(1), SetLocal(4)]);
                // The kernel counts twice what was asked for, and the JDK halves that again.
                code.add(&[Local(1), If(self::If::Eq, label(1)), Local(2), Const(1), IfTwo(self::If::Ne, label(1))]);
                code.add(&[Local(3), Const((options::SENDS & 0xffff) as i64), IfTwo(self::If::Eq, label(0))]);
                code.add(&[Local(3), Const((options::RECEIVES & 0xffff) as i64), IfTwo(self::If::Ne, label(1))]);
                code.mark(0).add(&[Local(4), Const(2), Do(Ty::Int, self::Do::Div), ReturnValue]);
                code.mark(1).add(&[Local(4), ReturnValue]).end()
            }
            "setIntOption0" => {
                let bad = if is_windows { net } else { self.throw_io("java/net/SocketException") };
                code.add(&fd).add(&[Local(2), Local(3), Local(4), Sys(Sys::SetOption)]).or(bad, &[]);
                code.add(&[Pop(1), Return]).end()
            }
            // It asks with `select`: whether reading or writing would wait. An error is one more thing there, of a
            // connection that didn't come about.
            "poll" if is_windows => {
                let (and, or) = (Do(Ty::Int, self::Do::And), Do(Ty::Int, self::Do::Or));
                let has =
                    |local: u16, bits: i64, to: u32| [Local(local), Const(bits), and, If(self::If::Eq, label(to))];
                let over = (events::ERROR | events::GONE) as i64;
                code.add(&[Const(0), SetLocal(4), Const(0), SetLocal(6)]);
                code.add(&has(1, READS, 0)).add(&[Const(events::IN as i64), SetLocal(4)]).mark(0);
                code.add(&has(1, WRITES, 1)).add(&[Local(4), Const(events::OUT as i64), or, SetLocal(4)]).mark(1);
                code.add(&fd).add(&[Local(4), Local(2), Until(self::Until::Poll), Sys(Sys::Poll)]).or(net, &[]);
                code.add(&[SetLocal(5)]).add(&has(5, events::IN as i64 | over, 2)).add(&has(1, READS, 2));
                code.add(&[Const(READS), SetLocal(6)]).mark(2);
                code.add(&has(5, events::OUT as i64 | over, 3)).add(&has(1, WRITES, 3));
                code.add(&[Local(6), Const(WRITES), or, SetLocal(6)]).mark(3);
                code.add(&has(5, events::ERROR as i64, 4)).add(&[Local(6), Const(1), or, SetLocal(6)]).mark(4);
                code.add(&[Local(6), ReturnValue]).end()
            }
            "poll" => {
                code.add(&fd).add(&[Local(1), Local(2), Until(self::Until::Poll), Sys(Sys::Poll)]);
                code.add(&[SetLocal(4), Local(4), Const(-number_of("EINTR")), IfTwo(self::If::Eq, label(0))]);
                code.add(&[Local(4)]).or(net, &[]).add(&[ReturnValue]).mark(0).add(&[Const(0), ReturnValue]).end()
            }
            "pollConnect" => {
                let io = self.throw_io(IO_EXCEPTION);
                code.add(&fd).add(&[Const(events::OUT as i64), Local(1), Until(self::Until::Poll), Sys(Sys::Poll)]);
                code.add(&[SetLocal(3), Local(3), If(self::If::Eq, label(0))]);
                code.add(&[Local(3), Const(-number_of("EINTR")), IfTwo(self::If::Eq, label(0)), Local(3)]);
                code.or(io, &[]).add(&[Pop(1)]).add(&fd).add(&option(options::ERROR)).add(&[Sys(Sys::Option)]);
                code.or(net, &[]).add(&[Pop(1), SetLocal(4), Local(4), If(self::If::Eq, label(1))]);
                // JDK 17 says no more than the error.
                let is_plain = !is_windows && self.version.tells_only_the_systems_error;
                let failed = match is_plain {
                    true => net,
                    false => self.throw_net_with(if is_windows { ": getsockopt" } else { " (connect failed)" }),
                };
                code.add(&[Const(0), Local(4), Do(Ty::Int, self::Do::Sub), Call(failed)]).mark(1);
                if is_windows || is_plain {
                    return Some(code.add(&[Const(1), ReturnValue]).mark(0).add(&[Const(0), ReturnValue]).end());
                }
                code.add(&[
                    Local(3),
                    Const(events::GONE as i64),
                    Do(Ty::Int, self::Do::And),
                    If(self::If::Eq, label(2)),
                ]);
                let closed = self.throw_net_with(" (peer closed connection after accepting)");
                code.add(&[Const(-number_of("ENOTCONN")), Call(closed)]).mark(2).add(&[Const(1), ReturnValue]);
                code.mark(0).add(&[Const(0), ReturnValue]).end()
            }
            "available" => code.add(&fd).add(&[Sys(Sys::Left)]).or(net, &[]).add(&[ReturnValue]).end(),
            "sendOOB" => {
                let io = self.throw_io(IO_EXCEPTION);
                let status = self.outcome(io, false);
                code.add(&fd).add(&[Local(1), Sys(Sys::WriteUrgent), status, ReturnValue]).end()
            }
            // On Windows such a byte is told to nobody, so there is none to throw away.
            "discardOOB" => vec![Const(0), ReturnValue],
            "joinOrDrop4" | "blockOrUnblock4" => {
                use crate::guest::calls::Change::{Block, Join, Leave, Unblock};
                let (yes, no) = if name == "joinOrDrop4" { (Join, Leave) } else { (Block, Unblock) };
                code.add(&self.fd(1)).add(&[Local(2), Local(3), Local(4)]);
                code.add(&[Local(0), If(self::If::Eq, label(0)), Sys(Sys::Group(yes)), Goto(label(1))]);
                code.mark(0)
                    .add(&[Sys(Sys::Group(no))])
                    .mark(1)
                    .or(net, &[])
                    .add(&[Pop(1), Const(0), ReturnValue])
                    .end()
            }
            // The interface is a number, and here it is known by its address. Of IPv6 there are no groups yet, but macOS has
            // sockets of IPv6 join those of IPv4 this way.
            "joinOrDrop6" if self.system.is_mac() => {
                use crate::guest::calls::Change::{Join, Leave};
                let (by_index, stop) = (self.by_index(), self.refuse("groups of IPv6".into()));
                code.add(&number_of_bytes(2, 8)).add(&[Const(0xffff), IfTwo(self::If::Eq, label(0)), stop]).mark(0);
                code.add(&self.fd(1)).add(&number_of_bytes(2, 12)).add(&[Local(3), by_index]);
                code.add(&[Local(4), If(self::If::Eq, label(4))]).add(&number_of_bytes(4, 12)).add(&[Goto(label(5))]);
                code.mark(4).add(&[Const(0)]).mark(5);
                code.add(&[Local(0), If(self::If::Eq, label(6)), Sys(Sys::Group(Join)), Goto(label(7))]).mark(6);
                code.add(&[Sys(Sys::Group(Leave))]).mark(7).or(net, &[]);
                code.add(&[Pop(1), Const(0), ReturnValue]).end()
            }
            "joinOrDrop6" | "blockOrUnblock6" if self.system == System::Linux => {
                let fd = self.fd(1);
                self.joins_six(name, fd, net)
            }
            "setInterface6" => {
                let by_index = self.by_index();
                code.add(&fd).add(&option(options::GROUPS_BY)).add(&[Local(1), by_index, Sys(Sys::SetOption)]);
                code.or(net, &[]).add(&[Pop(1), Return]).end()
            }
            "getInterface6" => {
                code.add(&fd).add(&option(options::GROUPS_BY)).add(&[Sys(Sys::Option)]).or(net, &[]);
                code.add(&[Pop(1), SetLocal(1), Local(1), If(self::If::Ne, label(0)), Const(0), ReturnValue]).mark(0);
                code.add(&[Local(1), Const(LOOPBACK), IfTwo(self::If::Ne, label(1)), Const(1), ReturnValue]).mark(1);
                code.add(&[Const(2), ReturnValue]).end()
            }
            "setInterface4" => {
                code.add(&fd).add(&option(options::GROUPS_BY)).add(&[Local(1), Sys(Sys::SetOption)]).or(net, &[]);
                code.add(&[Pop(1), Return]).end()
            }
            "getInterface4" => {
                code.add(&fd).add(&option(options::GROUPS_BY)).add(&[Sys(Sys::Option)]).or(net, &[]);
                code.add(&[Pop(1), ReturnValue]).end()
            }
            _ => return None,
        })
    }

    /// What `connect` answered: 1, or not yet, or a signal came.
    fn connects(&mut self, net: u32, code: &mut Code) -> Vec<Ins> {
        code.add(&[SetLocal(5), Local(5), If(self::If::Ge, label(0))]);
        for (i, (error, status)) in (1..).zip([("EINPROGRESS", UNAVAILABLE), ("EINTR", INTERRUPTED)]) {
            code.add(&[Local(5), Const(-number_of(error)), IfTwo(self::If::Ne, label(i))]);
            code.add(&[Const(status), ReturnValue]).mark(i);
        }
        code.add(&[Local(5), Call(net)]).mark(0).add(&[Const(1), ReturnValue]).end()
    }

    /// Takes a connection from the listener, and puts its number into the FileDescriptor in local 1. Leaves port and
    /// address. This error means that it is to try again.
    fn accepts(&mut self, fd: &[Ins], again: &str) -> Code {
        let io = self.throw_io(IO_EXCEPTION);
        let status = self.outcome(io, false);
        let mut code = Code::new(&[]);
        code.mark(1).add(fd).add(&[Sys(Sys::Accept), SetLocal(3), Local(3), If(self::If::Ge, label(0))]);
        code.add(&[Local(3), Const(-number_of(again)), IfTwo(self::If::Eq, label(1)), Local(3), status, ReturnValue]);
        code.mark(0).add(&[Local(1), Local(3), self.put(DESCRIPTOR, "fd", "I")]);
        code
    }

    fn io_util(&mut self, method: &str) -> Option<Vec<Ins>> {
        let io = self.throw_io(IO_EXCEPTION);
        let net = if self.system.is_windows() { self.throw_net_for("ioctlsocket") } else { io };
        let mut code = Code::new(&[]);
        Some(match method {
            "configureBlocking(IZ)V" => {
                code.add(&[Local(0), Local(1), Sys(Sys::Waits)]).or(net, &[]).add(&[Pop(1), Return]).end()
            }
            "configureBlocking(Ljava/io/FileDescriptor;Z)V" => {
                code.add(&self.fd(0)).add(&[Local(1), Sys(Sys::Waits)]).or(net, &[]).add(&[Pop(1), Return]).end()
            }
            // The one that reads above, the one that writes below.
            "makePipe(Z)J" => {
                code.add(&[Sys(Sys::Make(What::Pipe))]).or(io, &[]).add(&[SetLocal(1), SetLocal(2)]);
                code.add(&[Local(0), If(self::If::Ne, label(0))]);
                for n in [1, 2] {
                    code.add(&[Local(n), Const(0), Sys(Sys::Waits)]).or(io, &[]).add(&[Pop(1)]);
                }
                code.mark(0).add(&[Local(1), Const(0), Const(32), Do(Ty::Long, self::Do::Shl), Local(2), Const(0)]);
                code.add(&[Do(Ty::Long, self::Do::Or), ReturnWide]).end()
            }
            "write1(IB)I" => {
                let status = self.outcome(io, false);
                code.add(&[Local(0), Local(1), Sys(Sys::WriteOne), status, ReturnValue]).end()
            }
            // Reads until there is less than it asked for.
            "drain(I)Z" => {
                code.add(&[Const(16), Allocate, SetLocal(1), Const(0), SetLocal(3)]).mark(0);
                code.add(&[Local(0), Const(0), Local(1), Const(16), Sys(Sys::Read { at: false }), SetLocal(2)]);
                code.add(&[Local(3), Local(2), Do(Ty::Int, self::Do::Add), SetLocal(3)]);
                code.add(&[Local(2), Const(16), IfTwo(self::If::Eq, label(0)), Local(1), Free]);
                code.add(&[Local(2), Const(-number_of("EAGAIN")), IfTwo(self::If::Eq, label(1)), Local(2)]);
                code.or(io, &[]).add(&[Pop(1)]).mark(1).add(&[Local(3), If(self::If::Gt, label(2))]);
                code.add(&[Const(0), ReturnValue]).mark(2).add(&[Const(1), ReturnValue]).end()
            }
            "drain1(I)I" => {
                let status = self.outcome(io, false);
                code.add(&[Local(0), Sys(Sys::ReadOne), SetLocal(1), Local(1), If(self::If::Ge, label(0)), Local(1)]);
                code.add(&[status, SetLocal(1), Local(1), Const(UNAVAILABLE), IfTwo(self::If::Eq, label(1))]);
                code.add(&[Local(1), ReturnValue]).mark(1).add(&[Const(0), ReturnValue]);
                code.mark(0).add(&[If(self::If::Lt, label(1)), Const(1), ReturnValue]).end()
            }
            "fdLimit()I" => vec![MostOpen, ReturnValue],
            _ => return None,
        })
    }

    /// Reading and writing of sockets and pipes: a number, an address and how many bytes; or a list of places and how
    /// many of them.
    fn moves(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let io = self.throw_io(IO_EXCEPTION);
        let is_stream = class.ends_with("SocketDispatcher");
        let (name, _) = method.split_once('(')?;
        let is_windows = self.system.is_windows();
        if let ("write0", true, true) = (name, is_stream, is_windows) {
            return Some(self.writes_pieces());
        }
        let mut code = Code::new(&self.fd(0));
        if let ("read0", true, true) = (name, is_stream, is_windows) {
            code.add(&[Local(3), Const(MOST), IfTwo(self::If::Le, label(9)), Const(MOST), SetLocal(3)]).mark(9);
        }
        let reads = name.starts_with("read");
        match name {
            "read0" => code.add(&[Const(0), Local(1), Local(3), Sys(Sys::Read { at: false })]),
            "write0" => code.add(&[Const(0), Local(1), Local(3), Sys(Sys::Write { at: false })]),
            "readv0" => code.add(&[Local(1), Local(3), Sys(Sys::ReadParts)]),
            "writev0" => code.add(&[Local(1), Local(3), Sys(Sys::WriteParts)]),
            "close0" => {
                // It answers if it isn't over yet.
                let mut code = Code::new(&[Local(0), Sys(Sys::Close)]);
                code.or(io, &[]).add(&[SetLocal(1), Local(1), If(self::If::Eq, label(0))]);
                code.add(&[Local(1), Local(1), Sys(Sys::LingersUntil), Sys(Sys::Lingers), Pop(1)]);
                return Some(code.mark(0).add(&[Return]).end());
            }
            "dup0" => {
                code.add(&self.fd(1)).add(&[Sys(Sys::Same)]).or(io, &[]).add(&[Pop(1), Return]);
                return Some(code.end());
            }
            _ => return None,
        };
        code.add(&[SetLocal(4), Local(4), If(self::If::Ge, label(0))]);
        let (errors, thrower) = match is_stream {
            true if reads && is_windows => {
                let reset = Some("Connection reset".into());
                (&["ECONNRESET"][..], self.thrower("sun/net/ConnectionResetException", reset))
            }
            true if reads => {
                let reset = Some("Connection reset".into());
                (&["ECONNRESET", "EPIPE"][..], self.thrower("sun/net/ConnectionResetException", reset))
            }
            true => (&[][..], 0),
            false if is_windows => (&["ECONNRESET"][..], self.thrower(UNREACHABLE, None)),
            false => (&["ECONNREFUSED"][..], self.thrower(UNREACHABLE, None)),
        };
        for (i, e) in (1..).zip(errors) {
            code.add(&[Local(4), Const(-number_of(e)), IfTwo(self::If::Ne, label(i)), Call(thrower)]).mark(i);
        }
        let status = self.outcome(io, reads);
        code.mark(0).add(&[Local(4), status]);
        code.add(if name.ends_with("v0") { &[Const(0), ReturnWide] } else { &[ReturnValue] }).end().into()
    }

    /// Windows is given one piece after another, until one doesn't go whole. What went counts, whatever came then.
    fn writes_pieces(&mut self) -> Vec<Ins> {
        let io = self.throw_io(IO_EXCEPTION);
        let status = self.outcome(io, false);
        let by_peer = self.thrower(IO_EXCEPTION, Some("Connection reset by peer".into()));
        let add = |of: Ty| Do(of, self::Do::Add);
        let mut code = Code::new(&[Const(0), SetLocal(4)]);
        code.mark(0).add(&[Local(3), Local(4), Do(Ty::Int, self::Do::Sub), SetLocal(5)]);
        code.add(&[Local(5), Const(MOST), IfTwo(self::If::Le, label(1)), Const(MOST), SetLocal(5)]).mark(1);
        code.add(&self.fd(0)).add(&[Const(0), Local(1), Local(5), Sys(Sys::Write { at: false }), SetLocal(6)]);
        code.add(&[Local(6), If(self::If::Ge, label(2)), Local(4), If(self::If::Gt, label(3))]);
        code.add(&[Local(6), Const(-number_of("ECONNRESET")), IfTwo(self::If::Ne, label(4)), Call(by_peer)]).mark(4);
        code.add(&[Local(6), status, ReturnValue]).mark(2);
        code.add(&[Local(4), Local(6), add(Ty::Int), SetLocal(4)]);
        code.add(&[Local(1), Const(0), Local(6), Const(0), add(Ty::Long), Pop(1), SetLocal(1)]);
        code.add(&[Local(4), Local(3), IfTwo(self::If::Ge, label(3)), Local(6), Const(MOST)]);
        code.add(&[IfTwo(self::If::Eq, label(0))]).mark(3).add(&[Local(4), ReturnValue]).end()
    }

    fn datagrams(&mut self, method: &str) -> Option<Vec<Ins>> {
        let net = self.throw_net_for(match method.split_once('(')?.0 {
            "disconnect0" => "connect",
            "receive0" => "recvfrom",
            _ => "sendto",
        });
        let status = self.outcome(net, false);
        let unreachable = self.thrower(UNREACHABLE, None);
        let refused = if self.system.is_windows() { "ECONNRESET" } else { "ECONNREFUSED" };
        let refused = Const(-number_of(refused));
        let fd = self.fd(0);
        let mut code = Code::new(&[]);
        Some(match method {
            "disconnect0(Ljava/io/FileDescriptor;Z)V" => {
                code.add(&fd).add(&[Sys(Sys::Disconnect)]).or(net, &[]).add(&[Pop(1), Return]).end()
            }
            // Number, bytes, how many, where the sender's address goes, and whether it speaks with one alone.
            "receive0(Ljava/io/FileDescriptor;JIJZ)I" => {
                code.add(&[Local(3), Const(65536), IfTwo(self::If::Le, label(0)), Const(65536), SetLocal(3)]).mark(0);
                code.add(&fd).add(&[Local(1), Local(3), Sys(Sys::Receive), SetLocal(7)]);
                code.add(&[Local(7), If(self::If::Lt, label(1)), SetLocal(8)]);
                code.add(&[Const(0), Local(4), Local(8), PutAt(Element::Wide, Order::Plain)]);
                if self.ipv6 {
                    let further =
                        |n| [Const(0), Local(4), Const(0), Const(n), Const(0), Do(Ty::Long, self::Do::Add), Pop(1)];
                    for at in [8, 16] {
                        code.add(&[SetLocal(8)]).add(&further(at)).add(&[Local(8), PutAt(Element::Wide, Order::Plain)]);
                    }
                    // Of which interface it is.
                    code.add(&further(24)).add(&[Const(0), PutAt(Element::Int, Order::Plain)]);
                }
                code.add(&[Local(7), ReturnValue]);
                // Of somebody that isn't there: only who speaks with one alone is told.
                code.mark(1).add(&[Local(7), refused, IfTwo(self::If::Ne, label(2)), Local(6)]);
                code.add(&[If(self::If::Eq, label(0)), Call(unreachable)]).mark(2);
                code.add(&[Local(7), status, ReturnValue]).end()
            }
            "send0(Ljava/io/FileDescriptor;JIJI)I" => {
                code.mark(1);
                if !self.system.is_windows() {
                    code.add(&[Local(3), Const(LONGEST as i64 + 29), IfTwo(self::If::Le, label(0))]);
                    code.add(&[Const(LONGEST as i64 + 29), SetLocal(3)]).mark(0);
                }
                code.add(&fd).add(&[Local(1), Local(3), Local(4), Sys(Sys::Send), SetLocal(7)]);
                code.add(&[Local(7), refused, IfTwo(self::If::Ne, label(2)), Local(4), Const(0)]);
                code.add(&[IfTwo(self::If::Ne, label(1)), Call(unreachable)]).mark(2);
                code.add(&[Local(7), status, ReturnValue]).end()
            }
            _ => return None,
        })
    }

    fn path_sockets(&mut self, method: &str) -> Option<Vec<Ins>> {
        let net = self.throw_net_for(match method.split_once('(')?.0 {
            "socket0" => "WSASocketW",
            "localAddress0" => "getsockname",
            "bind0" => "bind",
            _ => "connect",
        });
        let fd = self.fd(0);
        let mut code = Code::new(&[]);
        let name = method.split_once('(')?.0;
        if matches!(name, "bind0" | "connect0") {
            // The room for a path in an address, less two.
            let most = if self.system.is_mac() { 102 } else { 106 };
            let long = Call(self.thrower("java/net/SocketException", Some("Unix domain path too long".into())));
            code.add(&[Local(1), Length, Const(most), IfTwo(self::If::Le, label(9)), long]).mark(9);
        }
        Some(match name {
            "init" => vec![Const(1), ReturnValue],
            "socket0" => code.add(&[Sys(Sys::Make(What::Path))]).or(net, &[]).add(&[ReturnValue]).end(),
            "bind0" => code.add(&fd).add(&[Local(1), Sys(Sys::BindPath)]).or(net, &[]).add(&[Pop(1), Return]).end(),
            "connect0" => self.connects(net, code.add(&fd).add(&[Local(1), Sys(Sys::ConnectPath)])),
            // Here there is no such error, so none means that it is to try again.
            "accept0" => {
                let mut code = self.accepts(&fd, "ENXIO");
                code.add(&[Pop(5), Local(2), Const(0), Local(3), Sys(Sys::PathName { other: true })]).or(net, &[]);
                code.add(&[Pop(1), PutElement(Element::Reference), Const(1), ReturnValue]).end()
            }
            "localAddress0" => {
                code.add(&fd).add(&[Sys(Sys::PathName { other: false })]).or(net, &[]);
                code.add(&[Pop(1), ReturnValue]).end()
            }
            _ => return None,
        })
    }

    /// The same as Linux's by names and most numbers. A handle is a long, 2 is to change and 3 to let go, and to be told
    /// once is the highest bit.
    fn windows_watches(&mut self, method: &str) -> Option<Vec<Ins>> {
        let io = self.throw_io(IO_EXCEPTION);
        let mut code = Code::new(&[]);
        Some(match method {
            "create()J" => code.add(&[Sys(Sys::Make(What::Watch))]).or(io, &[]).add(&[Const(0), ReturnWide]).end(),
            "ctl(JIJI)I" => {
                code.add(&[Local(2), Const(1), IfTwo(self::If::Eq, label(0))]);
                code.add(&[Const(5), Local(2), Do(Ty::Int, self::Do::Sub), SetLocal(2)]).mark(0);
                code.add(&[Local(5), If(self::If::Ge, label(1)), Local(5), Const(i32::MAX as i64)]);
                code.add(&[Do(Ty::Int, self::Do::And), Const(events::ONCE as i64), Do(Ty::Int, self::Do::Or)]);
                code.add(&[SetLocal(5)]).mark(1);
                code.add(&[Local(0), Local(2), Local(3), Local(5), Sys(Sys::Watch), SetLocal(6), Const(0), Local(6)]);
                code.add(&[Do(Ty::Int, self::Do::Sub), ReturnValue]).end()
            }
            "wait(JJII)I" => {
                let status = self.outcome(io, false);
                code.add(&[Local(0), Local(2), Local(4), Local(5), Until(self::Until::Poll), Sys(Sys::Watched)]);
                code.add(&[status, ReturnValue]).end()
            }
            "close(J)V" => code.add(&[Local(0), Sys(Sys::Close)]).or(io, &[]).add(&[Pop(1), Return]).end(),
            _ => return self.watches(method),
        })
    }

    /// Windows's completion ports.
    fn ports(&mut self, method: &str) -> Option<Vec<Ins>> {
        const TOLD: &str = "sun/nio/ch/Iocp$CompletionStatus";
        let io = self.throw_io(IO_EXCEPTION);
        let mut code = Code::new(&[]);
        Some(match method {
            "initIDs()V" => vec![Return],
            // A new one if there is no file or socket to join to one.
            "createIoCompletionPort(JJII)J" => {
                code.add(&[Local(0), Const(-1), IfTwo(self::If::Ne, label(0)), Sys(Sys::Make(What::Port))]).or(io, &[]);
                code.add(&[Const(0), ReturnWide]).mark(0).add(&[Local(2), Local(0), Local(4), Sys(Sys::JoinPort)]);
                code.or(io, &[]).add(&[Pop(1), Local(2), Const(0), ReturnWide]).end()
            }
            "close0(J)V" => code.add(&[Local(0), Sys(Sys::Close)]).or(io, &[]).add(&[Pop(1), Return]).end(),
            "getQueuedCompletionStatus(JLsun/nio/ch/Iocp$CompletionStatus;)V" => {
                code.add(&[Local(0), Sys(Sys::TakeDone)]).or(io, &[]);
                for (n, field) in [(3, "error"), (4, "bytesTransferred"), (5, "completionKey")] {
                    code.add(&[SetLocal(n), Local(2), Local(n), self.put(TOLD, field, "I")]);
                }
                let put = self.put(TOLD, "overlapped", "J");
                code.add(&[SetLocal(6), Local(2), Local(6), Const(0), put, Return]).end()
            }
            "postQueuedCompletionStatus(JI)V" => {
                code.add(&[Local(0), Local(2), Sys(Sys::Post)]).or(io, &[]).add(&[Pop(1), Return]).end()
            }
            "getErrorMessage(I)Ljava/lang/String;" => {
                let own = PORT_ERRORS.iter().map(|e| (e.1, e.2));
                let all: Vec<_> = own.chain(self.system.errors().map(|e| (e.1, e.2))).collect();
                for (i, (number, text)) in (0..).zip(all) {
                    let text = self.refer(Ref::Text(text.into()));
                    code.add(&[Local(0), Const(number), IfTwo(self::If::Ne, label(i)), text, ReturnValue]);
                    code.mark(i);
                }
                code.add(&[Const(0), ReturnValue]).end()
            }
            _ => return None,
        })
    }

    /// What asynchronous channels begin on Windows. They hear of all from the port, also if it's done at once.
    fn begins(&mut self, method: &str) -> Option<Vec<Ins>> {
        let io = self.throw_io(IO_EXCEPTION);
        let mut code = Code::new(&[]);
        Some(match method {
            "initIDs()V" | "updateAcceptContext(JJ)V" | "updateConnectContext(J)V" => vec![Return],
            "closesocket0(J)V" => code.add(&[Local(0), Sys(Sys::Close)]).or(io, &[]).add(&[Pop(1), Return]).end(),
            "shutdown0(JI)V" => {
                code.add(&[Local(0), Local(2), Sys(Sys::Shutdown)]).or(io, &[]).add(&[Pop(1), Return]).end()
            }
            "connect0(JZLjava/net/InetAddress;IJ)I" => {
                code.add(&[Local(0), Local(5)]);
                self.address(&mut code, 3, 2, 7);
                code.add(&[Local(4), Sys(Sys::Begin(Begins::Connect))]).or(io, &[]);
                code.add(&[Pop(1), Const(UNAVAILABLE), ReturnValue]).end()
            }
            // Taken at once: 0.
            "accept0(JJJJ)I" => {
                code.add(&[Local(0), Local(4), Local(2), Const(0), Sys(Sys::Begin(Begins::Accept))]).or(io, &[]);
                code.add(&[If(self::If::Ne, label(0)), Const(UNAVAILABLE), ReturnValue]).mark(0);
                code.add(&[Const(0), ReturnValue]).end()
            }
            // The end, if that side was shut.
            "read0(JIJJ)I" | "write0(JIJJ)I" => {
                let what = if method.starts_with("read") { Begins::Receive } else { Begins::Send };
                code.add(&[Local(0), Local(5), Local(3), Local(2), Sys(Sys::Begin(what)), SetLocal(7), Local(7)]);
                code.add(&[Const(-number_of("ESHUTDOWN")), IfTwo(self::If::Ne, label(0)), Const(-1), ReturnValue]);
                code.mark(0).add(&[Local(7)]).or(io, &[]).add(&[Pop(1), Const(UNAVAILABLE), ReturnValue]).end()
            }
            // Simple: a file is read and written before that call is over, and only what came of it is told later.
            "readFile(JJIJJ)I" | "writeFile(JJIJJ)I" => {
                let reads = method.starts_with("read");
                let what = if reads { Sys::Read { at: true } } else { Sys::Write { at: true } };
                code.add(&[Local(0), Const(0), Local(2), Local(4), Local(5), Sys(what)])
                    .or(io, &[])
                    .add(&[SetLocal(9)]);
                if reads {
                    code.add(&[Local(9), If(self::If::Ne, label(0)), Local(4), If(self::If::Eq, label(0))]);
                    code.add(&[Const(-1), ReturnValue]).mark(0);
                }
                code.add(&[Local(0), Local(7), Local(9), Const(0), Sys(Sys::Begin(Begins::Done))]).or(io, &[]);
                code.add(&[Pop(1), Const(UNAVAILABLE), ReturnValue]).end()
            }
            "lockFile(JJJZJ)I" => {
                code.add(&[Local(0), Local(7), Local(2), Local(4), Local(6), Sys(Sys::Begin(Begins::Lock))])
                    .or(io, &[])
                    .add(&[If(self::If::Eq, label(0)), Const(0), ReturnValue]);
                code.mark(0).add(&[Const(UNAVAILABLE), ReturnValue]).end()
            }
            _ => return None,
        })
    }

    fn watches(&mut self, method: &str) -> Option<Vec<Ins>> {
        let io = self.throw_io(IO_EXCEPTION);
        let (size, number) = event_layout(self.system, &self.architecture);
        let mut code = Code::new(&[]);
        Some(match method {
            "eventSize()I" => vec![Const(size as i64), ReturnValue],
            "eventsOffset()I" => vec![Const(0), ReturnValue],
            "dataOffset()I" => vec![Const(number as i64), ReturnValue],
            "create()I" => code.add(&[Sys(Sys::Make(What::Watch))]).or(io, &[]).add(&[ReturnValue]).end(),
            "eventfd0()I" => code.add(&[Sys(Sys::Make(What::Counter))]).or(io, &[]).add(&[ReturnValue]).end(),
            // It gives the error back.
            "ctl(IIII)I" => {
                code.add(&[Local(0), Local(1), Local(2), Local(3), Sys(Sys::Watch), SetLocal(4), Const(0), Local(4)]);
                code.add(&[Do(Ty::Int, self::Do::Sub), ReturnValue]).end()
            }
            "wait(IJII)I" => {
                let status = self.outcome(io, false);
                code.add(&[Local(0), Local(1), Local(3), Local(4), Until(self::Until::Poll), Sys(Sys::Watched)]);
                code.add(&[status, ReturnValue]).end()
            }
            "set0(I)I" => {
                let status = self.outcome(io, false);
                code.add(&[Const(8), Allocate, SetLocal(1), Const(0), Local(1), Const(1)]);
                code.add(&[PutAt(Element::Wide, Order::Plain), Local(0), Const(0), Local(1), Const(8)]);
                code.add(&[Sys(Sys::Write { at: false }), Local(1), Free, status, ReturnValue]).end()
            }
            _ => return None,
        })
    }

    /// macOS's kqueue. An event is a number, a long; what is waited for, a short; flags, a short; and more that Java
    /// doesn't look at.
    fn queues(&mut self, method: &str) -> Option<Vec<Ins>> {
        let io = self.throw_io(IO_EXCEPTION);
        let mut code = Code::new(&[]);
        Some(match method {
            "keventSize()I" => vec![Const(QUEUED as i64), ReturnValue],
            "identOffset()I" => vec![Const(0), ReturnValue],
            "filterOffset()I" => vec![Const(8), ReturnValue],
            "flagsOffset()I" => vec![Const(10), ReturnValue],
            "create()I" => code.add(&[Sys(Sys::Make(What::Queue))]).or(io, &[]).add(&[ReturnValue]).end(),
            // It gives the error back.
            "register(IIII)I" => {
                code.add(&[Local(0), Local(1), Local(2), Local(3), Sys(Sys::Change), SetLocal(4)]);
                code.add(&self.number_for_java(4)).add(&[ReturnValue]).end()
            }
            "poll(IJIJ)I" => {
                let status = self.outcome(io, false);
                code.add(&[Local(0), Local(1), Local(3), Local(4), Until(self::Until::Poll), Sys(Sys::Queued)]);
                code.add(&[status, ReturnValue]).end()
            }
            _ => return None,
        })
    }

    /// The addresses of a name, as objects that know the name. The number behind it says which: 1, those of IPv4; 2, of IPv6;
    /// 4 and 8, those or these first.
    fn look_up(&mut self) -> Ins {
        let name = "the addresses of a name";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let bytes = self.refer(call(VIRTUAL, "java/lang/String", "getBytes()[B"));
        let words = unknown_words(self.system);
        let unknown = self.unknown_host(words);
        let linux = ("", ": No address associated with hostname");
        let none = self.unknown_host(if self.system == System::Linux { linux } else { words });
        let holder = self.get(INET, "holder", &format!("L{HOLDER};"));
        let array = self.refer(Ref::NewArray("[Ljava/net/InetAddress;".into()));
        let mut code = Code::new(&[Local(0), bytes, Local(1), Sys(Sys::LookUp), SetLocal(2)]);
        code.add(&[Local(2), Const(0), GetElement(Element::Int), If(self::If::Ne, label(0)), Local(0), Call(unknown)]);
        code.mark(0).add(&[Local(2), Length, Const(1), IfTwo(self::If::Ne, label(1)), Local(0), Call(none)]).mark(1);
        code.add(&[Local(2), Length, Const(2), Do(Ty::Int, self::Do::Shr), array, SetLocal(3)]);
        code.add(&[Const(0), SetLocal(4), Const(1), SetLocal(6)]).mark(2);
        code.add(&[Local(4), Local(3), Length, IfTwo(self::If::Ge, label(3))]);
        for _ in 0..4 {
            code.add(&[Local(2), Local(6), GetElement(Element::Int), Inc(6, 1)]);
        }
        code.add(&[self.inet_of(), SetLocal(5)]);
        for field in ["hostName", "originalHostName"] {
            code.add(&[Local(5), holder, Local(0), self.put(HOLDER, field, "Ljava/lang/String;")]);
        }
        code.add(&[Local(3), Local(4), Local(5), PutElement(Element::Reference), Inc(4, 1), Goto(label(2))]);
        let code = code.mark(3).add(&[Local(3), ReturnValue]).end();
        Call(self.made(name, 2, 7, code))
    }

    /// The machine's own address, by its name. Not every computer's name has one: then it is the loopback address.
    fn own_ip(&mut self) -> [Ins; 1] {
        let name = "the machine's own address";
        if let Some(m) = self.method_names.get(name) {
            return [Call(*m)];
        }
        let mut code = Code::new(&[Sys(Sys::Host), Const(1), Sys(Sys::LookUp), SetLocal(0)]);
        code.add(&[Local(0), Length, Const(1), IfTwo(self::If::Ne, label(0)), Const(LOOPBACK), ReturnValue]);
        let code = code.mark(0).add(&[Local(0), Const(4), GetElement(Element::Int), ReturnValue]).end();
        [Call(self.made(name, 0, 1, code))]
    }

    /// The four numbers of its address of IPv6 go behind the first number of an array in this local. That is all there is in it
    /// if its name has none, as on many a computer that has IPv6.
    fn own_six(&self, to: u16) -> [Ins; 4] {
        [Sys(Sys::Host), Const(2), Sys(Sys::LookUp), SetLocal(to)]
    }

    /// Whether, a socket, a group, an interface's number and a sender or none: it joins a group of IPv6 or leaves it, or
    /// hears that sender there or doesn't.
    pub(super) fn joins_six(&mut self, name: &str, fd: [Ins; 2], wrong: u32) -> Vec<Ins> {
        use crate::guest::calls::Change::{Block, Join, Leave, Unblock};
        let (yes, no) = if name == "joinOrDrop6" { (Join, Leave) } else { (Block, Unblock) };
        let by_index = self.by_index();
        let mut code = Code::new(&fd);
        code.add(&numbers_of_bytes(2, true)).add(&[Local(3), by_index, Local(4), If(self::If::Eq, label(0))]);
        code.add(&numbers_of_bytes(4, true)).add(&[Goto(label(1))]).mark(0).add(&[Const(0); 4]).mark(1);
        code.add(&[Local(0), If(self::If::Eq, label(2)), Sys(Sys::GroupOfSix(yes)), Goto(label(3))]).mark(2);
        code.add(&[Sys(Sys::GroupOfSix(no))]).mark(3).or(wrong, &[]).add(&[Pop(1), Const(0), ReturnValue]).end()
    }

    /// The address of the interface whose number is on top, or 0.
    fn by_index(&mut self) -> Ins {
        let name = "the address of an interface";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let mut code = Code::new(&[Local(0), If(self::If::Ne, label(0)), Const(0), ReturnValue]);
        code.mark(0).add(&[Local(0), Const(1), IfTwo(self::If::Ne, label(1)), Const(LOOPBACK), ReturnValue]);
        code.mark(1).add(&self.own_ip()).add(&[ReturnValue]);
        let code = code.end();
        Call(self.made(name, 1, 1, code))
    }

    /// `lo`, or `eth0`: each machine has these two, macOS as `lo0` and `en0`.
    fn interface(&mut self, n: i64) -> Ins {
        let (lo, eth) = self.system.interfaces();
        let (name, short) = (format!("network interface {n}"), if n == 1 { lo } else { eth });
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Call(*m);
        }
        let ip = if n == 1 { vec![Const(LOOPBACK)] } else { self.own_ip().to_vec() };
        let mut code = Code::new(&[self.refer(Ref::New(INTERFACE.into())), Dup(1, 0)]);
        code.add(&[self.refer(call(SPECIAL, INTERFACE, "<init>()V")), SetLocal(0)]);
        code.add(&ip).add(&[SetLocal(1)]);
        let text = self.refer(Ref::Text(short.into()));
        for field in ["name", "displayName"] {
            code.add(&[Local(0), text, self.put(INTERFACE, field, "Ljava/lang/String;")]);
        }
        code.add(&[Local(0), Const(n), self.put(INTERFACE, "index", "I")]);
        code.add(&[self.refer(Ref::New(BINDING.into())), Dup(1, 0)]);
        code.add(&[self.refer(call(SPECIAL, BINDING, "<init>()V")), SetLocal(2)]);
        code.add(&[Local(1), self.inet(), SetLocal(3)]);
        code.add(&[Local(2), Local(3), self.put(BINDING, "address", "Ljava/net/InetAddress;")]);
        code.add(&[Local(2), Const(if n == 1 { 8 } else { 24 }), self.put(BINDING, "maskLength", "S")]);
        if n != 1 {
            code.add(&[Local(2), Local(1), Const(255), Do(Ty::Int, self::Do::Or), self.inet()]);
            code.add(&[self.put(BINDING, "broadcast", "Ljava/net/Inet4Address;")]);
        }
        for (field, of, count) in [("addrs", INET, 1), ("bindings", BINDING, 1), ("childs", INTERFACE, 0)] {
            let of = format!("[L{of};");
            code.add(&[Local(0), Const(count), self.refer(Ref::NewArray(of.clone()))]);
            if count > 0 {
                let what = Local(if field == "addrs" { 3 } else { 2 });
                code.add(&[Dup(1, 0), Const(0), what, PutElement(Element::Reference)]);
            }
            code.add(&[self.put(INTERFACE, field, &of)]);
        }
        let code = code.add(&[Local(0), ReturnValue]).end();
        Call(self.made(&name, 0, 4, code))
    }

    /// One of them with its address of IPv6 before the other, if there is IPv6. Windows doesn't say there of which interface it
    /// is.
    fn interface_of_both(&mut self, n: i64) -> Ins {
        let one = self.interface(n);
        if !self.ipv6 {
            return one;
        }
        let name = format!("network interface {n} with IPv6");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Call(*m);
        }
        let holder = self.get(INET6, "holder6", &format!("L{HOLDER6};"));
        let mut code = Code::new(&[one, SetLocal(0), self.speaks_ipv6(), If(self::If::Ne, label(0))]);
        code.add(&[Local(0), ReturnValue]).mark(0);
        if n == 1 {
            code.add(&[Const(0), Const(0), Const(0), Const(1)]);
        } else {
            code.add(&self.own_six(1)).add(&[Local(1), Length, Const(1), IfTwo(self::If::Ne, label(1))]);
            code.add(&[Local(0), ReturnValue]).mark(1);
            for i in 1..=4 {
                code.add(&[Local(1), Const(i), GetElement(Element::Int)]);
            }
        }
        code.add(&[self.inet_of(), SetLocal(1)]);
        if !self.system.is_windows() {
            let interface = format!("L{INTERFACE};");
            code.add(&[Local(1), holder, SetLocal(2)]);
            code.add(&[Local(2), Const(n), self.put(HOLDER6, "scope_id", "I")]);
            code.add(&[Local(2), Const(1), self.put(HOLDER6, "scope_id_set", "Z")]);
            code.add(&[Local(2), Local(0), self.put(HOLDER6, "scope_ifname", &interface)]);
        }
        code.add(&[self.refer(Ref::New(BINDING.into())), Dup(1, 0)]);
        code.add(&[self.refer(call(SPECIAL, BINDING, "<init>()V")), SetLocal(2)]);
        code.add(&[Local(2), Local(1), self.put(BINDING, "address", "Ljava/net/InetAddress;")]);
        code.add(&[Local(2), Const(if n == 1 { 128 } else { 64 }), self.put(BINDING, "maskLength", "S")]);
        for (field, of, first) in [("addrs", INET, 1), ("bindings", BINDING, 2)] {
            let of = format!("[L{of};");
            code.add(&[Const(2), self.refer(Ref::NewArray(of.clone())), SetLocal(3)]);
            code.add(&[Local(3), Const(0), Local(first), PutElement(Element::Reference), Local(3), Const(1)]);
            code.add(&[Local(0), self.get(INTERFACE, field, &of), Const(0), GetElement(Element::Reference)]);
            code.add(&[PutElement(Element::Reference), Local(0), Local(3), self.put(INTERFACE, field, &of)]);
        }
        let code = code.add(&[Local(0), ReturnValue]).end();
        Call(self.made(&name, 0, 4, code))
    }

    fn interfaces(&mut self, method: &str) -> Option<Vec<Ins>> {
        let (lo, eth) = (self.interface_of_both(1), self.interface_of_both(2));
        let mut code = Code::new(&[]);
        Some(match method.split_once('(')?.0 {
            "init" => vec![Return],
            "getAll" => {
                code.add(&[Const(2), self.refer(Ref::NewArray(format!("[L{INTERFACE};")))]);
                for (i, make) in [(0, eth), (1, lo)] {
                    code.add(&[Dup(1, 0), Const(i), make, PutElement(Element::Reference)]);
                }
                code.add(&[ReturnValue]).end()
            }
            "getByName0" => {
                let names = self.system.interfaces();
                let equals = self.refer(call(VIRTUAL, "java/lang/String", "equals(Ljava/lang/Object;)Z"));
                for (i, name, make) in [(0, names.0, lo), (1, names.1, eth)] {
                    let name = self.refer(Ref::Text(name.into()));
                    code.add(&[Local(0), name, equals, If(self::If::Eq, label(i)), make, ReturnValue]).mark(i);
                }
                code.add(&[Const(0), ReturnValue]).end()
            }
            "getByIndex0" => {
                for (i, make) in [(1, lo), (2, eth)] {
                    code.add(&[Local(0), Const(i), IfTwo(self::If::Ne, label(i as u32)), make, ReturnValue]);
                    code.mark(i as u32);
                }
                code.add(&[Const(0), ReturnValue]).end()
            }
            m @ ("getByInetAddress0" | "boundInetAddress0") => {
                let yes = |make| if m == "boundInetAddress0" { Const(1) } else { make };
                let asked = self.ip(0);
                if self.ipv6 {
                    let is_own = self.refer(call(VIRTUAL, INET, "isLoopbackAddress()Z"));
                    code.add(&self.family(0)).add(&[self.of_ipv6(), IfTwo(self::If::Ne, label(2)), Local(0), is_own]);
                    code.add(&[If(self::If::Eq, label(3)), yes(lo), ReturnValue]).mark(3);
                    let holder = self.get(INET6, "holder6", &format!("L{HOLDER6};"));
                    code.add(&[Local(0), holder, self.get(HOLDER6, "ipaddress", "[B"), SetLocal(1)]);
                    code.add(&self.own_six(2)).add(&[Local(2), Length, Const(1), IfTwo(self::If::Eq, label(1))]);
                    for i in 0..4 {
                        code.add(&number_of_bytes(1, 4 * i)).add(&[Local(2), Const(1 + i), GetElement(Element::Int)]);
                        code.add(&[IfTwo(self::If::Ne, label(1))]);
                    }
                    code.add(&[yes(eth), ReturnValue]).mark(2);
                }
                code.add(&asked).add(&[Const(LOOPBACK), IfTwo(self::If::Ne, label(0)), yes(lo), ReturnValue]).mark(0);
                code.add(&asked).add(&self.own_ip()).add(&[IfTwo(self::If::Ne, label(1)), yes(eth), ReturnValue]);
                code.mark(1).add(&[Const(0), ReturnValue]).end()
            }
            "isUp0" => vec![Const(1), ReturnValue],
            "isP2P0" => vec![Const(0), ReturnValue],
            m @ ("isLoopback0" | "supportsMulticast0" | "getMTU0") => {
                let (of_lo, of_eth) = match m {
                    "isLoopback0" => (1, 0),
                    "supportsMulticast0" => ((self.system != System::Linux) as i64, 1),
                    _ if self.system.is_mac() => (16384, 1500),
                    _ => (65536, 1500),
                };
                code.add(&[Local(1), Const(1), IfTwo(self::If::Ne, label(0)), Const(of_lo), ReturnValue]).mark(0);
                code.add(&[Const(of_eth), ReturnValue]).end()
            }
            // One that a person may give out: 02, and then the machine's address.
            "getMacAddr0" => {
                code.add(&[Local(2), Const(1), IfTwo(self::If::Ne, label(0)), Const(0), ReturnValue]).mark(0);
                code.add(&self.own_ip()).add(&[SetLocal(3), Const(6)]);
                code.add(&[self.refer(Ref::NewArray("[B".into())), SetLocal(4)]);
                code.add(&[Local(4), Const(0), Const(2), PutElement(Element::Byte)]);
                for i in 0..4 {
                    code.add(&[Local(4), Const(2 + i), Local(3), Const(24 - 8 * i), Do(Ty::Int, self::Do::Shr)]);
                    code.add(&[PutElement(Element::Byte)]);
                }
                code.add(&[Local(4), ReturnValue]).end()
            }
            _ => return None,
        })
    }

    /// Those of `jdk.net`: a number in local 0, and what it is to be.
    fn more_options(&mut self, method: &str) -> Option<Vec<Ins>> {
        let bad = self.throw_io("java/net/SocketException");
        let (name, _) = method.split_once('(')?;
        let mut code = Code::new(&[Local(0)]);
        // For whether it may be cut, 2 is no, and 0 is yes.
        let (level, number) = match name.get(3..)? {
            "TcpKeepAliveProbes0" => (6, 6),
            "TcpKeepAliveTime0" => (6, 4),
            "TcpKeepAliveIntvl0" => (6, 5),
            "QuickAck0" => (6, 12),
            "IncomingNapiId0" => (1, 56),
            // macOS has another number for it, and its 10 is a group's.
            "IpDontFragment0" => (0, if self.system == System::Linux { 10 } else { 28 }),
            _ => {
                let yes =
                    matches!(name, "keepAliveOptionsSupported0" | "quickAckSupported0" | "incomingNapiIdSupported0")
                        || name == "ipDontFragmentSupported0";
                return yes.then(|| vec![Const(1), ReturnValue]);
            }
        };
        let is_cut = level == 0;
        code.add(&[Const(level), Const(number)]);
        if name.starts_with("get") {
            code.add(&[Sys(Sys::Option)]).or(bad, &[]).add(&[Pop(1)]);
            if is_cut {
                code.add(&[Const(1), Do(Ty::Int, self::Do::Shr)]);
            }
            return Some(code.add(&[ReturnValue]).end());
        }
        code.add(&[Local(1)]);
        if is_cut {
            code.add(&[Const(1), Do(Ty::Int, self::Do::Shl)]);
        }
        Some(code.add(&[Sys(Sys::SetOption)]).or(bad, &[]).add(&[Pop(1), Return]).end())
    }
}
