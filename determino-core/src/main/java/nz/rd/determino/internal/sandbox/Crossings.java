package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Hooks.hook;
import static nz.rd.determino.internal.sandbox.Hooks.just;
import static nz.rd.determino.internal.sandbox.Hooks.wrap;

import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * The edge between stepped code (the program, and copies stepped inside), whose reads and writes go through the run's
 * memory model, and code outside it, which reads and writes memory as it is: the JDK's own, copies not stepped inside,
 * stand-ins, and program classes whose steps are at calls.
 *
 * <p><b>The rule: when a thread leaves stepped code, by a call out or by the end of a method that outside code called
 * (a return or a throw), nothing of its own is still pending.</b> Its stores that outside code may read are in memory: they
 * wait in the thread's buffer under X86_64 alone. And it keeps no value from before for what outside code may write: a
 * read hoisted out of a loop ({@link Jmm}'s {@code lastUnseen}, {@link CompilerLayer}'s {@code writtenUnseen}).
 *
 * <p>The way back in needs nothing: no other thread runs while outside code does, and a model sees what that code wrote at
 * the next read of it, as a value in memory that no write put there.
 *
 * <p>This class is the only one that says what leaving needs ({@link Leaves}); {@link CrossingsRt} does it. A call out needs
 * the stores to arrays, and all of them if it is given an array or an {@code Object}. The exceptions:
 * <ul>
 *   <li>Fields may go on waiting, in every other call and at a method's end: outside code can't name the program's
 *       fields, and stores let go at each of the JDK's calls would lose what a machine shows.
 *   <li>But a field of a class not stepped inside ({@code modCount} of {@code AbstractList}), which that class's code does
 *       name: in memory at the store ({@link #storedForOutside}).
 *   <li>And the methods that serialization calls, after which it reads every field ({@link #SERIALIZATION}).
 *   <li>A static call, or one of {@link #NO_VIEWS}, given only such: it can reach no array.
 *   <li>{@code ThreadLocal.set}: it reads nothing of what it keeps.
 *   <li>A lookup ({@link #LOOKUPS}): the stores to arrays alone.
 *   <li>A copy's own calls: the stores to arrays alone.
 *   <li>A constructor that throws: no handler may go around one. What it left in an array that others have may still wait.
 * </ul>
 * Reflection, handles and {@code Unsafe} are accesses the model sees. What a call is to a search (a step on what it is
 * given) is {@link JdkCalls}'s to say.
 */
final class Crossings {
    /** What a thread that leaves stepped code lets go first. */
    enum Leaves {
        NOTHING(null),
        /** Its stores to arrays, and those before them. */
        ARRAYS("arrays"),
        /** As {@link #ARRAYS}, and its later loads stay after the call. */
        FOR_A_LOOKUP("forALookup"),
        /** All its stores, and its later loads stay after the call. */
        ALL("all");

        private final String hook;

        Leaves(String hook) {
            this.hook = hook;
        }

        /** The hook that does it, for before the call; there is none for {@link #NOTHING}. */
        AbstractInsnNode hook() {
            return Hooks.hook(CrossingsRt.class, hook, "()V");
        }
    }

    private final RewriteContext ctx;
    private final Program program;
    private final JdkCalls jdk;

    Crossings(RewriteContext ctx, JdkCalls jdk) {
        this.ctx = ctx;
        this.program = ctx.program;
        this.jdk = jdk;
    }

    /** What {@code call} needs first. Code whose steps are at calls has nothing pending: its stores are the JVM's own. */
    Leaves callOut(MethodInsnNode call) {
        if (ctx.atCalls()) {
            return Leaves.NOTHING;
        }
        boolean standIn = call.owner.startsWith(Program.SURROGATE)
                && Program.replaced(call.owner.substring(Program.SURROGATE.length()));
        if (program.view(call.owner).steppedInside() && !standIn) {
            // Unless it runs what the class inherits from one not stepped inside (setStackTrace of an exception of the
            // program's, a reader's read). Object's equals and an enum's reach no array.
            String runs = jdk.inheritedOutside(call);
            if (runs == null || runs.equals("java/lang/Object") || runs.equals("java/lang/Enum")) {
                return Leaves.NOTHING;
            }
        } else if (ClassFacts.isGuest(call.owner) && !call.owner.startsWith(Program.SURROGATE)) {
            return ctx.isSurrogate() ? Leaves.ARRAYS : Leaves.ALL; // The program's own, which reads its fields too.
        }
        if (!givenAny(call)) {
            return reachesArrays(call) ? Leaves.ARRAYS : Leaves.NOTHING;
        }
        return ctx.isSurrogate()
                ? Leaves.ARRAYS
                : LOOKUPS.contains(call.name + call.desc) ? Leaves.FOR_A_LOOKUP : Leaves.ALL;
    }

    /**
     * Whether a call is given an array the program wrote, or an {@code Object} that may be one ({@code Arrays.copyOf},
     * {@code List.of(E...)}, {@code new String(byte[])}), or is a method of an array ({@code clone}).
     */
    private static boolean givenAny(MethodInsnNode call) {
        if (call.owner.equals("java/lang/ThreadLocal") || call.owner.equals("java/lang/InheritableThreadLocal")) {
            return false; // set(Object) keeps the reference; it reads nothing of it.
        }
        String params = call.desc.substring(1, call.desc.indexOf(')'));
        return call.owner.startsWith("[") || params.contains("[") || params.contains("Ljava/lang/Object;");
    }

    /**
     * Whether a call may reach an array the program wrote through an object that was given it earlier, a view over the
     * array: {@code Arrays.asList(a)}'s list, {@code ByteBuffer.wrap(b)}, a stream, a {@code CharBuffer} (as a {@code
     * CharSequence}), the heap buffer a channel writes. The receiver or an argument is an object of a class that may hold one.
     */
    private static boolean reachesArrays(MethodInsnNode call) {
        if (call.getOpcode() != Opcodes.INVOKESTATIC && !call.name.equals("<init>") && !NO_VIEWS.contains(call.owner)) {
            return true;
        }
        for (Type t : Type.getArgumentTypes(call.desc)) {
            if (t.getSort() == Type.OBJECT && !NO_VIEWS.contains(t.getInternalName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Lookups: their {@code Object} is compared by its own {@code hashCode} and {@code equals}, never read as an array (an
     * array's are its identity), so they reach the program's arrays only through a view. A {@code ConcurrentHashMap.get} is
     * no locked instruction ({@code JdkSync.LOCK_FREE_READS}). But the compiler can't read a field of the object a get
     * returns before the get.
     */
    private static final Set<String> LOOKUPS = Set.of(
            "get(Ljava/lang/Object;)Ljava/lang/Object;",
            "containsKey(Ljava/lang/Object;)Z",
            "getOrDefault(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
            "contains(Ljava/lang/Object;)Z");

    /** Classes whose objects never hold on to an array they were given: they copy it, or never take one. */
    private static final Set<String> NO_VIEWS = Set.of(
            "java/lang/String",
            "java/lang/StringBuilder",
            "java/lang/StringBuffer",
            "java/lang/AbstractStringBuilder",
            "java/lang/Integer",
            "java/lang/Long",
            "java/lang/Short",
            "java/lang/Byte",
            "java/lang/Character",
            "java/lang/Boolean",
            "java/lang/Double",
            "java/lang/Float",
            "java/lang/Class",
            "java/lang/Thread",
            "java/lang/Enum",
            "java/lang/Throwable",
            "java/lang/Exception",
            "java/lang/RuntimeException");

    /** The methods of a class that serialization calls, by name; it then reads fields the method may have written. */
    private static final Set<String> SERIALIZATION = Set.of(
            "writeObject",
            "readObject",
            "readObjectNoData",
            "writeReplace",
            "readResolve",
            "writeExternal",
            "readExternal");

    /**
     * Whether a method (as the program has it, before its rewriting) may leave stores to arrays behind at its end: it stores
     * to one, or calls code that may. Not {@code <clinit>}: outside code reads nothing it wrote before the program goes on.
     */
    static boolean mayStoreToArrays(MethodNode m) {
        if (m.name.equals("<clinit>")) {
            return false;
        }
        for (AbstractInsnNode insn : m.instructions) {
            if (insn instanceof MethodInsnNode
                    || insn.getOpcode() >= Opcodes.IASTORE && insn.getOpcode() <= Opcodes.SASTORE) {
                return true;
            }
        }
        return false;
    }

    /** The ends of a method that outside code may have called, once its body is rewritten. */
    void methodEnds(ClassNode cn, MethodNode m, boolean storesToArrays) {
        boolean forSerialization = !ctx.isSurrogate() && SERIALIZATION.contains(m.name);
        if (ctx.atCalls() || !storesToArrays && !forSerialization) {
            return;
        }
        if (m.name.equals("<init>")) {
            // One the JDK's code calls (a stream's mapToObj(Next::new)). Only where it returns: a handler over all of
            // it
            // isn't allowed while `this` isn't made yet.
            for (AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn.getOpcode() == Opcodes.RETURN) {
                    m.instructions.insertBefore(insn, hook(CrossingsRt.class, "methodEnds", "()V"));
                }
            }
            return;
        }
        // A throw too: the JDK's code that called it may catch it, and go on with what it was given (Scanner).
        wrap(
                cn,
                m,
                false,
                InsnList::new,
                () -> just(
                        hook(CrossingsRt.class, forSerialization ? "serializationsMethodEnds" : "methodEnds", "()V")));
    }

    /** After a store to a field that {@code declaring} declares: a hook, if that class's own code, outside, may read it. */
    void storedForOutside(InsnList code, String declaring) {
        if (!ctx.isSurrogate()
                && declaring.startsWith(Program.SURROGATE)
                && !program.view(declaring).steppedInside()) {
            code.add(hook(CrossingsRt.class, "storedForOutside", "()V"));
        }
    }
}
