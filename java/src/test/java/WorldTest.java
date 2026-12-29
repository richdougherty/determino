import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import nz.rd.determino.world.DeterminoException;
import nz.rd.determino.world.EmulatedObject;
import nz.rd.determino.world.EmulatedProcess;
import nz.rd.determino.world.EmulatedThread;
import nz.rd.determino.world.Fault;
import nz.rd.determino.world.Ended;
import nz.rd.determino.world.KernelException;
import nz.rd.determino.world.Machine;
import nz.rd.determino.world.NotModelledException;
import nz.rd.determino.world.NotReachedException;
import nz.rd.determino.world.Origin;
import nz.rd.determino.world.ScriptedProcess;
import nz.rd.determino.world.ScriptedProcess.Act;
import nz.rd.determino.world.ScriptedProcess.OpenFile;
import nz.rd.determino.world.Point;
import nz.rd.determino.world.Rest;
import nz.rd.determino.world.Waits;
import nz.rd.determino.world.World;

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
        if (!expected.equals(found)) {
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
            same(Rest.Kind.GOES, w.rest().kind());
            same(Ended.Reason.RESTS, w.run().go().reason());
            Rest rest = w.rest();
            same(Rest.Kind.DEADLOCK, rest.kind());
            same(List.of("0/0/1", "0/0/2"), rest.threads().stream().map(EmulatedThread::id).toList());
            same(true, rest.toString().startsWith("deadlock: 0/0/1 \"left-first\", 0/0/2 \"right-first\""));
            Waits left = w.waits().stream().filter(x -> x.thread().id().equals("0/0/1")).findFirst().orElseThrow();
            same(Thread.State.BLOCKED, left.state());
            same(true, left.on().orElseThrow().startsWith("java.lang.Object@"));
            same("0/0/2", left.owner().orElseThrow().id());
        }
        try (World w = new World()) {
            w.java(GUESTS, "Hello").start();
            w.run().go();
            same(Rest.Kind.OVER, w.rest().kind());
            same(List.of(), w.waits());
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
            same(true, w.sameAs(before) == false && w.observed());
            same(true, w.changesShown(before).contains(".balance = 3 (was 0)\n"));
            same(true, w.changesSince(before).contains("\"after_shown\":\"3\""));
            EmulatedObject till = (EmulatedObject) jvm.objectAt(main.calls().get(0).locals()[1]);
            Origin stored = w.origin(jvm, jvm.addressOf(till, "balance")).orElseThrow();
            same("0/0/0", stored.thread().id());
            same(true, stored.toString().startsWith("0/0/0 \"main\" at shop.Till.pay:15, step " + stored.step()));
            same(true, w.origin(jvm, jvm.addressOf("shop.Till.opened")).isEmpty());
            same(true, w.birth(jvm, till.address()).isEmpty());
            EmulatedObject other = (EmulatedObject) jvm.objectAt(main.calls().get(0).locals()[2]);
            same(true, w.birth(jvm, other.address()).orElseThrow().shown().contains(" at shop.Till.main:34, step "));
            w.tag(jvm, till.address(), "first");
            same(List.of("0/0 " + till.address() + " first"), w.tags());
            w.observe(false);
            same(Optional.empty(), w.origin(jvm, jvm.addressOf(till, "balance")));
            // The thread that returned from main waits for the other to end, and is not said to wait for anything.
            same(false, main.endsJvm());
        }
    }

    static void aProgramRunsToItsEnd() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Given").arguments("one", "two words", "").options("-Da.b=1").processors(3).start();
            same(Ended.Reason.RESTS, w.run().go().reason());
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
            same(true, ann.isIn("WorldTest$Till.pay"));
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
            w.run().until(m.says("waits")).go();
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
            EmulatedThread a = jvm.begin("Thread-0").until(Point.store("TwoWords.all")).highFirst();
            jvm.begin("Thread-1", a).alone();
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
                same(true, w.sameAs(other));
                w.run().go();
                same(false, w.sameAs(other));
                other.save(file);
                try (World again = World.load(file)) {
                    again.run().go();
                    same(true, again.sameAs(w));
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
                jvm.put("/data/state", "old".getBytes());
                for (Optional<String> own; (own = w.possibleSteps().stream().filter(s -> s.matches("(send|page|commit) .*")).findFirst()).isPresent(); ) {
                    w.step(own.get());
                }
                w.run().holdDisk().go();
                var found = new TreeSet<String>();
                jvm.afterPowerCuts("/data", 1000).forEach(files -> found.add(new String(files.get("/data/state"))));
                same(main.equals("Careful") ? Set.of("old", "new") : Set.of("old", "new", "\0\0\0"), found);
                fails(IllegalArgumentException.class, () -> jvm.afterPowerCuts("/data", 1));
                for (Map<String, byte[]> files : jvm.afterPowerCuts("/data", 1000)) {
                    try (World again = w.copy()) {
                        Machine second = again.machines().get(0);
                        second.failPower("/data", files);
                        same(new String(files.get("/data/state")), new String(second.file("/data/state").get()));
                        again.run().go();
                        same("new", new String(second.file("/data/state").get()));
                    }
                }
            }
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
            main.transferAtMost(3);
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
        same(true, ends.size() > 2);
    }

    static void aParkEndsForNoReason() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Hasty").start();
            EmulatedThread main = jvm.main().until(Point.method("Hasty.main")).until(Point.method("LockSupport.park"));
            w.run().only(main).go();
            main.wake();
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
            jvm.put("/app/all", all);
            same(Optional.of(true), jvm.file("/app/all").map(b -> java.util.Arrays.equals(b, all)));
            same(Optional.empty(), jvm.file("/none"));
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
            a.put("/data", new byte[] {1, 2, 3});
            a.flipBit("/data", 1, 0);
            same(Optional.of((byte) 3), a.file("/data").map(d -> d[1]));
            fails(IllegalStateException.class, () -> a.flipBit("/data", 3, 0));
            fails(IllegalStateException.class, () -> a.flipBit("/nothing", 0, 0));
        }
    }

    static void aStoreCanBePutOffOnArm() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Buffers").memory("arm").start();
            EmulatedThread a = jvm.begin("Thread-0").until(Point.store("Buffers.x")).putOff();
            same(true, w.possibleSteps().contains("late " + a.id() + "/0/0"));
            fails(NotReachedException.class, () -> jvm.main().putOff());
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

    static void aRunGoesOnUntilAMachineSaysSomethingAndLinksAreCutAndMended() {
        try (World w = new World()) {
            Machine a = w.java(GUESTS, "Echo").start();
            Machine b = w.java(GUESTS, "Echo").start();
            a.type("one\n");
            b.type("one\ntwo\n");
            same("1/0/0", w.run().until(b.says("said two")).go().at().id());
            w.run().go();
            same(Ended.Reason.RESTS, w.run().until(Point.says("one")).go().reason());
            try (World before = w.copy()) {
                w.cut(a, b);
                same(false, w.sameAs(before));
                w.mend(a, b);
                same(true, w.sameAs(before));
                // One way is cut already.
                w.step("cut 0/1");
                w.cut(a, b);
                w.step("mend 1/0");
                w.mend(a, b);
                same(true, w.sameAs(before));
            }
        }
    }

    static void whatASocketSendsCanStayOnItsWay() {
        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Connections").arguments("overtaken").start();
            jvm.beginAll("Thread-0", "Thread-1");
            same(Ended.Reason.RESTS, w.run().holdNetwork().go().reason());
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
            jvm.inOrder(true);
            try (var quick = jvm.quick()) {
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
            jvm.discard("Moves$Waits.a");
            fails(IllegalStateException.class, () -> jvm.discard("Moves$Waits.a"));
            fails(IllegalArgumentException.class, () -> jvm.compile("Moves$Waits.a", "loops=1"));
            jvm.compileQuickly("Moves$Waits.a");
            same(true, jvm.code("Moves$Waits.a").contains("compiled from 0 quickly"));
            jvm.compile("Moves$Waits.b");
            w.run().go();
            same(0, jvm.status().getAsInt());
            fails(NotReachedException.class, () -> a.loadOlder(1));
        }

        try (World w = new World()) {
            Machine jvm = w.java(GUESTS, "Copying").start();
            jvm.intrinsic("java.lang.System.arraycopy", "vector");
            EmulatedThread copier = jvm.begin("copier").until(Point.text("store int[]"));
            copier.elementFirst(7).elementFirst(0);
            same("[1, 0, 0, 0, 0, 0, 0, 1, 0, 0]", ((EmulatedObject) jvm.staticField("Copying.TO")).elements().toString());
            fails(NotReachedException.class, () -> copier.elementFirst(7));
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

    /** Runs the tests of these names, or all of them. */
    public static void main(String[] names) throws Exception {
        Set<String> wanted = new TreeSet<>(List.of(names));
        int passed = 0;
        for (var m : WorldTest.class.getDeclaredMethods()) {
            boolean isTest = m.getParameterCount() == 0 && !m.isSynthetic();
            if (isTest && (names.length == 0 || wanted.remove(m.getName()))) {
                m.invoke(null);
                System.out.println("ok " + m.getName());
                passed++;
            }
        }
        if (!wanted.isEmpty()) {
            throw new IllegalArgumentException("no such tests: " + wanted);
        }
        System.out.println(passed + " tests passed");
    }
}
