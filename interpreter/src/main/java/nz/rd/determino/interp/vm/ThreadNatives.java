package nz.rd.determino.interp.vm;

import java.util.List;
import java.util.function.BiConsumer;
import nz.rd.determino.interp.sched.Sleep.Footprint;

/**
 * What a program can ask about threads other than the one that asks: which there are, where each is, what it waits for;
 * by Thread's own methods and by the management beans (java.lang.management), whose Java code is the JDK's.
 *
 * <p>Asking is a step that is ordered against every other step, as Thread.getState is (see {@link Natives}), so each
 * state that another thread passes through at one of its own steps can be seen.
 *
 * <p>Not as a JVM has it: the threads a JVM has for itself (Reference Handler, Signal Dispatcher) are not there; a
 * stack begins with the Java method that waits, without the native one above it (Unsafe.park); how often a thread
 * blocked or waited is told as 0; and the optional measurements (processor time, allocation, contention) are told to
 * be unsupported, which the interface allows a JVM. The monitors and synchronizers a thread holds, memory and
 * collector beans are not modelled and end the run by name.
 */
final class ThreadNatives {
    private final Machine vm;

    private ThreadNatives(Machine vm) {
        this.vm = vm;
    }

    static void register(Machine vm, BiConsumer<String, Natives.Model> reg) {
        ThreadNatives n = new ThreadNatives(vm);
        String thread = "java/lang/Thread.";
        reg.accept(thread + "getThreads()[Ljava/lang/Thread;", n.looking((t, a) -> n.living(t)));
        reg.accept(thread + "getStackTrace0()Ljava/lang/Object;", n.looking((t, a) -> {
            GuestThread of = (GuestThread) ((Obj) a[0]).vmData;
            return of == null || !of.alive() ? null : LangNatives.trace(vm, t, of, Integer.MAX_VALUE);
        }));
        reg.accept(thread + "dumpThreads([Ljava/lang/Thread;)[[Ljava/lang/StackTraceElement;", n.looking((t, a) -> {
            Arr of = (Arr) a[0];
            Arr out = vm.newArray(t, vm.klass("[[Ljava/lang/StackTraceElement;"), of.length);
            for (int i = 0; i < of.length; i++) {
                GuestThread g = (GuestThread) ((Obj) of.peek(i)).vmData;
                out.poke(i, g == null || !g.alive() ? null : LangNatives.trace(vm, t, g, Integer.MAX_VALUE));
            }
            return out;
        }));
        n.management(reg);
    }

    private Natives.Model looking(Natives.Model m) {
        return (t, a) -> vm.visible(t, Footprint.ALL) ? m.call(t, a) : Natives.RETRY;
    }

    private Arr living(GuestThread t) {
        List<Obj> all = vm.threads.stream().filter(GuestThread::listed).map(g -> g.object).toList();
        Arr out = vm.newArray(t, vm.klass("[Ljava/lang/Thread;"), all.size());
        for (int i = 0; i < out.length; i++) {
            out.poke(i, all.get(i));
        }
        return out;
    }

    private void management(BiConsumer<String, Natives.Model> reg) {
        // In place of its body, which finds and loads a native library: the JDK's libraries are the models of their natives.
        reg.accept("java/lang/Runtime.loadLibrary0(Ljava/lang/Class;Ljava/lang/String;)V", (t, a) -> {
            Klass by = (Klass) ((Obj) a[1]).vmData;
            if (by.file != null || !vm.source.isJdks(by.name)) {
                throw vm.unmodelled("a native library of the program's own (" + vm.hostString(a[2]) + ")");
            }
            return null;
        });
        String machine = "sun/management/VMManagementImpl.";
        reg.accept(machine + "getVersion0()Ljava/lang/String;", (t, a) -> vm.intern("4.0"));
        reg.accept(machine + "initOptionalSupportFields()V", (t, a) -> null); // all false: none is supported
        reg.accept(machine + "isThreadContentionMonitoringEnabled()Z", (t, a) -> 0);
        reg.accept(machine + "isThreadCpuTimeEnabled()Z", (t, a) -> 0);
        reg.accept(machine + "isThreadAllocatedMemoryEnabled()Z", (t, a) -> 0);
        reg.accept(machine + "getVmArguments0()[Ljava/lang/String;", (t, a) -> vm.newArray(t, vm.klass("[Ljava/lang/String;"), 0));
        reg.accept(machine + "getAvailableProcessors()I", (t, a) -> vm.os.processors());
        reg.accept(machine + "getLiveThreadCount()I", looking((t, a) -> living(t).length));
        reg.accept(machine + "getDaemonThreadCount()I", looking((t, a) -> (int) vm.threads.stream().filter(g -> g.listed() && g.daemon).count()));
        reg.accept(machine + "getTotalThreadCount()J", looking((t, a) -> vm.threads.stream().filter(g -> g.started).count()));
        String bean = "sun/management/ThreadImpl.";
        reg.accept(bean + "getThreads()[Ljava/lang/Thread;", looking((t, a) -> living(t)));
        reg.accept(bean + "getThreadInfo1([JI[Ljava/lang/management/ThreadInfo;)V", looking((t, a) -> {
            Arr ids = (Arr) a[0];
            int most = (Integer) a[1] < 0 ? Integer.MAX_VALUE : (Integer) a[1];
            for (int i = 0; i < ids.length; i++) {
                GuestThread of = byId((Long) ids.peek(i));
                if (of != null) {
                    ((Arr) a[2]).poke(i, info(t, of, most));
                }
            }
            return Natives.CALLED;
        }));
        reg.accept(bean + "dumpThreads0([JZZI)[Ljava/lang/management/ThreadInfo;", looking((t, a) -> {
            if ((Integer) a[1] != 0 || (Integer) a[2] != 0) {
                throw vm.unmodelled("the monitors and synchronizers a thread holds (ThreadMXBean.dumpAllThreads)");
            }
            List<GuestThread> of = a[0] == null ? vm.threads.stream().filter(GuestThread::listed).toList()
                    : java.util.stream.IntStream.range(0, ((Arr) a[0]).length).mapToObj(i -> byId((Long) ((Arr) a[0]).peek(i))).toList();
            Arr out = vm.newArray(t, vm.klass("[Ljava/lang/management/ThreadInfo;"), of.size());
            t.top().push(out, 0); // the call's value; the constructors now run above it
            for (int i = 0; i < out.length; i++) {
                out.poke(i, of.get(i) == null ? null : info(t, of.get(i), (Integer) a[3]));
            }
            return Natives.CALLED;
        }));
    }

    private GuestThread byId(long id) {
        for (GuestThread g : vm.threads) {
            if (g.listed() && vm.getField(g.object, "tid").equals(id)) {
                return g;
            }
        }
        return null;
    }

    /** A ThreadInfo of a thread as it is now; its constructor is called next. */
    private Obj info(GuestThread t, GuestThread of, int most) {
        Klass k = vm.klass("java/lang/management/ThreadInfo");
        Obj info = vm.newObject(t, k);
        int status = switch (of.state()) { // the bits jdk.internal.misc.VM.toThreadState reads
            case "BLOCKED" -> 0x401;
            case "WAITING" -> 0x11;
            case "TIMED_WAITING" -> 0x21;
            default -> 5;
        };
        Ref at = waitsAt(of);
        Object owner = null;
        if (at instanceof Obj lock && of.waits == GuestThread.Waits.PARK) { // a java.util.concurrent lock says itself who has it
            owner = lock.klass.isSubclassOf(vm.klass("java/util/concurrent/locks/AbstractOwnableSynchronizer")) ? vm.getField(lock, "exclusiveOwnerThread") : null;
        } else if (at != null && at.monitor.owner != null) {
            owner = at.monitor.owner.object;
        }
        vm.invoke.push(t, k.methods.get("<init>(Ljava/lang/Thread;ILjava/lang/Object;Ljava/lang/Thread;JJJJ[Ljava/lang/StackTraceElement;)V"), new Object[] {
            info, of.object, status, at, owner, 0L, -1L, 0L, -1L, LangNatives.trace(vm, t, of, most)}, null);
        return info;
    }

    /** The object whose monitor the thread wants or whose notify it waits for, or what LockSupport.park was told; or null. */
    private Ref waitsAt(GuestThread of) {
        if (of.blocker == null || of.waits == null) {
            return null;
        }
        return switch (of.waits) {
            case PARK -> (Ref) vm.getField(of.object, "parkBlocker");
            case MONITOR, WAIT -> vm.refs.values().stream()
                    .filter(r -> r.monitor != null && (of.waitingOn != null ? r.monitor == of.waitingOn : r.monitor.queued.contains(of))).findFirst().orElse(null);
            case SLEEP -> null;
        };
    }
}
