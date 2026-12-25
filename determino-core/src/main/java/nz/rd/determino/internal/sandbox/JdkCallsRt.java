package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Rt.ctx;

import nz.rd.determino.internal.engine.Ctx;
import nz.rd.determino.internal.engine.Engine;
import nz.rd.determino.internal.jdk.JdkClasses;
import nz.rd.determino.internal.jdk.JdkMonitors;

/**
 * Hooks around the program's calls into the JDK's code, which the sandbox doesn't see inside: a step and a fence where
 * that code may synchronise, the sandbox's monitor where it takes a real one, and a compiler barrier where C2 wouldn't
 * inline the call. What the thread itself must have done by then is {@link CrossingsRt}'s.
 */
public final class JdkCallsRt {
    private JdkCallsRt() {}

    /** Before a call that hands the program's arrays to the JDK's code ({@code JdkCalls.arraysGiven}): a step on them. */
    public static void jdkGivenArrays(Object a, Object b, boolean writes, int site) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).memory.arraysGiven(c, a, b, writes, true, site);
        }
    }

    /**
     * {@code System.arraycopy} in a copy's code ({@code ArrayList.remove}, and {@code grow} by {@code Arrays.copyOf}): the
     * JVM's, as part of the step before, which is told what elements it reads and writes.
     */
    public static void copysArraycopy(Object src, int srcPos, Object dest, int destPos, int length) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).memory.copysArraycopy(c, src, srcPos, dest, destPos, length);
        }
        System.arraycopy(src, srcPos, dest, destPos, length);
    }

    /**
     * Before a call that reads arrays where nobody sees, in a copy's code or after the call's own step: told as part of the
     * step before.
     */
    public static void copyReadsArrays(Object a, Object b, boolean writes, int site) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).memory.arraysGiven(c, a, b, writes, false, site);
        }
    }

    /** Before {@code super.clone()}: a step on the object's fields. */
    public static void copiesFields(Object o, int site) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).memory.copiesFields(c, o, site);
        }
    }

    /**
     * Before the JDK's code reads or changes {@code used}: if that is {@code Arrays.asList}'s list, or a view, a wrapper or
     * an iterator of one, or a buffer over an array, a step on the elements of the array under it, which the program may
     * reach by the array too.
     */
    private static void usesUnderlying(Ctx c, Object used, boolean writes, int site) {
        Object array = arrayUnder(used);
        if (array != null) {
            Machine.of(c).memory.arraysGiven(c, array, null, writes, true, site);
        }
    }

    /** Before a copy's code reads what remains of {@code buffer}, a buffer of the program's, or writes there: as part of its last step. */
    public static void copyUsesBuffer(java.nio.Buffer buffer, int length, boolean writes) {
        Ctx c = Engine.current();
        Object array = c == null ? null : underBuffer(buffer);
        if (array != null) {
            int from = buffer.hasArray() ? buffer.arrayOffset() + buffer.position() : 0;
            length = buffer.hasArray() ? length : java.lang.reflect.Array.getLength(array); // Where it starts isn't told.
            if (writes) {
                Machine.of(c).memory.arrayFilled(c, "put", array, from, length);
            } else {
                Machine.of(c).memory.arrayRead(c, "get", array, from, length);
            }
        }
    }

    /** Before a call that is given {@code buffer}, whose code may read what remains of it. */
    public static void callReadsBuffer(java.nio.Buffer buffer) {
        if (buffer != null) {
            copyUsesBuffer(buffer, buffer.remaining(), false);
        }
    }

    /**
     * Before {@code o.hashCode()}, where a hook makes the call: the thread's stores to the array under {@code o} are in memory,
     * and no later read of it is older than what the JDK's code reads, which is a step.
     */
    static void hashReads(Object o) {
        Ctx c = CrossingsRt.forAHash(o) ? Engine.current() : null;
        Object array = c == null ? null : arrayUnder(o);
        if (array != null) {
            Machine.of(c).memory.hashed(c, array);
        }
    }

    private static Object arrayUnder(Object used) {
        return used instanceof java.nio.Buffer b ? underBuffer(b) : underList(ConcurrentUse.shown(used));
    }

    private static Object underList(Object shown) {
        long offset = ARRAY_UNDER.get(shown.getClass());
        return offset <= 0 ? null : nz.rd.determino.internal.host.HostUnsafe.getReference(shown, offset);
    }

    /**
     * Where {@code Arrays.asList}'s list, or its iterator, has its array; less than 0 where a stream has the one it reads, which
     * the program gave it: that far below; 0 for any other class.
     */
    private static final ClassValue<Long> ARRAY_UNDER = new ClassValue<>() {
        @Override
        protected Long computeValue(Class<?> type) {
            String name = jdkClass(type);
            if (!nz.rd.determino.internal.host.HostUnsafe.available()
                    || !name.equals("java.util.Arrays$ArrayList")
                            && !name.equals("java.util.Arrays$ArrayItr")
                            && !name.equals("java.io.ByteArrayInputStream")
                            && !name.equals("java.io.CharArrayReader")) {
                return 0L;
            }
            try {
                return name.startsWith("java.io.")
                        ? -nz.rd.determino.internal.host.HostUnsafe.objectFieldOffset(type.getDeclaredField("buf"))
                        : nz.rd.determino.internal.host.HostUnsafe.objectFieldOffset(type.getDeclaredField("a"));
            } catch (ReflectiveOperationException e) {
                return 0L;
            }
        }
    };

    /** A heap buffer's array, or null: for a direct one, or a view as another type. */
    private static Object underBuffer(java.nio.Buffer b) {
        return b.hasArray()
                ? b.array()
                : BYTES_UNDER > 0 && b.isReadOnly() && b instanceof java.nio.ByteBuffer
                        ? nz.rd.determino.internal.host.HostUnsafe.getReference(b, BYTES_UNDER)
                        : null;
    }

    /** Where a {@code ByteBuffer} has its array, which one that can only be read doesn't give; 0 if that can't be asked. */
    private static final long BYTES_UNDER = bytesUnder();

    private static long bytesUnder() {
        try {
            return nz.rd.determino.internal.host.HostUnsafe.available()
                    ? nz.rd.determino.internal.host.HostUnsafe.objectFieldOffset(
                            java.nio.ByteBuffer.class.getDeclaredField("hb"))
                    : 0;
        } catch (ReflectiveOperationException e) {
            return 0;
        }
    }

    /** The methods, up to their arguments, that write the array under a list or a buffer: they have no others. */
    private static boolean writesElements(Object receiver, String method) {
        return receiver instanceof java.nio.Buffer
                ? method.startsWith("put") || method.startsWith("compact(")
                : method.startsWith("set(") || method.startsWith("sort(") || method.startsWith("replaceAll(");
    }

    /** The methods that read no element, of a list, an iterator or a buffer. A stream reads them later: it is told as it is made. */
    private static final java.util.Set<String> READ_NO_ELEMENT = java.util.Set.of(
            "size",
            "isEmpty",
            "iterator",
            "listIterator",
            "subList",
            "reversed",
            "hasNext",
            "hasPrevious",
            "nextIndex",
            "previousIndex",
            "add",
            "position",
            "limit",
            "capacity",
            "mark",
            "reset",
            "flip",
            "rewind",
            "clear",
            "remaining",
            "hasRemaining",
            "slice",
            "duplicate",
            "asReadOnlyBuffer",
            "array",
            "arrayOffset",
            "hasArray",
            "isDirect",
            "isReadOnly",
            "order",
            "getClass");

    /** Every call on a JDK object comes here: whether there is an array is asked first, before the method's name is read. */
    private static void elementsUsed(Ctx c, Object receiver, String method, int site) {
        Object array;
        if (receiver instanceof java.nio.Buffer b) {
            array = underBuffer(b);
        } else {
            Object shown = ConcurrentUse.shown(receiver);
            long offset = ARRAY_UNDER.get(shown.getClass());
            if (offset == 0) {
                return;
            }
            array = nz.rd.determino.internal.host.HostUnsafe.getReference(shown, Math.abs(offset));
            if (offset < 0) {
                if (array != null) { // No step: a stream is read a byte at a time.
                    Machine.of(c).memory.readUnseen(c, array);
                }
                return;
            }
        }
        if (array == null) {
            return;
        }
        boolean writes = writesElements(receiver, method);
        if (writes || !READ_NO_ELEMENT.contains(method.substring(0, method.indexOf('(')))) {
            Machine.of(c).memory.arraysGiven(c, array, null, writes, true, site);
        }
    }

    /** Before and after a call C2 doesn't inline (too big, native, recursive): a compiler barrier. Takes no step. */
    public static void compiledCall() {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).compiler.compiledCall(c);
        }
    }

    /** Where the method makes an object that it then stores ({@link NewObjects}). Takes no step. */
    public static void newObject() {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).compiler.newObject(c);
        }
    }

    /** Before a call into the JDK's code that may synchronise, unseen: a step that may touch anything, and a fence. */
    public static void jdkCall(int site) {
        Ctx c = ctx();
        Machine.of(c).jdkSync.call(c, site);
    }

    /** As {@link #jdkVirtual}, for a call through a handle that takes nothing: no step here for a fence, whose step is its own. */
    public static void handleCall(java.lang.invoke.MethodHandle h, int site) {
        if (!SeamsRt.isFence(h)) {
            jdkVirtual(h, site);
        }
    }

    /** As {@link #jdkCall}, from a copy's code ({@link JdkCalls#copysCall}). */
    public static void copysCall(int site) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).jdkSync.copysCall(c, site);
        }
    }

    /** The steps the run has taken, before a collection's code, unseen, runs the program's ({@link JdkCalls#programRan}). */
    public static long steps() {
        Ctx c = Engine.current();
        return c == null ? 0 : c.engine().steps();
    }

    /** After it: {@code before} is what {@link #steps} gave. */
    public static void programRan(long before, int site) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).jdkSync.goesOn(c, site, before);
        }
    }

    /** After a library's call that may have run the program's code ({@link JdkCalls#libraryRan}). */
    public static void libraryRan(long before, int site) {
        Ctx c = Engine.current();
        if (c != null && c.engine().steps() != before) { // Mostly none: the machine's lookup is dear for so many calls.
            Machine.of(c).jdkSync.libraryGoesOn(c, site, before);
        }
    }

    /** After a {@code ClassValue.get} ({@link JdkCalls#classValue}). */
    public static void valueComputed() {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).jdkSync.returned(c);
        }
    }

    /** After a collection's code ran the program's on an element, and goes on to the next ({@link JdkCalls#traversed}). */
    public static void traversed(int site, boolean changes) {
        Ctx c = Engine.current();
        if (c == null) {
            return;
        }
        if (changes) {
            Machine.of(c).jdkSync.goesOn(c, site, -1); // Always a step.
        } else {
            Machine.of(c).jdkSync.looks(c, site, false);
        }
    }

    /** The same in an interface's own code ({@code Iterable.forEach}), if threads meet in {@code all}. */
    public static void traversed(Object all, int site, boolean changes) {
        if (meetsThreads(all)) {
            traversed(site, changes);
        }
    }

    /** As a collection's spliterator is asked to go on ({@link JdkCalls#traversalStarts}). */
    public static void traversalStarts(int site) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).jdkSync.looks(c, site, true);
        }
    }

    /** The same, of a spliterator of {@code all}'s that isn't its class's own; null if it is of an iterator alone. */
    public static void traversalStarts(Object all, int site) {
        if (all != null && meetsThreads(all)) {
            traversalStarts(site);
        }
    }

    /** Whether {@code all} is a collection of {@code java.util.concurrent}'s, or an iterator of one, that isn't stepped inside. */
    private static boolean meetsThreads(Object all) {
        Callee callee = CALLEES.get(all.getClass());
        Ctx c = Engine.current();
        if (callee == null
                || c == null
                || !callee.jdkClass().startsWith("java.util.concurrent.")
                || callee.jdkClass().startsWith("java.util.concurrent.CopyOnWrite")) {
            return false;
        }
        ClassView view = view(callee, Machine.of(c));
        return !view.steppedInside() && view.callSynchronises();
    }

    /** {@link #copysCall}, if a call into the receiver's code synchronises, as {@link #jdkVirtual} is for the program's. */
    public static void copysInterfaceCall(Object receiver, int site) {
        Callee callee = receiver == null ? null : CALLEES.get(receiver.getClass());
        Ctx c = Engine.current();
        if (callee == null || c == null) {
            return;
        }
        Machine machine = Machine.of(c);
        if (callee.treatment() == null
                && receiver instanceof java.util.concurrent.Executor
                && callee.jdkClass().startsWith("java.util.concurrent.")) {
            // CompletableFuture.supplyAsync, with CompletableFuture inside alone: its task would run on the host's
            // pool.
            Sites.Site s = machine.site(site);
            Rt.unsupported(s.where() + " gives a task to a " + callee.jdkClass()
                    + ", which runs as the JDK's own code, outside"
                    + " the sandbox, on threads unseen. Bring it inside with treat(Treatment."
                    + nz.rd.determino.Treatment.UNDER_TEST.name() + ", \"java.util.concurrent.**\")");
        }
        ClassView view = view(callee, machine);
        if (!view.steppedInside() && view.callSynchronises()) {
            machine.jdkSync.copysCall(c, site);
        }
    }

    /**
     * After a step of a copy's code, unseen ({@link CopyBlocking#resumes}): what another thread did at it, or to wake it, was
     * through the copy's state, which no model sees, so what the JDK's calls that may synchronise have published is seen.
     */
    public static void jdkResumed() {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).jdkSync.resumed(c);
        }
    }

    /**
     * Before the JDK's unseen code reads {@code given}: a step, if it is an object that threads share, whose own code
     * isn't stepped inside (a concurrent collection, an atomic, a synchronized wrapper). For an array, its elements.
     */
    public static void jdkReads(Object given, int site) {
        if (given instanceof Object[] several) {
            Ctx c = several.length == 0 ? null : Engine.current();
            JdkMethods.Reads reads = c == null ? null : reads(Machine.of(c).site(site));
            if (reads == JdkMethods.Reads.TEXT || reads == JdkMethods.Reads.HASH) { // Others keep them unread.
                for (Object one : several) {
                    if (!isValue(one) && !(one instanceof Object[])) {
                        use(one, false, site);
                    }
                }
            }
        } else if (given != null) {
            use(given, false, site);
        }
        jdkUses(given, false, site);
    }

    /** Before {@code Objects.equals(a, b)}: {@link #jdkReads} of each, and a use of two collections, which it goes through. */
    public static void jdkCompares(Object a, Object b, int site) {
        usesCompared(a, b, site);
        jdkUses(a, false, site);
        jdkUses(b, false, site);
    }

    /** Before {@code receiver.equals(given)}, of the JDK's code: the same of {@code given} alone, as the call uses its receiver. */
    public static void jdkComparesWith(Object receiver, Object given, int site) {
        if (compare(receiver, given)) {
            usesValue(given, site);
        }
        jdkUses(given, false, site);
    }

    /** A list's {@code equals} goes through both, given another list, as a set's and a map's do; given anything else, or itself, neither. */
    private static boolean compare(Object a, Object b) {
        return a != b
                && a != null
                && b != null
                && COMPARES_AS.get(a.getClass()) instanceof String as
                && as.equals(COMPARES_AS.get(b.getClass()));
    }

    private static void usesCompared(Object a, Object b, int site) {
        if (compare(a, b)) {
            usesValue(a, site);
            usesValue(b, site);
        }
    }

    /**
     * Which of a list, a set or a map an object of the class is, or null: those whose {@code equals} and {@code hashCode} ask
     * what they hold. By name, as a run's copies implement its own copies of the interfaces.
     */
    private static final ClassValue<String> COMPARES_AS = new ClassValue<>() {
        @Override
        protected String computeValue(Class<?> c) {
            for (Class<?> k = c; k != null; k = k.getSuperclass()) {
                for (Class<?> i : k.getInterfaces()) {
                    String name = i.getName(); // A copy's is the JDK class's.
                    if (name.equals("java.util.List") || name.equals("java.util.Set") || name.equals("java.util.Map")) {
                        return name;
                    }
                    if (get(i) instanceof String above) {
                        return above;
                    }
                }
            }
            return null;
        }
    };

    /** Whether it is a class whose use is seen, or a view that may show one: a program's own class makes its text itself. */
    private static final ClassValue<Boolean> USED_FOR_VALUE = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> c) {
            return Program.isCopy(c) && useSeen(c);
        }
    };

    /** A use of {@code o} that reads what it holds, if it is a JDK copy's whose use is seen: its text, hash or equality. */
    private static void usesValue(Object o, int site) {
        Object real = SeamsRt.crossedValue(o);
        Ctx c = USED_FOR_VALUE.get(real.getClass()) ? Engine.current() : null;
        if (c != null) {
            Machine machine = Machine.of(c);
            Sites.Site s = machine.site(site);
            machine.uses.given(c, real, s.owner(), s.name(), false, site);
        }
    }

    /** {@link #jdkReads}, where the JDK's code changes it ({@code Collections.addAll}). */
    public static void jdkChanges(Object given, int site) {
        if (given != null) {
            use(given, true, site);
        }
        jdkUses(given, true, site);
    }

    /** The program calls a builder or a matcher left outside that threads may share: {@link ConcurrentUse#outside}. */
    public static void outsideUse(Object receiver, int site) {
        Ctx c = receiver == null ? null : Engine.current();
        if (c != null) {
            Machine machine = Machine.of(c);
            if (!machine.uses.changedJustNow(c, receiver)) {
                machine.uses.outside(c, receiver, machine.site(site).name(), site);
            }
        }
    }

    /** The JDK's code is given such an object: it reads it, or appends to it ({@code Matcher.appendTail}). */
    public static void outsideGiven(Object given, int site) {
        Ctx c = given == null ? null : Engine.current();
        if (c != null) {
            Machine machine = Machine.of(c);
            machine.uses.outside(c, given, machine.site(site).name().startsWith("append") ? "append" : "toString", site);
        }
    }

    /** The JDK's code uses what it was given, unseen, as if the program had called its methods: {@link ConcurrentUse}. */
    private static void use(Object given, boolean changes, int site) {
        Object real = SeamsRt.crossedValue(given);
        if (ConcurrentUse.isOutside(real)) {
            Ctx c = Engine.current();
            if (c != null) {
                Sites.Site s = Machine.of(c).site(site);
                if (reads(s) == JdkMethods.Reads.TEXT || s.name().equals(JdkMethods.NEW)) {
                    Machine.of(c).uses.outside(c, real, "toString", site);
                }
            }
            return;
        }
        if (!useSeen(real.getClass())) {
            return;
        }
        Ctx c = Engine.current();
        if (c == null) {
            return;
        }
        Machine machine = Machine.of(c);
        Sites.Site s = machine.site(site);
        JdkMethods.Reads reads = reads(s);
        if (reads == JdkMethods.Reads.TEXT
                || reads == JdkMethods.Reads.HASH && COMPARES_AS.get(real.getClass()) != null) {
            usesValue(real, site);
        } else if (changes || reads == JdkMethods.Reads.ELEMENTS) {
            machine.uses.given(c, real, s.owner(), s.name(), changes, site);
        }
    }

    private static JdkMethods.Reads reads(Sites.Site s) {
        return JdkMethods.reads(s.owner(), s.name());
    }

    /**
     * Before a copy's code, or a record's own method, makes the text of an element: a step, if it is an object that threads
     * share (an atomic, a concurrent collection, a wrapper of one), whose own code is unseen.
     */
    public static void elementsText(Object element, int site) {
        if (isValue(element)) {
            return;
        }
        if (MAY_BE_SHARED.get(element.getClass())) {
            jdkReads(element, site);
        } else {
            usesValue(element, site);
        }
    }

    /**
     * {@code element.hashCode()} in a copy's code: {@link SeedsRt#hashCode}, after a step if the element is one that threads
     * share. None for an object that hashes by identity (an atomic).
     */
    public static int elementsHash(Object element, int site) {
        if (element instanceof String || element instanceof Integer) {
            return element.hashCode();
        }
        CrossingsRt.forAHash(element); // Before the step, which says what is read.
        if (element != null && !readsValue(element, site) && COMPARES_AS.get(element.getClass()) != null) {
            usesValue(element, site);
        }
        return SeedsRt.hashCode(element);
    }

    /** {@code Objects.hashCode(element)} in a copy's code, as {@link #elementsHash}. */
    public static int elementsHashOrZero(Object element, int site) {
        return element == null ? 0 : elementsHash(element, site);
    }

    /** A step before {@code element}'s own code reads what it holds, for its hash or equality, if threads share it; whether they do. */
    static boolean readsValue(Object element, int site) {
        if (!MAY_BE_SHARED.get(element.getClass()) || SeedsRt.hashesByIdentity(element.getClass())) {
            return false;
        }
        jdkReads(element, site);
        return true;
    }

    /** {@link #elementsHash}'s step, before {@code a.equals(b)}, for either. */
    public static void elementsEquality(Object a, Object b, int site) {
        if (a != b && !isValue(a) && b != null) {
            usesCompared(a, b, site);
            if (readsValue(a, site) || b.getClass() != a.getClass()) {
                readsValue(b, site);
            }
        }
    }

    /** Most elements: nothing to ask of their classes. */
    private static boolean isValue(Object element) {
        return element == null || element instanceof String || element instanceof Integer || element instanceof Long;
    }

    /** Whether an object of the class may be one that threads share ({@link #jdkUses}), or show one that is. */
    private static final ClassValue<Boolean> MAY_BE_SHARED = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> c) {
            return java.lang.reflect.Proxy.isProxyClass(c) || ConcurrentUse.mayShow(c) || forSharing(jdkClass(c));
        }
    };

    private static void jdkUses(Object given, boolean changes, int site) {
        if (given == null) {
            return;
        }
        if (given instanceof Object[] several) {
            if (several.length > 0
                    && Engine.current() instanceof Ctx c
                    && Machine.of(c).site(site).name().equals("deepEquals")) { // Given as Objects, by Objects.deepEquals.
                Machine.of(c).memory.arraysGiven(c, several, null, false, true, site);
            }
            for (Object one : several) {
                if (!(one instanceof Object[])) {
                    jdkUses(one, false, site);
                } else if (Engine.current() instanceof Ctx c
                        && Machine.of(c).site(site).name().startsWith("deep")) { // The others don't look inside.
                    Machine.of(c).memory.arraysGiven(c, one, null, false, true, site);
                }
            }
            return;
        }
        given = SeamsRt.crossedValue(given);
        if (given instanceof String
                || given instanceof Number && given.getClass().getName().startsWith("java.lang.")) {
            return;
        }
        given = ConcurrentUse.shown(given);
        Callee callee = CALLEES.get(given.getClass());
        if (!forSharing(callee.jdkClass())) {
            Ctx c = Engine.current();
            if (c != null) {
                usesUnderlying(c, given, changes, site);
            }
            return;
        }
        Ctx c = Engine.current();
        if (c == null) {
            return;
        }
        Machine machine = Machine.of(c);
        ClassView view = view(callee, machine);
        if (view.callSynchronises()) {
            boolean holdsValue = Atomics.holdsValues(given);
            if (changes || !holdsValue && callee.jdkClass().startsWith("java.util.concurrent.atomic.")) {
                // An adder's text too: volatile reads of what no model sees, so as strong as a call of its toString.
                machine.jdkSync.call(
                        c, site, callee.jdkClass(), given.getClass().getName());
            } else {
                machine.jdkSync.reads(c, site);
                if (holdsValue) {
                    machine.atomics.readUnseen(c, given);
                }
            }
        }
    }

    /** The JDK's classes (binary names) whose objects threads share, and whose state another's code may read. */
    private static boolean forSharing(String jdkClass) {
        return jdkClass.startsWith("java.util.concurrent.")
                || jdkClass.startsWith("java.util.Collections$Synchronized")
                || jdkClass.equals("java.util.Vector")
                || jdkClass.equals("java.util.Stack")
                || jdkClass.startsWith("java.util.Hashtable")
                || jdkClass.equals("java.lang.StringBuffer");
    }

    /**
     * Before a virtual call into the JDK: as {@link #jdkCall} if a call into the receiver's code synchronises
     * ({@link ClassView#callSynchronises}); else nothing.
     */
    public static void jdkVirtual(Object receiver, int site) {
        receiver = SeamsRt.hostOf(receiver);
        Callee callee = receiver == null ? null : CALLEES.get(receiver.getClass());
        if (callee == null) {
            return;
        }
        if (callee.treatment() == null) {
            // The host's class: as the run's JDK table has it (each edition has its own).
            Ctx c = Engine.current();
            JdkTable table =
                    c == null ? JdkTable.E2026_12_TABLE : Machine.of(c).program.jdk();
            if (table.hostView(callee.jdkClass()).callSynchronises()) {
                c = ctx();
                String className = RunFileSystem.standsFor(receiver.getClass()) != null
                        ? callee.jdkClass()
                        : receiver.getClass().getName();
                Machine.of(c).jdkSync.call(c, site, callee.jdkClass(), className);
                if (Atomics.holdsValues(receiver)) {
                    Machine.of(c).atomics.readUnseen(c, receiver);
                }
            } else {
                shownIsCalled(receiver, site);
            }
        } else if (callee.treatment().callSynchronises()) {
            Ctx c = ctx();
            Machine.of(c)
                    .jdkSync
                    .call(c, site, callee.jdkClass(), receiver.getClass().getName());
        } else {
            shownIsCalled(receiver, site);
        }
    }

    /**
     * Before a call of a method that the program's class or interface has from a library not stepped inside: as {@link
     * #jdkCall}, unless {@code receiver}'s class overrides it with code that is stepped inside.
     */
    public static void libraryCall(Object receiver, String method, int site) {
        Runs runs = receiver == null ? null : RUNS.get(receiver.getClass()).of(method);
        if (runs != null) {
            called(receiver, runs, site);
        }
    }

    private static void called(Object receiver, Runs runs, int site) {
        if (!runs.view().steppedInside() && runs.view().callSynchronises()) {
            Ctx c = ctx();
            Machine.of(c)
                    .jdkSync
                    .call(c, site, runs.in(), receiver.getClass().getName());
        }
    }

    /** The class of the program's or of a library's whose code a call runs, and how it is treated. */
    private record Runs(ClassView view, String in) {}

    private static final ClassValue<Libraries> RUNS = new ClassValue<>() {
        @Override
        protected Libraries computeValue(Class<?> c) {
            return new Libraries(c);
        }
    };

    /**
     * What an object of the program's class {@code c} runs, where that class extends a library's that isn't stepped inside or
     * implements an interface of one: the library's code, or its own that overrides it.
     */
    private static final class Libraries {
        private final Class<?> of;
        /** It has code of a library's, and isn't a library's class itself. */
        private final boolean mixed;

        private final java.util.Map<String, java.util.Optional<Runs>> runs =
                new java.util.concurrent.ConcurrentHashMap<>();

        Libraries(Class<?> c) {
            of = c;
            boolean has = false;
            if (isPrograms(c) && !isLibrarys(c)) {
                for (Class<?> k = c; k != null && isPrograms(k); k = k.getSuperclass()) {
                    has |= isLibrarys(k);
                }
                for (Class<?> i : interfaces(c)) {
                    has |= isLibrarys(i);
                }
            }
            mixed = has;
        }

        /** What a call of {@code method} (its name and descriptor) runs; null if this has nothing to say of it. */
        Runs of(String method) {
            return mixed
                    ? runs.computeIfAbsent(method, m -> java.util.Optional.ofNullable(find(m)))
                            .orElse(null)
                    : null;
        }

        private Runs find(String method) {
            for (Class<?> k = of; k != null && isPrograms(k); k = k.getSuperclass()) {
                if (declares(k, method)) {
                    return new Runs(Program.view(k), k.getName());
                }
            }
            Class<?> nearest = null;
            for (Class<?> i : interfaces(of)) {
                if (isPrograms(i) && (nearest == null || nearest.isAssignableFrom(i)) && declares(i, method)) {
                    nearest = i;
                }
            }
            return nearest == null ? null : new Runs(Program.view(nearest), nearest.getName());
        }

        /** Whether a class has code of its own for it. Not, if a class that its methods name is missing. */
        private static boolean declares(Class<?> k, String method) {
            java.util.Set<String> declared = new java.util.HashSet<>();
            return Inherited.declared(k, k.getSuperclass(), declared, true) && declared.contains(method);
        }

        private static java.util.Set<Class<?>> interfaces(Class<?> c) {
            java.util.Set<Class<?>> all = new java.util.LinkedHashSet<>();
            for (Class<?> k = c; k != null; k = k.getSuperclass()) {
                add(k, all);
            }
            return all;
        }

        private static void add(Class<?> c, java.util.Set<Class<?>> all) {
            for (Class<?> i : c.getInterfaces()) {
                if (all.add(i)) {
                    add(i, all);
                }
            }
        }

        private static boolean isPrograms(Class<?> c) {
            return !c.isArray() && !JdkClasses.isJdk(c) && !Program.isCopy(c) && Program.view(c) != null;
        }

        private static boolean isLibrarys(Class<?> c) {
            return isPrograms(c) && !Program.view(c).steppedInside();
        }
    }

    /**
     * A call on a view or a wrapper that only passes it on ({@code Collections.newSetFromMap}, an unmodifiable list): if what
     * it shows is an object whose calls synchronise, it is a call on that.
     */
    private static void shownIsCalled(Object receiver, int site) {
        Object shown = ConcurrentUse.shown(receiver);
        Ctx c = shown == receiver ? null : Engine.current();
        if (c == null) {
            return;
        }
        Callee callee = CALLEES.get(shown.getClass());
        Machine machine = Machine.of(c);
        ClassView view = view(callee, machine);
        if (!view.steppedInside() && view.callSynchronises()) {
            machine.jdkSync.call(c, site, callee.jdkClass(), shown.getClass().getName());
        }
    }

    /** How the class whose code runs is treated: the host's, as the run's JDK table has it (each edition has its own). */
    private static ClassView view(Callee callee, Machine machine) {
        return callee.treatment() == null ? machine.program.jdk().hostView(callee.jdkClass()) : callee.treatment();
    }

    /**
     * {@link #jdkVirtual}; a use of the receiver, if its class's use is checked ({@link ConcurrentUse}); and if the
     * JDK method takes a real monitor ({@code JdkMonitors}: a synchronized method, a {@code Collections.synchronized*}
     * wrapper's mutex, a {@code Vector} iterator's vector), the sandbox's monitor on the same object first: it is what
     * the method does, seen. The object, for {@link #jdkUnlock}, or null; or what a call that runs the program's code meanwhile
     * goes on using ({@link ConcurrentUse.Traversal}).
     */
    public static Object jdkLock(Object receiver, String method, int site) {
        receiver = SeamsRt.hostOf(receiver);
        Runs runs = receiver == null ? null : RUNS.get(receiver.getClass()).of(method);
        if (runs == null) {
            jdkVirtual(receiver, site);
        } else {
            called(receiver, runs, site);
        }
        Ctx c = Engine.current();
        if (receiver == null || c == null) {
            return null;
        }
        if (useSeen(receiver.getClass())
                || INHERITED.get(receiver.getClass()).runs(method)) {
            Machine.of(c).uses.called(c, receiver, jdkClass(receiver.getClass()), method, site);
        } else if (ConcurrentUse.isOutside(receiver)) { // Through an interface: a CharSequence, an Appendable.
            Machine.of(c).uses.outside(c, receiver, method.substring(0, method.indexOf('(')), site);
        } else if (ConcurrentUse.iteratesAlone(receiver.getClass())) {
            Machine.of(c).uses.called(c, receiver, jdkClass(receiver.getClass()), method, site);
        }
        elementsUsed(c, receiver, method, site);
        Machine.of(c).uses.callsWrapper(c, receiver, method, site);
        JdkMonitors.Policy policy = JdkMonitors.of(receiver.getClass());
        // The policy names the JDK's methods by the JDK's descriptors; the program's call names the run's copies
        // (with java.util inside, Properties.merge takes the run's BiFunction).
        Object lock = policy.none() ? null : policy.lock(receiver, method.replace("L" + Program.SURROGATE, "L"));
        if (lock != null) {
            Machine.of(c).monitors.jdkEnter(c, lock);
            Machine.of(c).uses.locked(c);
        }
        ConcurrentUse.Traversal t = Machine.of(c).uses.traverses(c, receiver, method, site);
        if (t != null) {
            t.lock = lock;
            return t;
        }
        return lock;
    }

    /**
     * Before the program calls {@code super}'s method in a class of the JDK's that takes the object's real monitor for it: a
     * step, and the run's monitor. Gives the object, for {@link #jdkUnlock}; null if it takes none here.
     */
    public static Object jdkSuperLock(Object receiver, String method, int site) {
        Ctx c = Engine.current();
        Object lock = c == null
                ? null
                : JdkMonitors.of(receiver.getClass())
                        .superLock(receiver, method.replace("L" + Program.SURROGATE, "L"));
        if (lock != null) {
            jdkVirtual(receiver, site);
            Machine.of(c).monitors.jdkEnter(c, lock);
            Machine.of(c).uses.locked(c);
        }
        return lock;
    }

    /** How many times a loop of a class not stepped inside may go round while the run takes no step. */
    static final long UNSTEPPED_LOOP_LIMIT = 1L << 28;

    /** How often (rounds, less one) an unstepped loop tells the watchdog it is still counting toward its limit. */
    private static final long BUSY_EVERY = (1L << 20) - 1;

    /**
     * The back edge of a loop in a program class not stepped inside ({@code steps=AT_CALLS}), which takes no step: one
     * that goes round {@link #UNSTEPPED_LOOP_LIMIT} times with no step anywhere in the run waits, most likely, for
     * another thread that can't run until it steps. The run ends {@code LOST_CONTROL}, naming the class's treatment.
     */
    public static void unsteppedLoop(int site) {
        Ctx c = Engine.current();
        if (c == null) {
            return;
        }
        // Every round of the loop comes here: the machine (a service lookup) only once it has gone round too often.
        long rounds = c.unsteppedRound();
        if ((rounds & BUSY_EVERY) == 0 && rounds < UNSTEPPED_LOOP_LIMIT) {
            // Not a hang, whatever the time it takes on a loaded machine: the limit ends the loop, not the watchdog.
            c.engine().busy();
        } else if (rounds >= UNSTEPPED_LOOP_LIMIT) {
            Machine machine = Machine.of(c);
            Sites.Site s = machine.site(site);
            ClassView v = machine.program.view(s.owner().replace('.', '/'));
            machine.engine()
                    .fail(
                            nz.rd.determino.run.Outcome.Kind.LOST_CONTROL,
                            "a loop at " + s.where() + " went round " + UNSTEPPED_LOOP_LIMIT + " times with no step: "
                                    + s.owner() + " is " + v + " (steps=" + v.steps() + "), so no step is taken"
                                    + " inside it, and a loop there that waits for another thread spins unseen. Treat"
                                    + " it " + nz.rd.determino.Treatment.UNDER_TEST.name() + " (reached on thread \""
                                    + c.name() + "\")");
        }
    }

    /** After a call that {@link #jdkLock} came before, and that may have changed nothing: what it gave says ({@link JdkSync#gave}). */
    public static void jdkGave(Object result, String method) {
        Ctx c = Engine.current();
        if (c != null) {
            Machine.of(c).jdkSync.gave(c, method, result);
        }
    }

    public static void jdkGave(boolean result, String method) {
        jdkGave((Object) result, method);
    }

    /** After a call {@link #jdkLock} locked for, normally or not. */
    public static void jdkUnlock(Object lock) {
        Ctx c = Engine.current();
        if (lock == null || c == null) {
            return;
        }
        if (lock instanceof ConcurrentUse.Traversal t) {
            Machine.of(c).uses.traversed(c, t);
            lock = t.lock;
        }
        if (lock != null) {
            Machine.of(c).monitors.jdkExit(c, lock);
        }
    }

    /**
     * The code a call on an object of a class runs, judged by the nearest class up its superclasses that isn't stepped
     * inside: a program class given {@code steps=AT_CALLS}, a copy, or the JDK's own class, with its treatment and its
     * name (a copy's by the JDK class's: for {@code strictJdk}, {@link JdkTable#reviewed}). An array has no code of its
     * own. A class of the host's has no treatment here: its view is its run's JDK table's ({@link JdkTable#hostView}).
     */
    private record Callee(ClassView treatment, String jdkClass, boolean own) {
        Callee(ClassView treatment, String jdkClass) {
            this(treatment, jdkClass, false);
        }
    }

    /**
     * Whether a use of an object of {@code c} is checked ({@link ClassView#useChecked}): a NOT_THREAD_SAFE copy's own object,
     * not a program class's that extends one.
     */
    static boolean useChecked(Class<?> c) {
        Callee callee = CALLEES.get(c);
        return callee.own() && callee.treatment() != null && callee.treatment().useChecked();
    }

    /** Whether a use of an object of {@code c} is a step on it ({@link ClassView#useExplored}). */
    static boolean useExplored(Class<?> c) {
        Callee callee = CALLEES.get(c);
        return callee.own() && callee.treatment() != null && callee.treatment().useExplored();
    }

    private static boolean useSeen(Class<?> c) {
        return useChecked(c) || useExplored(c);
    }

    /** Before a call through a class of the program's, or its {@code super}, that inherits a copy's code ({@link Inherited}). */
    public static void inheritedUse(Object receiver, String method, boolean isSuper, int site) {
        Ctx c = Engine.current();
        if (receiver == null || c == null) {
            return;
        }
        Inherited inherited = INHERITED.get(receiver.getClass());
        if (isSuper ? inherited.superRuns(method) : inherited.runs(method)) {
            Machine.of(c).uses.called(c, receiver, jdkClass(receiver.getClass()), method, site);
        }
    }

    /**
     * Whether an object of the program's class {@code c} holds the state of a copy whose use is checked: its class extends
     * ArrayList, say. Its inherited code uses that state with no lock.
     */
    static boolean inheritsChecked(Class<?> c) {
        return INHERITED.get(c).copy instanceof Class<?> copy
                && Program.view(copy) instanceof ClassView v
                && v.useChecked();
    }

    /** As {@link #inheritsChecked}, of a copy whose use is a step ({@link ClassView#useExplored}). */
    static boolean inheritsExplored(Class<?> c) {
        return INHERITED.get(c).copy instanceof Class<?> copy
                && Program.view(copy) instanceof ClassView v
                && v.useExplored();
    }

    /**
     * What a class of the program's that extends a copy inherits: the copy, if its use is checked and it is a class whose
     * own fields hold its state (ArrayList). One that leaves that to its subclass (AbstractQueue) says nothing of whether
     * the object is thread-safe. The methods, by name and descriptor, are the copy's to run if no class of the program's
     * overrides them.
     */
    private static final class Inherited {
        final Class<?> copy;
        private final java.util.Set<String> overridden = new java.util.HashSet<>();
        private final java.util.Map<String, Boolean> inCopy = new java.util.concurrent.ConcurrentHashMap<>();

        Inherited(Class<?> c) {
            Class<?> k = c;
            while (k != null && !JdkClasses.isJdk(k) && !Program.isCopy(k)) {
                k = k.getSuperclass();
            }
            boolean seen = k != null
                    && k != c
                    && Program.isCopy(k)
                    && !java.lang.reflect.Modifier.isAbstract(k.getModifiers())
                    && Program.view(k) instanceof ClassView v
                    && v.useSeen();
            copy = seen && declared(c, k, overridden, false) ? k : null;
        }

        /** Whether a virtual call of {@code method} runs the copy's code. */
        boolean runs(String method) {
            return copy != null && !overridden.contains(method) && superRuns(method);
        }

        /** Whether the copy's own {@code method} is one of a class that holds state, not of an abstract one above it. */
        boolean superRuns(String method) {
            return copy != null && inCopy.computeIfAbsent(method, this::holdsState);
        }

        private boolean holdsState(String method) {
            for (Class<?> k = copy; k != null && !JdkClasses.isJdk(k); k = k.getSuperclass()) {
                java.util.Set<String> declared = new java.util.HashSet<>();
                if (declared(k, k.getSuperclass(), declared, false) && declared.contains(method)) {
                    return !java.lang.reflect.Modifier.isAbstract(k.getModifiers());
                }
            }
            return false;
        }

        /**
         * Adds the methods of the classes from {@code k} up to {@code end}, not its own, as a call names them. Asking loads the
         * classes that they name, so only of a class that extends a checked copy or a library's. {@code codeOnly}: not the abstract ones. False if one of
         * those is missing.
         */
        private static boolean declared(
                Class<?> k, Class<?> end, java.util.Set<String> into, boolean codeOnly) {
            try {
                for (; k != end; k = k.getSuperclass()) {
                    for (java.lang.reflect.Method m : k.getDeclaredMethods()) {
                        if (codeOnly && java.lang.reflect.Modifier.isAbstract(m.getModifiers())) {
                            continue;
                        }
                        StringBuilder method = new StringBuilder(m.getName()).append('(');
                        for (Class<?> p : m.getParameterTypes()) {
                            method.append(descriptor(p));
                        }
                        into.add(method.append(')')
                                .append(descriptor(m.getReturnType()))
                                .toString());
                    }
                }
                return true;
            } catch (LinkageError e) {
                return false;
            }
        }

        /** A type's descriptor by the name it was defined under, a copy's its surrogate name. */
        private static String descriptor(Class<?> c) {
            return c.isArray()
                    ? "[" + descriptor(c.getComponentType())
                    : c.isPrimitive()
                            ? c.descriptorString()
                            : "L" + Program.definedName(c).replace('.', '/') + ";";
        }
    }

    private static final ClassValue<Inherited> INHERITED = new ClassValue<>() {
        @Override
        protected Inherited computeValue(Class<?> c) {
            return new Inherited(c);
        }
    };

    /** The JDK class whose code a call on an object of {@code c} runs (a copy's by the JDK's own name). */
    static String jdkClass(Class<?> c) {
        return CALLEES.get(c).jdkClass();
    }

    private static final ClassValue<Callee> CALLEES = new ClassValue<>() {
        @Override
        protected Callee computeValue(Class<?> c) {
            if (c.isArray()) {
                return new Callee(ClassView.STATELESS, c.getName());
            }
            String standsFor = RunFileSystem.standsFor(c);
            if (standsFor != null) {
                // determino's own stand-in for a JDK class on a host whose JDK has none (Windows' RunPath).
                return new Callee(null, standsFor);
            }
            Class<?> k = c;
            while (!JdkClasses.isJdk(k)) {
                if (!Program.isCopy(k) && Program.view(k) instanceof ClassView v && !v.steppedInside()) {
                    // A program class not stepped inside: as a copy, its code unseen; its own object a use of it.
                    return new Callee(v, k.getName(), k == c);
                }
                if (Program.isCopy(k)) {
                    // Stepped inside, its own steps say what it does; not, it is the JDK's code, unseen.
                    // A use of the object only if the receiver's class is itself the copy: a program class that extends
                    // one
                    // (JCTools' queues extend AbstractQueue) is the program's object, its own code stepped and its own
                    // synchronisation counted, whatever it inherits.
                    return new Callee(
                            Program.view(k),
                            Program.definedName(k).substring(Program.SURROGATE_BINARY.length()),
                            k == c);
                }
                k = k.getSuperclass(); // The program's own class, stepped inside: its code is hooked.
            }
            return new Callee(null, k.getName());
        }
    };
}
