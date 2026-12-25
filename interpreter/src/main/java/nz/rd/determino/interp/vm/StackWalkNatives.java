package nz.rd.determino.interp.vm;

import java.util.function.BiConsumer;

/**
 * StackWalker, which loggers find their caller by. The JDK's own code walks; the machine puts a thread's frames into
 * its buffer, a batch at a time, as Class objects or as StackFrameInfos. The walk's anchor, a number that means
 * something to the JVM only, is here the number of frames still to come, and one.
 */
final class StackWalkNatives {
    private static final String WALKER = "java/lang/StackStreamFactory$AbstractStackWalker";
    /** Modes of a walk. */
    private static final int CLASSES_ONLY = 0x2;
    private static final int HIDDEN_TOO = 0x20;
    /** What MemberName's flags say beside the modifiers. */
    private static final int METHOD = 0x10000;
    private static final int CONSTRUCTOR = 0x20000;

    private StackWalkNatives() {}

    static void register(Machine vm, BiConsumer<String, Natives.Model> reg) {
        reg.accept("java/lang/StackStreamFactory.checkStackWalkModes()Z", (t, a) -> 1);
        reg.accept(WALKER + ".callStackWalk(JILjdk/internal/vm/ContinuationScope;Ljdk/internal/vm/Continuation;II[Ljava/lang/Object;)Ljava/lang/Object;", (t, a) -> {
            int next = t.frames.size() - 1;
            while (next >= 0 && walks(t.frames.get(next).m.owner)) {
                next--;
            }
            for (int skip = (Integer) a[2]; skip > 0; skip--) {
                next--;
            }
            int[] at = {next};
            int end = fill(vm, t, (Long) a[1], at, (Integer) a[5], (Integer) a[6], (Arr) a[7]);
            vm.invoke.push(t, vm.klass(WALKER).methods.get("doStackWalk(JIIII)Ljava/lang/Object;"), new Object[] {a[0], at[0] + 2L, a[2], a[5], a[6], end}, null);
            return Natives.CALLED;
        });
        reg.accept(WALKER + ".fetchStackFrames(JJII[Ljava/lang/Object;)I", (t, a) -> {
            int[] at = {(int) ((Long) a[2] - 2)};
            int end = fill(vm, t, (Long) a[1], at, (Integer) a[3], (Integer) a[4], (Arr) a[5]);
            vm.setField((Obj) a[0], "anchor", at[0] + 2L);
            return end;
        });
        // Its few methods read and make MemberNames, which is all that a StackFrameInfo wants of it.
        reg.accept("jdk/internal/access/SharedSecrets.getJavaLangInvokeAccess()Ljdk/internal/access/JavaLangInvokeAccess;", (t, a) -> {
            Klass k = vm.klass("jdk/internal/access/SharedSecrets");
            int slot = k.field("javaLangInvokeAccess").slot;
            if (k.statics[slot] == null) {
                k.statics[slot] = vm.newObject(t, vm.klass("java/lang/invoke/MethodHandleImpl$1"));
            }
            return k.statics[slot];
        });
        reg.accept("java/lang/StackTraceElement.initStackTraceElement(Ljava/lang/StackTraceElement;Ljava/lang/StackFrameInfo;)V", (t, a) -> {
            Obj member = (Obj) vm.getField((Obj) a[1], "memberName");
            Klass owner = (Klass) ((Obj) vm.getField(member, "clazz")).vmData;
            Klass.Method m = owner.methods.get(vm.hostString(vm.getField(member, "name")) + vm.hostString(vm.getField(member, "type")));
            LangNatives.tell(vm, (Obj) a[0], new LangNatives.At(owner, m.name, LangNatives.line(m, (Integer) vm.getField((Obj) a[1], "bci"))));
            return null;
        });
        // The machine counts instructions and not their bytes.
        reg.accept("java/lang/StackFrameInfo.getByteCodeIndex()I", (t, a) -> {
            throw vm.unmodelled("StackFrame.getByteCodeIndex");
        });
    }

    /** Whether a class is at work on the walk itself, above the frame that asked for it. */
    private static boolean walks(Klass k) {
        return k.name.equals("java/lang/StackWalker") || k.name.equals(WALKER) || k.superKlass != null && k.superKlass.name.equals(WALKER);
    }

    /** Puts up to {@code most} frames into the buffer, going down from {@code at}, which is left at the next. Returns where the buffer's frames end. */
    private static int fill(Machine vm, GuestThread t, long mode, int[] at, int most, int start, Arr buffer) {
        int end = start;
        for (; at[0] >= 0 && end < start + most; at[0]--) {
            Frame f = t.frames.get(at[0]);
            Klass.Method m = f.m;
            if ((mode & HIDDEN_TOO) == 0 && LangNatives.hidden(m)) {
                continue;
            }
            if ((mode & CLASSES_ONLY) != 0) {
                buffer.poke(end++, vm.mirror(m.owner));
                continue;
            }
            Obj info = (Obj) buffer.peek(end++);
            Obj member = (Obj) vm.getField(info, "memberName");
            vm.setField(member, "clazz", vm.mirror(m.owner));
            vm.setField(member, "name", vm.intern(m.name));
            vm.setField(member, "type", vm.intern(m.node.desc));
            vm.setField(member, "flags", m.node.access & 0xFFFF | (m.name.equals("<init>") ? CONSTRUCTOR : METHOD));
            vm.setField(info, "bci", LangNatives.at(f));
        }
        return end;
    }
}
