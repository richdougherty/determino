package nz.rd.determino.interp.vm;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import nz.rd.determino.interp.cpu.Late;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.cpu.Memory;
import nz.rd.determino.interp.sched.Places;
import nz.rd.determino.interp.sched.Sleep.Footprint;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.LineNumberNode;

/**
 * A look at a machine that stands before a scheduled step: only reads, and gives names and numbers, never the machine's
 * own objects. What it shows of the heap is the memory; a thread may still hold stores of its own, or see older values.
 */
public final class Look {
    /** Where a thread is: a method of its stack and the line in it ({@code -1}: not known). What the machine links for a string's concatenation or a lambda, and what it has in place of a part of the JDK, count as the JDK's. */
    public record At(String className, String method, String file, int line) {
        public boolean ofTheJdk() {
            return className.startsWith("java.") || className.startsWith("jdk.") || className.startsWith("sun.") || Indy.made(className) || className.startsWith("nz.rd.determino.guest.");
        }

        @Override
        public String toString() {
            return className.substring(className.lastIndexOf('.') + 1) + "." + method + (line < 0 ? "" : "(" + file + ":" + line + ")");
        }
    }

    /** The same, for a class. */
    static boolean ofTheJdk(Klass k) {
        String n = k.name;
        return n.startsWith("java/") || n.startsWith("jdk/") || n.startsWith("sun/") || n.startsWith("nz/rd/determino/guest/") || n.contains("$$Linked$");
    }

    /** A thread; {@code waitsFor} is null unless it can't go on; {@code stack} has the innermost method first; {@code passed}: the marks it has passed. */
    public record Thread(int id, String name, boolean ended, String waitsFor, List<At> stack, List<String> passed) {
        /** The innermost place in code that isn't the JDK's, if there is one. */
        public At where() {
            return stack.stream().filter(a -> !a.ofTheJdk()).findFirst().orElse(stack.isEmpty() ? null : stack.get(0));
        }
    }

    /**
     * A step that could come next: its doer by number and by name, what it touches, and where that thread is in the code
     * (null: no thread's step). {@code value}, asked as soon as the step is done (Machine.Watch.after), is what it stored or
     * loaded, as {@code " = 1"}, or nothing where that isn't known. {@code through}: the JDK's method that the program
     * called there and the thread is in, as {@code "Thread.start"}, or null. {@code stack}: the thread's methods, the innermost first.
     */
    public record Option(long actor, String who, String what, At where, String through, List<At> stack, Supplier<String> value) {
        Option(long actor, String who, String what, At where) {
            this(actor, who, what, where, null, List.of(), () -> "");
        }

        @Override
        public String toString() {
            return who + ": " + what + (where == null ? "" : "  at " + where);
        }
    }

    private Look() {}

    /** What the program has printed so far. */
    public static String printed(Machine vm) {
        return vm.stdout.toString();
    }

    public static List<Thread> threads(Machine vm) {
        List<Thread> all = new ArrayList<>();
        for (GuestThread t : vm.threads) {
            List<At> stack = new ArrayList<>();
            for (int i = t.frames.size() - 1; i >= 0; i--) {
                stack.add(at(t.frames.get(i)));
            }
            all.add(new Thread(t.id, name(vm, t), t.ended, t.alive() && !t.canRun() ? named(vm, t.blockedOn) : null, List.copyOf(stack), List.copyOf(t.passed)));
        }
        return all;
    }

    /** An exception that ended a thread, and where it was made; {@code cause}: as {@code getCause()}, or null. */
    public record Thrown(int thread, String exception, List<At> stack, Thrown cause) {}

    public static List<Thrown> thrown(Machine vm) {
        return vm.threads.stream().filter(t -> t.uncaught != null).map(t -> thrown(vm, t.id, (Obj) t.uncaught, 0)).toList();
    }

    private static Thrown thrown(Machine vm, int thread, Obj e, int deep) {
        List<At> stack = !(e.vmData instanceof List<?> made) ? List.of() : made.stream().map(x -> (LangNatives.At) x)
                .map(x -> new At(x.klass().name.replace('/', '.'), x.method(), x.klass().node == null ? null : x.klass().node.sourceFile, x.line())).toList();
        Object cause = vm.getField(e, "cause");
        return new Thrown(thread, vm.describe(e), stack, cause == null || cause == e || deep == 9 ? null : thrown(vm, thread, (Obj) cause, deep + 1));
    }

    /** Where in the program's own code the thread is whose turn it is; null: nowhere there. */
    public static At inHand(Machine vm) {
        List<At> stack = new ArrayList<>();
        if (vm.inHand != null) {
            vm.inHand.frames.forEach(f -> stack.add(0, at(f)));
        }
        return stack.stream().filter(a -> !a.ofTheJdk()).findFirst().orElse(null);
    }

    /** {@code thread} can't go on before {@code holder} has let go of {@code what}, or has ended. */
    public record Wait(int thread, String what, int holder) {}

    /** Who waits for whom: for a monitor, a lock of java.util.concurrent that has an owner, or a thread's end. Of other waits nothing is said. */
    public static List<Wait> waits(Machine vm) {
        List<Wait> all = new ArrayList<>();
        for (GuestThread t : vm.threads) {
            if (!t.alive() || t.canRun()) {
                continue;
            }
            java.util.regex.Matcher end = java.util.regex.Pattern.compile("the end of T(\\d+)").matcher(t.blockedOn);
            if (end.matches()) {
                int id = Integer.parseInt(end.group(1));
                all.add(new Wait(t.id, "the end of " + name(vm, vm.threads.get(id)), id));
            } else if (t.blockedOn.startsWith("monitor of ")) {
                // Whoever waits for a monitor has the object at hand: as a local variable, on its frame's stack, or as "this".
                for (Frame f : t.frames) {
                    java.util.stream.Stream.concat(java.util.Arrays.stream(f.locals), java.util.Arrays.stream(f.stack, 0, f.sp))
                            .filter(v -> v instanceof Ref r && r.monitor != null && r.monitor.owner != null && t.blockedOn.equals("monitor of " + r)).findFirst()
                            .ifPresent(v -> all.add(new Wait(t.id, "the lock of " + text(vm, v), ((Ref) v).monitor.owner.id)));
                    if (!all.isEmpty() && all.get(all.size() - 1).thread == t.id) {
                        break;
                    }
                }
            } else if (vm.getField(t.object, "parkBlocker") instanceof Obj sync && sync.klass.isSubclassOf(vm.klass("java/util/concurrent/locks/AbstractOwnableSynchronizer"))
                    && vm.getField(sync, "exclusiveOwnerThread") instanceof Obj owner) {
                String name = text(vm, sync);
                all.add(new Wait(t.id, name.replaceFirst("\\$[^@]*", ""), ((GuestThread) owner.vmData).id));
            }
        }
        return all;
    }

    /** The words with each thread's own name in place of its number. */
    private static String named(Machine vm, String words) {
        return words == null ? null : java.util.regex.Pattern.compile("\\bT(\\d+)\\b").matcher(words).replaceAll(m -> {
            int id = Integer.parseInt(m.group(1));
            return java.util.regex.Matcher.quoteReplacement(id < vm.threads.size() ? name(vm, vm.threads.get(id)) : m.group());
        });
    }

    private static String name(Machine vm, GuestThread t) {
        return t.object == null || vm.getField(t.object, "name") == null ? t.toString() : vm.hostString(vm.getField(t.object, "name"));
    }

    private static At at(Frame f) {
        int line = -1;
        for (int i = Math.min(f.pc, f.m.code.length - 1); i >= 0 && line < 0; i--) {
            AbstractInsnNode in = f.m.code[i];
            line = in instanceof LineNumberNode n ? n.line : -1;
        }
        return new At(f.m.owner.name.replace('/', '.'), f.m.name, f.m.owner.node.sourceFile, line);
    }

    /**
     * The whole state as sorted lines of text, {@code where/name = value}: the same telling the digest is made of,
     * so two states have the same lines just when a search by states takes them for one. For a file, or a diff.
     */
    public static java.util.List<String> lines(Machine vm) {
        return MachineState.lines(vm);
    }

    /** The first digits of the whole state's digest (see {@link MachineState}), or "none" where a layer can't tell its state. */
    public static String digits(Machine vm) {
        if (!vm.mem.hasState()) {
            return "none";
        }
        return "%04x".formatted(MachineState.of(vm).a() >>> 48);
    }

    /** The names of the classes loaded so far, as in {@code java.lang.String}; no arrays or primitives. */
    public static List<String> classes(Machine vm) {
        return vm.klasses.values().stream().filter(k -> k.node != null).map(k -> k.name.replace('/', '.')).sorted().toList();
    }

    /**
     * What memory holds at a path that starts at a static field: {@code "till"}, {@code "till.balance"}, {@code "queue.items[2].name"},
     * {@code "queue.items.length"}. A number, a character, a boolean, a String's text, null, an array as the list of its elements, or
     * the name of an object. Null too where the path comes to a null on its way, or the class isn't loaded yet.
     */
    public static Object field(Machine vm, String className, String path) {
        Object[] at = follow(vm, className, path);
        if (at[0] instanceof Arr a) {
            List<Object> all = new ArrayList<>();
            for (int i = 0; i < a.length; i++) {
                all.add(shown(vm, a.peek(i), a.klass.name.substring(1)));
            }
            return java.util.Collections.unmodifiableList(all);
        }
        return shown(vm, at[0], (String) at[1]);
    }

    /** What a variable has whose load isn't finished. */
    public static final String NOT_KNOWN_YET = "(not known yet)";

    /**
     * The local variables, by name, of the innermost method of a thread that isn't the JDK's, as {@link #field} shows values. None
     * where the class was compiled without their names, or the thread is in no such method.
     */
    public static java.util.Map<String, Object> locals(Machine vm, int thread) {
        java.util.Map<String, Object> all = new java.util.LinkedHashMap<>();
        List<Frame> frames = vm.threads.get(thread).frames;
        int i = frames.size() - 1;
        while (i >= 0 && at(frames.get(i)).ofTheJdk()) {
            i--;
        }
        if (i < 0 || frames.get(i).m.node.localVariables == null) {
            return all;
        }
        Frame f = frames.get(i);
        int pc = f.inCall ? f.pc - 1 : f.pc;
        List<AbstractInsnNode> code = java.util.Arrays.asList(f.m.code);
        f.m.node.localVariables.stream().sorted(java.util.Comparator.comparingInt(v -> v.index)).filter(v -> code.indexOf(v.start) <= pc && pc < code.indexOf(v.end)).forEach(v -> {
            Object is = f.locals[v.index];
            all.put(v.name, is instanceof Late late && late.held() == null ? NOT_KNOWN_YET : shown(vm, held(is), v.desc));
        });
        return all;
    }

    /** The name of the thread that holds the monitor of the object at this path, or null. */
    public static String owner(Machine vm, String className, String path) {
        return follow(vm, className, path)[0] instanceof Ref r && r.monitor != null && r.monitor.owner != null ? name(vm, r.monitor.owner) : null;
    }

    /** The static fields of a loaded class that aren't final, by name, as {@link #field} shows them. */
    public static java.util.Map<String, Object> fields(Machine vm, String className) {
        java.util.Map<String, Object> all = new java.util.TreeMap<>();
        Klass k = vm.klasses.get(className.replace('.', '/'));
        if (k != null && k.node != null) {
            for (org.objectweb.asm.tree.FieldNode f : k.node.fields) {
                if ((f.access & Opcodes.ACC_STATIC) != 0 && (f.access & (Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC)) == 0) {
                    all.put(f.name, field(vm, className, f.name));
                }
            }
        }
        return all;
    }

    private static final java.util.regex.Pattern PART = java.util.regex.Pattern.compile("\\.?([^.\\[\\]]+)|\\[(\\d+)\\]");

    /**
     * Puts something else into memory at a path, between two steps: a number, a character or a boolean of the field's own type, a
     * String or null. A thread that has the old value already keeps it. Only where memory is one for all threads.
     */
    public static void put(Machine vm, String className, String path, Object value) {
        switch (vm.platform.arch()) {
            case SEQUENTIAL, X86_64, X86_32, AARCH64 -> { }
            default -> throw new UnsupportedOperationException("on " + vm.platform.arch() + " threads may see different values of a field at one moment: which of them to change?");
        }
        Object[] at = follow(vm, className, path);
        if (at[2] == null) {
            throw new IllegalArgumentException(path + " isn't a place in memory here: a null on its way, a class not loaded yet, or an array's length");
        }
        String desc = (String) at[1];
        Object raw = value == null && desc.length() > 1 ? null : switch (value) {
            case Integer i when "I".equals(desc) -> i;
            case Long l when "J".equals(desc) -> l;
            case Float f when "F".equals(desc) -> f;
            case Double d when "D".equals(desc) -> d;
            case Short s when "S".equals(desc) -> (int) s;
            case Byte b when "B".equals(desc) -> (int) b;
            case Character c when "C".equals(desc) -> (int) c;
            case Boolean b when "Z".equals(desc) -> b ? 1 : 0;
            case String s when List.of("Ljava/lang/String;", "Ljava/lang/Object;", "Ljava/lang/CharSequence;").contains(desc) -> vm.string(vm.threads.get(0), s);
            case null, default -> throw new IllegalArgumentException("can't put " + (value == null ? "null" : "a " + value.getClass().getSimpleName()) + " into " + path + ", which is of type " + Type.getType(desc).getClassName());
        };
        ((Loc.Holder) at[2]).poke((int) at[3], raw);
    }

    /** The raw value at a path, its descriptor, and where it is: the holder (null: nowhere) and the index. */
    private static Object[] follow(Machine vm, String className, String path) {
        Klass k = vm.klasses.get(className.replace('.', '/'));
        if (k == null) {
            return new Object[] {null, "", null, 0};
        }
        java.util.regex.Matcher m = PART.matcher(path);
        Object v = null;
        String desc = "";
        Loc.Holder holder = null;
        int index = 0;
        int to = 0;
        do {
            if (!m.find() || m.start() != to || (to == 0 && (m.group(1) == null || path.startsWith(".")))) {
                throw new IllegalArgumentException("not a path: " + path + " (as in till, till.balance or queue.items[2])");
            }
            if (to > 0 && v == null) {
                return new Object[] {null, "", null, 0};
            }
            String name = m.group(1);
            if (v instanceof Arr a) {
                if (name == null && Integer.parseInt(m.group(2)) >= a.length) {
                    throw new IllegalArgumentException(path.substring(0, to) + " has " + a.length + " elements: no " + m.group());
                }
                if (name != null && !name.equals("length")) {
                    throw new IllegalArgumentException(path.substring(0, to) + " is an array: no field " + name);
                }
                holder = name == null ? a : null;
                index = name == null ? Integer.parseInt(m.group(2)) : 0;
                v = name == null ? a.peek(index) : (Object) a.length;
                desc = name == null ? a.klass.name.substring(1) : "I";
            } else {
                Klass of = to == 0 ? k : v instanceof Obj o ? o.klass : null;
                Klass.Field f = of == null || name == null ? null : of.field(name);
                if (f == null || (to == 0 && !f.isStatic())) {
                    throw new IllegalArgumentException("no " + (to == 0 ? "static field " + name + " in " + className : m.group() + " in " + path.substring(0, to)));
                }
                Object v0 = v;
                v = f.isStatic() ? f.owner.statics[f.slot] : ((Obj) v).fields[f.slot];
                desc = f.desc;
                holder = f.isStatic() ? f.owner : (Obj) v0;
                index = f.slot;
            }
            to = m.end();
        } while (to < path.length());
        return new Object[] {v, desc, holder, index};
    }

    private static Object shown(Machine vm, Object v, String desc) {
        return switch (v) {
            case Integer i when desc.equals("Z") -> i != 0;
            case Integer i when desc.equals("C") -> (char) i.intValue();
            case Obj o when o.klass.name.equals("java/lang/String") -> vm.hostString(o);
            case Obj o when BOXES.containsKey(o.klass.name) -> shown(vm, vm.getField(o, "value"), BOXES.get(o.klass.name));
            case Ref r -> place(vm, r, -1);
            case null -> null;
            default -> v;
        };
    }

    private static final java.util.Map<String, String> BOXES = java.util.Map.of("java/lang/Integer", "I", "java/lang/Long", "J", "java/lang/Short", "S", "java/lang/Byte", "B",
            "java/lang/Character", "C", "java/lang/Boolean", "Z", "java/lang/Float", "F", "java/lang/Double", "D");

    static List<Option> options(Machine vm, List<Long> actors, List<Footprint> footprints) {
        List<Option> all = new ArrayList<>();
        for (int i = 0; i < actors.size(); i++) {
            all.add(option(vm, actors.get(i), footprints.get(i)));
        }
        return all;
    }

    /** When a wait ends though somebody could go on, a reader should be able to tell whether that one was only waiting awake, or at work. */
    private static String thoughOthersCanGoOn(Machine vm, GuestThread waiter) {
        if (vm.world.slow()) {
            return ""; // asked for
        }
        StringBuilder all = new StringBuilder();
        for (GuestThread t : vm.threads) {
            if (t.canRun() && !t.frames.isEmpty()) {
                all.append(all.isEmpty() ? " though " : ", ").append(name(vm, t))
                        .append(vm.events.laps.goesRound(t, Laps.ROUND, false) ? " (going round at " : " (at one place " + String.format(Locale.ROOT, "%,d", Laps.VERY_LONG) + " times, at ").append(where(t)).append(")");
            }
        }
        return all.isEmpty() ? "" : all + " could go on, with " + length(waiter.deadline - vm.os.clock.peekNanos()) + " left";
    }

    private static At where(GuestThread t) {
        for (int i = t.frames.size() - 1; i >= 0; i--) {
            if (!ofTheJdk(t.frames.get(i).m.owner)) {
                return at(t.frames.get(i));
            }
        }
        return at(t.top());
    }

    private static String length(long nanos) {
        return nanos >= 1_000_000_000 ? String.format(Locale.ROOT, "%,d s", nanos / 1_000_000_000) : nanos >= 1_000_000 ? nanos / 1_000_000 + " ms" : Math.max(0, nanos) + " ns";
    }

    private static Option option(Machine vm, long actor, Footprint f) {
        int kind = (int) (actor >>> 58);
        if (kind == 3) {
            return new Option(actor, "the power", "fails", null);
        }
        if (kind == 4) {
            return new Option(actor, "the collector", "collects", null);
        }
        if (kind == 5) {
            return new Option(actor, "the clock", "ends the timed wait of " + name(vm, vm.threads.get((int) actor)) + thoughOthersCanGoOn(vm, vm.threads.get((int) actor)), null);
        }
        if (kind == 6) {
            return new Option(actor, "the clock", "is set " + ((actor & 1) == 0 ? "forward" : "back"), null);
        }
        if (kind == 1) {
            return new Option(actor, "the JVM", "lets " + name(vm, vm.threads.get((int) actor)) + " go on from its wait for no reason", null);
        }
        if (kind == 7) {
            return new Option(actor, "the disk", "will refuse the next write-out", null);
        }
        if (actor == 8L << 58) {
            return new Option(actor, "the disk", "is full", null);
        }
        if (kind >= 8) {
            return new Option(actor, "the processor", "shows a store before its thread makes it: " + touches(vm, f), null);
        }
        if (actor < vm.threads.size()) {
            GuestThread t = vm.threads.get((int) actor);
            List<Thread> all = threads(vm);
            String what = t.next == null ? (t.object != null && t.frames.size() == 1 ? "starts" : "goes on") : access(vm, t);
            if (t.frames.isEmpty()) {
                return new Option(actor, name(vm, t), "ends", null);
            }
            List<At> stack = all.get(t.id).stack();
            int own = 0;
            while (own < stack.size() && stack.get(own).ofTheJdk()) {
                own++;
            }
            Object[] expected = what == null ? failsToSwap(vm, t) : null;
            if (expected != null) {
                String is = " = " + text(vm, expected[0]) + ", and writes nothing: it expected " + text(vm, expected[1]);
                return new Option(actor, name(vm, t), touches(vm, t.next).replaceFirst("^writes ", "reads "), all.get(t.id).where(), through(stack, own), stack, () -> is);
            }
            return new Option(actor, name(vm, t), what != null ? what : touches(vm, t.next), all.get(t.id).where(), through(stack, own), stack, what != null ? () -> "" : valueAt(vm, t.next));
        }
        for (Memory.Pending p : vm.mem.pending()) {
            if (actor == ((1L << 32) | p.thread() | (p.number() << 34))) {
                return new Option(actor, "the processor of " + name(vm, vm.threads.get(p.thread())), "finishes a " + (p.write() ? "store to " : "load of ") + place(vm, p.loc().base, p.loc().index), null, null, List.of(),
                        () -> vm.mem.lastFinished() == null ? "" : " = " + text(vm, vm.mem.lastFinished()));
            }
        }
        return new Option(actor, "somebody", "step " + Long.toHexString(actor), null);
    }

    /** The JDK's method that the program called: {@code own} is where the program's own stack begins. */
    private static String through(List<At> stack, int own) {
        return own == 0 || own == stack.size() ? null : stack.get(own - 1).className().replaceFirst(".*\\.", "") + "." + stack.get(own - 1).method();
    }

    private static final java.util.regex.Pattern SWAP = java.util.regex.Pattern.compile("(weakC|c)ompareAnd(Set|Exchange)(Int|Long|Reference)?(Plain|Acquire|Release)?");

    /** If the thread stands before a compare-and-set that will find another value, that value and the expected one; else null. Only where threads take turns: elsewhere it isn't settled yet what it finds. */
    private static Object[] failsToSwap(Machine vm, GuestThread t) {
        Footprint f = t.next;
        Frame top = t.top();
        if (vm.platform.arch() != nz.rd.determino.interp.Platform.Arch.SEQUENTIAL || f.all() || f.places().size() != 1 || f.places().get(0)[1] < 0
                || !(top.m.code[Math.min(top.pc, top.m.code.length - 1)] instanceof org.objectweb.asm.tree.MethodInsnNode call && SWAP.matcher(call.name).matches()) || top.sp < 2) {
            return null;
        }
        Loc.Holder h = vm.named(f.places().get(0)[0]);
        Object is = h == null ? null : h.peek((int) f.places().get(0)[1]), expected = held(top.stack[top.sp - 2]);
        boolean alike = is instanceof Ref || is == null || expected instanceof Ref || expected == null || is.getClass() == expected.getClass(); // a byte may lie on the stack as an int
        return h == null || !alike || Natives.same(is, expected) ? null : new Object[] {is, expected};
    }

    /** What is at the one place that a step touches, for the step's end: taking turns, that is what it stored or loaded. Nothing where a thread's stores wait. */
    private static Supplier<String> valueAt(Machine vm, Footprint f) {
        if (f.all() || f.places().size() != 1 || f.places().get(0)[1] < 0 || vm.platform.arch() != nz.rd.determino.interp.Platform.Arch.SEQUENTIAL) {
            return () -> "";
        }
        Loc.Holder h = vm.named(f.places().get(0)[0]);
        int index = (int) f.places().get(0)[1];
        return h == null ? () -> "" : () -> " = " + text(vm, h.peek(index));
    }

    /** A place as a person would name it: class names without their package, a Thread object by its thread's name. */
    private static String place(Machine vm, Loc.Holder h, int index) {
        String of;
        if (h instanceof Obj o && o.vmData instanceof GuestThread t) {
            of = "Thread \"" + name(vm, t) + "\"";
        } else if (h instanceof Ref r) {
            of = simple(r.klass.name) + "@" + Long.toHexString(r.id);
        } else if (h instanceof Klass k) {
            of = simple(k.name);
        } else {
            return "a place of the runtime's own";
        }
        if (index < 0) {
            return of;
        }
        String full = Places.describe(h, index);
        return h instanceof Arr ? of + "[" + index + "]" : of + full.substring(full.lastIndexOf('.'));
    }

    private static String simple(String className) {
        String name = className.startsWith("[") ? Type.getType(className).getClassName().replace('.', '/') : className;
        return name.substring(name.lastIndexOf('/') + 1);
    }

    /** The field or array access that the thread has stopped before, or null if it stopped before something else. */
    private static String access(Machine vm, GuestThread t) {
        if (t.frames.isEmpty() || t.pendingThrow != null) {
            return null;
        }
        Frame f = t.top();
        AbstractInsnNode in = f.m.code[f.pc];
        int op = in.getOpcode();
        boolean write;
        Object holder;
        int index;
        if (in instanceof FieldInsnNode && f.m.resolved[f.pc] instanceof Klass.Field fd) {
            write = op == Opcodes.PUTFIELD || op == Opcodes.PUTSTATIC;
            holder = fd.isStatic() ? fd.owner : held(f.stack[f.sp - (write ? 2 : 1)]);
            index = fd.slot;
        } else if ((op >= Opcodes.IALOAD && op <= Opcodes.SALOAD) || (op >= Opcodes.IASTORE && op <= Opcodes.SASTORE)) {
            write = op >= Opcodes.IASTORE;
            holder = held(f.stack[f.sp - (write ? 3 : 2)]);
            index = held(f.stack[f.sp - (write ? 2 : 1)]) instanceof Integer i ? i : -1;
        } else {
            return lock(vm, t, f, in);
        }
        if (!(holder instanceof Loc.Holder h) || index < 0) {
            return null;
        }
        // Where accesses finish as steps of their own, this step only hands it to the processor.
        boolean later = vm.mem.finishesLater() || (write && t.next.places().stream().allMatch(p -> p[2] == 1) && vm.platform.arch() != nz.rd.determino.interp.Platform.Arch.SEQUENTIAL);
        Object v = write ? held(f.stack[f.sp - 1]) : null;
        String place = place(vm, h, index);
        String value = v == null && write && f.stack[f.sp - 1] != null ? "" : " = " + text(vm, v);
        return write ? (later ? "comes to a store to " : "writes ") + place + value
                : (later ? "comes to a load of " : "reads ") + place + (vm.platform.arch() == nz.rd.determino.interp.Platform.Arch.SEQUENTIAL ? " = " + text(vm, h.peek(index)) : "");
    }

    /** What the thread is about to do with a monitor, or null if that isn't what it stopped before. */
    private static String lock(Machine vm, GuestThread t, Frame f, AbstractInsnNode in) {
        Footprint next = t.next;
        if (next.all() || next.places().size() != 1 || next.places().get(0)[1] >= 0 || !(vm.named(next.places().get(0)[0]) instanceof Ref r)) {
            return null;
        }
        int op = in.getOpcode();
        boolean has = r.monitor != null && r.monitor.owner == t;
        String of = place(vm, r, -1);
        if (op == Opcodes.MONITOREXIT || (op >= Opcodes.IRETURN && op <= Opcodes.RETURN && f.locked == r)) {
            return has && r.monitor.count > 1 ? "keeps the lock of " + of + ", which it had taken more than once" : "gives back the lock of " + of;
        }
        if (op == Opcodes.MONITORENTER || (f.m.resolved[f.pc] instanceof Klass.Method m && (m.node.access & Opcodes.ACC_SYNCHRONIZED) != 0)) {
            return has ? "has the lock of " + of + " and takes it again"
                    : r.monitor != null && r.monitor.owner != null ? "comes to the lock of " + of + ", which " + name(vm, r.monitor.owner) + " has" : "takes the lock of " + of;
        }
        if (in instanceof org.objectweb.asm.tree.MethodInsnNode call && call.name.startsWith("notify") && call.desc.equals("()V") && has) {
            return "notifies on " + of + (r.monitor.waiters.isEmpty() ? ", where nobody waits" : "");
        }
        return null;
    }

    /** A value of a frame without asking the processor for it: null if it hasn't one yet. */
    private static Object held(Object v) {
        return v instanceof Late late ? late.held() : v;
    }

    private static String text(Machine vm, Object v) {
        return v instanceof Obj o && o.klass.name.equals("java/lang/String") ? "\"" + vm.hostString(o) + "\"" : v instanceof Obj o && BOXES.containsKey(o.klass.name) ? String.valueOf(shown(vm, o, "")) : v instanceof Ref r ? place(vm, r, -1) : String.valueOf(v);
    }

    private static String touches(Machine vm, Footprint f) {
        if (f.all()) {
            return "goes on";
        }
        List<String> all = new ArrayList<>();
        for (long[] p : f.places()) {
            Loc.Holder h = vm.named(p[0]);
            String place = h == null ? "a place of the runtime's own" : place(vm, h, (int) p[1]);
            if (p[0] == Places.CLOCK || p[0] == Places.IDENTITY_HASHES || p[0] == Places.INTERNED_STRINGS) {
                all.add(p[0] == Places.CLOCK ? "reads the clock" : p[0] == Places.INTERNED_STRINGS ? "uses the table of interned strings"
                        : p[1] == 0 ? "takes the next identity hash" : p[2] == 1 ? "gives an object its identity hash" : "finds an object's identity hash");
            } else if (p[1] < 0 && h instanceof Klass) {
                all.add((p[2] == 1 ? "begins or ends the initialization of " : "looks at the initialization of ") + place);
            } else {
                all.add(p[1] < 0 && h != null ? "uses the lock of " + place : (p[2] == 1 ? "writes " : "reads ") + place);
            }
        }
        return all.isEmpty() ? "goes on to its next access" : String.join(", ", all);
    }
}
