//! Native methods of `sun.nio.ch` and `sun.nio.fs` that only Android's class library has, or has with other arguments.

use crate::disk::system::number_of;
use crate::guest::calls::flags;
use crate::jvm::instructions::Until as Wait;
use crate::jvm::native::files::{label, Code, DESCRIPTOR, IO_EXCEPTION};
use crate::jvm::native::sys::{Sys as Call_, What};
use crate::jvm::{Do, Element, If, Ins, Jvm, Ref, Ty};
use crate::memory::Order;
use crate::net::sockets::events;
use crate::net::sockets::options;
use Ins::{Sys, *};

/// The most that one datagram has.
const LONGEST: i64 = 65_536;
/// A `pollfd`: the number, an int; what is asked, a short; and what there is, another.
const POLLED: i64 = 8;
const PLUS: Ins = Do(Ty::Long, self::Do::Add);

impl Jvm {
    pub(super) fn art_nio(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let io = self.throw_io(IO_EXCEPTION);
        let mut code = Code::new(&[]);
        let file = self.get(class, "fd", &format!("L{DESCRIPTOR};"));
        Some(match (class.strip_prefix("sun/nio/").unwrap_or(class), method) {
            ("ch/EPoll", "epollCreate()I") => return self.native_of(class, "create()I"),
            ("ch/EPoll", "epollCtl(IIII)I") => return self.native_of(class, "ctl(IIII)I"),
            ("ch/EPoll", "epollWait(IJI)I") => {
                code.add(&[Local(0), Local(1), Local(3), Const(-1), Until(Wait::Poll), Sys(Call_::Watched)]);
                code.or(io, &[]).add(&[ReturnValue]).end()
            }
            // The number leads to nothing from then on, until nobody uses it any more.
            ("ch/FileDispatcherImpl", "preClose0(Ljava/io/FileDescriptor;)V") => {
                let (null, path) = (self.refer(Ref::Text("/dev/null".into())), self.path(1));
                code.add(&[null, SetLocal(1)]).add(&path);
                code.add(&[Const(flags::READ_AND_WRITE.into()), Const(0), Sys(Call_::Open)])
                    .or(io, &[])
                    .add(&[SetLocal(1), Local(1)]);
                code.add(&self.number_in(0)).add(&[Sys(Call_::Same)]).or(io, &[]);
                code.add(&[Pop(1), Local(1), Sys(Call_::Close), Pop(1), Return]).end()
            }
            ("ch/FileDispatcherImpl", m) if m.starts_with("read") || m.starts_with("write") => {
                let (reads, parts) = (m.starts_with("read"), m.ends_with("J"));
                let call = match (reads, parts) {
                    (true, false) => Call_::Read { at: false },
                    (false, false) => Call_::Write { at: false },
                    (true, true) => Call_::ReadParts,
                    (false, true) => Call_::WriteParts,
                };
                let status = self.outcome(io, reads);
                code.add(&self.number_in(0));
                if !parts {
                    code.add(&[Const(0)]);
                }
                code.add(&[Local(1), Local(3), Sys(call), status]);
                code.add(if parts { &[Const(0), ReturnWide] } else { &[ReturnValue] }).end()
            }
            ("ch/SocketChannelImpl", "sendOutOfBandData(Ljava/io/FileDescriptor;B)I") => {
                let status = self.outcome(io, false);
                code.add(&self.number_in(0)).add(&[Local(1), Sys(Call_::WriteUrgent), status, ReturnValue]).end()
            }
            ("ch/Net", m) if m.starts_with("joinOrDrop6(") || m.starts_with("blockOrUnblock6(") => {
                let (fd, net) = (self.number_in(1), self.throw_net());
                self.joins_six(m.split('(').next()?, fd, net)
            }
            (
                "fs/LinuxNativeDispatcher",
                "fgetxattr0(IJJI)I" | "flistxattr(IJI)I" | "fremovexattr0(IJ)V" | "fsetxattr0(IJJI)V",
            ) => return self.dispatcher(method),
            ("ch/EPollPort", "close0(I)V") => vec![Local(0), Sys(Call_::Close), Pop(1), Return],
            ("ch/EPollPort", "drain1(I)V") => {
                code.add(&[Local(0), Sys(Call_::ReadOne)]).or(io, &[]).add(&[Pop(2), Return]).end()
            }
            ("ch/EPollPort" | "ch/PollArrayWrapper", "interrupt(I)V") => {
                code.add(&[Local(0), Const(1), Sys(Call_::WriteOne)]).or(io, &[]).add(&[Pop(1), Return]).end()
            }
            // Simple: a pipe, as only the first is read from and only the second written to.
            ("ch/EPollPort", "socketpair([I)V") => {
                code.add(&[Sys(Call_::Make(What::Pipe))]).or(io, &[]).add(&[SetLocal(1), SetLocal(2)]);
                for i in 0..2 {
                    code.add(&[Local(0), Const(i), Local(1 + i as u16), PutElement(Element::Int)]);
                }
                code.add(&[Return]).end()
            }
            ("ch/PollArrayWrapper", "poll0(JIJ)I") => self.polls_all(io),
            ("ch/FileChannelImpl", "position0(Ljava/io/FileDescriptor;J)J") => {
                // Where it is, if it is told none.
                let fd = self.number_in(1);
                code.add(&[LocalWide(2), ConstWide(0), Compare(Ty::Long, 0), If(self::If::Lt, label(0))]);
                code.add(&fd).add(&[Local(2), Const(0), Sys(Call_::Seek)]).or(io, &[]).add(&[Const(0), ReturnWide]);
                code.mark(0).add(&fd).add(&[Const(0), Const(1), Sys(Call_::Seek)]).or(io, &[]);
                code.add(&[Const(0), ReturnWide]).end()
            }
            ("ch/FileChannelImpl", "map0(IJJ)J") => {
                let map = self.as_elsewhere("sun/nio/ch/FileDispatcherImpl", "map0(Ljava/io/FileDescriptor;IJJZ)J", 7);
                vec![Local(0), file, Local(1), LocalWide(2), LocalWide(4), Const(0), map, ReturnWide]
            }
            ("ch/IOUtil", "randomBytes([B)Z") => {
                vec![Call(self.thrower("java/lang/UnsupportedOperationException", None))]
            }
            ("ch/ServerSocketChannelImpl" | "ch/UnixAsynchronousServerSocketChannelImpl", m)
                if m.starts_with("accept0(") =>
            {
                let status = self.outcome(io, false);
                code.mark(0).add(&self.number_in(1)).add(&[Sys(Call_::Accept), SetLocal(4), Local(4)]);
                code.add(&[If(self::If::Ge, label(1)), Local(4), Const(-number_of("ECONNABORTED"))]);
                code.add(&[IfTwo(self::If::Eq, label(0)), Local(4), status, ReturnValue]).mark(1);
                code.add(&[self.socket_address_of(), SetLocal(5)]);
                code.add(&[Local(2), Local(4), self.put(DESCRIPTOR, "descriptor", "I")]);
                code.add(&[Local(3), Const(0), Local(5), PutElement(Element::Reference), Const(1), ReturnValue]);
                code.end()
            }
            ("ch/SocketChannelImpl", "checkConnect(Ljava/io/FileDescriptor;ZZ)I") => {
                let net = self.throw_net();
                code.add(&[Local(2), If(self::If::Ne, label(1)), Const(-1), SetLocal(3), Local(1)]);
                code.add(&[If(self::If::Ne, label(0)), Const(0), SetLocal(3)]).mark(0);
                code.add(&self.number_in(0)).add(&[Const(events::OUT as i64), Local(3), Until(Wait::Poll)]);
                code.add(&[Sys(Call_::Poll)]).or(io, &[]).add(&[If(self::If::Ne, label(1)), Const(-2), ReturnValue]);
                code.mark(1).add(&self.number_in(0));
                code.add(&[Const((options::ERROR >> 16) as i64), Const((options::ERROR & 0xffff) as i64)]);
                code.add(&[Sys(Call_::Option)]).or(net, &[]).add(&[Pop(1), SetLocal(4), Local(4)]);
                code.add(&[If(self::If::Eq, label(2)), Const(0), Local(4), Do(Ty::Int, self::Do::Sub), Call(net)]);
                code.mark(2).add(&[Const(1), ReturnValue]).end()
            }
            ("ch/DatagramChannelImpl", "receive0(Ljava/io/FileDescriptor;JIZ)I") => {
                let (net, sender) = (self.throw_net(), self.put(class, "sender", "Ljava/net/SocketAddress;"));
                let status = self.outcome(net, false);
                let gone = Call(self.thrower("java/net/PortUnreachableException", None));
                code.add(&[Local(4), Const(LONGEST), IfTwo(self::If::Le, label(0)), Const(LONGEST), SetLocal(4)]);
                code.mark(0).add(&self.number_in(1)).add(&[Const(0), Local(2), Local(4), Sys(Call_::ReceiveFrom)]);
                code.add(&[SetLocal(6), Local(6), If(self::If::Lt, label(1)), SetLocal(7), Local(7)]);
                // Simple: another object for each, also from who sent the last.
                code.add(&[If(self::If::Ne, label(3)), Pop(5), Local(0), Const(0), sender, Local(6), ReturnValue]);
                code.mark(3).add(&[self.socket_address_of(), SetLocal(7), Local(0), Local(7), sender]);
                code.add(&[Local(6), ReturnValue]).mark(1);
                // Of somebody that isn't there: only who speaks with one alone is told.
                code.add(&[Local(6), Const(-number_of("ECONNREFUSED")), IfTwo(self::If::Ne, label(2)), Local(5)]);
                code.add(&[If(self::If::Eq, label(0)), gone]).mark(2).add(&[Local(6), status, ReturnValue]).end()
            }
            ("ch/DatagramChannelImpl", "send0(ZLjava/io/FileDescriptor;JILjava/net/InetAddress;I)I") => {
                let net = self.throw_net();
                let status = self.outcome(net, false);
                let gone = Call(self.thrower("java/net/PortUnreachableException", None));
                code.add(&[Local(5), Const(LONGEST), IfTwo(self::If::Le, label(0)), Const(LONGEST), SetLocal(5)]);
                code.mark(0).add(&self.number_in(2)).add(&[Const(0), Local(3), Local(5)]);
                self.numbers(&mut code, 2, 6, 8);
                code.add(&[
                    Local(7),
                    Const(0),
                    Sys(Call_::SendTo),
                    SetLocal(8),
                    Local(8),
                    Const(-number_of("ECONNREFUSED")),
                ]);
                code.add(&[IfTwo(self::If::Ne, label(1)), gone]).mark(1).add(&[Local(8), status, ReturnValue]).end()
            }
            ("fs/UnixNativeDispatcher", "close(I)V") => return self.native_of(class, "close0(I)V"),
            _ => return None,
        })
    }

    /// Waits for what is asked of several files: an address, how many, and how long in milliseconds. Simple: first each is
    /// looked at, then an epoll of its own waits for all, whose number is taken for as long, and then each is looked at again.
    fn polls_all(&mut self, io: u32) -> Vec<Ins> {
        let plain = Order::Plain;
        let (at, watch, i, found, asks, fd) = (7, 8, 9, 10, 11, 12);
        let times = [Const(POLLED), Do(Ty::Int, self::Do::Mul), Const(0), PLUS];
        let part = |n: i64| {
            [Const(0), LocalWide(1), Local(i), times[0], times[1], Const(0), PLUS, Const(n), Const(0), PLUS, Pop(1)]
        };
        // Until the last, each: its number, and what is asked.
        let each = |code: &mut Code, n: u32| {
            code.add(&[Const(0), SetLocal(i)]).mark(n);
            code.add(&[Local(i), Local(3), IfTwo(self::If::Ge, label(n + 2))]);
            code.add(&part(0)).add(&[GetAt(Element::Int, plain), SetLocal(fd)]);
            code.add(&part(4)).add(&[GetAt(Element::Short, plain), SetLocal(asks)]);
        };
        let next = |code: &mut Code, n: u32| {
            code.mark(n + 1).add(&[Inc(i, 1), Goto(label(n))]).mark(n + 2);
        };
        let mut code = Code::new(&[Const(-1), SetLocal(watch)]);
        // A look at all.
        code.mark(0).add(&[Const(0), SetLocal(found)]);
        each(&mut code, 10);
        code.add(&[Const(0), SetLocal(at), Local(fd), If(self::If::Lt, label(13))]);
        code.add(&[Local(fd), Local(asks), Const(0), Until(Wait::Poll), Sys(Call_::Poll), SetLocal(at)]).mark(13);
        code.add(&part(6)).add(&[Local(at), PutAt(Element::Short, plain)]);
        code.add(&[Local(at), If(self::If::Eq, label(11)), Inc(found, 1)]);
        next(&mut code, 10);
        // Something, or no time left, or it has waited already.
        code.add(&[Local(found), If(self::If::Ne, label(1)), LocalWide(4), ConstWide(0), Compare(Ty::Long, 0)]);
        code.add(&[If(self::If::Eq, label(1)), Local(watch), If(self::If::Ge, label(1))]);
        code.add(&[Sys(Call_::Make(What::Watch))]).or(io, &[]).add(&[SetLocal(watch)]);
        each(&mut code, 20);
        code.add(&[Local(fd), If(self::If::Lt, label(21)), Local(watch), Const(1), Local(fd), Local(asks)]);
        code.add(&[Sys(Call_::Watch), Pop(1)]);
        next(&mut code, 20);
        code.add(&[Const(16), Allocate, SetLocal(at)]).mark(2);
        code.add(&[Local(watch), Local(at), Const(1), LocalWide(4), Convert(Ty::Long, Ty::Int), Until(Wait::Poll)]);
        code.add(&[Sys(Call_::Watched), SetLocal(found), Local(found), Const(-number_of("EINTR"))]);
        code.add(&[IfTwo(self::If::Eq, label(2)), Local(at), Free, Local(watch), Sys(Call_::Close), Pop(1)]);
        code.add(&[Goto(label(0))]).mark(1).add(&[Local(found), ReturnValue]).end()
    }
}
