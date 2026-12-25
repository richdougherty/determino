package nz.rd.determino.interp.vm;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.interp.Digest;
import nz.rd.determino.interp.cpu.Loc;

/**
 * The state of a whole machine, as a {@link Digest}: the runtime's own (threads with their frames, monitors, parking,
 * class initialization, what was printed), the heap as reached from those, and each layer's below and beside it
 * (processor, operating system, collector).
 *
 * <p>An object is named by its id. Ids need not be the same over interleavings for this to be right: within one
 * state a name stands for one object, so two different states never get one digest by naming; names that differ
 * between two orders that come to "the same" state only make the search see two states where it could see one.
 *
 * <p>Left out, each because the rest of the state gives it again or the program cannot see it: what methods have
 * resolved (making a link initializes classes and makes objects, which are state; which call sites are linked is
 * told, since the classes made for them are named by a count), the classes that are loaded and not initialized (but
 * for their Class objects), where exceptions were made, counts for reports. The search's own clocks of who comes
 * after whom are told when the search goes by states seen (sched.Places.state). Every field of the machine is on a list with what is true of it: DigestCoversStateTest.
 *
 * <p>A thread that waits is "what it waits for, in words, and whether that holds now": it does its instruction
 * again when it may go on, so the instruction (its frame) and the rest of the state say what will happen.
 */
final class MachineState implements Digest.Names {
    private final Machine vm;
    private final List<Ref> todo = new ArrayList<>();
    private final Set<Ref> met = Collections.newSetFromMap(new IdentityHashMap<>());

    private MachineState(Machine vm) {
        this.vm = vm;
    }

    static Digest.Key of(Machine vm) {
        return told(vm, new MachineState(vm), false).key();
    }

    /**
     * The same state as sorted lines of text, each {@code where/name = value}: what a reader, or a diff of two
     * states, goes by. Two states have the same lines just when they have the same digest (but for a collision).
     */
    static List<String> lines(Machine vm) {
        return told(vm, new MachineState(vm), true).lines();
    }

    private static Digest told(Machine vm, MachineState s, boolean lines) {
        Digest d = lines ? Digest.listing(s) : new Digest(s);
        s.machine(d);
        while (!s.todo.isEmpty()) {
            Ref r = s.todo.remove(s.todo.size() - 1);
            d.addUnordered(s.object(r, d.apart().in("object", d.listing() ? called(r) : null)));
        }
        return d;
    }

    /** An object's name in the lines: who made it and as which of their allocations (the same in every run), and its class. */
    private static String called(Ref r) {
        return Long.toHexString(r.id) + " " + r.klass.name;
    }

    @Override
    public void name(Object o, Digest d) {
        if (o instanceof Ref r) {
            d.said(d.listing() ? "object " + called(r) : null, 20, r.id);
            if (met.add(r)) {
                todo.add(r);
            }
        } else if (o instanceof Klass k) {
            d.said(d.listing() ? "class " + k.name : null, 21, k.name);
        } else if (o instanceof GuestThread t) {
            d.said(d.listing() ? "thread " + t.id : null, 22, t.id, t.stableId);
        } else if (o instanceof Loc.Cell c) {
            d.said(d.listing() ? "cell " + c.id : null, 23, c.id);
        } else {
            throw new IllegalStateException("no way to say what state this is: " + o.getClass().getName());
        }
    }

    /** In a search by states: the order of the search's counts, by which they are told. */
    private nz.rd.determino.interp.sched.Places.Ranks ranks;

    private void machine(Digest d) {
        // Each layer's part has its place in the lines; inside a layer, what has no name yet is numbered.
        if (vm.knows != null) {
            d.in("compiler knows");
            vm.knows.state(d);
            d.out();
        }
        if (vm.seen != null) {
            d.in("search clocks");
            java.util.List<int[]> inits = new java.util.ArrayList<>();
            for (Klass k : vm.klasses.values()) {
                if (k.initClock != null) {
                    inits.add(k.initClock);
                }
            }
            ranks = vm.places.ranks(inits);
            vm.places.state(d, ranks); // the search's clocks of who comes after whom, by their order: see Places.state
            d.out();
        }
        d.in("machine");
        d.named("more than one thread").add(vm.concurrent).named("identity hashes given").add(vm.identityHashes).named("output").add(vm.stdout);
        d.named("main gave").value(vm.result);
        d.named("time may pass").add(vm.events.timeMayPass()); // it goes by how much the threads have worked, which is not told
        d.in("classes written");
        written(d);
        d.out();
        d.named("threads").add(vm.threads.size());
        d.out();
        for (GuestThread t : vm.threads) {
            d.in("thread", t.id);
            thread(t, d);
            d.out();
        }
        for (Klass k : vm.klasses.values()) {
            // A class not initialized is told only for its Class object, which may be locked or changed before that.
            if (k.init != Klass.Init.NOT || k.mirror != null) {
                Digest one = d.apart().in("class", k.name);
                one.named("name").add(k.name).named("initialized").said(k.init, k.init.ordinal()).named("initialized by").value(k.initThread);
                one.named("initialized at").add(k.initStamp).named("its Class object").value(k.mirror);
                one.named("early and not yet used").add(k.earlyUnused ? 1 : 0); // while so, what the program touches is held against it (EarlyWatch)
                if (k.failedWith != null) {
                    one.named("failed").add(k.failure).named("by").value(k.failedWith);
                }
                if (vm.seen != null && k.initClock != null) {
                    // The search's clock kept at the end of the initialization: the first other thread to use the
                    // class comes after it, so in a search by states it is state like the other clocks.
                    one.in("initializer's clock");
                    ranks.tell(one, k.initClock);
                    one.out();
                }
                String[] names = one.listing() ? staticNames(k) : null;
                for (int i = 0; i < k.statics.length; i++) {
                    one.named(names == null ? null : names[i]).value(k.statics[i]);
                }
                d.addUnordered(one);
            }
        }
        for (Map.Entry<String, Obj> e : vm.interned.entrySet()) {
            d.addUnordered(d.apart().in("interned string").add(e.getKey()).value(e.getValue()));
        }
        for (Object o : vm.held) {
            d.addUnordered(d.apart().in("held by the machine").value(o));
        }
        d.in("memory");
        vm.mem.state(d);
        d.out().in("os");
        vm.os.state(d);
        d.out().in("collector");
        vm.collector.state(d);
        d.out();
    }

    private static String[] staticNames(Klass k) {
        String[] names = new String[k.statics.length];
        for (Klass.Field f : k.declaredFields()) {
            if (f.isStatic() && f.slot >= 0 && f.slot < names.length) {
                names[f.slot] = "static " + f.name;
            }
        }
        return names;
    }

    /** What the classes that the machine wrote were written for: their names only count them. */
    private void written(Digest d) {
        d.add(vm.indy.linked.size());
        for (String site : vm.indy.linked) {
            d.add(site);
        }
        if (vm.invoke != null) {
            for (Map.Entry<String, Klass.Method> e : vm.invoke.written.entrySet()) {
                d.addUnordered(d.apart().add(24).add(e.getKey()).add(e.getValue().key()));
            }
        }
    }

    private void thread(GuestThread t, Digest d) {
        d.named("id").add(t.id).named("stable id").add(t.stableId).named("its Thread object").value(t.object);
        d.named("started").add(t.started).named("ended").add(t.ended).named("daemon").add(t.daemon);
        d.named("blocked").add(t.blocker != null).named("blocked on").add(t.blockedOn).named("kind of wait").add(t.waits == null ? null : t.waits.name()).named("could go on").add(t.blocker != null && t.canRun());
        d.named("deadline").add(t.deadline).named("timed out").add(t.timedOut).named("to be thrown").value(t.pendingThrow);
        d.named("uncaught").value(t.uncaught).named("uncaught handed on").add(t.dispatched);
        d.named("asks for a step").add(t.wantsGrant).named("has a step waiting").add(t.next != null);
        d.named("park permit").add(t.permit).named("park permit in memory").value(t.permitWord.peek(0)).named("alive in memory").value(t.lifeWord.peek(0));
        d.named("interrupted").add(t.interrupted).named("in wait").add(t.waitingOn != null).named("monitor count kept over wait").add(t.waitCount);
        d.named("notified").add(t.notified).named("objects made").add(t.allocations).named("threads made").add(t.spawned).named("threads named").add(t.named);
        d.named("ended at").add(t.endStamp).named("branches predicted").add(t.predicted);
        // The laps count for something only while somebody waits with a time limit; else they only put the threads in order.
        java.util.Map<GuestThread.Stood, Integer> laps = vm.events.someTimeLimit ? vm.events.laps.of(t) : java.util.Map.of();
        d.named("one step").add(t.oneStep == null ? "" : t.oneStep.name);
        // A first time is no lap yet, and is left out: how a thread came to where it stands makes no other state of it.
        d.named("let others go").add(t.letOthersGo > 0).named("came round to").add((int) laps.values().stream().filter(n -> n > 1).count());
        laps.forEach((at, times) -> {
            if (times > 1) {
                d.addUnordered(d.apart().add(at.method().key()).add(at.pc()).add(Math.min(Laps.ROUND, times)));
            }
        });
        d.named("array copy at").add(t.copy == null ? -1 : t.copy.at);
        if (t.copy != null) {
            d.in("array copy loaded");
            for (Object v : t.copy.loaded) {
                d.value(v);
            }
            d.out();
        }
        d.in("call depends on");
        vm.mem.depState(t.callDep, d);
        d.out();
        Digest seen = d.apart().in("class initializations seen").named("thread").add(t.id);
        for (Klass k : t.initsSeen) {
            seen.addUnordered(seen.apart().add(k.name));
        }
        d.addUnordered(seen);
        d.named("frames").add(t.frames.size()).named("stack overflowing").add(t.overflowing);
        int depth = 0;
        for (Frame f : t.frames) {
            d.in("frame", d.listing() ? depth++ + " " + f.m.key() : null);
            d.named("method").add(f.m.key()).named("first word of a two-word access").value(f.firstWord).named("high word first").add(f.highFirst);
            d.named("pc").add(f.pc).named("sp").add(f.sp).named("in a call").add(f.inCall).named("holds lock of").value(f.locked);
            d.named("does something on return").add(f.onReturn != null).named("holds for return").value(f.onReturnHolds).named("initializing").value(f.initializing);
            d.in("depends on");
            vm.mem.depState(f.dep, d);
            d.out();
            for (int i = 0; i < f.locals.length; i++) {
                d.named(d.listing() ? "local " + i : null).value(f.locals[i]);
                d.in("local depends on", i);
                vm.mem.depState(f.localDeps[i], d);
                d.out();
            }
            for (int i = 0; i < f.sp; i++) {
                d.named(d.listing() ? "stack " + i : null).value(f.stack[i]);
                d.in("stack depends on", i);
                vm.mem.depState(f.stackDeps[i], d);
                d.out();
            }
            for (int i = f.sp; i < f.stack.length; i++) {
                // popped and not yet written over: a collection still takes it as held
                d.named(d.listing() ? "stack " + i + " (popped)" : null).value(f.stack[i]);
            }
            d.out();
        }
    }

    private Digest object(Ref r, Digest d) {
        d.named("id").add(r.id).named("class").add(r.klass.name).named("identity hash").add(r.hash);
        if (r.monitor != null) {
            Monitor m = r.monitor;
            d.named("monitor owner").value(m.owner).named("monitor count").add(m.count).named("lock word in memory").value(m.word.peek(0));
            d.named("monitor inflated").add(m.inflated ? 1 : 0).named("monitor waiters").add(m.waiters.size());
            d.in("monitor waiters");
            for (GuestThread w : m.waiters) {
                d.value(w);
            }
            d.out();
            for (GuestThread w : m.queued) {
                d.addUnordered(d.apart().named("queued for the monitor").value(w)); // who came first changes nothing
            }
        } else {
            d.named("monitor").add(-1);
        }
        if (r instanceof Obj o) {
            for (int i = 0; i < o.fields.length; i++) {
                d.named(d.listing() ? "field " + o.klass.instanceField(i).name : null).value(o.fields[i]);
            }
            d.in("kept by the machine");
            kept(o.vmData, d);
            d.out();
        } else {
            Arr a = (Arr) r;
            d.named("length").add(a.length);
            d.in("elements");
            switch (a.data) {
                case byte[] x -> d.add(x);
                case char[] x -> { for (char c : x) d.add(c); }
                case short[] x -> { for (short c : x) d.add(c); }
                case int[] x -> { for (int c : x) d.add(c); }
                case long[] x -> { for (long c : x) d.add(c); }
                case float[] x -> { for (float c : x) d.add(Float.floatToRawIntBits(c)); }
                case double[] x -> { for (double c : x) d.add(Double.doubleToRawLongBits(c)); }
                default -> { for (Object v : (Object[]) a.data) d.value(v); }
            }
            d.out();
        }
        return d;
    }

    /** What the machine keeps for an object. */
    private void kept(Object data, Digest d) {
        if (data == null) {
            d.add(30);
        } else if (data instanceof Klass || data instanceof GuestThread) {
            d.value(data);
        } else if (data instanceof InvokeNatives.Handle h) {
            d.add(31).add(h.kind.ordinal()).add(h.desc).value(h.refc).add(h.method == null ? null : h.method.key());
            d.add(h.field == null ? null : h.field.owner.name + "." + h.field.name).value(h.inner).add(h.pos).add(h.bound.length);
            for (Object b : h.bound) {
                d.value(b);
            }
        } else if (data instanceof VarHandles.Target t) {
            d.add(32).add(t.field() == null ? null : t.field().owner.name + "." + t.field().name).value(t.array()).add(t.view()).add(t.big());
        } else if (data instanceof List<?> trace) {
            d.add(33).add(trace.size());
            for (Object at : trace) {
                LangNatives.At x = (LangNatives.At) at;
                d.add(x.klass().name).add(x.method()).add(x.line());
            }
        } else {
            throw new IllegalStateException("no way to say what state this is: " + data.getClass().getName());
        }
    }
}
