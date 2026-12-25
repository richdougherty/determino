package nz.rd.determino.interp.vm;

import java.util.function.BiConsumer;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.jit.AccessCode.Mode;
import nz.rd.determino.interp.os.Network;
import nz.rd.determino.interp.sched.Sleep.Footprint;

/**
 * The boundary to the network: what java.net.Socket and ServerSocket (through the JDK's own NioSocketImpl, stepped as
 * it is) and the socket channels ask of the system goes to the run's {@link Network}, never to the host's sockets.
 * What a socket operation does is the network's to say; here is the passing of arguments and results.
 *
 * <p>Every socket operation is a scheduled step. What it touches is a place of the model's: a connection (both ends
 * share one), a listener's port, and for whatever takes a new descriptor, port or connection, the one place those
 * numbers come from. So two threads' operations on different connections are independent, and a search tries one
 * order of them. Closing a listener touches everything. An accept, a read with nothing to take or a write with no
 * room blocks the guest thread until the model says it can go on; how many of the waiting bytes a read takes is the
 * chooser's choice ("read-size"; choice 0 is all of them).
 *
 * <p>Time limits (SO_TIMEOUT) are the JDK's own code, stepped: it sets the socket not to wait and asks, through poll,
 * to be woken when the socket is ready or the time is over. The time is the run's clock's.
 *
 * <p>Also here, the referee's service {@code Wire.mayReset}: a "reset" choice, no connection or which one.
 *
 * <p>Addresses: loopback only. A name is looked up by the network ("localhost" is all it knows).
 *
 * <p>Bodies replaced by models, each with its reason where it is registered: BootLoader.loadLibrary,
 * NioSocketImpl.tryRead and tryWrite, Class.getEnumConstantsShared, ExtendedSocketOptions's PlatformSocketOptions.create,
 * SocksSocketImpl$3.run, SdpProvider's constructor, SecurityProperties.includedInExceptions, CleanerImpl.start,
 * InetAddress.loadResolver, SelectorProvider$Holder.loadProviderAsService.
 *
 * <p>Not here: selectors, datagram sockets, socket options but SO_LINGER (taken and without effect), a connect with
 * a time limit to a listener that holds all the connections it may, a thread blocked on a socket
 * that another closes or interrupts (sockets.md R2, R3).
 */
final class NetNatives {
    private final Machine vm;
    private final AgreedNumbers numbers;

    private NetNatives(Machine vm) {
        this.vm = vm;
        numbers = new AgreedNumbers();
    }

    private interface NetOp {
        Object run(GuestThread t, Object[] a) throws Network.Refused;
    }

    private static java.util.Set<String> inExceptions;

    /**
     * What the stepped JDK puts into the words of its exceptions (a host's name, say): its security property
     * {@code jdk.includeInExceptions}, as its own {@code conf/security/java.security} sets it. JDK 21 sets nothing
     * there, JDK 25 {@code hostInfoExclSocket}.
     */
    private static java.util.Set<String> inExceptions() {
        if (inExceptions == null) {
            java.util.Set<String> in = new java.util.HashSet<>();
            try {
                for (String line : java.nio.file.Files.readAllLines(java.nio.file.Path.of(System.getProperty("java.home"), "conf", "security", "java.security"))) {
                    if (line.startsWith("jdk.includeInExceptions=")) {
                        for (String word : line.substring(line.indexOf('=') + 1).split(",")) {
                            in.add(word.trim());
                        }
                    }
                }
            } catch (java.io.IOException e) {
                // a JDK without the file: nothing is included, as without the property
            }
            inExceptions = in;
        }
        return inExceptions;
    }

    static void register(Machine vm, BiConsumer<String, Natives.Model> reg) {
        new NetNatives(vm).register(reg);
    }

    /** The network as a holder of places, for what a step touches: no object of the program's has this number. */
    private static final long NET = -0x4e4554L;

    private interface Touches {
        Footprint of(GuestThread t, Object[] a);
    }

    /** An operation on one socket: it touches that socket's place in the model (a connection's two ends share one). */
    private Footprint socket(GuestThread t, Object descriptor) {
        return Footprint.of(NET, vm.os.net.place(fd(t, descriptor)), true);
    }

    /** An operation that takes a new number (a descriptor, a port, a connection) and touches a port. */
    private static Footprint numbersAnd(int port) {
        return Footprint.of(NET, Network.NUMBERS, true).and(NET, port, true);
    }

    private void net(BiConsumer<String, Natives.Model> reg, String key, String refusal, Touches touches, NetOp op) {
        reg.accept(key, (t, a) -> {
            if (!vm.visible(t, touches.of(t, a))) {
                return Natives.RETRY;
            }
            try {
                return op.run(t, a);
            } catch (Network.Refused e) {
                vm.throwNew(t, refusal, e.getMessage());
                return null;
            }
        });
    }

    private void register(BiConsumer<String, Natives.Model> reg) {
        String io = "java/io/IOException";
        String sock = "java/net/SocketException";
        String n = "sun/nio/ch/Net.";
        String impl = "sun/nio/ch/NioSocketImpl.";
        // START
        reg.accept("jdk/internal/loader/BootLoader.setBootLoaderUnnamedModule0(Ljava/lang/Module;)V", (t, a) -> null);
        // In place of its body, which finds and loads a native library: the natives it would bring are the models here.
        reg.accept("jdk/internal/loader/BootLoader.loadLibrary(Ljava/lang/String;)V", (t, a) -> null);
        reg.accept("java/net/InetAddress.init()V", (t, a) -> null);
        reg.accept("java/net/Inet4Address.init()V", (t, a) -> null);
        reg.accept("java/net/Inet6Address.init()V", (t, a) -> null);
        // The run's one host has no other name than this, and so no address but the loopback.
        reg.accept("java/net/Inet4AddressImpl.getLocalHostName()Ljava/lang/String;", (t, a) -> vm.string(t, "localhost"));
        reg.accept("java/net/InetAddress.isIPv4Available()Z", (t, a) -> 1);
        reg.accept("java/net/InetAddress.isIPv6Supported()Z", (t, a) -> 0);
        reg.accept("sun/nio/ch/IOUtil.initIDs()V", (t, a) -> null);
        reg.accept("sun/nio/ch/IOUtil.iovMax()I", (t, a) -> 1024);
        reg.accept("sun/nio/ch/IOUtil.writevMax()J", (t, a) -> (long) Integer.MAX_VALUE);
        reg.accept("sun/nio/ch/Net.initIDs()V", (t, a) -> null);
        reg.accept("sun/nio/ch/Net.isIPv6Available0()Z", (t, a) -> 0);
        reg.accept("sun/nio/ch/Net.isReusePortAvailable0()Z", (t, a) -> 0);
        reg.accept("sun/nio/ch/Net.isExclusiveBindAvailable()I", (t, a) -> -1);
        reg.accept("sun/nio/ch/Net.shouldSetBothIPv4AndIPv6Options0()Z", (t, a) -> 0);
        reg.accept("sun/nio/ch/Net.canIPv6SocketJoinIPv4Group0()Z", (t, a) -> 0);
        reg.accept("sun/nio/ch/Net.canJoin6WithIPv4Group0()Z", (t, a) -> 0);
        reg.accept("sun/nio/ch/Net.canUseIPv6OptionsWithIPv4LocalAddress0()Z", (t, a) -> 0);
        reg.accept("sun/nio/ch/Net.pollinValue()S", (t, a) -> 1);
        reg.accept("sun/nio/ch/Net.polloutValue()S", (t, a) -> 4);
        reg.accept("sun/nio/ch/Net.pollerrValue()S", (t, a) -> 8);
        reg.accept("sun/nio/ch/Net.pollhupValue()S", (t, a) -> 16);
        reg.accept("sun/nio/ch/Net.pollnvalValue()S", (t, a) -> 32);
        reg.accept("sun/nio/ch/Net.pollconnValue()S", (t, a) -> 4);
        reg.accept("sun/nio/ch/NativeThread.init()V", (t, a) -> null);
        reg.accept("sun/nio/ch/NativeThread.current0()J", (t, a) -> (long) t.id + 1);
        reg.accept("sun/nio/ch/NativeThread.signal0(J)V", (t, a) -> null);
        reg.accept("sun/nio/ch/NativeThread.supportPendingSignals0()Z", (t, a) -> 0);
        reg.accept("sun/nio/ch/UnixDispatcher.init()V", (t, a) -> null);
        reg.accept("sun/nio/ch/FileDispatcherImpl.init0()V", (t, a) -> null);
        reg.accept("sun/nio/ch/UnixFileDispatcherImpl.init0()V", (t, a) -> null);
        // In place of its body, which calls the enum's values() by reflection (Method.invoke is not modelled): the array
        // values() copies, javac's $VALUES. Enum.valueOf and EnumMap come here. Not a network matter; it is here because
        // the socket classes were the first to need it.
        reg.accept("java/lang/Class.getEnumConstantsShared()[Ljava/lang/Object;", (t, a) -> {
            Klass k = (Klass) ((Obj) a[0]).vmData;
            if (k.superKlass == null || !k.superKlass.name.equals("java/lang/Enum")) {
                return null;
            }
            if (!vm.ensureInit(t, k)) {
                return Natives.RETRY;
            }
            Klass.Field values = k.field("$VALUES");
            if (values == null) {
                throw vm.unmodelled("the constants of an enum without a $VALUES field: " + k.name);
            }
            return vm.access.read(t.id, new Loc(k, values.slot), 0, Mode.PLAIN);
        });
        // In place of its body, which picks the system's class of extended options by reflection and loads its native
        // library: the plain class, which supports none of them (quick-ack, keep-alive tuning, peer credentials).
        reg.accept("jdk/net/ExtendedSocketOptions$PlatformSocketOptions.create()Ljdk/net/ExtendedSocketOptions$PlatformSocketOptions;",
                (t, a) -> vm.newObject(t, vm.klass("jdk/net/ExtendedSocketOptions$PlatformSocketOptions")));
        reg.accept(n + "shouldShutdownWriteBeforeClose0()Z", (t, a) -> vm.os.channelsEndOutputBeforeClose() ? 1 : 0);
        reg.accept("sun/nio/ch/IOUtil.fdVal(Ljava/io/FileDescriptor;)I", (t, a) -> fd(t, a[0]));
        reg.accept("sun/nio/ch/IOUtil.setfdVal(Ljava/io/FileDescriptor;I)V", (t, a) -> {
            setFd(t, a[0], (Integer) a[1]);
            return null;
        });
        // Whether calls on the socket wait is the network's to keep: the JDK turns waiting off for a socket with a time
        // limit, and then asks to be told (poll) when the socket is ready.
        reg.accept("sun/nio/ch/IOUtil.configureBlocking(Ljava/io/FileDescriptor;Z)V", (t, a) -> {
            vm.os.net.setWaits(fd(t, a[0]), (Integer) a[1] != 0);
            return null;
        });
        // Waits until the socket is ready for what is asked (1 to read or accept, 4 to write: the values given above),
        // or the time limit in milliseconds is over (-1 for none): what it is ready for, 0 if the time ran out. The
        // time is the run's clock's: it runs out only when nothing else can happen.
        reg.accept(n + "poll(Ljava/io/FileDescriptor;IJ)I", (t, a) -> {
            int fd = fd(t, a[0]);
            int events = (Integer) a[1];
            long millis = (Long) a[2];
            if (t.timedOut) {
                t.timedOut = false;
                t.deadline = -1;
                return 0;
            }
            if (!vm.visible(t, socket(t, a[0]))) {
                return Natives.RETRY;
            }
            java.util.function.BooleanSupplier ready = () -> (events & 1) != 0 && vm.os.net.readReady(fd) && vm.os.net.acceptReady(fd) || (events & 4) != 0 && vm.os.net.writeReady(fd);
            if (ready.getAsBoolean() || millis == 0) {
                t.deadline = -1;
                return ready.getAsBoolean() ? events : 0;
            }
            t.deadline = millis > 0 ? vm.os.clock.peekNanos() + millis * 1_000_000 : -1;
            vm.block(t, "a socket to be ready", ready);
            return Natives.RETRY;
        });
        // Socket options are kept and have no effect: nothing they tune (buffers, Nagle, reuse) is modelled. But for
        // SO_LINGER, which the network keeps: the JDK's own close asks for it, and ends the output first unless it is 0.
        // (Off is -1, as its native says it.)
        net(reg, n + "setIntOption0(Ljava/io/FileDescriptor;ZIIIZ)V", sock, (t, a) -> socket(t, a[0]), (t, a) -> {
            String option = a[2] + "/" + a[3];
            if (option.equals(numbers.socket("SO_LINGER"))) {
                vm.os.net.setLinger(fd(t, a[0]), (Integer) a[4]);
            } else {
                vm.os.net.setOption(fd(t, a[0]), option, (Integer) a[4]);
            }
            return null;
        });
        net(reg, n + "getIntOption0(Ljava/io/FileDescriptor;ZII)I", sock, (t, a) -> socket(t, a[0]), (t, a) -> {
            String option = a[2] + "/" + a[3];
            if (option.equals(numbers.socket("SO_LINGER"))) {
                return vm.os.net.linger(fd(t, a[0]));
            }
            Integer set = vm.os.net.option(fd(t, a[0]), option);
            // Else what a Linux JVM tells of a new socket.
            return set != null ? set : option.equals(numbers.socket("SO_RCVBUF")) ? 65536 : option.equals(numbers.socket("SO_SNDBUF")) ? 8192 : 0;
        });

        net(reg, n + "socket0(ZZZZ)I", sock, (t, a) -> Footprint.of(NET, Network.NUMBERS, true), (t, a) -> {
            if ((Integer) a[1] == 0) {
                throw vm.unmodelled("a datagram socket (the network model has TCP only)");
            }
            int fd = vm.os.net.open();
            if ((Integer) a[2] != 0) { // for a listener: it may take a port that closed connections still have
                vm.os.net.setOption(fd, numbers.socket("SO_REUSEADDR"), 1);
            }
            return fd;
        });
        net(reg, n + "bind0(Ljava/io/FileDescriptor;ZZLjava/net/InetAddress;I)V", "java/net/BindException", (t, a) -> numbersAnd((Integer) a[4]), (t, a) -> {
            vm.os.net.bind(fd(t, a[0]), (Integer) a[4]);
            return null;
        });
        net(reg, n + "listen(Ljava/io/FileDescriptor;I)V", sock, (t, a) -> numbersAnd(vm.os.net.portOf(fd(t, a[0]))), (t, a) -> {
            vm.os.net.listen(fd(t, a[0]), (Integer) a[1]);
            return null;
        });
        net(reg, n + "connect0(ZLjava/io/FileDescriptor;Ljava/net/InetAddress;I)I", "java/net/ConnectException", (t, a) -> numbersAnd((Integer) a[3]), (t, a) -> {
            loopback(t, a[2]);
            int port = (Integer) a[3];
            if (!vm.os.net.canConnect(port)) {
                // The listener holds all the connections it may (sockets.md C2): this one waits for an accept to make room.
                if (!vm.os.net.waits(fd(t, a[1]))) {
                    throw vm.unmodelled("a connect with a time limit to a listener that holds all the connections it may");
                }
                vm.block(t, "room among a listener's connections", () -> vm.os.net.canConnect(port));
                return Natives.RETRY;
            }
            vm.os.net.connect(fd(t, a[1]), port);
            return 1;
        });
        reg.accept(n + "accept(Ljava/io/FileDescriptor;Ljava/io/FileDescriptor;[Ljava/net/InetSocketAddress;)I", (t, a) -> {
            int fd = fd(t, a[0]);
            if (!vm.visible(t, numbersAnd(vm.os.net.portOf(fd)))) {
                return Natives.RETRY;
            }
            if (!vm.os.net.isOpen(fd)) {
                return CLOSED_MEANWHILE;
            }
            try {
                if (!vm.os.net.canAccept(fd)) {
                    if (!vm.os.net.waits(fd)) {
                        return -2; // the JDK's own number for "nothing now"
                    }
                    vm.block(t, "a connection to accept", () -> vm.os.net.acceptReady(fd));
                    return Natives.RETRY;
                }
                int accepted = vm.os.net.accept(fd);
                setFd(t, a[1], accepted);
                Obj address = vm.newObject(t, vm.klass("java/net/InetSocketAddress"));
                Obj holder = vm.newObject(t, vm.klass("java/net/InetSocketAddress$InetSocketAddressHolder"));
                vm.setField(holder, "addr", loopbackAddress(t));
                vm.setField(holder, "port", vm.os.net.peerPort(accepted));
                vm.setField(address, "holder", holder);
                vm.access.write(t.id, new Loc((Arr) a[2], 0), address, 0, 0, Mode.PLAIN);
                return 1;
            } catch (Network.Refused e) {
                vm.throwNew(t, sock, e.getMessage());
                return null;
            }
        });
        net(reg, n + "localPort(Ljava/io/FileDescriptor;)I", sock, (t, a) -> socket(t, a[0]), (t, a) -> vm.os.net.localPort(fd(t, a[0])));
        net(reg, n + "localInetAddress(Ljava/io/FileDescriptor;)Ljava/net/InetAddress;", sock, (t, a) -> socket(t, a[0]), (t, a) -> loopbackAddress(t));
        net(reg, n + "shutdown(Ljava/io/FileDescriptor;I)V", sock, (t, a) -> socket(t, a[0]), (t, a) -> {
            // 0 ends reading, 1 writing, 2 both (the system's own numbers).
            int how = (Integer) a[1];
            if (how != 1) {
                vm.os.net.shutdownInput(fd(t, a[0]));
            }
            if (how != 0) {
                vm.os.net.shutdownOutput(fd(t, a[0]));
            }
            return null;
        });
        net(reg, n + "available(Ljava/io/FileDescriptor;)I", sock, (t, a) -> socket(t, a[0]), (t, a) -> Math.max(0, vm.os.net.readable(fd(t, a[0]))));
        // In place of their bodies, which copy through buffers outside the heap (memory the machine doesn't have): the
        // same read and write of the caller's array, straight from and to the model.
        reg.accept(impl + "tryRead(Ljava/io/FileDescriptor;[BII)I", (t, a) -> read(t, fd(t, a[1]), (Arr) a[2], (Integer) a[3], (Integer) a[4]));
        reg.accept(impl + "tryWrite(Ljava/io/FileDescriptor;[BII)I", (t, a) -> write(t, fd(t, a[1]), (Arr) a[2], (Integer) a[3], (Integer) a[4]));
        // The referee's service by which a program says where a connection may be reset: one "reset" choice, none or which.
        reg.accept("nz/rd/determino/guest/Wire.mayReset()Z", (t, a) -> {
            if (!vm.visible(t, Footprint.ALL)) {
                return Natives.RETRY;
            }
            int choice = vm.chooser.choose("reset", 1 + vm.os.net.connections());
            if (choice == 0) {
                return 0;
            }
            vm.os.net.reset(choice - 1);
            return 1;
        });
        // A close while other threads are in a call on the socket has two halves: preClose0 ends the connection and wakes
        // them, and the last of them to leave does close0, which then finds nothing left to do.
        for (String close : new String[] {"preClose0", "close0"}) {
            net(reg, "sun/nio/ch/UnixDispatcher." + close + "(Ljava/io/FileDescriptor;)V", io, (t, a) -> vm.os.net.listens(fd(t, a[0])) ? Footprint.ALL : socket(t, a[0]), (t, a) -> {
                vm.os.net.close(fd(t, a[0]));
                return null;
            });
        }
        // A Windows JDK's: one call, by the number, whether or not others are in a call on the socket.
        net(reg, "sun/nio/ch/SocketDispatcher.close0(I)V", io, (t, a) -> vm.os.net.listens((Integer) a[0]) ? Footprint.ALL : Footprint.of(NET, vm.os.net.place((Integer) a[0]), true), (t, a) -> {
            vm.os.net.close((Integer) a[0]);
            return null;
        });
        // In place of its body, which asks for the default proxy selector (made by reflection from start-up properties):
        // there is none, so every connection is direct.
        reg.accept("java/net/SocksSocketImpl$3.run()Ljava/net/ProxySelector;", (t, a) -> null);
        // In place of its body, which reads the start-up property table for a Sockets Direct Protocol file: none is
        // configured, and the provider's hooks then do nothing.
        reg.accept("sun/net/sdp/SdpProvider.<init>()V", (t, a) -> null);
        // In place of its body, which reads the security properties (a file of the JDK's, through start-up state not
        // built here) for what an exception's message may name: as that file of the stepped JDK says.
        reg.accept("sun/security/util/SecurityProperties.includedInExceptions(Ljava/lang/String;)Z", (t, a) -> inExceptions().contains(vm.hostString(a[0])) ? 1 : 0);
        // In place of its body, which starts the thread that runs cleaning actions of forgotten objects: no such thread, so
        // a socket that is forgotten stays open; one that is closed is cleaned by its close as before.
        reg.accept("jdk/internal/ref/CleanerImpl.start(Ljava/lang/ref/Cleaner;Ljava/util/concurrent/ThreadFactory;)V", (t, a) -> null);
        // In place of their bodies, which look for installed providers through the service loader (which needs the module
        // system, not built here): there are none installed, so the JDK's built-in resolver and its default provider of
        // channels are what a real JVM would end with too.
        reg.accept("java/net/InetAddress.loadResolver()Ljava/net/spi/InetAddressResolver;", (t, a) -> {
            Klass k = vm.klass("java/net/InetAddress");
            return vm.access.read(t.id, new Loc(k, k.field("BUILTIN_RESOLVER").slot), 0, Mode.PLAIN);
        });
        reg.accept("java/nio/channels/spi/SelectorProvider$Holder.loadProviderAsService()Ljava/nio/channels/spi/SelectorProvider;", (t, a) -> null);
        // A name looked up: the network says what addresses it has.
        reg.accept("java/net/Inet4AddressImpl.lookupAllHostAddr(Ljava/lang/String;)[Ljava/net/InetAddress;", (t, a) -> {
            String name = vm.hostString(a[1]);
            if (!vm.os.net.knows(name)) {
                vm.throwNew(t, "java/net/UnknownHostException", vm.os.unknownHost(name));
                return null;
            }
            Arr addresses = vm.newArray(t, vm.arrayOf(vm.klass("java/net/InetAddress")), 1);
            Obj address = loopbackAddress(t);
            // As the JDK's native does: the address remembers the name it was looked up by.
            vm.setField((Obj) vm.getField(address, "holder"), "hostName", a[1]);
            vm.access.write(t.id, new Loc(addresses, 0), address, 0, 0, Mode.PLAIN);
            return addresses;
        });
    }

    static NetNatives of(Machine vm) {
        return new NetNatives(vm);
    }

    /**
     * What a call finds whose socket another thread has closed since it began: the JDK's own number for a call that a
     * signal ended. Its classes then look whether the socket is still open, and say in their own words that it isn't.
     */
    private static final int CLOSED_MEANWHILE = -3;

    /**
     * A read from a socket into an array of the program's: how many bytes; -1 at the end of the stream; with nothing
     * there, the thread waits, or on a socket that doesn't wait gets -2 (the JDK's own number for "nothing now").
     */
    Object read(GuestThread t, int fd, Arr into, int offset, int max) {
        if (!vm.visible(t, Footprint.of(NET, vm.os.net.place(fd), true))) {
            return Natives.RETRY;
        }
        if (!vm.os.net.isOpen(fd)) {
            return CLOSED_MEANWHILE;
        }
        try {
            int waiting = vm.os.net.readable(fd);
            if (waiting == 0) {
                if (!vm.os.net.waits(fd)) {
                    return -2;
                }
                vm.block(t, "bytes to read from a socket", () -> vm.os.net.readReady(fd));
                return Natives.RETRY;
            }
            if (waiting < 0) {
                return -1;
            }
            int most = Math.min(waiting, max);
            // Any non-empty prefix of what waits is a read the system may give (sockets.md T2). Choice 0 is all of it.
            int count = most <= 1 ? most : most - vm.chooser.choose("read-size", most);
            byte[] b = vm.os.net.read(fd, count);
            for (int i = 0; i < b.length; i++) {
                vm.access.write(t.id, new Loc(into, offset + i), (int) b[i], 0, 0, Mode.PLAIN);
            }
            return count;
        } catch (Network.Refused e) {
            // The JDK's own classes turn this one into a SocketException, and remember it for every later read.
            vm.throwNew(t, e.connectionReset ? "sun/net/ConnectionResetException" : "java/net/SocketException", e.getMessage());
            return null;
        }
    }

    /** A write to a socket: it takes what the peer's queue has room for and says how much; with no room the thread waits for the reader (sockets.md S4), or on a socket that doesn't wait gets -2. */
    Object write(GuestThread t, int fd, Arr from, int offset, int count) {
        if (!vm.visible(t, Footprint.of(NET, vm.os.net.place(fd), true))) {
            return Natives.RETRY;
        }
        if (!vm.os.net.isOpen(fd)) {
            return CLOSED_MEANWHILE;
        }
        try {
            int room = vm.os.net.writable(fd);
            if (room == 0) {
                if (!vm.os.net.waits(fd)) {
                    return -2;
                }
                vm.block(t, "room to write to a socket", () -> vm.os.net.writeReady(fd));
                return Natives.RETRY;
            }
            byte[] b = new byte[Math.min(room, count)];
            for (int i = 0; i < b.length; i++) {
                b[i] = (byte) (int) (Integer) vm.access.read(t.id, new Loc(from, offset + i), 0, Mode.PLAIN);
            }
            vm.os.net.write(fd, b);
            return b.length;
        } catch (Network.Refused e) {
            vm.throwNew(t, "java/net/SocketException", e.getMessage());
            return null;
        }
    }

    private Object field(GuestThread t, Obj o, String name) {
        return vm.access.read(t.id, new Loc(o, o.klass.field(name).slot), 0, Mode.PLAIN);
    }

    private void setFd(GuestThread t, Object descriptor, int fd) {
        Obj d = (Obj) descriptor;
        vm.access.write(t.id, new Loc(d, d.klass.field("fd").slot), fd, 0, 0, Mode.PLAIN);
    }

    /** 127.0.0.1 as the JDK holds an address; made directly, the object is new and nobody else's yet. */
    private Obj loopbackAddress(GuestThread t) {
        Obj address = vm.newObject(t, vm.klass("java/net/Inet4Address"));
        Obj holder = vm.newObject(t, vm.klass("java/net/InetAddress$InetAddressHolder"));
        vm.setField(holder, "address", 0x7f000001);
        vm.setField(holder, "family", 1);
        vm.setField(address, "holder", holder);
        return address;
    }

    private void loopback(GuestThread t, Object address) {
        Object holder = field(t, (Obj) address, "holder");
        int a = (Integer) field(t, (Obj) holder, "address");
        if (a >>> 24 != 127 && a != 0) {
            throw vm.unmodelled("a connection to an address that is not loopback (the network model is one host)");
        }
    }

    private int fd(GuestThread t, Object descriptor) {
        return (Integer) field(t, (Obj) descriptor, "fd");
    }
}
