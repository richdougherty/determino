package nz.rd.determino.interp.vm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.nio.file.Path;
import java.util.List;
import nz.rd.determino.interp.Digest;
import nz.rd.determino.interp.Platform;
import nz.rd.determino.interp.classes.ClassSource;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.cpu.Memory;
import nz.rd.determino.interp.cpu.PropagatingStorage;
import nz.rd.determino.interp.cpu.X86Tso;
import nz.rd.determino.interp.os.FileSystem;
import nz.rd.determino.interp.os.Os;
import nz.rd.determino.interp.sched.Chooser;
import nz.rd.determino.interp.sched.Places;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;

/**
 * Pairs of states that differ in one thing that matters later must have different digests ({@link MachineState}). Each
 * pair is one run made twice to the same point, where one thing is then done in two ways.
 */
class MachineStateTest {
    private static final Platform X86 = Platform.hotspot(Platform.Arch.X86_64, Platform.Tier.C2);
    private static final Platform ARM = Platform.hotspot(Platform.Arch.AARCH64, Platform.Tier.C2);

    interface Change {
        void to(Machine vm) throws Exception;
    }

    /** The digest after {@code change}, made once two threads run. */
    private static Digest.Key after(Platform p, Change change) {
        Digest.Key[] key = new Digest.Key[1];
        Chooser predictsTaken = (kind, n) -> kind.equals("predict") ? 1 : 0;
        Machine vm = new Machine(p, new ClassSource(Path.of("target/test-classes")), predictsTaken, Places.ALL_LOUD);
        vm.watch = (at, options) -> {
            if (at.threads.size() == 2) {
                try {
                    change.to(at);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                key[0] = MachineState.of(at);
                throw new Machine.Ended("");
            }
        };
        try {
            vm.run(Program.class.getName().replace('.', '/'), "go", null);
        } catch (Machine.Ended e) {
            return key[0];
        }
        throw new IllegalStateException("two threads never ran");
    }

    private static void differ(Platform p, Change one, Change other) {
        assertEquals(after(p, one), after(p, one), "the same twice");
        assertNotEquals(after(p, one), after(p, other));
    }

    static class Program extends Thread {
        static int x;

        static Object go() {
            new Program().start();
            return x;
        }

        @Override
        public void run() {
            int r = x;
            r += 1;
            r += 2;
            x = r == 1 ? 3 : 4;
        }
    }

    private static Klass program(Machine vm) {
        return vm.klass(Program.class.getName().replace('.', '/'));
    }

    private static Loc x(Machine vm) {
        return new Loc(program(vm), program(vm).field("x").slot);
    }

    private static void set(Object of, String field, Object value) throws Exception {
        java.lang.reflect.Field f = of.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(of, value);
    }

    /** The state as lines after {@code change}, made once two threads run. */
    private static List<String> linesAfter(Platform p, Change change) {
        List<List<String>> lines = new java.util.ArrayList<>();
        Machine vm = new Machine(p, new ClassSource(Path.of("target/test-classes")), Chooser.FIRST, Places.ALL_LOUD);
        vm.watch = (at, options) -> {
            if (at.threads.size() == 2) {
                try {
                    change.to(at);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                lines.add(MachineState.lines(at));
                throw new Machine.Ended("");
            }
        };
        try {
            vm.run(Program.class.getName().replace('.', '/'), "go", null);
        } catch (Machine.Ended e) {
            return lines.get(0);
        }
        throw new IllegalStateException("two threads never ran");
    }

    /** The system's part by name too: a file written differs in the lines of that file, found by its path. */
    @Test
    void theStateAsLinesNamesAFile() throws Exception {
        List<String> without = linesAfter(Platform.sequential(), vm -> {});
        List<String> with = linesAfter(Platform.sequential(), vm -> {
            int fd = vm.os.files.open("/tmp/note", new nz.rd.determino.interp.os.FileSystem.How(true, true, true, false, false, false, false, false));
            vm.os.files.write(fd, new byte[] {7, 8, 9});
        });
        List<String> only = new java.util.ArrayList<>(with);
        only.removeAll(without);
        assertEquals(true, only.stream().anyMatch(l -> l.startsWith("os/files/root/name tmp/name note/seen = ")), String.join("\n", only));
        assertEquals(true, without.stream().anyMatch(l -> l.startsWith("os/clock/nanoseconds since start = ")), "the clock by name");
    }

    /** The same telling as text: two states that differ in one static field differ in that field's line, by its name. */
    @Test
    void theStateAsLinesNamesWhatDiffers() {
        for (Platform p : new Platform[] {Platform.sequential(), X86, ARM}) {
            List<String> five = linesAfter(p, vm -> program(vm).statics[program(vm).field("x").slot] = 5);
            List<String> six = linesAfter(p, vm -> program(vm).statics[program(vm).field("x").slot] = 6);
            assertEquals(five, linesAfter(p, vm -> program(vm).statics[program(vm).field("x").slot] = 5), "the same twice");
            List<String> onlyFive = new java.util.ArrayList<>(five);
            onlyFive.removeAll(six);
            List<String> onlySix = new java.util.ArrayList<>(six);
            onlySix.removeAll(five);
            String where = "class " + Program.class.getName().replace('.', '/') + "/static x = ";
            assertEquals(List.of(where + "5"), onlyFive, "on " + p);
            assertEquals(List.of(where + "6"), onlySix, "on " + p);
            // Threads, frames and objects are told by names a reader knows.
            assertEquals(true, five.stream().anyMatch(l -> l.startsWith("thread 1/frame 0 ") && l.contains("/pc = ")), "a frame's pc, by name");
            assertEquals(true, five.stream().anyMatch(l -> l.startsWith("object ") && l.contains("/field ")), "an object's field, by name");
        }
    }

    @Test
    void whichThreadKnowsAField() {
        differ(X86, vm -> read(vm, 0), vm -> read(vm, 1));
    }

    /** One thread knows x and the other the next field. */
    private static void read(Machine vm, int thread) {
        Loc x = x(vm);
        vm.knows.read(0, thread == 0 ? x : new Loc(x.base, x.index + 1), 0);
        vm.knows.read(1, thread == 1 ? x : new Loc(x.base, x.index + 1), 0);
    }

    /** Both threads know both fields, each one of them from a store. */
    @Test
    void whichThreadStoredAField() {
        differ(X86, vm -> stored(vm, 0), vm -> stored(vm, 1));
    }

    private static void stored(Machine vm, int thread) {
        Loc x = x(vm);
        Loc next = new Loc(x.base, x.index + 1);
        for (int t = 0; t < 2; t++) {
            vm.knows.wrote(t, t == thread ? x : next, 0);
            vm.knows.read(t, t == thread ? next : x, 0);
        }
    }

    /** Main may return while other threads still run: what it gave is the run's outcome, and so part of the state. */
    @Test
    void whatMainReturned() {
        differ(X86, vm -> vm.result = 1, vm -> vm.result = 2);
        differ(X86, vm -> vm.result = null, vm -> vm.result = vm.mirror(program(vm)));
    }

    @Test
    void whichThreadHasSeenAClassInitialized() {
        differ(X86, vm -> vm.threads.get(0).initsSeen.add(vm.klass("java/lang/Void")), vm -> vm.threads.get(1).initsSeen.add(vm.klass("java/lang/Void")));
    }

    @Test
    void whetherAClassWasInitializedWhileOthersRan() {
        differ(X86, vm -> program(vm).initStamp = 0, vm -> program(vm).initStamp = 1);
    }

    @Test
    void whoIsQueuedForAMonitor() {
        differ(X86, vm -> vm.monitor(vm.threads.get(0).object).queued.add(vm.threads.get(0)), vm -> vm.monitor(vm.threads.get(0).object).queued.add(vm.threads.get(1)));
    }

    @Test
    void theMonitorOfAClassNotInitialized() {
        differ(X86, vm -> vm.monitor(vm.mirror(vm.klass("java/lang/Void"))).inflated = false, vm -> vm.monitor(vm.mirror(vm.klass("java/lang/Void"))).inflated = true);
    }

    @Test
    void whatAWrittenClassIsFor() {
        differ(X86, vm -> vm.indy.linked.add("A.run()V@1"), vm -> vm.indy.linked.add("A.run()V@2"));
        differ(X86, vm -> vm.invoke.written.put("STATIC ()V", program(vm).methods.get("run()V")), vm -> vm.invoke.written.put("VIRTUAL ()V", program(vm).methods.get("run()V")));
    }

    @Test
    void whatWasPoppedAndIsStillHeld() {
        differ(X86, vm -> { }, vm -> vm.threads.get(1).top().stack[0] = vm.threads.get(0).object);
    }

    /** The {@code which}th instruction of this opcode in Program.run, done on an unfinished load of x; then the frame stands at one place whichever it was. */
    private static void step(Machine vm, int opcode, int which, Object... onStack) {
        GuestThread t = vm.threads.get(1);
        Klass.Method m = program(vm).methods.get("run()V");
        Frame f = new Frame(m, vm.mem);
        vm.mem.nextLoadMayStayLate();
        Object late = vm.access.read(t.id, x(vm), 0, nz.rd.determino.interp.jit.AccessCode.Mode.PLAIN);
        for (int i = 0; i < f.locals.length; i++) {
            f.locals[i] = late;
        }
        if (onStack.length > 0) {
            f.push(late);
            for (Object o : onStack) {
                f.push(o);
            }
        }
        while (m.code[f.pc].getOpcode() != opcode || which-- > 0) {
            f.pc++;
        }
        t.frames.add(f);
        t.granted = true;
        vm.interp.step(t);
        f.pc = 0;
    }

    @Test
    void whatIsAddedToAnUnfinishedValue() {
        differ(ARM, vm -> step(vm, Opcodes.IINC, 0), vm -> step(vm, Opcodes.IINC, 1));
    }

    @Test
    void whatAnUnfinishedValueIsPredictedAgainst() {
        differ(ARM, vm -> step(vm, Opcodes.IF_ICMPNE, 0, 1), vm -> step(vm, Opcodes.IF_ICMPNE, 0, 2));
    }

    @Test
    void howFullTheHeapIs() {
        differ(X86, vm -> set(vm.collector, "used", 1L), vm -> set(vm.collector, "used", 2L));
    }

    @Test
    void whichReferencesWaitForTheirQueue() {
        differ(X86, vm -> { }, vm -> {
            java.lang.reflect.Field f = vm.collector.getClass().getDeclaredField("toEnqueue");
            f.setAccessible(true);
            @SuppressWarnings("unchecked")
            List<Obj> waiting = (List<Obj>) f.get(vm.collector);
            waiting.add(vm.threads.get(0).object);
        });
    }

    // ---- the layers by themselves ----

    interface Feeds {
        void state(Digest d);
    }

    private static Digest.Key of(Feeds layer) {
        Digest d = new Digest((o, into) -> into.add(((Loc.Cell) o).id));
        layer.state(d);
        return d.key();
    }

    private static Loc place(int id) {
        Loc.Cell c = new Loc.Cell();
        c.id = id;
        return c.loc();
    }

    @Test
    void whatTheOutsideWasTold() {
        Os one = Os.of(Platform.Os.LINUX);
        Os other = Os.of(Platform.Os.LINUX);
        assertEquals(of(one::state), of(other::state));
        other.told.add("acknowledged");
        assertNotEquals(of(one::state), of(other::state));
    }

    /** A file made before a directory is listed, or after: the same files, and another listing. */
    @Test
    void whatAListingStillHas() throws Exception {
        FileSystem.How make = new FileSystem.How(false, true, true, false, false, false, false, false);
        FileSystem before = Os.of(Platform.Os.LINUX).files;
        before.open("f", make);
        long listing = before.openListing(".");
        FileSystem after = Os.of(Platform.Os.LINUX).files;
        after.openListing(".");
        after.open("f", make);
        assertNotEquals(of(before::state), of(after::state));
        assertNotEquals(null, before.nextListed(listing));
        FileSystem once = Os.of(Platform.Os.LINUX).files;
        once.open("f", make);
        once.openListing(".");
        assertNotEquals(of(before::state), of(once::state), "one name already read");
    }

    /** On macOS fsync hands the content to the drive: the first or the third of three contents, of the same bytes. */
    @Test
    void whichContentWasHandedOver() throws Exception {
        Digest.Key[] keys = new Digest.Key[2];
        for (int late = 0; late < 2; late++) {
            FileSystem files = Os.of(Platform.Os.MACOS).files;
            int fd = files.open("f", new FileSystem.How(false, true, true, false, false, false, false, false));
            for (int i = 0; i < 3; i++) {
                files.writeAt(fd, 0, new byte[] {(byte) (i % 2)});
                if (i == 2 * late) {
                    files.sync(fd, FileSystem.Sync.FSYNC);
                }
            }
            keys[late] = of(files::state);
        }
        assertNotEquals(keys[0], keys[1]);
    }

    @Test
    void whichHalfIsInAStoreBuffer() {
        X86Tso low = new X86Tso();
        X86Tso high = new X86Tso();
        low.concurrent();
        high.concurrent();
        low.store(0, place(1).low(), 1, 0, 0, Memory.StoreKind.PLAIN);
        high.store(0, place(1).high(), 1, 0, 0, Memory.StoreKind.PLAIN);
        assertNotEquals(of(low::state), of(high::state));
    }

    interface Writes {
        void to(PropagatingStorage s, Loc x, Loc y);
    }

    private static Digest.Key power(int before, Writes writes) {
        PropagatingStorage s = new PropagatingStorage(Chooser.FIRST);
        Loc x = place(1);
        x.poke(before);
        writes.to(s, x, place(2));
        return of(s::state);
    }

    /** A thread that no write has reached still reads it. */
    @Test
    void whatAPlaceHeldBeforeAnyWriteOnPower() {
        assertNotEquals(power(0, (s, x, y) -> s.write(0, x, 5)), power(1, (s, x, y) -> s.write(0, x, 5)));
    }

    /** Of two writes that nothing orders, the last write to the place being a third. */
    @Test
    void whichWriteWasMadeFirstOnPower() {
        assertNotEquals(power(0, (s, x, y) -> { s.write(0, x, 1); s.write(1, x, 2); s.write(2, x, 3); }),
                power(0, (s, x, y) -> { s.write(1, x, 2); s.write(0, x, 1); s.write(2, x, 3); }));
    }

    /** A write reaches threads 0 and 3, the one before a barrier of thread 1's reaches both and the other after it. */
    @Test
    void whereAWriteCameBeforeABarrierOnPower() {
        assertNotEquals(power(0, (s, x, y) -> around(s, y, 0, 3)), power(0, (s, x, y) -> around(s, y, 3, 0)));
    }

    private static void around(PropagatingStorage s, Loc y, int early, int late) {
        s.observes(3, 3); // so that there are four threads
        s.write(2, y, 1);
        s.arrives(early, y);
        s.pass(s.barrier(1, Memory.Barrier.FULL));
        s.arrives(late, y);
    }
}
