package nz.rd.determino.interp;

import static org.objectweb.asm.Opcodes.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;

/**
 * A very small concurrent program, made from a seed or written down in a test, as class files for the interpreter.
 *
 * <p>Main writes the first values, starts the threads, opens the search ({@code guest.Search}) and joins them; from
 * there to the end is closed again, with one thread left. The outcome is for each thread the digits of what its reads
 * gave, and after a stroke the places' last values. A thread is a subclass of Thread, so none of the JDK's code runs in the
 * stretch but the accesses of the program itself and the threads' ends: a search with every access a choice can end.
 *
 * <p>What a thread needs besides (the VarHandles, the lock) it loads before the stretch: it then waits for a further
 * thread, the gate, which opens the search when all are there. Main sleeps meanwhile, and so takes no step between theirs.
 */
record SmallProgram(boolean gated, int places, int volatiles, int[] first, List<List<Op>> threads) {
    enum Kind {
        /** By getstatic and putstatic: a volatile access if the place is one of the volatile ones. */
        READ, WRITE,
        /** By VarHandle, in the mode {@link Op#mode}. */
        GET, SET,
        CAS, ADD,
        /** Writes what the thread last read. */
        PASS_ON,
        /** What follows it, in number {@link Op#value}, is done with the lock held. */
        LOCKED,
        /** The next operation is done only if the thread's last read gave {@link Op#value}. */
        IF,
        /** Makes an object, writes and reads its field: nobody else's. */
        OWN,
        /** Reads a static field of a class whose initializer sets it to the place's value and 5. */
        LAZY,
        /** Sleeps {@link Op#value} milliseconds: where another thread sleeps as long, both waits end together. */
        SLEEP,
        /** Reads the clock: the digit tells how many readings came before. */
        CLOCK,
        /** Asks for a new object's identity hash: the digit tells who asked first. */
        HASH
    }

    record Op(Kind kind, int place, int value, String mode) {
        @Override
        public String toString() {
            String p = String.valueOf((char) ('a' + place));
            return switch (kind) {
                case READ -> "r=" + p;
                case WRITE -> p + "=" + value;
                case GET -> "r=" + p + ".get" + mode;
                case SET -> p + ".set" + mode + "(" + value + ")";
                case CAS -> "r=" + p + ".cas(" + value + "," + (value + 1) + ")";
                case ADD -> "r=" + p + ".getAndAdd(1)";
                case PASS_ON -> p + "=r";
                case LOCKED -> "locked " + value + ":";
                case IF -> "if r==" + value + ":";
                case OWN -> "own object";
                case LAZY -> "r=Lazy" + p + ".v";
                case SLEEP -> "sleep " + value;
                case CLOCK -> "r=clock";
                case HASH -> "r=hash";
            };
        }

        boolean shared() {
            return kind != Kind.LOCKED && kind != Kind.IF && kind != Kind.OWN && kind != Kind.SLEEP;
        }

        /** An access that others can tell; of a class's initialization, who does it. */
        boolean writes() {
            return kind != Kind.READ && kind != Kind.GET && kind != Kind.SLEEP;
        }

        boolean reads() {
            return switch (kind) {
                case READ, GET, CAS, ADD, OWN, LAZY, CLOCK, HASH -> true;
                default -> false;
            };
        }
    }

    static Op read(int place) {
        return new Op(Kind.READ, place, 0, "");
    }

    static Op write(int place, int value) {
        return new Op(Kind.WRITE, place, value, "");
    }

    static Op lazy(int place) {
        return new Op(Kind.LAZY, place, 0, "");
    }

    static Op ifRead(int value) {
        return new Op(Kind.IF, 0, value, "");
    }

    static Op get(int place, String mode) {
        return new Op(Kind.GET, place, 0, mode);
    }

    static Op set(int place, int value, String mode) {
        return new Op(Kind.SET, place, value, mode);
    }

    @Override
    public String toString() {
        StringBuilder b = new StringBuilder(gated ? "gated; " : "");
        for (int p = 0; p < places; p++) {
            b.append((volatiles >> p & 1) != 0 ? "volatile " : "").append((char) ('a' + p)).append('=').append(first[p]).append("; ");
        }
        for (List<Op> t : threads) {
            b.append("| ");
            t.forEach(o -> b.append(o).append(o.kind == Kind.IF || o.kind == Kind.LOCKED ? " " : "; "));
        }
        return b.toString();
    }

    /** The program of a seed: two threads mostly, or three, of one to four accesses each and {@code most} together, 3 or more. */
    static SmallProgram of(long seed, int most) {
        return of(seed, most, false);
    }

    /**
     * {@code unseen}: more often than not an operation is one by which threads meet without touching a place of the
     * program's: equal sleeps, a class's initialization, the clock, identity hashes.
     */
    static SmallProgram of(long seed, int most, boolean unseen) {
        Random r = new Random(seed * 0x9E3779B97F4A7C15L ^ 0x5DEECE66DL);
        while (true) {
            SmallProgram p = any(r, most, unseen);
            if (p.conflicts() >= Math.min(2, most - 2)) {
                return p;
            }
        }
    }

    /** How many pairs of accesses of two threads are to one place, one of them a write: with none there is nothing to search. */
    private int conflicts() {
        int n = 0;
        for (int t = 0; t < threads.size(); t++) {
            for (int u = 0; u < t; u++) {
                for (Op a : threads.get(t)) {
                    for (Op b : threads.get(u)) {
                        n += a.shared() && b.shared() && a.place == b.place && (a.writes() || b.writes()) ? 1 : 0;
                    }
                }
            }
        }
        return n;
    }

    private static SmallProgram any(Random r, int most, boolean unseen) {
        int places = r.nextInt(3) == 0 ? 3 : 2;
        int volatiles = r.nextInt(3) == 0 ? r.nextInt(1 << places) : 0;
        int[] first = new int[places];
        for (int p = 0; p < places; p++) {
            first[p] = r.nextInt(3) == 0 ? 1 + r.nextInt(2) : 0; // handed over by Thread.start
        }
        int count = r.nextInt(6) == 0 ? 3 : 2;
        boolean handles = r.nextInt(2) == 0;
        List<List<Op>> threads = new ArrayList<>();
        int left = count + r.nextInt(most - count + 1);
        for (int t = 0; t < count; t++) {
            List<Op> ops = new ArrayList<>();
            int accesses = 1 + r.nextInt(Math.min(4, left - (count - 1 - t)));
            left -= accesses;
            if (handles && accesses > 1 && r.nextInt(6) == 0) {
                ops.add(new Op(Kind.LOCKED, 0, 1 + r.nextInt(accesses), ""));
            }
            boolean read = false;
            for (int i = 0; i < accesses; i++) {
                if (read && r.nextInt(3) == 0) {
                    ops.add(ifRead(r.nextInt(3)));
                }
                Op o = unseen && r.nextInt(5) < 3 ? unseen(r, places) : access(r, places, handles, read);
                read |= o.reads();
                ops.add(o);
            }
            threads.add(ops);
        }
        return new SmallProgram(count == 3 || r.nextInt(3) > 0, places, volatiles, first, threads);
    }

    private static Op unseen(Random r, int places) {
        return switch (r.nextInt(5)) {
            case 0, 1 -> new Op(Kind.SLEEP, 0, 1 + r.nextInt(2), "");
            case 2 -> lazy(r.nextInt(places));
            case 3 -> new Op(Kind.CLOCK, 0, 0, "");
            default -> new Op(Kind.HASH, 0, 0, "");
        };
    }

    private static Op access(Random r, int places, boolean handles, boolean read) {
        int p = r.nextInt(places);
        int v = 1 + r.nextInt(3);
        int k = r.nextInt(handles ? 20 : 11);
        if (k < 4) {
            return read(p);
        }
        if (k < 8) {
            return read && r.nextInt(4) == 0 ? new Op(Kind.PASS_ON, p, 0, "") : write(p, v);
        }
        if (k == 8) {
            return new Op(Kind.OWN, 0, v, "");
        }
        if (k < 11) {
            return lazy(p);
        }
        if (k < 14) {
            return get(p, List.of("Opaque", "Acquire", "Volatile").get(k - 11));
        }
        if (k < 17) {
            return set(p, v, List.of("Opaque", "Release", "Volatile").get(k - 14));
        }
        return k < 19 ? new Op(Kind.CAS, p, r.nextInt(3), "") : new Op(Kind.ADD, p, 0, "");
    }

    /** {@code gated}: the stretch begins with the threads waiting at the gate, and not with their first instruction. */
    SmallProgram {
        gated |= needsHandles(threads);
    }

    /** Whether threads must load something before the stretch. */
    private static boolean needsHandles(List<List<Op>> threads) {
        return threads.stream().flatMap(List::stream).anyMatch(o -> switch (o.kind) {
            case GET, SET, CAS, ADD, LOCKED -> true;
            default -> false;
        });
    }

    // ---- as class files ----

    private static final String VH = "java/lang/invoke/VarHandle";

    /** Writes the program's class files; {@code name} is the program to search. */
    void write(Path dir, String name) throws IOException {
        ClassWriter c = begin(name, "java/lang/Object");
        for (int p = 0; p < places; p++) {
            c.visitField(ACC_STATIC | ((volatiles >> p & 1) != 0 ? ACC_VOLATILE : 0), place(p), "I", null, null);
            c.visitField(ACC_STATIC | ACC_FINAL, "H" + p, "L" + VH + ";", null, null);
        }
        c.visitField(ACC_STATIC | ACC_FINAL, "lock", "Ljava/lang/Object;", null, null);
        MethodVisitor m = c.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null);
        if (gated) {
            for (int p = 0; p < places; p++) {
                m.visitMethodInsn(INVOKESTATIC, "java/lang/invoke/MethodHandles", "lookup", "()Ljava/lang/invoke/MethodHandles$Lookup;", false);
                m.visitLdcInsn(org.objectweb.asm.Type.getObjectType(name));
                m.visitLdcInsn(place(p));
                m.visitFieldInsn(GETSTATIC, "java/lang/Integer", "TYPE", "Ljava/lang/Class;");
                m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findStaticVarHandle", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)L" + VH + ";", false);
                m.visitFieldInsn(PUTSTATIC, name, "H" + p, "L" + VH + ";");
            }
            m.visitTypeInsn(NEW, "java/lang/Object");
            m.visitInsn(DUP);
            m.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
            m.visitFieldInsn(PUTSTATIC, name, "lock", "Ljava/lang/Object;");
        }
        end(m, RETURN);

        m = c.visitMethod(ACC_PUBLIC | ACC_STATIC, "run", "()Ljava/lang/Object;", null, null);
        for (int p = 0; p < places; p++) {
            m.visitInsn(ICONST_0 + first[p]);
            m.visitFieldInsn(PUTSTATIC, name, place(p), "I");
        }
        int n = threads.size();
        make(m, name + "$Gate", n + 1);
        for (int t = 0; t < n; t++) {
            make(m, name + "$T" + t, t + 1);
            if (gated) {
                m.visitVarInsn(ALOAD, t + 1);
                m.visitVarInsn(ALOAD, n + 1);
                m.visitFieldInsn(PUTFIELD, name + "$T" + t, "gate", "Ljava/lang/Thread;");
            }
        }
        // Outside the stretch the thread that was started first goes first. So the gate opens the search either when the
        // others have not begun, or when all of them wait for it.
        for (int t = 0; t <= n; t++) {
            m.visitVarInsn(ALOAD, gated ? t + 1 : t == 0 ? n + 1 : t);
            m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Thread", "start", "()V", false);
        }
        // Time goes on only when nothing else can happen: main is no part of the stretch.
        // (Where the threads sleep themselves, main sleeps longer than all of them.)
        m.visitLdcInsn(threads.stream().flatMap(List::stream).anyMatch(o -> o.kind == Kind.SLEEP) ? 100L : 1L);
        m.visitMethodInsn(INVOKESTATIC, "java/lang/Thread", "sleep", "(J)V", false);
        for (int t = 0; t <= n; t++) {
            m.visitVarInsn(ALOAD, t + 1);
            m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Thread", "join", "()V", false);
        }
        // Two steps: the first goes with its waking, at the second a known end is looked for.
        m.visitMethodInsn(INVOKESTATIC, "java/lang/Thread", "yield", "()V", false);
        m.visitMethodInsn(INVOKESTATIC, "java/lang/Thread", "yield", "()V", false);
        m.visitMethodInsn(INVOKESTATIC, "nz/rd/determino/guest/Search", "until", "()V", false);
        // The outcome's digits as a String over them, by String's own constructor: a few instructions, where making the
        // text of a number would be most of the run.
        m.visitTypeInsn(NEW, "java/lang/String");
        m.visitInsn(DUP);
        m.visitIntInsn(BIPUSH, digits());
        m.visitIntInsn(NEWARRAY, T_BYTE);
        int at = 0;
        for (int t = 0; t < n; t++) {
            for (int i = reads(t) - 1, tens = (int) Math.pow(10, i); i >= 0; i--, tens /= 10) {
                m.visitInsn(DUP);
                m.visitIntInsn(BIPUSH, at++);
                m.visitVarInsn(ALOAD, t + 1);
                m.visitFieldInsn(GETFIELD, name + "$T" + t, "out", "I");
                m.visitIntInsn(BIPUSH, tens);
                m.visitInsn(IDIV);
                m.visitIntInsn(BIPUSH, 10);
                m.visitInsn(IREM);
                digit(m);
            }
            m.visitInsn(DUP);
            m.visitIntInsn(BIPUSH, at++);
            m.visitIntInsn(BIPUSH, t == n - 1 ? '/' : ',');
            m.visitInsn(BASTORE);
        }
        for (int p = 0; p < places; p++) {
            m.visitInsn(DUP);
            m.visitIntInsn(BIPUSH, at++);
            m.visitFieldInsn(GETSTATIC, name, place(p), "I");
            digit(m);
        }
        m.visitInsn(ICONST_0);
        m.visitMethodInsn(INVOKESPECIAL, "java/lang/String", "<init>", "([BB)V", false);
        end(m, ARETURN);
        write(dir, name, c);

        for (int t = 0; t < n; t++) {
            write(dir, name + "$T" + t, thread(name, name + "$T" + t, threads.get(t), gated));
        }
        c = begin(name + "$Gate", "java/lang/Thread");
        m = c.visitMethod(ACC_PUBLIC, "run", "()V", null, null);
        m.visitMethodInsn(INVOKESTATIC, "nz/rd/determino/guest/Search", "from", "()V", false);
        end(m, RETURN);
        write(dir, name + "$Gate", c);
        c = begin(name + "$Own", "java/lang/Object");
        c.visitField(0, "f", "I", null, null);
        write(dir, name + "$Own", c);
        for (int p = 0; p < places; p++) {
            c = begin(name + "$Lazy" + p, "java/lang/Object");
            c.visitField(ACC_STATIC, "v", "I", null, null);
            m = c.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null);
            m.visitFieldInsn(GETSTATIC, name, place(p), "I");
            m.visitInsn(ICONST_5);
            m.visitInsn(IADD);
            m.visitFieldInsn(PUTSTATIC, name + "$Lazy" + p, "v", "I");
            end(m, RETURN);
            write(dir, name + "$Lazy" + p, c);
        }
    }

    private int reads(int thread) {
        return (int) threads.get(thread).stream().filter(Op::reads).count();
    }

    private int digits() {
        int n = threads.size() + places;
        for (int t = 0; t < threads.size(); t++) {
            n += reads(t);
        }
        return n;
    }

    private static void digit(MethodVisitor m) {
        m.visitIntInsn(BIPUSH, '0');
        m.visitInsn(IADD);
        m.visitInsn(BASTORE);
    }

    private static String place(int p) {
        return String.valueOf((char) ('a' + p));
    }

    private static ClassWriter begin(String name, String superName) {
        ClassWriter c = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        c.visit(V1_8, ACC_PUBLIC | ACC_SUPER, name, null, superName, null);
        MethodVisitor m = c.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null);
        m.visitVarInsn(ALOAD, 0);
        m.visitMethodInsn(INVOKESPECIAL, superName, "<init>", "()V", false);
        end(m, RETURN);
        return c;
    }

    private static void make(MethodVisitor m, String type, int local) {
        m.visitTypeInsn(NEW, type);
        m.visitInsn(DUP);
        m.visitMethodInsn(INVOKESPECIAL, type, "<init>", "()V", false);
        m.visitVarInsn(ASTORE, local);
    }

    private static void end(MethodVisitor m, int opcode) {
        m.visitInsn(opcode);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    private static void write(Path dir, String name, ClassWriter c) throws IOException {
        c.visitEnd();
        Files.write(dir.resolve(name + ".class"), c.toByteArray());
    }

    /** Locals: 0 this, 1 to 3 the handles, 4 the lock, 5 on the reads, in order, and then the handle of its result. */
    private ClassWriter thread(String program, String name, List<Op> ops, boolean gated) {
        ClassWriter c = begin(name, "java/lang/Thread");
        c.visitField(ACC_VOLATILE, "out", "I", null, null);
        c.visitField(0, "gate", "Ljava/lang/Thread;", null, null);
        MethodVisitor m = c.visitMethod(ACC_PUBLIC, "run", "()V", null, null);
        int reads = (int) ops.stream().filter(Op::reads).count();
        for (int i = 0; i < reads; i++) {
            m.visitInsn(ICONST_0);
            m.visitVarInsn(ISTORE, 5 + i);
        }
        if (gated) {
            for (int p = 0; p < places; p++) {
                m.visitFieldInsn(GETSTATIC, program, "H" + p, "L" + VH + ";");
                m.visitVarInsn(ASTORE, 1 + p);
            }
            m.visitFieldInsn(GETSTATIC, program, "lock", "Ljava/lang/Object;");
            m.visitVarInsn(ASTORE, 4);
            m.visitMethodInsn(INVOKESTATIC, "java/lang/invoke/MethodHandles", "lookup", "()Ljava/lang/invoke/MethodHandles$Lookup;", false);
            m.visitLdcInsn(org.objectweb.asm.Type.getObjectType(name));
            m.visitLdcInsn("out");
            m.visitFieldInsn(GETSTATIC, "java/lang/Integer", "TYPE", "Ljava/lang/Class;");
            m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findVarHandle", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)L" + VH + ";", false);
            m.visitVarInsn(ASTORE, 5 + reads);
            m.visitVarInsn(ALOAD, 0);
            m.visitFieldInsn(GETFIELD, name, "gate", "Ljava/lang/Thread;");
            m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Thread", "join", "()V", false);
        }
        int read = 5;
        int locked = 0;
        Label skip = null;
        for (Op o : ops) {
            int h = 1 + o.place;
            Label after = skip;
            skip = null;
            switch (o.kind) {
                case READ -> m.visitFieldInsn(GETSTATIC, program, place(o.place), "I");
                case WRITE -> {
                    m.visitInsn(ICONST_0 + o.value);
                    m.visitFieldInsn(PUTSTATIC, program, place(o.place), "I");
                }
                case GET -> {
                    m.visitVarInsn(ALOAD, h);
                    m.visitMethodInsn(INVOKEVIRTUAL, VH, "get" + o.mode, "()I", false);
                }
                case SET -> {
                    m.visitVarInsn(ALOAD, h);
                    m.visitInsn(ICONST_0 + o.value);
                    m.visitMethodInsn(INVOKEVIRTUAL, VH, "set" + o.mode, "(I)V", false);
                }
                case CAS -> {
                    m.visitVarInsn(ALOAD, h);
                    m.visitInsn(ICONST_0 + o.value);
                    m.visitInsn(ICONST_0 + o.value + 1);
                    m.visitMethodInsn(INVOKEVIRTUAL, VH, "compareAndSet", "(II)Z", false);
                }
                case ADD -> {
                    m.visitVarInsn(ALOAD, h);
                    m.visitInsn(ICONST_1);
                    m.visitMethodInsn(INVOKEVIRTUAL, VH, "getAndAdd", "(I)I", false);
                }
                case PASS_ON -> {
                    m.visitVarInsn(ILOAD, read - 1);
                    m.visitFieldInsn(PUTSTATIC, program, place(o.place), "I");
                }
                case LOCKED -> {
                    m.visitVarInsn(ALOAD, 4);
                    m.visitInsn(MONITORENTER);
                    locked = o.value + 1;
                }
                case IF -> {
                    skip = new Label();
                    m.visitVarInsn(ILOAD, read - 1);
                    m.visitInsn(ICONST_0 + o.value);
                    m.visitJumpInsn(IF_ICMPNE, skip);
                }
                case OWN -> {
                    m.visitTypeInsn(NEW, program + "$Own");
                    m.visitInsn(DUP);
                    m.visitMethodInsn(INVOKESPECIAL, program + "$Own", "<init>", "()V", false);
                    m.visitInsn(DUP);
                    m.visitInsn(ICONST_0 + o.value);
                    m.visitFieldInsn(PUTFIELD, program + "$Own", "f", "I");
                    m.visitFieldInsn(GETFIELD, program + "$Own", "f", "I");
                }
                case LAZY -> m.visitFieldInsn(GETSTATIC, program + "$Lazy" + o.place, "v", "I");
                case SLEEP -> {
                    m.visitLdcInsn((long) o.value);
                    m.visitMethodInsn(INVOKESTATIC, "java/lang/Thread", "sleep", "(J)V", false);
                }
                case CLOCK -> {
                    m.visitMethodInsn(INVOKESTATIC, "java/lang/System", "nanoTime", "()J", false);
                    m.visitLdcInsn(1000L);
                    m.visitInsn(LDIV);
                    m.visitLdcInsn(10L);
                    m.visitInsn(LREM);
                    m.visitInsn(L2I);
                }
                case HASH -> {
                    m.visitTypeInsn(NEW, program + "$Own");
                    m.visitInsn(DUP);
                    m.visitMethodInsn(INVOKESPECIAL, program + "$Own", "<init>", "()V", false);
                    m.visitMethodInsn(INVOKESTATIC, "java/lang/System", "identityHashCode", "(Ljava/lang/Object;)I", false);
                    m.visitIntInsn(BIPUSH, 8);
                    m.visitInsn(IUSHR);
                    m.visitIntInsn(BIPUSH, 10);
                    m.visitInsn(IREM);
                }
            }
            if (o.reads()) {
                m.visitVarInsn(ISTORE, read++);
            }
            if (after != null) {
                m.visitLabel(after);
            }
            // An "if" and what it guards count as two and one: the lock is let go only after a whole operation.
            if (locked > 0 && o.kind != Kind.IF && --locked == 0) {
                m.visitVarInsn(ALOAD, 4);
                m.visitInsn(MONITOREXIT);
            }
        }
        if (locked > 0) {
            m.visitVarInsn(ALOAD, 4);
            m.visitInsn(MONITOREXIT);
        }
        if (reads > 0) {
            if (gated) {
                m.visitVarInsn(ALOAD, 5 + reads);
            }
            m.visitVarInsn(ALOAD, 0);
            m.visitInsn(ICONST_0);
            for (int i = 0; i < reads; i++) {
                m.visitIntInsn(BIPUSH, 10);
                m.visitInsn(IMUL);
                m.visitVarInsn(ILOAD, 5 + i);
                m.visitInsn(IADD);
            }
            // With a handle at hand by an atomic instruction: one step on every processor, and not two.
            if (gated) {
                m.visitMethodInsn(INVOKEVIRTUAL, VH, "getAndSet", "(L" + name + ";I)I", false);
                m.visitInsn(POP);
            } else {
                m.visitFieldInsn(PUTFIELD, name, "out", "I");
            }
        }
        end(m, RETURN);
        return c;
    }

    // ---- smaller ones ----

    /** Every program with one operation less, or with a first value of 0: to reduce one that shows a difference. */
    List<SmallProgram> smaller() {
        List<SmallProgram> all = new ArrayList<>();
        for (int t = 0; t < threads.size(); t++) {
            if (threads.size() > 2) {
                List<List<Op>> less = new ArrayList<>(threads);
                less.remove(t);
                all.add(new SmallProgram(gated, places, volatiles, first, less));
            }
            for (int i = 0; i < threads.get(t).size(); i++) {
                List<Op> ops = new ArrayList<>(threads.get(t));
                Op gone = ops.remove(i);
                if (gone.reads() && ops.subList(0, i).stream().noneMatch(Op::reads)) {
                    // What rested on that read goes too.
                    while (i < ops.size() && ops.subList(i, ops.size()).stream().anyMatch(o -> o.kind == Kind.IF || o.kind == Kind.PASS_ON)) {
                        ops.remove(i);
                    }
                }
                if (ops.isEmpty() || ops.get(ops.size() - 1).kind == Kind.IF || ops.get(ops.size() - 1).kind == Kind.LOCKED) {
                    continue;
                }
                List<List<Op>> less = new ArrayList<>(threads);
                less.set(t, ops);
                all.add(new SmallProgram(gated, places, volatiles, first, less));
            }
        }
        for (int p = 0; p < places; p++) {
            if (first[p] != 0) {
                int[] f = first.clone();
                f[p] = 0;
                all.add(new SmallProgram(gated, places, volatiles, f, threads));
            }
            if ((volatiles >> p & 1) != 0) {
                all.add(new SmallProgram(gated, places, volatiles & ~(1 << p), first, threads));
            }
        }
        return all;
    }
}
