import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import nz.rd.determino.world.Analysis;
import nz.rd.determino.world.AnalysisOptions;
import nz.rd.determino.world.Bookmark;
import nz.rd.determino.world.Accesses;
import nz.rd.determino.world.AlteredHit;
import nz.rd.determino.world.AlteredHits;
import nz.rd.determino.world.Call;
import nz.rd.determino.world.Conflict;
import nz.rd.determino.world.DelayedHit;
import nz.rd.determino.world.DelayedHits;
import nz.rd.determino.world.DeterminoException;
import nz.rd.determino.world.DroppedReplies;
import nz.rd.determino.world.EmulatedObject;
import nz.rd.determino.world.EmulatedProcess;
import nz.rd.determino.world.EmulatedThread;
import nz.rd.determino.world.Ended;
import nz.rd.determino.world.Fault;
import nz.rd.determino.world.FaultRun;
import nz.rd.determino.world.FaultSweep;
import nz.rd.determino.world.FileState;
import nz.rd.determino.world.HappensBefore;
import nz.rd.determino.world.Hit;
import nz.rd.determino.world.InFlight;
import nz.rd.determino.world.JavaCall;
import nz.rd.determino.world.JavaException;
import nz.rd.determino.world.Instruction;
import nz.rd.determino.world.KernelException;
import nz.rd.determino.world.Policy;
import nz.rd.determino.world.LoggedAccess;
import nz.rd.determino.world.LostUpdate;
import nz.rd.determino.world.Machine;
import nz.rd.determino.world.NativeBlock;
import nz.rd.determino.world.NativeCall;
import nz.rd.determino.world.NativeMemoryException;
import nz.rd.determino.world.NotModelledException;
import nz.rd.determino.world.NotReachedException;
import nz.rd.determino.world.Origin;
import nz.rd.determino.world.Point;
import nz.rd.determino.world.Race;
import nz.rd.determino.world.RaceOptions;
import nz.rd.determino.world.Rest;
import nz.rd.determino.world.Recording;
import nz.rd.determino.world.ScriptedProcess;
import nz.rd.determino.world.PendingEvent;
import nz.rd.determino.world.Server;
import nz.rd.determino.world.Client;
import nz.rd.determino.world.Exchange;
import nz.rd.determino.world.Exchanges;
import nz.rd.determino.world.MonitorState;
import nz.rd.determino.world.ClockState;
import nz.rd.determino.world.NetworkSummary;
import nz.rd.determino.world.Profile;
import nz.rd.determino.world.Timeline;
import nz.rd.determino.world.Views;
import nz.rd.determino.world.SocketState;
import nz.rd.determino.world.Splits;
import nz.rd.determino.world.LeakedFile;
import nz.rd.determino.world.LockOrderInversion;
import nz.rd.determino.world.MissedNotification;
import nz.rd.determino.world.StaleLoad;
import nz.rd.determino.world.Syscall;
import nz.rd.determino.world.Traffic;
import nz.rd.determino.world.TriedOrder;
import nz.rd.determino.world.TriedRace;
import nz.rd.determino.world.VirtualThread;
import nz.rd.determino.world.Waits;
import nz.rd.determino.world.UnpairedCall;
import nz.rd.determino.world.UnsyncedOutput;
import nz.rd.determino.world.World;
import nz.rd.determino.world.ScriptedProcess.Act;
import nz.rd.determino.world.ScriptedProcess.OpenFile;

/** With no test library, so that nothing has to be fetched. The programs are those of tests/guests. */
public class WorldTest {
    static final String GUESTS = System.getProperty("guests");

    interface Body {
        void run() throws Exception;
    }

    /** Its console. With a JDK for Windows it is a Windows machine, and lines end as they do there. */
    static String said(Machine m) {
        return m.console().replace("\r\n", "\n");
    }

    static void same(Object expected, Object found) {
        if (!java.util.Objects.equals(expected, found)) {
            throw new AssertionError("expected " + expected + " but found " + found);
        }
    }

    static void fails(Class<? extends Exception> with, Body body) {
        try {
            body.run();
        } catch (Exception e) {
            same(with, e.getClass());
            return;
        }
        throw new AssertionError("it didn't fail with " + with);
    }

    static void aWorldAtRestSaysWhy() {
        try (World w = new World()) {
            w.java(GUESTS, "Embrace").start();
            same(Rest.Kind.GOES, w.stopReason().kind());
            same(Ended.Reason.IDLE, w.run().go().reason());
            Rest rest = w.stopReason();
            same(Rest.Kind.DEADLOCK, rest.kind());
            same(List.of("0/0/1", "0/0/2"), rest.threads().stream().map(EmulatedThread::id).toList());
            same(true, rest.toString().startsWith("deadlock: 0/0/1 \"left-first\", 0/0/2 \"right-first\""));
            Waits left = w.threadStates().stream().filter(x -> x.thread().id().equals("0/0/1")).findFirst().orElseThrow();
            same(Thread.State.BLOCKED, left.state());
            same(true, left.on().orElseThrow().startsWith("java.lang.Object@"));
            same("0/0/2", left.owner().orElseThrow().id());
        }
        try (World w = new World()) {
            w.java(GUESTS, "Hello").start();
            w.run().go();
            same(Rest.Kind.OVER, w.stopReason().kind());
            same(List.of(), w.threadStates());
        }
    }

    static void whatARunChangedAndWhoStoredIt() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS + "/../debugged/files", "shop.Till").start();
            EmulatedThread main = jvm.threads().get(0).until(Point.line("shop.Till", 31));
            World before = w.copy();
            same("", w.changesShown(before));
            same(false, w.observed());
            w.observe(true);
            main.until(Point.line("shop.Till", 36));
            same(true, w.stateEquals(before) == false && w.observed());
            same(true, w.changesShown(before).contains(".balance = 3 (was 0)\n"));
            same(true, w.changesSince(before).contains("\"after_shown\":\"3\""));
            EmulatedObject till = (EmulatedObject) jvm.objectAt(main.calls().get(0).locals()[1]);
            same(List.of(), jvm.referencesTo(till, 10));
            Origin stored = w.lastWriter(jvm, jvm.addressOf(till, "balance")).orElseThrow();
            same("0/0/0", stored.thread().id());
            same(true, stored.toString().startsWith("0/0/0 \"main\" at shop.Till.pay:15, step " + stored.step()));
            same(true, w.lastWriter(jvm, jvm.addressOf("shop.Till.opened")).isEmpty());
            same(true, w.allocationSite(jvm, till.address()).isEmpty());
            EmulatedObject other = (EmulatedObject) jvm.objectAt(main.calls().get(0).locals()[2]);
            same(true, w.allocationSite(jvm, other.address()).orElseThrow().shown().contains(" at shop.Till.main:34, step "));
            w.tag(jvm, till.address(), "first");
            same(List.of("0/0 " + till.address() + " first"), w.tags());
            w.observe(false);
            same(Optional.empty(), w.lastWriter(jvm, jvm.addressOf(till, "balance")));
            // The thread that returned from main waits for the other to end, and is not said to wait for anything.
            same(false, main.endsJvm());
        }
    }

    static void aProgramRunsToItsEnd() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Given").arguments("one", "two words", "").options("-Da.b=1").processors(3).start();
            same(Ended.Reason.IDLE, w.run().go().reason());
            same(0, jvm.status().getAsInt());
            same(List.of("[one, two words, ] String[]", "a.b=1"), jvm.console().lines().limit(2).toList());
            same(List.of(), jvm.threads());
        }
    }

    static class Till {
        static long balance = 100;

        static void pay(long sum) {
            if (balance >= sum) {
                balance -= sum;
            }
        }

        public static void main(String[] args) throws Exception {
            Thread ann = new Thread(() -> pay(80), "Ann");
            Thread bob = new Thread(() -> pay(80), "Bob");
            ann.start();
            bob.start();
            ann.join();
            bob.join();
            System.out.println("left: " + balance);
        }
    }

    static void theProgramCanBeAClassWithinTheTest() {
        try (World w = new World()) {
            Machine jvm = w.java(Till.class).start();
            EmulatedThread ann = jvm.begin("Ann").until(Point.store("WorldTest$Till.balance"));
            w.run().hold(ann).go();
            same(20L, jvm.staticField("WorldTest$Till.balance"));
            same(true, ann.onStack("WorldTest$Till.pay"));
            same("WorldTest$Till", ann.calls().get(0).className());
            same(true, ann.calls().get(0).loader().isPresent());
            w.run().go();
            same("left: 20\n", said(jvm));
        }
    }

    static void aLockOfAProcessThatIsKilledGoesToTheNext() {
        try (World w = new World()) {
            String home = System.getenv("JAVA_HOME");
            String disk = home != null && Files.exists(Path.of(home, "bin", "java.exe")) ? "C:\\" : "/tmp";
            Machine m = w.java(GUESTS, "Takes").arguments(disk, "one", "waits").start();
            w.run().holdTime().go(); // of two that start together either may be the first at the lock
            EmulatedProcess two = m.java("Takes").arguments(disk, "two").start();
            EmulatedProcess one = m.processes().get(0);
            same(List.of(one, two), m.processes());
            same(two, two.main().process());
            w.run().holdTime().go();
            same(m.console(), one.output());
            one.kill();
            w.run().go();
            same("one has turn 1\ntwo has turn 2\ntwo is done\n", said(m));
            same(true, one.status().getAsInt() != 0);
            same(0, two.status().getAsInt());
            m.failPower();
            same(1, m.processes().size());
            fails(IllegalArgumentException.class, two::status);
        }
    }

    static void aTestPlaysAProcessThatHoldsALock() {
        try (World w = new World()) {
            String home = System.getenv("JAVA_HOME");
            String disk = home != null && Files.exists(Path.of(home, "bin", "java.exe")) ? "C:\\" : "/tmp/";
            Machine m = w.java(GUESTS, "Takes").arguments(disk, "one").start();
            ScriptedProcess backup = m.scriptedProcess("backup", "--all");
            fails(KernelException.class, () -> backup.act(Act.open(disk + "turns", "r")));
            OpenFile turns = backup.act(Act.open(disk + "turns", "w+"));
            same(4L, backup.act(Act.write(turns, new byte[] {0, 0, 0, 41})));
            same(true, backup.act(Act.lock(turns, 100, 1, false)));
            same(List.of(m.processes().get(0), backup), m.processes());
            w.run().holdTime().go();
            same("", m.console());
            backup.act(Act.unlock(turns, 100, 1));
            m.main().until(Point.text("write"));
            same(false, backup.act(Act.tryLock(turns, 100, 1, false)));
            Act<Boolean> lock = Act.lock(turns, 100, 1, false);
            fails(NotReachedException.class, () -> backup.act(lock));
            backup.leave(lock);
            fails(NotReachedException.class, () -> backup.answer(lock));
            w.run().go();
            same(true, backup.answer(lock));
            backup.act(Act.seek(turns, 0));
            same(42, (int) backup.act(Act.read(turns, 100))[3]);
            backup.act(Act.exit(2));
            same(2, backup.status().getAsInt());
            same("one has turn 42\none is done\n", said(m));
        }
    }

    /** The numbers of the user that programs run as, and of its group: those of the system that JAVA_HOME's JDK is for. */
    static String firstUser() {
        String home = System.getenv("JAVA_HOME");
        if (home == null || !Files.exists(Path.of(home, "release"))) {
            return "1000 1000";
        }
        try {
            String release = Files.readString(Path.of(home, "release"));
            return release.contains("Windows") ? "0 0" : release.contains("Darwin") ? "501 20" : "1000 1000";
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    static void aTestPlaysWhatAProgramStarts() {
        String home = System.getenv("JAVA_HOME");
        boolean isWindows = home != null && Files.exists(Path.of(home, "bin", "java.exe"));
        try (World w = new World()) {
            Machine m = w.java(GUESTS, "Consults").arguments("oracle", "-v").environment("NAME", "value").start();
            m.registerProgram(isWindows ? "C:\\Windows\\oracle.exe" : "/usr/bin/oracle");
            w.run().holdTime().go();
            ScriptedProcess oracle = (ScriptedProcess) m.processes().get(1);
            same(List.of("oracle", "-v"), oracle.command());
            same("question\n", new String(oracle.act(Act.read(new OpenFile(oracle, 0), 100))));
            oracle.act(Act.write(new OpenFile(oracle, 1), "answer\n".getBytes()));
            oracle.act(Act.write(new OpenFile(oracle, 2), "doubt\n".getBytes()));
            oracle.act(Act.exit(3));
            w.run().until(m.outputs("waits")).go();
            if (isWindows) {
                fails(IllegalStateException.class, m.processes().get(0)::terminate);
                return;
            }
            m.processes().get(0).terminate();
            w.run().holdTime().go();
            same(143, m.status().getAsInt());
            same("answer and doubt, 3, value\nwaits\nhook\n", said(m));
        }
    }

    static void aTestPlaysTheClientOfAServer() {
        try (World w = new World()) {
            Machine server = w.java(GUESTS, "Machines").arguments("stream").name("m0").start();
            ScriptedProcess client = w.machine("m1").scriptedProcess("client");
            w.run().holdTime().go();
            Act<OpenFile> connect = client.connect(server, 7000);
            w.run().holdTime().go();
            OpenFile s = client.answer(connect);
            client.act(Act.write(s, new byte[] {7}));
            w.run().holdTime().go();
            same(2, (int) client.act(Act.read(s, 10))[0]);
            same(0, client.act(Act.read(s, 10)).length);
            same(true, server.console().contains("heard 7 from m1"));
        }
    }

    static void aScriptedProcessHasTheKernelsOtherCalls() {
        try (World w = new World()) {
            ScriptedProcess p = w.machine("m0").scriptedProcess("p");
            same(022L, p.act(Act.umask(077)));
            OpenFile file = p.act(Act.open("/tmp/f", "w"));
            p.act(Act.setAttribute("/tmp/f", "user.note", new byte[] {0, -1}));
            same(List.of("user.note"), p.act(Act.attributes("/tmp/f")));
            same(-1, (int) p.act(Act.getAttribute("/tmp/f", "user.note"))[1]);
            p.act(Act.removeAttribute("/tmp/f", "user.note"));
            fails(KernelException.class, () -> p.act(Act.getAttribute("/tmp/f", "user.note")));
            same(2L, p.act(Act.write(p.act(Act.memoryFile()), new byte[2])));
            fails(KernelException.class, () -> p.act(Act.receive(file, 1, true, false)));
        }
    }

    static String text(byte[] bytes) {
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    static void aClientAsksAServerAndGetsWhatCameBack() {
        try (World w = new World()) {
            Machine server = w.java(GUESTS, "Talks").start();
            try (World early = w.copy()) {
                String why = message(() -> early.connectClient(7000));
                same(true, why.endsWith("the server opened port 7000 only after this; run the world until it listens, and then connect"));
            }
            w.run().go();
            same(true, message(() -> w.connectClient(7001)).endsWith("nothing listens on port 7001 of this machine; open: 7000"));
            Client client = w.connectClient(7000, server);
            same("hello\n", text(client.request()));
            same("6\n", text(client.request("size é\n")));
            same("", text(client.request("size")));
            // From one moment, one request in each of two copies; the world itself does not move.
            try (World one = w.copy(); World other = w.copy()) {
                same("6\n", text(client.on(one).request(" 1\n")));
                Client bye = client.on(other);
                same("4\nbye\n", text(bye.request("\nbye\n")));
                same(Optional.of(Client.End.CLOSED), bye.ended());
            }
            same(Optional.empty(), client.ended());
            same("4\n", text(client.request("\n")));
            // Time stands still unless it may go by.
            same("", text(client.request("wait\n")));
            same("now\n4\n", text(client.request("size\n".getBytes(), Duration.ofSeconds(5), 100_000_000)));
            same(9_000_000, client.request("send 9000000\n").length);
            try (World copy = w.copy()) {
                Client resets = client.on(copy);
                same(0, resets.request("reset\n").length);
                same(Optional.of(Client.End.RESET), resets.ended());
            }
            try (World copy = w.copy()) {
                byte[] much = new byte[8_000_000];
                System.arraycopy("deaf\n".getBytes(), 0, much, 0, 5);
                same(true, message(() -> client.on(copy).request(much)).startsWith("the server does not read: "));
            }
        }
    }

    static String message(Body body) {
        try {
            body.run();
        } catch (Exception e) {
            return e.getMessage();
        }
        throw new AssertionError("it didn't fail");
    }

    /** Sends a line to a server and prints the reply, for which it waits a second. */
    static class Buys {
        public static void main(String[] args) throws java.io.IOException {
            try (java.net.Socket s = new java.net.Socket(args[0], 7000)) {
                s.setSoTimeout(1000);
                s.getOutputStream().write("buy\n".getBytes());
                System.out.println("got " + new String(s.getInputStream().readNBytes(3)));
            } catch (java.net.SocketTimeoutException e) {
                System.out.println("no reply");
            }
        }
    }

    /** Pays, and tries once more if no reply comes. */
    static class Pays {
        public static void main(String[] args) throws java.io.IOException {
            for (int i = 0; i < 2; i++) {
                try (java.net.Socket s = new java.net.Socket(args[0], 7000)) {
                    s.setSoTimeout(1000);
                    s.getOutputStream().write("pay".getBytes());
                    if (s.getInputStream().read() >= 0) {
                        return;
                    }
                } catch (java.net.SocketTimeoutException e) {
                    System.out.println("again");
                }
            }
        }
    }

    static void eachReplyOfAServerIsDroppedInTurn() {
        try (World w = new World()) {
            Server server = w.server(7000).onData((c, data) -> c.send("thanks"));
            w.java(Pays.class).arguments(server.address()).start();
            for (boolean closes : List.of(false, true)) {
                DroppedReplies<Integer> dropped = server.eachDroppedReply(copy -> {
                    copy.run().go();
                    return server.on(copy).connections().size();
                }, closes, reply -> reply.requestText().equals("pay"));
                same("""
                        dropped 1 of 1 replies, one per run; 1 differs from the baseline 1
                        without reply 1, "thanks" to "pay" on connection 0: 2""", dropped.toString());
            }
            same(0, server.connections().size());
        }
    }

    static void virtualThreadsAreListedWithTheirCalls() {
        try (World w = new World()) {
            Machine m = w.java(GUESTS, "Virtuals").start();
            w.run().until(Point.outputs("ends TERMINATED")).go().at();
            List<VirtualThread> all = m.virtualThreads();
            same(List.of("parks WAITING", "sleeps TIMED_WAITING", "enters BLOCKED", "awaits WAITING"),
                    all.stream().map(t -> t.name() + " " + t.state()).toList());
            same(true, all.get(0).on().orElseThrow().contains("CountDownLatch$Sync"));
            same(Optional.empty(), all.get(0).carrier());
            same(true, all.get(0).calls().stream().anyMatch(c -> c.className().equals("Virtuals") && c.method().equals("await")));
            // JDK 21 keeps the carrier of one that waits for a monitor.
            same(true, all.get(2).carrier().stream().allMatch(m.threads()::contains));
        }
    }

    static void aRequestIsDividedAtEveryByte() {
        try (World w = new World()) {
            w.java(GUESTS, "Commands").start();
            w.run().go();
            Client client = w.connectClient(7000);
            Splits<byte[]> splits = client.eachSplit("GET\r\nSET\r\n".getBytes(), copy -> client.on(copy).request());
            same("""
                    split 10 bytes in 10 ways, one per run; 3 differ from the baseline "<GET><SET>"
                    at 4: "<GET><><SET>"
                    at 9: "<GET><SET><>"
                    at every byte: "<GET><><SET><>"
                    first: "GET\\r" | "\\nSET\\r\\n\"""", splits.toString());
            same(3, client.eachSplit("GET\r\n".getBytes(), copy -> text(client.on(copy).request()), 2, 3, 4).runs().size());
            same(4, client.eachTruncation("GET\r\n".getBytes(), copy -> copy.run().go().reason()).runs().size());
        }
        try (World w = new World()) {
            Server server = w.server(7000);
            Machine jvm = w.java(Buys.class).arguments(server.address()).start();
            w.run().holdTime().go();
            Splits<String> splits = server.connections().get(0).eachSplit("yes".getBytes(), copy -> {
                copy.run().go();
                return said(copy.machines().get(jvm.number()));
            });
            same("got yes\n", splits.baseline());
            same(List.of(), splits.different());
            same(3, splits.runs().size());
        }
    }

    static void aWorldIsKeptInAFileUntilSomethingOfItChanges() throws java.io.IOException {
        int[] made = {0};
        java.util.function.Supplier<World> make = () -> {
            made[0]++;
            World w = new World();
            w.java(GUESTS, "Tills").start();
            return w;
        };
        String now = Long.toString(System.nanoTime());
        for (String of : List.of("a", "a", "b")) {
            try (World w = World.cached("tills " + now, make, of)) {
                w.run().go();
                same(java.util.OptionalInt.of(0), w.machines().get(0).status());
            }
        }
        same(2, made[0]);
        same(true, message(() -> World.cached("served " + now, () -> {
            World w = new World();
            w.server(7000);
            return w;
        })).startsWith("cannot keep a world with a server"));
    }

    static void aServerRepeatsARecording() throws java.io.IOException {
        String[][] chunks = {{"s", "hello\n"}, {"c", "login pid=4711\n"}, {"s", "welcome\n"}, {"c", "list\n"}, {"s", "one\ntwo\n"}, {"s", "three\n"}};
        String all = java.util.stream.Stream.of(chunks)
                .map(c -> "[\"" + c[0] + "\", \"" + java.util.HexFormat.of().formatHex(c[1].getBytes()) + "\"]")
                .collect(java.util.stream.Collectors.joining(", "));
        Path file = java.nio.file.Files.createTempFile("session", ".json");
        java.nio.file.Files.writeString(file, "[[], [" + all + "]]");
        Recording session = Recording.read(file, Recording::lines, 1);
        same(3, session.exchanges());
        same(1, session.exchangeContaining("login"));
        same(true, message(() -> session.exchangeContaining("logout")).contains("never sent \"logout\""));
        same(true, message(() -> Recording.read(file, Recording::lines, 2)).contains("no connection 2: the recording has 2"));
        try (World w = new World()) {
            Server server = w.server(7000).replay(session, session.exchangeContaining("list"));
            Client client = w.connectClient(7000, server.machine());
            // Half a request, and then its rest with the next one.
            same("hello\n", text(client.request("login pid")));
            same("0 -> \"hello\\n\"\n0 <- \"login pid\"", server.transcript());
            try (World copy = w.copy()) {
                same("welcome\n", text(client.on(copy).request("=9\nlist\n")));
                Server.Connection c = server.on(copy).connections().get(0);
                same(List.of("one\n", "two\n", "three\n"), c.held().stream().map(WorldTest::text).toList());
                c.release(1);
                same(true, server.on(copy).transcript().endsWith("0 -> \"welcome\\n\"\n0 -> \"one\\n\""));
            }
            same(List.of(), server.connections().get(0).held());
        }
        same(List.of("ab", "c"), Recording.mysqlPackets("\2\0\0\0ab\1\0\0\1c\5\0\0\2x".getBytes()).stream().map(p -> text(p).substring(4)).toList());
    }

    static void aRecordingHasWhatARealClientAndServerSent() throws Exception {
        java.net.InetAddress here = java.net.InetAddress.getLoopbackAddress();
        Path file = java.nio.file.Files.createTempDirectory("recording").resolve("session.json");
        int port;
        try (java.net.ServerSocket probe = new java.net.ServerSocket(0)) {
            port = probe.getLocalPort();
        }
        try (java.net.ServerSocket real = new java.net.ServerSocket(0, 5, here)) {
            Thread recorder = new Thread(() -> {
                try {
                    Recording.record(port, real.getLocalPort(), file);
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
            recorder.setDaemon(true);
            recorder.start();
            java.net.Socket client = null;
            while (client == null) {
                try {
                    client = new java.net.Socket(here, port);
                } catch (java.net.ConnectException notYet) {
                    Thread.sleep(20);
                }
            }
            try (java.net.Socket c = client; java.net.Socket served = real.accept()) {
                served.getOutputStream().write("hello\n".getBytes());
                same("hello\n", text(c.getInputStream().readNBytes(6)));
                c.getOutputStream().write("list\n".getBytes());
                same("list\n", text(served.getInputStream().readNBytes(5)));
                served.getOutputStream().write("LIST\n".getBytes());
                same("LIST\n", text(c.getInputStream().readNBytes(5)));
            }
        }
        while (!java.nio.file.Files.exists(file)) {
            Thread.sleep(20);
        }
        same("[[[\"s\", \"68656c6c6f0a\"], [\"c\", \"6c6973740a\"], [\"s\", \"4c4953540a\"]]]", java.nio.file.Files.readString(file));
    }

    static void aRunIsProfiledAfterItIsOver() {
        try (World w = new World()) {
            w.java(GUESTS, "Tills").start();
            fails(IllegalStateException.class, w::historyProfile);
            w.recordHistory(true);
            Profile during = w.profile(() -> w.run().go());
            same(during.bySelf(), w.historyProfile().bySelf());
        }
    }

    static void aServersReplyCanBeDelayed() {
        for (var reply : Map.of(Duration.ofMillis(500), "got yes\n", Duration.ofSeconds(2), "no reply\n").entrySet()) {
            try (World w = new World()) {
                Server server = w.server(7000).onData((c, data) -> c.send("yes", reply.getKey()));
                Machine jvm = w.java(Buys.class).arguments(server.address()).start();
                w.run().holdTime().go();
                try (World copy = w.copy()) {
                    copy.run().go();
                    same(reply.getValue(), said(copy.machines().get(jvm.number())));
                }
                w.run().go();
                same(reply.getValue(), said(jvm));
            }
        }
    }

    static void aTestPlaysAServer() {
        try (World w = new World()) {
            List<String> closed = new ArrayList<>();
            Server server = w.server(7000)
                    .onConnect(c -> c.hold(true))
                    .onData((c, data) -> c.send(text(data).equals("buy\n") ? "yes" : "no "))
                    .onClose(c -> closed.add(c.toString()));
            Machine jvm = w.java(Buys.class).arguments(server.address()).start();
            Ended ended = w.run().holdTime().go();
            same(List.of("the server on port 7000 holds 1 reply until `release` on connection 0"),
                    ended.diagnostics().stream().filter(d -> d.contains("server")).toList());
            // The copy has a server of its own, with the reply that is kept back.
            try (World late = w.copy()) {
                late.run().go();
                same("no reply\n", said(late.machines().get(jvm.number())));
                same(List.of(), server.on(late).connections().get(0).log().stream().filter(m -> !m.received()).toList());
                same(false, server.on(late).connections().get(0).isOpen());
            }
            same(true, server.connections().get(0).isOpen());
            server.connections().get(0).release();
            w.run().go();
            same("got yes\n", said(jvm));
            same("0 <- \"buy\\n\"\n0 -> \"yes\"", server.transcript());
            same(List.of("connection 0", "connection 0"), closed);
            Server.Connection c = server.connections().get(0);
            same("bu", text(c.consume(2)));
            same("y\n", text(c.unread()));
            same("buy\n", text(server.on(w).connections().get(0).log().get(0).data()));
            server.connections().get(0).hold(false);
            fails(java.io.UncheckedIOException.class, () -> server.connections().get(0).send("late"));
            w.recordHistory(true);
            same(true, message(w::undo).contains("a server that the test plays"));
        }
    }

    /** Attaches a server that sends back what it reads. {@code log} gets what it read. */
    private static void echo(World w, ScriptedProcess p, OpenFile listener, OpenFile watcher, List<String> log) {
        w.attach(p, () -> {
            for (OpenFile file : p.woken()) {
                if (file.equals(listener)) {
                    p.act(Act.watch(watcher, p.act(Act.accept(listener))));
                    continue;
                }
                byte[] data = p.act(Act.read(file, 100));
                log.add(text(data));
                if (data.length > 0) {
                    p.act(Act.write(file, data));
                } else {
                    p.act(Act.close(file));
                }
            }
        }, copy -> {
            Machine there = copy.machines().get(p.machine().number());
            ScriptedProcess twin = (ScriptedProcess) there.processes().get(0);
            echo(copy, twin, new OpenFile(twin, listener.number()), new OpenFile(twin, watcher.number()), new ArrayList<>(log));
        });
    }

    static void aRunCallsWhatIsAttachedToAScriptedProcess() {
        try (World w = new World()) {
            Machine machine = w.machine("echo");
            ScriptedProcess p = machine.scriptedProcess("echo");
            OpenFile listener = p.listen(7000);
            OpenFile watcher = p.watcher();
            p.act(Act.watch(watcher, listener));
            p.waitOn(watcher);
            List<String> log = new ArrayList<>();
            ScriptedProcess client = w.machine("client").scriptedProcess("client");
            Act<OpenFile> connect = client.connect(machine, 7000);
            same(true, message(() -> w.run().go()).contains("nothing is attached to its process"));
            echo(w, p, listener, watcher, log);
            w.run().go();
            OpenFile socket = client.answer(connect);
            client.act(Act.write(socket, "one".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            try (World copy = w.copy()) {
                copy.run().go();
                ScriptedProcess there = (ScriptedProcess) copy.machines().get(1).processes().get(0);
                same("one", text(there.act(Act.read(new OpenFile(there, socket.number()), 100))));
            }
            same(List.of(), log);
            w.run().go();
            same(List.of("one"), log);
            same("one", text(client.act(Act.read(socket, 100))));
            // No longer waiting, it is not woken.
            p.stopWaiting();
            client.act(Act.write(socket, "two".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            w.run().go();
            same(List.of("one"), log);
            // Nor by a file that isn't watched any more.
            p.act(Act.unwatch(watcher, listener));
            p.waitOn(watcher);
            w.run().go();
            same(List.of("one", "two"), log);
            w.recordHistory(true);
            same(true, message(w::undo).contains("a process that the test plays"));
        }
    }

    static void aClientTriesEverySequenceOfSomeMessages() {
        try (World w = new World()) {
            w.java(GUESTS, "Talks").start();
            w.run().go();
            Client client = w.connectClient(7000);
            client.request();
            Exchanges tree = client.eachExchange(List.of("si", "ze\n", "bye\n"), 2);
            same(3 + 2 * 3, tree.all().size());
            same("4\n", tree.get("si", "ze\\n").text());
            same(Optional.of(Client.End.CLOSED), tree.get("bye\\n").ended());
            same(List.of("si: \"\"", "  si: \"\"", "  ze\\n: \"4\\n\""), tree.toString().lines().limit(3).toList());
            // On from one of them, though the tree keeps no world.
            Client after = tree.clientAfter("si");
            same("6\n", text(after.request("ze 1\n")));
            after.world().close();

            // Messages that repeat something from the reply.
            Exchanges repeats = client.eachExchange(
                    last -> Map.of("size", ("size " + last.map(e -> e.text().strip().repeat(3)).orElse("") + "\n").getBytes()),
                    3, 10, 100_000_000);
            same(List.of("5\n", "8\n", "8\n"), repeats.all().stream().map(Exchange::text).toList());
            // A message of which a part was read as another.
            Exchanges parts = client.eachExchange(List.of("size\n", "unknown\nsize 1\nsize 2\n"), 1);
            same(1, parts.extraReplies("^\\d+$", Map.of()).size());
            fails(IllegalArgumentException.class, () -> client.eachExchange(last -> Map.of("a", "a\n".getBytes()), 3, 2, 1_000_000));
        }
    }

    static void aDatagramArrivesThatNoProgramSent() {
        try (World w = new World()) {
            w.setAddresses("m1", "10.0.0.9");
            Machine server = w.java(GUESTS, "Machines").arguments("datagram").name("m0").start();
            w.run().holdTime().go();
            w.injectDatagram(new byte[] {5}, "203.0.113.9:53", server.address() + ":7000");
            w.run().holdTime().go();
            same(true, server.console().contains("got 5 from 203.0.113.9"));
            fails(IllegalArgumentException.class, () -> w.injectDatagram(new byte[1], "m0", server.address() + ":7000"));
        }
    }

    static void aThreadStaysInTheMiddleOfAWrite() {
        try (World w = new World()) {
            Machine m = w.java(GUESTS, "Midway").arguments("over").start();
            m.setDiskLatency(Duration.ofMillis(5));
            same(Duration.ofMillis(5), m.diskLatency());
            same(java.util.OptionalLong.empty(), m.diskBandwidth());
            m.limitDiskBandwidth(1_000_000);
            same(java.util.OptionalLong.of(1_000_000), m.diskBandwidth());
            m.limitDiskBandwidth(0);
            same("main", w.copy().run().until(Point.starts("Thread-0")).go().at().name().orElseThrow());
            EmulatedThread writer = w.run().until(Point.begins("Thread-0")).go().at();
            EmulatedThread reader = w.run().hold(writer).until(Point.begins("Thread-1")).go().at();
            same(Optional.empty(), writer.fileSyscall());
            while (!writer.nextStep().startsWith("write fd")) {
                writer.step();
            }
            Syscall write = writer.fileSyscall().orElseThrow();
            same(List.of("write", 12L), List.of(write.call(), write.size()));
            // That is all of it.
            fails(NotReachedException.class, () -> writer.stepIo(12));
            if (System.getenv("JAVA_HOME") == null || Files.exists(Path.of(System.getenv("JAVA_HOME"), "lib", "libjava.so"))) {
                writer.stepIo(5);
                reader.runAlone();
                w.run().go();
                same("wrote 12 | bbbbbaaaaaaa | bbbbbbbbbbbb\n", m.console());
            }
        }
    }

    static void theClocksAndPendingStoresOfAMachineAreTold() {
        try (World w = new World()) {
            Machine m = w.java(GUESTS, "Buffers").memory("arm").start();
            EmulatedThread a = w.run().until(Point.begins("Thread-0")).go().at();
            ClockState before = m.clock();
            a.until(Point.store("Buffers.x")).step();
            ClockState after = m.clock();
            // No time goes by while threads run, unless a pace is set.
            same(0L, before.cyclesPerStep());
            same(before.cycles(), after.cycles());
            same(after.monotonic().minus(before.monotonic()), Duration.between(before.wallClock(), after.wallClock()));
            w.advanceTime(Duration.ofSeconds(2));
            same(2L, m.clock().monotonic().minus(after.monotonic()).toSeconds());
            m.flushStores();
            same(0, a.pendingStores());
        }
    }

    static void eachMachineHasItsOwnClocksAndTimeStopsAtEachPendingEvent() {
        try (World w = new World()) {
            Instant start = Instant.parse("2028-02-29T23:59:50Z");
            Machine a = w.java(GUESTS, "SleepsOnce").arguments("3000").startTime(start).start();
            Machine b = w.java(GUESTS, "SleepsOnce").arguments("1000").start();
            same(start, a.clock().wallClock());
            w.run().holdTime().go();
            same(List.of(b, a), w.pendingEvents().stream().map(PendingEvent::machine).toList());
            same(PendingEvent.Kind.THREAD, w.advanceToNextEvent().orElseThrow().kind());
            same("", said(b));
            w.run().holdTime().go();
            same("awake\n", said(b));
            // Of this machine alone, and no thread runs.
            Duration before = b.clock().monotonic();
            a.advanceClock(Duration.ofSeconds(5));
            same(before, b.clock().monotonic());
            same("", said(a));
            a.setWallClock(start);
            a.shiftWallClock(Duration.ofSeconds(-1));
            same(start.minusSeconds(1), a.clock().wallClock());
            w.run().holdTime().go();
            same("awake\n", said(a));
            same(Optional.empty(), w.advanceToNextEvent());
        }
    }

    static void timeThatPassesIsTheSameOnEveryMachineApartFromDrift() {
        try (World w = new World()) {
            Machine busy = w.java(GUESTS, "SpinsOn").pace(1000).start();
            Machine other = w.java(GUESTS, "SleepsOnce").arguments("60000").start();
            Duration a = busy.clock().monotonic();
            Duration b = other.clock().monotonic();
            same(Ended.Reason.TIME, w.run().drift(other, 100).advanceTime(Duration.ofMillis(10)).reason());
            same(Duration.ofMillis(10), busy.clock().monotonic().minus(a));
            same(Duration.ofNanos(10_001_000), other.clock().monotonic().minus(b));
        }
    }

    static void aNetworkSummaryShowsWhatBecameOfTheData() {
        try (World w = new World()) {
            w.observe(true);
            w.java(GUESTS, "Backlog").arguments("wrong").start();
            w.run().until(Point.text("send")).go().at().step();
            w.run().until(Point.text("send")).go().at().fail("EAGAIN");
            w.run().go();
            NetworkSummary all = w.networkSummary();
            same(List.of("number 2"), all.neverSent().stream().map(NetworkSummary.Datagram::text).toList());
            same(List.of("number 5"), all.resent().stream().map(NetworkSummary.Datagram::text).toList());
            same(true, all.undelivered().isEmpty() && all.flows().isEmpty() && !all.isClean());
            same(true, all.toString().contains("failed and never sent: 1\n  "));
            same(true, all.toString().contains(" \"number 2\": sent 0, failed 1, received 0, pending 0"));
        }
        try (World w = new World()) {
            w.observe(true);
            w.java(GUESTS, "Stuck").arguments("closed").start();
            w.run().go();
            NetworkSummary.Flow flow = w.networkSummary().dropped().get(0);
            same(List.of(1000L, 400L, 600L), List.of(flow.written(), flow.read(), flow.dropped()));
        }
    }

    static void aProfileShowsWhereTheStepsWent() throws IOException {
        try (World w = new World()) {
            w.java(GUESTS, "Loop").start();
            EmulatedThread main = w.run().until(Point.method("Loop.main")).go().at();
            Ended[] ended = new Ended[1];
            Profile profile = w.profile(() -> ended[0] = w.run().go());
            same(true, Math.abs(profile.steps() - ended[0].steps()) <= 1009);
            same("Loop.main", profile.bySelf().keySet().iterator().next());
            // The JVM's own steps at the end are in no method of the program.
            same(true, profile.byTotal().get("Loop.main") > 0.99 * profile.steps());
            same(Set.of("main"), profile.byThread().keySet());
            same(true, profile.toString().matches("(?s)[\\d,]+ steps: .*% own.*\n    self   total  method\n.*Loop\\.main.*"));
            Path file = Files.createTempFile("profile", ".txt");
            profile.save(file);
            same(true, Files.readString(file).matches("(?s)(main;[^\n]* \\d+\n)+"));
            Files.delete(file);
            same("no steps", w.profile(() -> {}).toString());
        }
    }

    static void eachThreadsViewOfAFieldIsTold() {
        try (World w = new World()) {
            Machine m = w.java(GUESTS, "Buffers").memory("arm").start();
            EmulatedProcess jvm = m.processes().get(0);
            EmulatedThread a = w.run().until(Point.begins("Thread-0")).go().at();
            EmulatedThread b = w.run().hold(a).until(Point.begins("Thread-1")).go().at();
            a.until(Point.store("Buffers.x")).step();
            Views x = jvm.views("Buffers.x");
            same(1L, x.inMemory());
            same(List.of(1L), x.of(a).mayLoad());
            same(List.of(1L, 0L), x.of(b).mayLoad());
            same(List.of(), x.of(b).pendingStores());
            same(jvm.addressOf("Buffers.x"), x.address());
            same(true, jvm.pendingViews().stream().anyMatch(v -> v.toString().equals(x.toString())));
            same(List.of("Buffers.x"), jvm.pendingViews(5, false).stream().map(Views::name).toList());
            same(jvm.pendingViews().getLast().address(), jvm.pendingViews(1, true).getFirst().address());
            fails(IllegalArgumentException.class, () -> jvm.views("Buffers.nothing"));
        }
        try (World w = new World()) {
            EmulatedProcess jvm = w.java(GUESTS, "Buffers").memory("plain").start().processes().get(0);
            w.run().until(Point.store("Buffers.x")).go();
            same(List.of(), jvm.pendingViews());
        }
    }

    static void aTimelineShowsWhenEachThreadRan() {
        try (World w = new World()) {
            w.java(GUESTS, "Tills").start();
            fails(IllegalStateException.class, w::timeline);
        }
        try (World w = new World()) {
            w.java(GUESTS, "Tills").start();
            w.recordHistory(true);
            w.run().go();
            Timeline timeline = w.timeline(40);
            Timeline.ThreadTimeline main = timeline.threads().get(0);
            same(Optional.of("main"), main.name());
            same(true, main.spans().stream().map(Timeline.Span::state).toList().containsAll(List.of("RUNNING", "WAITING")));
            same(true, timeline.toString().matches("(?s)steps 0 to \\d+, .*\\nmain +[#+.WT]{1,40}\\n.*"));
        }
    }

    static void theMonitorsOfAWorldAreListed() {
        try (World w = new World()) {
            w.java(GUESTS, "Letters").start();
            EmulatedThread reader = w.run().until(Point.method("Letters.read")).go().at();
            reader.until(Point.store("Letters.sum"));
            MonitorState held = w.monitors().stream().filter(m -> m.owner().equals(Optional.of(reader))).findFirst().orElseThrow();
            same(1, held.entryCount());
            same("Letters.class: owned by thread 0/0/1 reader", held.toString());
            EmulatedThread main = w.machines().get(0).processes().get(0).threads().get(0);
            same(true, w.monitors().stream().anyMatch(m -> m.owner().isEmpty() && m.waiting().equals(List.of(main))));
        }
    }

    static void aMachineHasIpv6IfItIsToldTo() {
        for (boolean on : new boolean[] {false, true}) {
            try (World w = new World()) {
                Machine jvm = w.java(GUESTS, "BothKinds").ipv6(on).start();
                w.run().go();
                same(on, said(jvm).startsWith("every address of \"localhost\": [localhost/127.0.0.1, localhost/0:0:0:0:0:0:0:1]\n"));
            }
        }
    }

    static void machinesWithIpv6FindEachOtherByIt() {
        try (World w = new World()) {
            Machine db = w.java(GUESTS, "NearSix").ipv6(true).name("db").arguments("serves").start();
            Machine other = w.java(GUESTS, "NearSix").ipv6(true).arguments("other.example").start();
            same("fd00::1", db.ipv6Address().get());
            same(false, w.java(GUESTS, "NearSix").start().ipv6Address().isPresent());
            w.setAddresses("other.example", "fd00::1", db.address());
            w.run().only(db.main()).until(Point.text("accept")).go();
            w.run().maxSteps(30_000_000).go();
            same(true, other.console().contains("a stream by IPv6: 16 fd00:0:0:0:0:0:0:2 other.example/[fd00:0:0:0:0:0:0:1]:8000"));
        }
    }

    static void whatKeepsAClassLoaderIsListed() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Plugins").autoCollect(true).start();
            jvm.main().until(Point.method("java.lang.System.gc"));
            List<String> path = jvm.gcRootPath(jvm.object("Plugins.last").object("referent"));
            same("Plugins.atExit", path.get(0));
            same(true, path.get(path.size() - 1).startsWith("Plugins$PluginLoader@"));
        }
    }

    /** The one thread has stored the high half when the other loads both. */
    static void aLongComesInTwoHalvesOn32Bits() {
        try (World w = new World()) {
            Machine jvm;
            try {
                jvm = w.java(GUESTS, "TwoWords").arguments("static").bits(32).start();
            } catch (RuntimeException e) {
                // JAVA_HOME's JDK is this computer's, and that may be one for macOS or Windows.
                same(true, e.getMessage().contains("needs a JDK for Linux"));
                return;
            }
            EmulatedThread a = jvm.begin("Thread-0").until(Point.store("TwoWords.all")).accessHighFirst();
            jvm.begin("Thread-1", a).runAlone();
            w.run().go();
            same("ffffffff00000000\n", said(jvm));
        }
    }

    /** Both are woken for the one reference, and OpenJ9 lets the second go on without. */
    static void twoThreadsRemoveFromAQueueOfOpenJ9s() {
        try (World w = new World()) {
            String folder = Path.of(GUESTS).resolveSibling("openj9").resolve("classes").toString();
            Machine jvm;
            try {
                jvm = w.java(folder, "Removes").jvm("openj9").start();
            } catch (RuntimeException e) {
                same(true, e.getMessage().contains("is here only for Linux on 64 bits"));
                return;
            }
            w.run().go();
            same("a reference: 1, nothing: 1\n", said(jvm));
        }
    }

    static void bothReadZeroWhenTheirStoresWait() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Buffers").memory("x86").start();
            EmulatedThread a = jvm.begin("Thread-0").until(Point.load("Buffers.y")).step();
            EmulatedThread b = jvm.begin("Thread-1", a).until(Point.load("Buffers.x")).step();
            same(0L, jvm.staticField("Buffers.x"));
            same("lambda$main$1", b.calls().get(0).method());
            w.run().go();
            same("0,0\n", said(jvm));
        }
    }

    static void aCopyGoesItsOwnWayAndASavedWorldIsTheSame() throws IOException {
        Path file = Files.createTempFile("half", ".world");
        try (World w = new World()) {
            w.java(GUESTS, "Buffers").start();
            same("main", w.run().until(Point.line("Buffers", 16)).go().at().name().get());
            try (World other = w.copy()) {
                same(true, w.stateEquals(other));
                w.run().go();
                same(false, w.stateEquals(other));
                other.save(file);
                try (World again = World.load(file)) {
                    again.run().go();
                    same(true, again.stateEquals(w));
                }
            }
        } finally {
            Files.delete(file);
        }
    }

    static void theDiskTellsAllThatAPowerCutCanLeave() {
        for (String main : List.of("Careful", "Careless")) {
            try (World w = new World()) {
                Machine jvm = w.java(GUESTS, main).disk("ext4").start();
                jvm.writeFile("/data/state", "old".getBytes());
                for (Optional<String> own; (own = w.possibleSteps().stream().filter(s -> s.matches("(send|page|commit) .*")).findFirst()).isPresent(); ) {
                    w.step(own.get());
                }
                w.run().holdDisk().go();
                var found = new TreeSet<String>();
                jvm.afterPowerCuts("/data", 1000).forEach(files -> found.add(new String(files.get("/data/state"))));
                same(main.equals("Careful") ? Set.of("old", "new") : Set.of("old", "new", "\0\0\0"), found);
                fails(IllegalArgumentException.class, () -> jvm.afterPowerCuts("/data", 1));
                Set<String> some = new TreeSet<>();
                jvm.afterRepresentativePowerCuts("/data").forEach(files -> some.add(new String(files.get("/data/state"))));
                same(found, some); // As little waits here as there are kinds of it.
                for (Map<String, byte[]> files : jvm.afterPowerCuts("/data", 1000)) {
                    try (World again = w.copy()) {
                        Machine second = again.machines().get(0);
                        second.failPower("/data", files);
                        same(new String(files.get("/data/state")), new String(second.readFile("/data/state").get()));
                        again.run().go();
                        same("new", new String(second.readFile("/data/state").get()));
                    }
                }
            }
        }
    }

    static void eachCallThatChangesAFileFailsOnce() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Reports").start();
            Function<World, String> says = world -> {
                world.run().go();
                return world.machines().get(0).console().strip();
            };
            FaultSweep<String> sweep = w.eachFailedSyscall(says, "ENOSPC");
            same("saved", sweep.baseline());
            same(List.of("make directory", "create", "write", "sync"), sweep.calls().stream().map(Syscall::call).toList());
            same(List.of(3, 4), sweep.different().stream().map(r -> r.where().get().number()).filter(n -> n > 2).toList());
            same(true, sweep.toString().contains(" of 4 calls that change files, one per run, with ENOSPC; "));
            same(true, sweep.toString().replace("C:", "").replace('\\', '/').contains("call 3, write of 6000 bytes, /app/data/report at Reports.main:"));
            // What an assertion says is an outcome too.
            FaultSweep<Object> asserts = w.eachFailedSyscall(world -> {
                same("saved", says.apply(world));
                return null;
            }, "ENOSPC", call -> call.call().equals("write"));
            same(1, asserts.runs().size());
            same(AssertionError.class, asserts.different().get(0).error().getClass());
            // The world itself did not move.
            same("", jvm.console());
        }
    }

    static void eachStateThatAPowerCutCanLeaveIsTried() {
        for (String main : List.of("Careful", "Careless")) {
            try (World w = new World()) {
                Machine jvm = w.java(GUESTS, main).disk("ext4").start();
                jvm.writeFile("/data/state", "old".getBytes());
                FaultSweep<String> sweep = jvm.eachPowerCut("/data", world -> {
                    Machine again = world.machines().get(0);
                    int before = again.console().length();
                    world.run().go();
                    return again.console().substring(before).lines().findFirst().orElse("");
                });
                same("read new", sweep.baseline());
                Set<String> outcomes = sweep.runs().stream().map(FaultRun::outcome).collect(Collectors.toSet());
                same(main.equals("Careful") ? Set.of("read old", "read new") : Set.of("read old", "read new", "read 000"), outcomes);
                same(main.equals("Careful") ? 6 : 9, sweep.runs().size());
                same(Optional.empty(), sweep.runs().get(sweep.runs().size() - 1).where());
            }
        }
    }

    static void eachReadIsCutShortOnce() {
        for (boolean careful : List.of(false, true)) {
            try (World w = new World()) {
                Machine jvm = w.java(GUESTS, "Frames").arguments(careful ? new String[] {"careful"} : new String[0]).start();
                ScriptedProcess client = w.machine("client").scriptedProcess("client");
                w.run().holdTime().go();
                Act<OpenFile> connect = client.connect(jvm, 7000);
                w.run().holdTime().go();
                OpenFile socket = client.answer(connect);
                client.act(Act.write(socket, new byte[] {4, 'a', 'b', 'c', 'd', 2, 'x', 'y'}));
                client.act(Act.close(socket));
                FaultSweep<String> sweep = w.eachShortIo(world -> {
                    world.run().go();
                    return said(world.machines().get(0));
                }, 1, call -> call.call().equals("read"));
                same("abcd\nxy\n", sweep.baseline());
                same(2, sweep.runs().size());
                same(careful ? 0 : 2, sweep.different().size());
            }
        }
    }

    static void ofAnArrayOnlyWhatIsAskedForIsRead() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Vast").options("-Xmx31g").start();
            w.run().go();
            EmulatedObject numbers = (EmulatedObject) jvm.staticField("Vast.numbers");
            same("long[]", numbers.className());
            same(2_000_000_000, numbers.length());
            same(List.of(0L, 42L), numbers.elements(1_999_999_998, 2_000_000_000));
            fails(IndexOutOfBoundsException.class, () -> numbers.elements(1_999_999_999, 2_000_000_001));
        }
    }

    static void callsLeadToObjects() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Buffers").start();
            var call = jvm.main().until(Point.line("Buffers.main", 16)).calls().get(0);
            same("Buffers.main:16", call.toString());
            same(List.of(), ((EmulatedObject) call.local(0)).elements());
            EmulatedObject thread = (EmulatedObject) call.local(1);
            same("java.lang.Thread", thread.className());
            same("Thread-0", thread.get("name"));
            same(5L, thread.object("holder").get("priority"));
            same(true, jvm.look("memory").contains("java.lang.Thread@"));
            same(true, jvm.look("heap").contains("  java.lang.Thread\n"));
            same("\"m0\"", w.state("machines/0/name", 0));
            same(true, w.state("", 1).contains("\"machines\":{\"...\":\"1 entry\"}"));
            fails(IllegalArgumentException.class, () -> w.state("nothing", 1));
            fails(IllegalArgumentException.class, () -> thread.get("nothing"));
        }
    }

    static void aFieldCanBeAChar() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Corners").arguments("record").start();
            w.run().go();
            same('9', jvm.staticField("Corners.LETTER"));
        }
    }

    static void aSystemCallFailsOrDoesOnlyAPart() {
        String home = System.getenv("JAVA_HOME");
        if (home != null && Files.exists(Path.of(home, "bin", "java.exe"))) {
            // Windows writes to a file all or nothing.
            return;
        }
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Refused").arguments("channel").start();
            EmulatedThread main = jvm.main().until(Point.method("Refused.asks")).until(Point.text("write fd"));
            same("ENOSPC", main.possibleErrors().get(0));
            main.shortIo(3);
            same(List.of(), main.possibleErrors());
            main.until(Point.method("Refused.asks")).until(Point.text("write fd")).fail("ENOSPC");
            w.run().go();
            same("channel: 3 of 10\nagain: java.io.IOException: No space left on device\n", jvm.console());
        }
    }

    static void aRunUnderChaosIsTheSameForTheSameSeed() {
        java.util.Set<String> ends = new java.util.HashSet<>();
        for (int seed = 0; seed < 12; seed++) {
            String[] said = new String[2];
            for (int i = 0; i < 2; i++) {
                try (World w = new World()) {
                    Machine jvm = w.java(GUESTS, "Hasty").start();
                    w.run().chaos(seed).go();
                    said[i] = jvm.console();
                }
            }
            same(said[0], said[1]);
            ends.add(said[0]);
        }
        // How many there are depends on the JDK of the system.
        same(true, ends.size() > 1);
    }

    static void aPolicyForARunAndForAWorld() {
        Policy byPriority = new Policy().quantum(50).priority("main", 9).priority("c", 2).priority("b", 1);
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Turns").start();
            w.setPolicy(byPriority);
            World other = w.copy();
            w.run().go();
            same("cccbbbaaa", jvm.console());
            same(byPriority.toString(), w.policy().toString());
            other.run().policy(new Policy().untilBlocked()).go();
            same("aaabbbccc", other.machines().get(0).console());
            same("chaos=7 threads=round-robin", Policy.chaos(7).threads("round-robin").toString());
            other.setPolicy(Policy.parse(" network=delayed  priority=my%20;pool-*:2 "));
            same(new Policy().priority("my pool-*", 2).network("delayed").toString(), other.policy().toString());
            other.setPolicy(new Policy());
            same("", other.policy().toString());
            fails(IllegalArgumentException.class, () -> w.setPolicy(new Policy().network("slow")));
        }
    }

    static void aWorldFromAFile() throws IOException {
        Path file = Files.createTempFile("world", ".json");
        String classes = Path.of(GUESTS).toAbsolutePath().toString().replace("\\", "\\\\");
        Files.writeString(file, "{\"format\": 1, \"policy\": \"quantum=50\", \"machines\": [{\"main\": \"Turns\", \"class_path\": [\"" + classes
            + "\"], \"files\": {\"/a\": {\"text\": \"1\"}}}]}");
        try (World w = World.fromFile(file); World again = World.fromFile(file, Map.of("main", "Nowhere \"\n", "options", List.of("-Da=b")))) {
            same("quantum=50", w.policy().toString());
            w.run().policy(new Policy()).go();
            same("aaabbbccc", w.machines().get(0).console());
            again.run().go();
            same(true, again.machines().get(0).console().contains("Nowhere \""));
        }
        fails(IllegalArgumentException.class, () -> World.fromFile(file, Map.of("memry", "x86")));
        fails(IllegalArgumentException.class, () -> World.fromFile(file, Map.of("seed", 1.5)));
        Files.delete(file);
    }

    static void aParkEndsForNoReason() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Hasty").start();
            EmulatedThread main = jvm.main().until(Point.method("Hasty.main")).until(Point.method("LockSupport.park"));
            w.run().only(main).go();
            main.spuriousWakeup();
            w.run().only(main).go();
            same(true, jvm.console().contains("one park: false"));
        }
    }

    static void aNameHasTwoAddressesAndTheProcessorsChange() {
        try (World w = new World()) {
            Machine db = w.java(GUESTS, "Surprised").name("db").arguments("listens").start();
            same("10.0.0.1", db.address());
            Machine client = w.java(GUESTS, "Surprised").arguments("name").start();
            w.setAddresses("db.example", "10.0.0.99", db.address());
            Machine jvm = w.java(GUESTS, "Surprised").processors(8).arguments("processors").start();
            jvm.main().until(Point.method("Surprised.between"));
            jvm.setProcessors(2);
            w.run().go();
            same("8 2", String.join(" ", jvm.console().split("\\s+")));
            same(true, client.console().contains("db.example/" + db.address() + " answers"));
        }
    }

    static void filesKeepEachByte() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Buffers").start();
            byte[] all = new byte[256];
            for (int i = 0; i < all.length; i++) {
                all[i] = (byte) i;
            }
            jvm.writeFile("/app/all", all);
            same(Optional.of(true), jvm.readFile("/app/all").map(b -> java.util.Arrays.equals(b, all)));
            same(Optional.empty(), jvm.readFile("/none"));
        }
    }

    static void faultsAreListedAndAPartitionIsHealed() {
        try (World w = new World()) {
            Machine a = w.java(GUESTS, "Hello").start();
            Machine b = w.java(GUESTS, "Hello").start();
            Machine c = w.java(GUESTS, "Hello").start();
            List<Fault> faults = w.faults();
            same(true, faults.contains(new Fault("machine", "power 0", w.describe("power 0"))));
            same(true, faults.stream().anyMatch(f -> f.part().equals("process") && f.step().equals("kill 0/0")));
            w.partition(List.of(a, b));
            same(List.of("mend 0/2", "mend 1/2", "mend 2/0", "mend 2/1"),
                    w.faults().stream().map(Fault::step).filter(s -> s.startsWith("mend ")).sorted().toList());
            w.heal();
            same(0L, w.faults().stream().filter(f -> f.step().startsWith("mend ")).count());
            // A bit of a file flips on the drive, and the step is one of the world's script.
            a.writeFile("/data", new byte[] {1, 2, 3});
            a.flipBit("/data", 1, 0);
            same(Optional.of((byte) 3), a.readFile("/data").map(d -> d[1]));
            fails(IllegalStateException.class, () -> a.flipBit("/data", 3, 0));
            fails(IllegalStateException.class, () -> a.flipBit("/nothing", 0, 0));
        }
    }

    static void aStoreCanBePutOffOnArm() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Buffers").memory("arm").start();
            EmulatedThread a = jvm.begin("Thread-0").until(Point.store("Buffers.x")).defer();
            same(true, w.possibleSteps().contains("late " + a.id() + "/0/0"));
            fails(NotReachedException.class, () -> jvm.main().defer());
        }
    }

    static void threadsAreTakenAsTheyBeginAndRunToTheirEnd() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Buffers").start();
            List<EmulatedThread> both = jvm.beginAll("Thread-1", "Thread-0");
            same("0/0/2", both.get(0).id());
            Ended ended = w.run().until(both.get(0), Point.ends()).hold(both.get(1)).go();
            same(both.get(0).id(), ended.at().id());
            fails(NotReachedException.class, () -> jvm.beginAll("Thread-7"));
        }
    }

    /** Whether JAVA_HOME's JDK, whose system the machines have, is one for Linux. */
    static boolean isForLinux() {
        String home = System.getenv("JAVA_HOME");
        if (home == null) home = System.getProperty("java.home");
        try {
            return Files.readString(Path.of(home, "release")).contains("OS_NAME=\"Linux\"");
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    static void aProgramAsksTheTerminalAndItsScreenCanBeRead() {
        try (World w = new World()) {
            Machine a = w.java(GUESTS, "CursorAsks").start();
            if (!isForLinux()) {
                fails(IllegalArgumentException.class, () -> a.setTerminal(20, 6));
                return;
            }
            a.setTerminal(20, 6);
            w.run().go();
            same(List.of("", "  [2;3R", "", "", "", ""), a.screen());
            same(new Machine.Cursor(2, 0), a.cursor());
        }
    }

    static void aRunGoesOnUntilAMachineSaysSomethingAndLinksAreCutAndMended() {
        try (World w = new World()) {
            Machine a = w.java(GUESTS, "Echo").start();
            Machine b = w.java(GUESTS, "Echo").start();
            a.sendInput("one\n");
            b.sendInput("one\ntwo\n");
            same("1/0/0", w.run().until(b.outputs("said two")).go().at().id());
            w.run().go();
            same(Ended.Reason.IDLE, w.run().until(Point.outputs("one")).go().reason());
            try (World before = w.copy()) {
                w.disconnect(a, b);
                same(false, w.stateEquals(before));
                w.reconnect(a, b);
                same(true, w.stateEquals(before));
                w.setLatency(a, b, Duration.ofMillis(50));
                same(List.of("latency 50 ms", "latency 50 ms"), a.look("links").lines()
                        .map(l -> l.replaceAll(".*, ", "")).toList());
                w.setLatency(a, b, Duration.ZERO);
                w.setBandwidth(a, b, 1000);
                same(true, a.look("links").contains(": open, bandwidth 1000 bytes/s\n"));
                w.setBandwidth(a, b, 0);
                same(true, w.stateEquals(before));
                // One way is cut already.
                w.step("cut 0/1");
                w.disconnect(a, b);
                w.step("mend 1/0");
                w.reconnect(a, b);
                same(true, w.stateEquals(before));
            }
        }
    }

    static void whatASocketSendsCanStayOnItsWay() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Connections").arguments("overtaken").start();
            jvm.beginAll("Thread-0", "Thread-1");
            same(Ended.Reason.IDLE, w.run().holdNetwork().go().reason());
            same("0, 0 | 1, 1\n", said(jvm));
            same(true, w.possibleSteps().stream().anyMatch(s -> s.startsWith("arrive ")));
        }
    }

    static void aLoopIsCompiledAndItsCodeThrownAway() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Hashed").options("-XX:-UseSHA512Intrinsics").start();
            same("element", jvm.intrinsics().get("UseSHA256Intrinsics"));
            same("off", jvm.intrinsics().get("UseSHA512Intrinsics"));
            jvm.intrinsic("all", true);
            jvm.intrinsic("UseSHA256Intrinsics", false);
            jvm.intrinsic("UseCRC32Intrinsics", "whole");
            same("off", jvm.intrinsics().get("UseSHA256Intrinsics"));
            same("element", jvm.intrinsics().get("UseSHA512Intrinsics"));
            same("whole", jvm.intrinsics().get("UseCRC32Intrinsics"));
            fails(IllegalArgumentException.class, () -> jvm.intrinsic("UseSHA", false));
            Map<String, String> before = jvm.intrinsics();
            jvm.sequentiallyConsistent(true);
            try (var quick = jvm.fastForward()) {
                same("whole", jvm.intrinsics().get("zlib"));
            }
            same(before, jvm.intrinsics());
            w.run();
        }

        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Moves$Waits").start();
            EmulatedThread a = jvm.begin("Thread-0").until(Point.method("Moves$Waits.a"));
            List<String> made = a.compileLoop("loop=1", "loop:nowhere=0");
            same(true, made.get(1).startsWith("loop 1 of "));
            same(true, jvm.code("Moves$Waits.a").contains("compiled from 0 with " + made.get(0)));
            jvm.discardCode("Moves$Waits.a");
            fails(IllegalStateException.class, () -> jvm.discardCode("Moves$Waits.a"));
            fails(IllegalArgumentException.class, () -> jvm.compile("Moves$Waits.a", "loops=1"));
            jvm.compileC1("Moves$Waits.a");
            same(true, jvm.code("Moves$Waits.a").contains("compiled from 0 quickly"));
            jvm.compile("Moves$Waits.b");
            same(true, jvm.uncompiled("Moves$Waits.b").stream().allMatch(p -> p.startsWith("unresolved: Moves$Waits.b:")));
            w.run().go();
            same(0, jvm.status().getAsInt());
            fails(NotReachedException.class, () -> a.loadOlder(1));
        }

        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Copying").start();
            jvm.intrinsic("java.lang.System.arraycopy", "vector");
            EmulatedThread copier = jvm.begin("copier").until(Point.text("store int[]"));
            copier.accessElementFirst(7).accessElementFirst(0);
            same("[1, 0, 0, 0, 0, 0, 0, 1, 0, 0]", ((EmulatedObject) jvm.staticField("Copying.TO")).elements().toString());
            fails(NotReachedException.class, () -> copier.accessElementFirst(7));
        }
    }

    static void aQuirkIsSwitchedOff() {
        try (World w = new World()) {
            same(true, w.java(GUESTS, "Hello").start().quirks().get("c1-keeps-own-stores"));
            Machine other = w.java(GUESTS, "Hello").quirk("c1-keeps-own-stores", false).start();
            same(false, other.quirks().get("c1-keeps-own-stores"));
            fails(IllegalArgumentException.class, () -> w.java(GUESTS, "Hello").quirk("none", true).start());
        }
    }

    static void aFullDiskTakesAPartOfAWrite() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Full").arguments("/tmp").start();
            jvm.limitDiskSpace(1);
            w.run().go();
            // JAVA_HOME's JDK may be one for macOS or Windows, which write nothing of what doesn't fit.
            boolean linux = jvm.quirks().containsKey("linux-listener-end");
            String first = jvm.console().lines().findFirst().orElseThrow();
            same(true, linux ? first.equals("a: 4096") : first.startsWith("a: java.io.IOException: "));
            same(true, jvm.console().contains("b in part: java.io.IOException: "));
        }
    }

    static void aProcessCanHaveSoManyFilesOpen() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "OpenLimit").arguments("full").start();
            jvm.limitOpenFiles(64);
            w.run().go();
            same(true, jvm.console().contains("  FileInputStream: java.io.FileNotFoundException: FILE ("));
            jvm.limitOpenFiles(-1);
        }
    }

    static void aWrongUseOfNativeMemoryIsAnErrorOrIsReported() {
        for (boolean goesOn : new boolean[] {false, true}) {
            try (World w = new World()) {
                Machine jvm = w.java(GUESTS, "OffHeap").arguments("store after free").start();
                jvm.checkNativeMemory(goesOn, false, false);
                EmulatedThread main = jvm.main().until(Point.line("OffHeap.main", 43));
                NativeBlock block = jvm.nativeBlocks().stream().filter(b -> b.size() == 24).findFirst().orElseThrow();
                same("main", block.thread());
                same(false, block.mapped());
                same(true, block.calls().get(block.calls().size() - 1).startsWith("OffHeap.main("));
                main.until(Point.freesMemory(block.address()));
                same(true, jvm.nativeBlocks().contains(block));
                same(24, jvm.readMemory(block.address(), 24).length);
                same("amd64 plain", jvm.architecture() + " " + jvm.memoryModel());
                if (goesOn) {
                    w.run().go();
                    same("1", jvm.console().strip());
                } else {
                    fails(NativeMemoryException.class, () -> w.run().go());
                }
                same(true, jvm.nativeMemoryErrors().get(0).startsWith("native memory error: use after free: store of 4 bytes at "));
                same(false, jvm.nativeBlocks().contains(block));
            }
        }
    }

    static void anObjectCanFailToBeMade() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Buffers").start();
            jvm.main().until(Point.creates("java.lang.Thread")).fail();
            w.run().go();
            same(true, jvm.console().contains("java.lang.OutOfMemoryError: Java heap space"));
        }
    }

    static void whatCannotHappenIsAnError() {
        World w = new World();
        Machine jvm = w.java(GUESTS, "Buffers").start();
        fails(NotReachedException.class, () -> jvm.begin("Thread-0").until(Point.method("Buffers.main")));
        same(DeterminoException.class, NotReachedException.class.getSuperclass());
        same(DeterminoException.class, NotModelledException.class.getSuperclass());
        fails(IllegalStateException.class, () -> w.step("9/9/9"));
        fails(IllegalArgumentException.class, () -> w.step("nonsense"));
        fails(IllegalArgumentException.class, () -> jvm.staticField("Buffers.none"));
        fails(IllegalArgumentException.class, () -> w.java(GUESTS, "Buffers").memory("none").start());
        w.close();
        w.close();
        // Another world doesn't take its place.
        try (World other = new World()) {
            other.java(GUESTS, "Buffers").start();
            fails(IllegalArgumentException.class, w::possibleSteps);
        }
    }

    /** Two threads, each with worlds of its own, and one that both use. */
    static void threadsCanUseWorldsAtOnce() throws Exception {
        try (World shared = new World()) {
            Machine jvm = shared.java(GUESTS, "Buffers").start();
            var failed = new java.util.concurrent.atomic.AtomicReference<Throwable>();
            Runnable body = () -> {
                for (int i = 0; i < 20; i++) {
                    try (World mine = shared.copy()) {
                        mine.run().go();
                        same("0,1\n", said(mine.machines().get(0)));
                        jvm.look("threads");
                    }
                }
            };
            Thread[] all = {new Thread(body), new Thread(body)};
            for (Thread t : all) {
                t.setUncaughtExceptionHandler((x, e) -> failed.set(e));
                t.start();
            }
            for (Thread t : all) {
                t.join();
            }
            if (failed.get() != null) {
                throw new AssertionError(failed.get());
            }
        }
    }

    /** The program of tests/guests/debugged, compiled with its lines and names. */
    static Machine till(World w) {
        return w.java(Path.of(GUESTS).resolveSibling("debugged").resolve("files").toString(), "shop.Till").start();
    }

    static String place(Call c) {
        return c.method() + ":" + c.line().orElse(-1);
    }

    static void anInterruptEndsALongRunAndTheWorldGoesOn() {
        try (World w = new World()) {
            w.java(GUESTS, "Sweeps").start();
            Thread.currentThread().interrupt();
            Ended ended = w.run().maxSteps(30_000_000).go();
            same(true, Thread.interrupted());
            same(Ended.Reason.INTERRUPTED, ended.reason());
            same(true, ended.steps() < 1_000_000);
            same(Ended.Reason.LIMIT, w.run().maxSteps(200_000).go().reason());
            // Without a limit it would go on for good.
            Thread.currentThread().interrupt();
            same(Ended.Reason.INTERRUPTED, w.run().noStepLimit().go().reason());
            same(true, Thread.interrupted());
        }
    }

    static void aRunThatATimerKeepsAliveSaysWhichThreadTookTheStepsAndHowFarTimeWent() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Sweeps").start();
            EmulatedThread sweeper = jvm.begin("sweeper");
            Ended ended = w.run().maxSteps(200_000).go();
            same(Ended.Reason.LIMIT, ended.reason());
            Map.Entry<EmulatedThread, Long> busiest = ended.stepsByThread().entrySet().iterator().next();
            same(sweeper, busiest.getKey());
            same(true, busiest.getValue() > ended.steps() / 2);
            // Half a minute for each time round, and each takes some tens of steps.
            same(true, ended.seconds() > 3600);
            same(true, ended.time().toSeconds() > 3600);
            String shown = ended.toString();
            same(true, shown.matches("limit after \\d+ steps: \\d+% sweeper.*; [\\d.]+ s of the world's time; main is leaked: .*"));
            // With time held the same run rests, and nothing is said of where steps went.
            Ended rests = w.run().holdTime().maxSteps(20_000).go();
            same(Ended.Reason.IDLE, rests.reason());
            same(0.0, rests.seconds());
            same(true, rests.toString().matches("idle after \\d+ steps; main is leaked: .*"));
        }
    }

    static void timeGoesByAsFarAsItIsToldTo() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Sweeps").start();
            jvm.begin("sweeper");
            w.run().holdTime().go();
            same(0L, jvm.staticField("Sweeps.sweeps"));
            // The sleep of half a minute doesn't end within twenty seconds, and does within the next twenty.
            same(Duration.ofSeconds(20), w.advanceTime(Duration.ofSeconds(20)).time());
            same(0L, jvm.staticField("Sweeps.sweeps"));
            same(20.0, w.advanceTime(Duration.ofSeconds(20)).seconds());
            same(1L, jvm.staticField("Sweeps.sweeps"));
            same(true, w.advanceTime(Duration.ofSeconds(65)).seconds() >= 65);
            same(3L, jvm.staticField("Sweeps.sweeps"));
        }
    }

    static void threadsThatBeginLaterAreHeldByName() {
        try (World w = new World()) {
            till(w);
            same(Ended.Reason.IDLE, w.run().hold("nobody*", "oth*").go().reason());
            same(true, w.where().lines().anyMatch("other: can go"::equals));
            w.run().hold("nobody*").go();
            same(List.of(), w.threads());
        }
    }

    static void aRunThatComesToNoPointSaysWhichNameNothingHas() {
        try (World w = new World()) {
            till(w);
            Ended ended = w.run().until(Point.method("Till.pai")).go();
            same(List.of("Till has no method pai: did you mean pay?"), ended.diagnostics());
            same(true, ended.toString().endsWith(" steps; Till has no method pai: did you mean pay?"));
            same(List.of(), w.run().go().diagnostics());
        }
    }

    static void theRacesOfARunAreListed() {
        try (World w = new World()) {
            w.java(GUESTS, "Races").start();
            w.detectRaces(true);
            w.run().go();
            List<Race> own = w.races().stream().filter(r -> r.name().startsWith("Races.")).toList();
            same(List.of("Races.plain"), own.stream().map(Race::name).distinct().toList());
            same(Set.of("main", "other"), Set.of(own.get(0).first().threadName(), own.get(0).second().threadName()));
            same(Set.of(Race.Op.LOAD, Race.Op.STORE), Set.of(own.get(0).first().op(), own.get(0).second().op()));
            String report = w.racesReport();
            same(1L, report.lines().filter(l -> l.matches(" *\\d+  Races\\.plain: (load|store) at Races\\.\\S+ \\| (load|store) at Races\\..*")).count());
            same(true, report.matches("(?s).*\\d+ kinds? of data race\n.*\\d+ updates? that can be lost.*"));
        }
    }

    private static String said(World w) {
        w.run().go();
        return String.join(" ", w.machines().get(0).console().split("\\s+"));
    }

    /** A world that ran with its history, looking for races. */
    private static void watched(World w) {
        w.recordHistory(true);
        w.detectRaces(true);
        w.run().go();
    }

    static void aRaceIsTriedInItsOtherOrders() {
        try (World w = new World()) {
            w.java(GUESTS, "Tills").start();
            watched(w);
            String printed = w.machines().get(0).console();
            Function<String, Race> race = name -> w.races().stream().filter(r -> r.name().equals(name)).findFirst().orElseThrow();
            TriedRace<String> turned = w.tryRace(race.apply("Tills.name"), WorldTest::said);
            same(Set.of("no name 8"), turned.different().stream().map(TriedOrder::outcome).collect(Collectors.toSet()));
            TriedRace<String> harmless = w.tryRace(race.apply("Tills.statistics"), WorldTest::said);
            same(3, harmless.runs().size());
            same(List.of(), harmless.different());
            same(List.of(), harmless.runs().stream().flatMap(r -> r.unreached().stream()).toList());
            same(printed, w.machines().get(0).console());
        }
    }

    static void aLostUpdateIsTried() {
        try (World w = new World()) {
            w.java(GUESTS, "Tills").start();
            watched(w);
            LostUpdate update = w.lostUpdates().stream().filter(u -> u.name().equals("Tills.left")).findFirst().orElseThrow();
            TriedRace<String> tried = w.tryRace(update, WorldTest::said);
            same("4 8", tried.baseline());
            same(2, tried.different().size());
            same(true, tried.runs().stream().allMatch(r -> r.outcome().endsWith("9")));
            same(true, tried.toString().contains("held between its load at Tills.left:"));
            TriedRace<String> thrown = w.tryRace(update, copy -> {
                if (!said(copy).endsWith("8")) {
                    throw new AssertionError("a sale is lost");
                }
                return "";
            });
            same(2L, thrown.different().stream().filter(r -> r.error() instanceof AssertionError).count());
        }
    }

    static void anOrderThatIsNotReachedSaysWhy() {
        try (World w = new World()) {
            w.java(GUESTS, "Tills").start();
            w.detectRaces(true);
            w.run().go();
            Race race = w.races().stream().filter(r -> r.name().equals("Tills.name")).findFirst().orElseThrow();
            TriedRace<String> tried = w.tryRace(race, WorldTest::said);
            same(List.of(), tried.different());
            same(true, tried.runs().get(0).unreached().orElseThrow().contains("take a copy before the run that you watch"));
        }
    }

    static void anArmProcessorDefersTheStoreOfARace() {
        try (World w = new World()) {
            w.java(GUESTS, "Announces").memory("arm").start();
            watched(w);
            Race race = w.races().stream().filter(r -> r.name().startsWith("Announces") && r.name().endsWith(".size")).findFirst()
                    .orElseThrow();
            same(List.of("box 0"), w.tryRace(race, WorldTest::said).runs().stream().filter(r -> r.place().startsWith("defers"))
                    .map(TriedOrder::outcome).toList());
        }
    }

    static void anArmProcessorLoadsAnOlderValueInARace() {
        try (World w = new World()) {
            w.java(GUESTS, "Stale").memory("arm").start();
            w.recordHistory(true);
            w.detectRaces("Stale");
            w.run().hold("looks*").go();
            w.run().go();
            Race race = w.races().stream().filter(r -> r.name().equals("Stale.value")).findFirst().orElseThrow();
            same(Set.of("value 0"), w.tryRace(race, WorldTest::said).runs().stream().filter(r -> r.place().contains("stale value"))
                    .map(TriedOrder::outcome).collect(Collectors.toSet()));
        }
    }

    static void theRacesOfAHistoryAreThoseThatWereAskedFor() {
        try (World w = new World()) {
            w.java(GUESTS, "OneConsumer").start();
            w.recordHistory(true);
            w.detectRaces(new RaceOptions().packages("OneConsumer").includePotential().exclusiveCalls("Ring.nothing").exclusiveCalls("Ring.poll"));
            w.run().go();
            List<Race> calls = w.races().stream().filter(r -> r.first().op() == Race.Op.CALL).toList();
            same(1, calls.size());
            same(true, calls.get(0).name().endsWith(".poll()"));
            same(List.of(), w.potentialRaces().stream().filter(r -> r.first().op() == Race.Op.CALL).toList());
        }
    }

    static void whatOrdersTwoAccessesIsListed() {
        try (World w = new World()) {
            w.java(GUESTS, "Races").start();
            w.recordHistory(true);
            w.run().go();
            HappensBefore order = firstAndLast(w, "Races.beforeReady").orElseThrow();
            same(List.of("main", "other"), order.steps().stream().map(HappensBefore.Step::threadName).toList());
            same(true, order.steps().stream().allMatch(s -> s.event().contains("Races.ready")));
            same(4L, order.toString().lines().count());
            same(Optional.empty(), firstAndLast(w, "Races.plain"));
        }
    }

    private static Optional<HappensBefore> firstAndLast(World w, String field) {
        List<Race.Access> log = w.accessLog(field).stream().map(LoggedAccess::access).toList();
        Race.Access store = log.stream()
                .filter(a -> a.op() == Race.Op.STORE && List.of("main", "other").contains(a.threadName())).findFirst().orElseThrow();
        List<Race.Access> others = log.stream().filter(a -> !a.thread().equals(store.thread())).toList();
        return w.happensBefore(others.get(others.size() - 1), store);
    }

    static void bookmarksAreSavedWithTheHistory() throws Exception {
        Path file = Files.createTempFile("bookmarks", ".world");
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Buffers").start();
            w.recordHistory(true);
            List<EmulatedThread> both = jvm.beginAll("Thread-0", "Thread-1");
            w.bookmark("begun", "both threads have started", both.get(1));
            both.get(0).until(Point.store("Buffers.x")).step();
            w.bookmark("stored");
            w.save(file);
        }
        try (World w = World.load(file)) {
            same(List.of("begun", "stored"), w.bookmarks().stream().map(Bookmark::name).toList());
            Bookmark begun = w.bookmarks().getFirst();
            same(List.of("both threads have started", "Thread-1"), List.of(begun.note(), begun.thread().orElseThrow().name().orElseThrow()));
            same(List.of(true, false), List.of(w.goToBookmark("begun"), w.goToBookmark("other")));
            same(true, begun.step() > 0 && w.bookmarks().size() == 2);
            same(List.of(true, false), List.of(w.deleteBookmark("stored"), w.deleteBookmark("stored")));
        } finally {
            Files.delete(file);
        }
    }

    static void aLoadThatMissedAStoreIsFound() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Buffers").memory("x86").start();
            w.recordHistory(true);
            List<EmulatedThread> both = jvm.beginAll("Thread-0", "Thread-1");
            // It waits in the store buffer.
            both.get(0).until(Point.store("Buffers.x")).step();
            both.get(1).until(Point.load("Buffers.x")).step();
            StaleLoad one = w.staleLoads().stream().filter(s -> s.name().equals("Buffers.x")).findFirst().orElseThrow();
            same(List.of("Thread-1", "0", "Thread-0", "1", 1L),
                    List.of(one.load().threadName(), one.loaded(), one.store().threadName(), one.stored(), one.times()));
            same(true, one.toString().startsWith("Buffers.x: Thread-1 loaded 0 at " + one.load().location()));
        }
    }

    static void anAnalysisInPartsHasWhatTheSingleCallsHave() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Buffers").memory("x86").start();
            w.recordHistory(true);
            List<EmulatedThread> both = jvm.beginAll("Thread-0", "Thread-1");
            both.get(0).until(Point.store("Buffers.x")).step();
            both.get(1).until(Point.load("Buffers.x")).step();
            w.run().go();
            AnalysisOptions all = new AnalysisOptions().races().potentialRaces().staleLoads().accessLog("Buffers.x");
            try (Analysis analysis = w.analyze(all)) {
                same(List.of(false, false), List.of(analysis.advance(1), analysis.isDone()));
                String races = w.races().toString(), potential = w.potentialRaces().toString(), stale = w.staleLoads().toString();
                String log = w.accessLog("Buffers.x").toString();
                w.recordHistory(false);
                same(List.of(true, true), List.of(analysis.advance(Long.MAX_VALUE), analysis.isDone()));
                same(analysis.totalSteps(), analysis.steps());
                World found = analysis.world();
                same(List.of(races, potential, stale, log), List.of(found.races().toString(), found.potentialRaces().toString(),
                        found.staleLoads().toString(), found.accessLog("Buffers.x").toString()));
                same(true, stale.contains("Buffers.x"));
            }
        }
    }

    static void theAccessesToAFieldAreListedWithTheirValues() {
        try (World w = new World()) {
            w.java(GUESTS, "Counter").start();
            w.recordHistory(true);
            w.run().go();
            List<LoggedAccess> stores = w.accessLog("store Counter.without");
            same(2, stores.size());
            same(null, stores.get(0).loaded());
            same("1", stores.get(0).stored());
            same(true, stores.get(0).toString().endsWith(" at " + stores.get(0).access().location()));
            List<LoggedAccess> all = w.accessLog("Counter.without");
            same(Race.Op.LOAD, all.get(0).access().op());
            same("0", all.get(0).loaded());
            same(5, all.size());
        }
    }

    static void anUpdateThatAnotherThreadsStoreCanUndoIsListed() {
        try (World w = new World()) {
            w.java(GUESTS, "Updates").start();
            w.detectRaces(true);
            w.run().go();
            LostUpdate update = w.lostUpdates().stream().filter(u -> u.name().equals("Updates.apart")).findFirst().orElseThrow();
            same(update.load().thread(), update.store().thread());
            same(false, update.store().thread().equals(update.other().thread()));
            same(List.of(Race.Op.LOAD, Race.Op.STORE, Race.Op.STORE), List.of(update.load().op(), update.store().op(), update.other().op()));
            same(true, w.lostUpdates().stream().noneMatch(u -> u.name().equals("Updates.together")));
        }
    }

    static void eachThreadThatReachesAPointIsHeldThereWhileTheOthersGoOn() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Updates").start();
            Ended ended = w.run().holdAt(Point.method("Updates.setApart")).go();
            same(Ended.Reason.IDLE, ended.reason());
            same(List.of("a", "b"), ended.held().stream().map(t -> t.name().get()).toList());
            w.run().go();
            same(1L, jvm.staticField("Updates.apart"));
        }
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Updates").start();
            List<EmulatedThread> both = jvm.beginAll("a", "b");
            Point set = Point.method("Updates.setApart");
            Ended ended = w.run().until(Point.returns("Updates.both")).holdAt(both.get(0), set).go();
            same(both.get(1), ended.at());
            same(List.of(both.get(0)), ended.held());
        }
    }

    static void eachHitOfAPointIsListedAndDelayedInTurnAndAPointCanDependOnValues() {
        Point record = Point.method("Delays.record");
        try (World w = new World()) {
            w.java(GUESTS, "Delays").start();
            Function<World, String> said = copy -> {
                copy.run().go();
                return said(copy.machines().get(0)).strip();
            };
            List<Hit<Object>> hits = w.trace(record, t -> t.evaluate("customer"));
            same(2, hits.size());
            same(List.of(1, 2), hits.stream().map(Hit::number).toList());
            same("ann's customer", hits.get(0).shown());
            same(true, hits.get(0).toString().contains("ann  Delays.record"));

            DelayedHits<String> delayed = w.eachDelayedHit(record, said);
            same("sold 1, stock 0", delayed.baseline());
            same(List.of(2), delayed.different().stream().map(DelayedHit::number).toList());
            same("sold 2, stock -1", delayed.different().get(0).outcome());
            same(true, delayed.toString().startsWith("2 runs with one hit delayed, 1 differs from the baseline sold 1, stock 0"));
            same(true, w.eachDelayedHit(record, said, t -> true, 1).cut());
            same(Optional.empty(), delayed.unreached());
            same("0 runs with one hit delayed, 0 differ from the baseline sold 1, stock 0; the point was not reached; "
                    + "Delays has no method recort: did you mean record?", w.eachDelayedHit(Point.method("Delays.recort"), said).toString());
            same(0, w.eachDelayedHit(record, said, t -> false, 1).runs().size());

            Ended ended = w.run().until(record).when(t -> !t.evaluate("customer").equals("ann's customer")).go();
            same(false, ended.at().evaluate("customer").equals("ann's customer"));
            same(Ended.Reason.IDLE, w.run().until(record).when(t -> false).go().reason());
            same("sold 1, stock 0", said(w.machines().get(0)).strip());
        }
    }

    static void eachCallIsLeftOutOrMadeTwiceOrThrowsInARunOfItsOwn() {
        try (World w = new World()) {
            w.java(GUESTS, "Letters").start();
            Function<World, String> sum = world -> {
                world.run().go();
                return said(world.machines().get(0)).split(",")[0];
            };
            AlteredHits<String> lost = w.eachAlteredHit(Point.method("Letters.send"), t -> t.forceReturn(true), sum, t -> true, 3);
            same("sum 111", lost.baseline());
            same(List.of("sum 110", "sum 101", "sum 11"), lost.runs().stream().map(AlteredHit::outcome).toList());
            same(true, lost.cut());
            same(true, lost.toString().startsWith("3 runs with one hit altered, 3 differ from the baseline sum 111"));
            same(true, lost.runs().get(0).toString().startsWith("hit 1, main at Letters.send:"));

            AlteredHits<String> twice = w.eachAlteredHit(Point.method("Letters.read"), EmulatedThread::repeatCall, sum);
            same(List.of("sum 112", "sum 121", "sum 211"), twice.runs().stream().map(AlteredHit::outcome).toList());

            AlteredHits<String> thrown = w.eachAlteredHit(
                    Point.method("Letters.read"), t -> t.throwException("java.lang.IllegalStateException", "torn"), sum);
            same(true, thrown.runs().get(1).outcome().contains("IllegalStateException: torn"));
        }
    }

    static void eachWaitEndsForNoReasonInARunOfItsOwn() {
        try (World w = new World()) {
            w.java(GUESTS, "Letters").start();
            Function<World, String> sum = world -> {
                world.run().go();
                return said(world.machines().get(0)).split(",")[0];
            };
            // The program waits in loops, so it bears each.
            AlteredHits<String> woken = w.eachSpuriousWakeup(sum, "Letters", 100);
            same(List.of(), woken.different());
            same(false, woken.runs().isEmpty());
            same(true, woken.runs().stream().allMatch(r -> r.location().startsWith("Letters.")));
            same(true, w.eachSpuriousWakeup(sum).runs().size() >= woken.runs().size());
            same(Optional.of("no thread waited in Nobody in Object.wait or LockSupport.park"),
                    w.eachSpuriousWakeup(sum, "Nobody", 100).unreached());
        }
    }

    static void aCallIsMadeLateByAnotherThread() {
        String plain = "sum 111, 0 lost, weight 1.5, stamp 12 at 7";
        try (World w = new World()) {
            Machine m = w.java(GUESTS, "Letters").start();
            EmulatedThread main = w.run().until(Point.method("Letters.send")).go().at();
            int threads = w.threads().size();
            fails(IllegalArgumentException.class, () -> main.detachCall("no boolean"));
            same(threads, w.threads().size());
            EmulatedThread late = main.detachCall(true);
            same(Optional.of("detached call"), late.name());
            // The other letters overtake the first, and the last one ends the reading: it is still in the queue then.
            w.run().hold(late).go();
            same(plain.replace("111", "110") + "\n", said(m));
        }
        try (World w = new World()) {
            w.java(GUESTS, "Letters").start();
            AlteredHits<String> late = w.eachAlteredHit(Point.method("Letters.read"), EmulatedThread::detachCall, world -> {
                // The first run, in which every call is as it is, has no such thread.
                world.run().hold(world.threads().stream().filter(t -> t.name().equals(Optional.of("detached call")))
                        .toArray(EmulatedThread[]::new)).go();
                return said(world.machines().get(0)).split(",")[0];
            });
            same(List.of("sum 110", "sum 101", "sum 11"), late.different().stream().map(AlteredHit::outcome).toList());
        }
    }

    static void theWallClockIsShiftedAtEachReadInARunOfItsOwn() {
        try (World w = new World()) {
            w.java(GUESTS, "Lease").start();
            Function<World, String> says = world -> {
                world.run().go();
                return said(world.machines().get(0));
            };
            AlteredHits<String> forward = w.eachClockShift(Duration.ofSeconds(40), says);
            same("mine\ncareful ids grow: true\nsimple ids grow: true\n", forward.baseline());
            // The reads of the JDK's own for its class Clock are left out.
            same(List.of("Lease.take", "Lease.isMine", "Lease.id", "Lease.id", "Lease.simpleId", "Lease.simpleId"),
                    forward.runs().stream().map(r -> r.location().split(":")[0]).toList());
            same(List.of(forward.baseline().replace("mine", "lost")), forward.different().stream().map(AlteredHit::outcome).toList());
            same(true, forward.toString().startsWith("6 runs with the wall clock shifted by PT40S at one read each, 1 differs from "));
            AlteredHits<String> back = w.eachClockShift(Duration.ofHours(-1), says, "Lease", 100);
            same(List.of(back.runs().get(5)), back.different());
            same(Optional.of("no thread read the wall clock in shop"), w.eachClockShift(Duration.ofSeconds(1), says, "shop", 1).unreached());
        }
    }

    static void threadsThatNothingCanWakeAreListed() {
        try (World w = new World()) {
            w.java(GUESTS, "Forgotten").start();
            same(List.of(), w.leakedThreads());
            w.run().go();
            Set<String> names = w.leakedThreads().stream().map(t -> t.name().orElse("")).collect(Collectors.toSet());
            same(Set.of("main", "asks", "pool-1-thread-1"), names);
        }
    }

    static void outputBeforeTheFileIsDurableIsListed() {
        if (!isForLinux()) {
            return;  // the program syncs a directory, which Windows refuses to open
        }
        try (World w = new World()) {
            w.recordHistory(true);
            w.java(GUESTS, "SaysSaved").arguments("unsynced").disk("ext4").start();
            w.run().go();
            List<UnsyncedOutput> found = w.unsyncedOutputs();
            same(1, found.size());
            UnsyncedOutput early = found.get(0);
            same(List.of("/app/orders", "write", "SaysSaved.save:15", "console", "SaysSaved.main:31", 2L),
                    List.of(early.path(), early.change(), early.write().location(), early.destination(), early.output().location(), early.times()));
            try (Analysis analysis = w.analyze(new AnalysisOptions().unsyncedOutputs())) {
                analysis.advance(Long.MAX_VALUE);
                same(found.toString(), analysis.world().unsyncedOutputs().toString());
            }
        }
    }

    static void callsWithoutTheOtherAreListed() {
        try (World w = new World()) {
            w.recordHistory(true);
            w.java(GUESTS, "Lending").start();
            w.run().go();
            String report = w.report("findings", "{\"kinds\": [\"unpaired-call\"], \"calls\": [[\"Lending$Shelf.borrow\", \"Lending$Shelf.giveBack\"]]}");
            same(2, report.split("\"unpaired-call\"", -1).length - 1);
            same(true, w.report("timeline").contains("\"RUNNING\""));
            List<UnpairedCall> found = w.unpairedCalls("Lending$Shelf.borrow", "Lending$Shelf.giveBack");
            same(List.of(false, true), found.stream().map(UnpairedCall::isRelease).toList());
            same(List.of("reader", "main"), found.stream().map(c -> c.call().threadName()).toList());
            same(Optional.of("Lending.returnsTwice:41"), found.get(1).earlier().map(Race.Access::location));
        }
    }

    static void aNotificationBeforeTheWaitIsListed() {
        try (World w = new World()) {
            w.recordHistory(true);
            w.java(GUESTS, "EarlyNotify").arguments("condition").start();
            w.run().go();
            List<MissedNotification> found = w.missedNotifications();
            same(1, found.size());
            same(List.of("EarlyNotify.awaits:35", Race.Op.SIGNAL, "signaller", "EarlyNotify.signals:26"), List.of(found.get(0).location(),
                    found.get(0).notification().op(), found.get(0).notification().threadName(), found.get(0).notification().location()));
            same(true, found.get(0).toString().startsWith("main is waiting on "));
            try (Analysis analysis = w.analyze(new AnalysisOptions().missedNotifications())) {
                analysis.advance(Long.MAX_VALUE);
                same(found.toString(), analysis.world().missedNotifications().toString());
            }
        }
    }

    static void locksInOppositeOrdersAreListedThoughTheRunEnds() {
        for (String how : List.of("monitors", "guarded")) {
            try (World w = new World()) {
                w.recordHistory(true);
                w.java(GUESTS, "LockOrder").arguments(how).start();
                w.run().go();
                boolean isGuarded = how.equals("guarded");
                same(isGuarded ? 0 : 1, w.lockOrderInversions().size());
                same(isGuarded ? 1 : 0, w.guardedLockOrderInversions().size());
                LockOrderInversion found = (isGuarded ? w.guardedLockOrderInversions() : w.lockOrderInversions()).get(0);
                LockOrderInversion.Nested one = found.acquisitions().get(0), two = found.acquisitions().get(1);
                same(List.of(one.held().lock(), one.acquired().lock()), List.of(two.acquired().lock(), two.held().lock()));
                same(List.of("LockOrder.ledgerFirst:64", "LockOrder.journalFirst:73"),
                        List.of(one.held().access().location(), two.acquired().access().location()));
                try (Analysis analysis = w.analyze(new AnalysisOptions().lockOrderInversions())) {
                    analysis.advance(Long.MAX_VALUE);
                    same(w.lockOrderInversions().toString(), analysis.world().lockOrderInversions().toString());
                }
            }
        }
    }

    static void filesThatNothingCanCloseAreListedWithWhoOpenedThem() {
        try (World w = new World()) {
            w.recordHistory(true);
            w.java(GUESTS, "LeftOpen").arguments("leaks").start();
            w.run().go();
            List<LeakedFile> found = w.leakedFiles();
            // Which port a client gets depends on the operating system.
            same(List.of("/app/empty", "127.0.0.1:PORT -> 127.0.0.1:7000"),
                    found.stream().map(f -> f.name().replaceFirst(":\\d+ ->", ":PORT ->")).toList());
            LeakedFile file = found.get(0);
            same(List.of("file", "main", "LeftOpen.leaky:30", true, false, false), List.of(file.kind(), file.opened().threadName(),
                    file.opened().location(), file.hasEnded(), file.isReachable(), file.isJdk()));
            same("LeftOpen.main:21", file.stack().get(file.stack().size() - 1));
            same(true, w.openFiles().stream().anyMatch(f -> f.name().equals("/app/log") && f.isReachable()));
            try (Analysis analysis = w.analyze(new AnalysisOptions().leakedFiles())) {
                analysis.advance(Long.MAX_VALUE);
                same(found.toString(), analysis.world().leakedFiles().toString());
            }
        }
    }

    static void threadsAreHeldByNameOrPatternAndARunGoesPastWhereItStands() {
        try (World w = new World()) {
            Machine jvm = till(w);
            EmulatedThread main = jvm.threads().get(0);
            EmulatedThread other = jvm.begin("other");
            same(true, main.onStack("Till.main") && main.onStack("shop.Till.main") && !main.onStack("Till.pay"));
            // Held by a pattern, the other thread stays where it began while main ends.
            w.run().hold("oth*").go();
            same(List.of("other"), w.threads().stream().filter(EmulatedThread::canGo).map(t -> t.name().orElse("")).toList());
            List<String> where = w.where().lines().toList();
            same(true, where.contains("other: can go"));
            same(true, where.stream().anyMatch(l -> l.matches("main: waiting.*; in shop\\.Till\\.main:37")));
            try {
                w.run().hold("nobody");
                throw new AssertionError("a name of no thread was held");
            } catch (IllegalArgumentException e) {
                same(true, e.getMessage().matches("nobody: expected the name of a live thread \\(.*other.*\\), or a pattern"));
            }
            // It stands at the entry of its method: a run to that point ends at once, and with `again` at the next call of it.
            Point pay = Point.method("Till.pay");
            w.run().until(pay).only(other).go();
            same(true, other.onStack("Till.pay:14"));
            same(false, other.onStack("Till.pay:15"));
            same(0L, w.run().until(other, pay).go().steps());
            same(Ended.Reason.IDLE, w.run().until(other, pay).nextHit().go().reason());
        }
    }

    static void aThreadStopsBeforeAMethodReturnsAndWhereANamedMethodCalledIt() {
        try (World w = new World()) {
            EmulatedThread main = till(w).threads().get(0);
            main.until(Point.returns("ArrayList.add(Ljava/lang/Object;)Z"));
            Call add = main.calls().get(0);
            same("java.util.ArrayList.add", add.className() + "." + add.method());
            same(1L, add.operands()[add.operands().length - 1]);
            same("pay:17", place(main.calls().get(1)));
            // A method without a value returns too, at its last line.
            main.until(Point.returns("Till.pay"));
            same("pay:18", place(main.calls().get(0)));
        }
        try (World w = new World()) {
            EmulatedThread main = till(w).threads().get(0);
            // ArrayList.add(Object) calls a private add of three arguments: by name alone, both are the point.
            Point fromPay = Point.method("ArrayList.add", "Till.pay");
            main.until(fromPay);
            same(List.of("add(Ljava/lang/Object;)Z", "pay(Ljava/lang/String;I)V"),
                    main.calls().stream().limit(2).map(c -> c.method() + c.descriptor()).toList());
            w.run().only(main).until(Point.method("ArrayList.add")).nextHit().go().at();
            same(List.of("add", "add", "pay"), main.calls().stream().limit(3).map(Call::method).toList());
            // The next that pay calls itself is in the next turn of the loop.
            w.run().only(main).until(Point.method("ArrayList.add", "shop.Till.pay")).nextHit().go().at();
            same(List.of("add", "pay"), main.calls().stream().limit(2).map(Call::method).toList());
            same(1L, main.calls().get(1).rawLocals().get("amount"));
        }
    }

    static void aThreadStopsBeforeItThrowsAnExceptionOfAClassOrOfOneBelowIt() {
        try (World w = new World()) {
            till(w);
            try (World copy = w.copy()) {
                same(Ended.Reason.IDLE, copy.run().until(Point.throwsException("java.io.IOException")).go().reason());
            }
            // The first is caught in `refuses`; by a class above it, it is found as well.
            for (String name : List.of("IllegalArgumentException", "java.lang.RuntimeException", "Throwable")) {
                try (World copy = w.copy()) {
                    same("refuses:22", place(copy.run().until(Point.throwsException(name)).go().at().calls().get(0)));
                }
            }
            try (World copy = w.copy()) {
                same("refuses:22", place(copy.run().until(Point.throwsException()).go().at().calls().get(0)));
            }
            EmulatedThread thread = w.run().until(Point.throwsException("IllegalStateException")).go().at();
            same("main:40", place(thread.calls().get(0)));
        }
    }

    static void theFilesTheSocketsAndWhatIsInFlightAreData() {
        try (World w = new World()) {
            Machine asked = w.java(GUESTS, "Machines").arguments("stream").name("m0").disk("ext4").start();
            w.java(GUESTS, "Machines").arguments("stream").name("m1").start();
            w.run().until(Point.readsSocket()).go();
            SocketState listener = w.sockets().stream().filter(s -> s.state().equals("listening")).findFirst().orElseThrow();
            same(0, listener.machine());
            same(true, listener.local().endsWith(":7000"));
            same(true, w.sockets().stream().anyMatch(s -> s.remote().endsWith(":7000")));
            for (InFlight f : w.inFlight()) {
                same(true, f.toString().startsWith("tcp " + f.from() + " -> " + f.to() + ": "));
            }
            asked.writeFile("/data/a", "abc".getBytes());
            FileState file = asked.listFiles("/data").stream().filter(f -> f.path().equals("/data/a")).findFirst().orElseThrow();
            same("file " + firstUser() + " 3 true 3", file.type() + " " + file.user() + " " + file.group() + " " + file.size() + " " + file.isDurable() + " " + file.durableSize().getAsLong());
            same(true, file.toString().contains(" /data/a: inode " + file.inode() + ", 3 bytes"));
        }
    }

    static void anObservedWorldNotesWhoReadAndWroteWhichBytesOfWhichConnection() {
        try (World w = new World()) {
            w.java(GUESTS, "Machines").arguments("stream").name("m0").start();
            w.java(GUESTS, "Machines").arguments("stream").name("m1").start();
            same(List.of(), w.traffic());
            w.observe(true);
            w.run().go();
            List<Traffic> traffic = w.traffic();
            // The one asks with a 1, the other hears it and answers with a 2.
            same(List.of("1/0 true 1", "0/0 false 1", "0/0 true 2", "1/0 false 2"),
                    traffic.stream().map(t -> t.thread().process().toString().substring(8) + " " + t.sent() + " " + t.data()[0])
                            .toList());
            // Both ends of the one connection, each from its side, and the steps in their order.
            Traffic asked = traffic.get(0);
            Traffic heard = traffic.get(1);
            same(List.of(asked.local(), asked.remote()), List.of(heard.remote(), heard.local()));
            same(true, asked.remote().endsWith(":7000"));
            same(traffic.stream().map(Traffic::step).sorted().toList(), traffic.stream().map(Traffic::step).toList());
            same(true, asked.shown().matches(".*\"main\" at Machines\\.main:\\d+, step \\d+"));
            same(true, asked.toString().matches("\\S+:\\d+ -> \\S+:7000 \"\\\\x01\"  1/0/0 \"main\" at Machines\\.main:\\d+, step \\d+"));
            same(traffic, w.traffic(7000));
            same(List.of(), w.traffic(7001));
            // A copy has what was noted; its threads are its own.
            try (World copy = w.copy()) {
                same(traffic.toString(), copy.traffic().toString());
            }
        }
    }

    static void aThreadStopsBeforeItReadsFromAConnectionOrWritesToOne() {
        try (World w = new World()) {
            Machine server = w.java(GUESTS, "Machines").arguments("stream").name("m0").start();
            w.java(GUESTS, "Machines").arguments("stream").name("m1").start();
            try (World copy = w.copy()) {
                same(Ended.Reason.IDLE, copy.run().until(Point.writesSocket(7001)).go().reason());
            }
            // The first to write is the one that asks; nothing has been heard yet.
            EmulatedThread asks = w.run().until(Point.writesSocket(7000)).go().at();
            same("1/0/0", asks.id());
            same(true, asks.onStack("Machines.main"));
            same("", said(server));
            // The first to read is the server, before the byte is its own.
            EmulatedThread reads = w.run().until(Point.readsSocket()).go().at();
            same("0/0/0", reads.id());
            same("", said(server));
            w.run().go();
            same(true, said(server).contains("heard 1 from m1"));
        }
        try (World w = new World()) {
            w.java(GUESTS, "Reports").start();
            EmulatedThread main = w.run().until(Point.changesFile("/app/data/report")).go().at();
            same(true, main.onStack("Reports.main"));
        }
    }

    static List<EmulatedThread> bothAtAdd(World w) {
        Machine jvm = w.java(GUESTS, "Counter").start();
        // Both are started, and neither has run.
        EmulatedThread main = jvm.thread("main").until(Point.line("Counter.main", 30));
        List<EmulatedThread> both = jvm.threads().stream().filter(t -> !t.equals(main)).toList();
        for (EmulatedThread t : both) {
            w.run().until(t, Point.method("Counter.add")).only(t).go().at();
        }
        return both;
    }

    static void twoThreadsStretchesShareTheFieldsBothStoreAndTheMonitorBothTake() {
        try (World w = new World()) {
            List<EmulatedThread> both = bothAtAdd(w);
            String state = w.state("", 3);
            Accesses first = both.get(0).accesses(Point.returns("Counter.add"));
            Accesses second = both.get(1).accesses(Point.returns("Counter.add"));
            // Asked of a copy: the world stays as it is.
            same(state, w.state("", 3));
            same(true, first.reached() && second.reached());
            same(true, first.toString().matches("Thread-0: \\d+ places in \\d+ steps"));
            List<Conflict> shared = first.conflictsWith(second);
            same(List.of("monitor", "with", "without"),
                    shared.stream().map(s -> s.name().contains(".") ? s.name().substring(s.name().lastIndexOf('.') + 1) : "monitor")
                            .sorted().toList());
            Conflict without = shared.stream().filter(s -> s.name().endsWith(".without")).findFirst().orElseThrow();
            same(List.of(1L, 1L), List.of(without.first().loads(), without.first().stores()));
            same("Counter.add:9", without.first().first());
            same(without.first(), without.second());
            same(true, without.toString().matches(
                    "Counter@\\d+\\.without: loads 1, stores 1 from Counter\\.add:9 \\| loads 1, stores 1 from Counter\\.add:9"));
            Conflict monitor = shared.stream().filter(s -> !s.name().contains(".")).findFirst().orElseThrow();
            same(List.of(2L, 0L), List.of(monitor.first().monitor(), monitor.first().loads()));
            // What only one of them touches, and what each made for itself, is not among it.
            same(false, shared.stream().anyMatch(s -> s.name().contains("Thread")));
        }
    }

    static void aStretchThatDoesNotReachItsPointSaysSo() {
        try (World w = new World()) {
            EmulatedThread a = bothAtAdd(w).get(0);
            Accesses few = a.accesses(3, Point.returns("Counter.add"));
            same(false, few.reached());
            same(3L, few.steps());
            same(true, few.toString().endsWith(", point not reached"));
            // A thread that only reads a value shares nothing with another that only reads it.
            same(true, few.conflictsWith(few).stream().allMatch(s -> s.first().stores() > 0 || s.first().monitor() > 0));
        }
    }

    static void anExpressionIsEvaluatedAndTheWorldStaysAsItIs() {
        try (World w = new World()) {
            EmulatedThread main = w.java(GUESTS, "Evaluates").start().threads().get(0).until(Point.method("Evaluates.here"));
            World before = w.copy();
            same(15L, main.evaluate(1, "list.size() * n + 5"));
            same("plain[a, bc]", main.evaluate(1, "this.who() + list"));
            same(9L, main.evaluate(1, "adds(2)"));
            same(11L, ((EmulatedObject) main.evaluate(1, "next")).get("own"));
            same("main", main.evaluate("Thread.currentThread().getName()"));
            same(true, w.stateEquals(before));
        }
    }

    static void aRecordedRunIsGoneOverBackAndForward() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Buffers").start();
            EmulatedThread main = jvm.threads().get(0);
            fails(IllegalStateException.class, w::undo);
            w.recordHistory(true);
            same(true, w.recordsHistory());
            w.run().until(Point.line("Buffers.main", 17)).go();
            w.run().go();
            World end = w.copy();
            EmulatedThread writer = w.reverseContinue(Point.store("Buffers.x")).orElseThrow();
            same("Thread-0", writer.name().orElseThrow());
            same(0L, jvm.staticField("Buffers.x"));
            writer.reverseStep();
            same(writer, w.replayContinue(Point.store("Buffers.x")).orElseThrow());
            // It waits for that thread there: what that one did is done on the way.
            w.reverseContinue(Point.line("Buffers.main", 16));
            same("start", main.reverseStepInto().calls().get(0).method());
            List<Instruction> all = jvm.disassemble("Buffers.main");
            same(0, all.get(0).bytecodeIndex());
            same(20, all.get(all.size() - 1).line().getAsInt());
            w.replayContinue(Point.line("Buffers.main", 17));
            same(18, main.replayNextLine().calls().get(0).line().getAsInt());
            same(1L, jvm.staticField("Buffers.x"));
            same(true, w.replayContinue(Point.store("Buffers.x")).isEmpty());
            same(true, w.stateEquals(end));
            w.reverseSteps(5);
            same(false, w.stateEquals(end));
            w.replaySteps(100);
            same(true, w.stateEquals(end));
            same(true, w.undo());
            same(true, w.redo());
            same(true, w.stateEquals(end));
            fails(NotReachedException.class, main::replayStep);
        }
    }

    static void aThreadGoesByLines() {
        try (World w = new World()) {
            EmulatedThread main = w.java(GUESTS, "Evaluates").start().threads().get(0).until(Point.method("Evaluates.here"));
            String caller = main.calls().get(1).method();
            same(caller, main.stepOut().calls().get(0).method());
            int line = main.calls().get(0).line().getAsInt();
            same(true, main.nextLine().calls().get(0).line().getAsInt() != line);
        }
    }

    static final String JAVA_CALLED = "30000000000! 3\nn 0.5 NativeCallsJava.tells(Native Method)\n410000000000!\n";

    /** A machine whose native method tells a listener, a new one if there is none, and returns what it says. */
    static Machine tells(World w, String... arguments) {
        Machine jvm = w.java(GUESTS, "NativeCallsJava").arguments(arguments).start();
        jvm.nativeLibrary("tells").method("NativeCallsJava.tells", call -> {
            String seen = "NativeCallsJava$Listener.seen";
            JavaCall java = call.getObject(0) != null ? call.upcall(seen, call.getObject(0), call.getLong(1), "n", 0.5)
                    : call.upcall("NativeCallsJava$Counts.<init>", 40).thenApply(made -> call.upcall(seen, made, call.getLong(1), "n", 0.5));
            return java.thenApply(n -> call.upcall("NativeCallsJava.joined(Ljava/lang/String;C)Ljava/lang/String;", n.toString(), '!'));
        });
        return jvm;
    }

    static void aNativeMethodCallsJava() {
        try (World w = new World()) {
            Machine jvm = tells(w);
            same(Ended.Reason.IDLE, w.run().go().reason());
            same(JAVA_CALLED, said(jvm));
        }
        try (World w = new World()) {
            Machine jvm = tells(w, "both");
            w.run().go();
            same(JAVA_CALLED + "first\n130000000000!\n", said(jvm));
        }
    }

    static void aCopyCannotGoOnWithAFunctionThatWaits() {
        try (World w = new World()) {
            Machine jvm = tells(w);
            w.run().until(Point.method("NativeCallsJava$Counts.seen")).go().at();
            try (World copy = w.copy()) {
                fails(IllegalStateException.class, () -> copy.run().go());
            }
            w.run().go();
            same(JAVA_CALLED, said(jvm));
        }
    }

    static void aNativeCallIsDoneByHand() {
        try (World w = new World()) {
            Machine jvm = tells(w);
            EmulatedThread t = w.run().until(Point.method("NativeCallsJava.tells")).go().at();
            t.nativeCall().orElseThrow().upcall("NativeCallsJava$Counts.seen", t.nativeCall().orElseThrow().getObject(0), 6, "by hand", 1.5);
            same(true, t.nativeCall().isEmpty());
            Ended ended = w.run().go();
            same(Ended.Reason.NATIVE_CALL, ended.reason());
            same(t, ended.at());
            NativeCall call = t.nativeCall().orElseThrow();
            try {
                call.result();
                throw new AssertionError("it threw");
            } catch (JavaException e) {
                same("java.lang.IllegalStateException: by hand 1.5", e.getMessage());
            }
            call.returnValue("done");
            w.run().until(Point.method("java.io.PrintStream.println")).go();
            fails(IllegalStateException.class, () -> w.reverseContinue(Point.method("NativeCallsJava.main")));
        }
    }

    static void nativeCodeHandlesAnException() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "NativeCallsJava").start();
            jvm.nativeLibrary("tells").method("NativeCallsJava.tells", call -> {
                if (call.getObject(0) == null) {
                    throw new JavaException("java.lang.IllegalStateException");
                }
                return call.upcall("NativeCallsJava$Counts.seen", call.getObject(0), 7, "n", 0.5)
                        .thenApply(n -> "not here").exceptionally(e -> e.text().orElseThrow());
            });
            w.run().go();
            same(true, said(jvm).startsWith("n 0.5 8\n"));
            same(true, said(jvm).contains("java.lang.IllegalStateException\n\tat NativeCallsJava.tells(Native Method)"));
        }
    }

    static void aThreadGoesByLinesOverANativeMethod() {
        try (World w = new World()) {
            Machine jvm = tells(w);
            EmulatedThread main = jvm.threads().get(0).until(Point.line("NativeCallsJava.main", 32));
            same(34, main.nextLine().calls().get(0).line().getAsInt());
            same("30000000000! 3\n", said(jvm));
        }
    }

    static void aProgramCallsCFunctions() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Upcalls").options("--enable-preview").start();
            jvm.nativeLibrary("c").function("qsort", call -> sorts(call, 1, 1));
            w.run().go();
            same(true, said(jvm).endsWith("[-1, 3, 4, 5] true\n"));
        }
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Upcalls").options("--enable-preview").start();
            jvm.nativeLibrary("c").withoutFunction("qsort");
            w.run().go();
            same(true, said(jvm).contains("NoSuchElementException"));
        }
    }

    /** Insertion: element {@code i} goes down from place {@code at}. */
    static Object sorts(NativeCall call, int i, int at) {
        long array = call.getLong(0);
        int size = (int) call.getLong(2);
        if (i == call.getLong(1)) {
            return null;
        } else if (at == 0) {
            return sorts(call, i + 1, i + 1);
        }
        long above = array + (long) at * size;
        return call.upcall(call.getLong(3), above - size, above).thenApply(order -> {
            if ((Long) order <= 0) {
                return sorts(call, i + 1, i + 1);
            }
            byte[] kept = call.read(above, size);
            call.write(above, call.read(above - size, size));
            call.write(above - size, kept);
            return sorts(call, i, at - 1);
        });
    }

    /** Runs the tests of these names, or all of them. */
    public static void main(String[] names) throws Exception {
        Set<String> wanted = new TreeSet<>(List.of(names));
        List<String> failed = new ArrayList<>();
        int passed = 0;
        for (var m : WorldTest.class.getDeclaredMethods()) {
            boolean isTest = m.getParameterCount() == 0 && !m.isSynthetic();
            if (isTest && (names.length == 0 || wanted.remove(m.getName()))) {
                try {
                    m.invoke(null);
                    System.out.println("ok " + m.getName());
                    passed++;
                } catch (InvocationTargetException e) {
                    System.out.println("FAILED " + m.getName());
                    e.getCause().printStackTrace(System.out);
                    failed.add(m.getName());
                }
            }
        }
        if (!wanted.isEmpty()) {
            throw new IllegalArgumentException("no such tests: " + wanted);
        }
        System.out.println(passed + " tests passed" + (failed.isEmpty() ? "" : ", failed: " + failed));
        if (!failed.isEmpty()) {
            System.exit(1);
        }
    }
}
