package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.ClassFacts.isGuest;
import static nz.rd.determino.internal.sandbox.Hooks.hook;

import java.util.HashSet;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * The places where a run may inject a fault or call a probe, and the handlers that would take a host's error for one of
 * the program's.
 */
final class FaultHooks {
    private final RewriteContext ctx;
    private final ClassFacts facts;

    FaultHooks(RewriteContext ctx) {
        this.ctx = ctx;
        this.facts = ctx.facts;
    }

    /** A fault point: the program's handler, at the method's entry and before each normal return. */
    void faultPoint(ClassNode cn, MethodNode m) {
        String binary = cn.name.replace('/', '.');
        String point = binary.substring(binary.lastIndexOf('.') + 1) + "#" + m.name;
        boolean self = (m.access & Opcodes.ACC_STATIC) == 0 && !m.name.equals("<init>");
        for (AbstractInsnNode insn : m.instructions.toArray()) {
            int op = insn.getOpcode();
            if (op >= Opcodes.IRETURN && op <= Opcodes.RETURN) {
                m.instructions.insertBefore(insn, faultPointCall(point + ":exit", self));
            }
        }
        m.instructions.insert(faultPointCall(point + ":entry", self));
    }

    /** A probe ({@link Sandbox#probe}): the method's entry, its receiver (null in a static method or a constructor). */
    void probe(ClassNode cn, MethodNode m) {
        String binary = cn.name.replace('/', '.');
        boolean self = (m.access & Opcodes.ACC_STATIC) == 0 && !m.name.equals("<init>");
        InsnList call = new InsnList();
        call.add(new LdcInsnNode(binary.substring(binary.lastIndexOf('.') + 1) + "#" + m.name));
        call.add(self ? new VarInsnNode(Opcodes.ALOAD, 0) : new InsnNode(Opcodes.ACONST_NULL));
        call.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "nz/rd/determino/internal/sandbox/GuestRt",
                "probe",
                "(Ljava/lang/String;Ljava/lang/Object;)V",
                false));
        m.instructions.insert(call);
    }

    private InsnList faultPointCall(String point, boolean self) {
        InsnList call = new InsnList();
        call.add(new LdcInsnNode(point));
        call.add(self ? new VarInsnNode(Opcodes.ALOAD, 0) : new InsnNode(Opcodes.ACONST_NULL));
        call.add(new MethodInsnNode(
                Opcodes.INVOKESTATIC,
                "nz/rd/determino/internal/sandbox/GuestRt",
                "faultPoint",
                "(Ljava/lang/String;Ljava/lang/Object;)V",
                false));
        return call;
    }

    /**
     * Whether a class is one the host JVM throws an OutOfMemoryError as: that class, or the program's subclass of it.
     * (A StackOverflowError the host throws reaches the program as on a JVM: see Faults.handled.)
     */
    boolean hostErrorMade(String owner) {
        return owner.equals(OUT_OF_MEMORY_ERROR) || SiteRewriter.isGuest(owner) && facts.isA(owner, OUT_OF_MEMORY_ERROR);
    }

    private static final String OUT_OF_MEMORY_ERROR = "java/lang/OutOfMemoryError";

    /** The types a handler takes an OutOfMemoryError through. */
    private static final Set<String> VM_ERROR_HANDLERS =
            Set.of("java/lang/Throwable", "java/lang/Error", "java/lang/VirtualMachineError", OUT_OF_MEMORY_ERROR);

    /** The other types a handler takes a NullPointerException through, or an exception that a task's one causes. */
    private static final Set<String> NULL_HANDLERS = Set.of(
            "java/lang/Exception",
            "java/lang/RuntimeException",
            "java/lang/NullPointerException",
            "java/lang/ArithmeticException", // This and the next four: FastThrow's.
            "java/lang/ArrayStoreException",
            "java/lang/ClassCastException",
            "java/lang/IndexOutOfBoundsException",
            "java/lang/ArrayIndexOutOfBoundsException",
            "java/util/concurrent/ExecutionException",
            "java/util/concurrent/CompletionException");

    /**
     * Each handler that could take an OutOfMemoryError reports the one it catches (FaultsRt.handled): one the run
     * didn't make was the host JVM's, thrown where its own heap ran out, at an allocation no schedule could bring
     * back, and the run ends there. Only a handler that begins by
     * storing its exception (as javac's do): the exception is unusable until it is in a local.
     *
     * <p>The program's own that could take a NullPointerException, or what one causes, have it say what it would of
     * the code as written ({@link NullText#explain}).
     */
    void hostErrors(MethodNode m) {
        Set<LabelNode> explained = new HashSet<>();
        for (TryCatchBlockNode block : m.tryCatchBlocks) {
            boolean error = block.type == null || VM_ERROR_HANDLERS.contains(block.type);
            if (!error && (ctx.isSurrogate() || !NULL_HANDLERS.contains(block.type) || !explained.add(block.handler))) {
                continue;
            }
            // Past the label's line number and frame, to the handler's first instruction.
            AbstractInsnNode n = block.handler.getNext();
            while (n instanceof LineNumberNode || n instanceof FrameNode) {
                n = n.getNext();
            }
            if (n instanceof VarInsnNode v && v.getOpcode() == Opcodes.ASTORE) {
                InsnList caught = new InsnList();
                caught.add(new VarInsnNode(Opcodes.ALOAD, v.var));
                caught.add(hook(FaultsRt.class, error ? "handled" : "explain", "(Ljava/lang/Throwable;)V"));
                m.instructions.insert(v, caught);
            }
        }
    }
}
