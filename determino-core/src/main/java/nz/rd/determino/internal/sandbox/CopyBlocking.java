package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.Hooks.hook;

import java.util.List;
import java.util.Map;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Where a copy whose code isn't stepped inside waits, the run's (blocking inside an own copy is the run's at every
 * value). The copy's code runs as written, unseen, the
 * call into it being the step ({@link JdkCalls}), except for its monitors ({@code synchronized} methods and blocks,
 * {@code wait} and {@code notify}), its parks ({@code LockSupport}'s and {@code Unsafe}'s), and the current thread and interrupt status those go
 * by:
 *
 * <ul>
 *   <li>A monitor is the run's ({@link Monitors#jdkEnter}), taken with no step unless another thread holds it. A
 *       thread holds one across steps only while the copy runs the program's code under it (the lambda
 *       {@code ConcurrentHashMap.compute} runs under its bin's lock, {@code Hashtable.compute} under the table's), and
 *       another thread that needs it waits in the schedule, as on a JVM: on the copy's own lock, so at its granularity
 *       (a bin's first node, a {@code ReservationNode}), and a deadlock the JDK's code can have is the run's.
 *   <li>A park is the run's ({@link ParkingRt}), a step that waits until an unpark: {@code LinkedBlockingQueue.take} on
 *       an empty queue, through the copy of {@code ReentrantLock}'s condition. Woken through the copy's state, which no
 *       model sees, it then acquires what the JDK's calls that synchronise have published ({@link JdkSync#resumed}), as it
 *       does after any other step ({@link #resumes}).
 *   <li>The current thread is the run's, and so is its interrupt status, asked with no step.
 * </ul>
 */
final class CopyBlocking {
    private CopyBlocking() {}

    private static final String LOCK_SUPPORT = "java/util/concurrent/locks/LockSupport";

    /** {@code insn}, in a copy's method, made the run's if it is one of the above. Says whether it was. */
    static boolean instruction(MethodNode m, AbstractInsnNode insn) {
        if (insn.getOpcode() == Opcodes.MONITORENTER || insn.getOpcode() == Opcodes.MONITOREXIT) {
            String name = insn.getOpcode() == Opcodes.MONITORENTER ? "jdkEnter" : "jdkExit";
            m.instructions.set(insn, hook(MonitorsRt.class, name, "(Ljava/lang/Object;)V"));
            return true;
        }
        if (!(insn instanceof MethodInsnNode call)) {
            return false;
        }
        String sig = call.name + call.desc;
        boolean virtual = call.getOpcode() == Opcodes.INVOKEVIRTUAL;
        MethodInsnNode replacement = null;
        if (virtual && (call.name.equals("wait") || call.name.equals("notify") || call.name.equals("notifyAll"))) {
            // Object's, final: whatever the owner names.
            replacement = switch (sig) {
                case "wait()V", "notify()V", "notifyAll()V" -> hook(
                        MonitorsRt.class,
                        "obj" + Character.toUpperCase(call.name.charAt(0)) + call.name.substring(1),
                        "(Ljava/lang/Object;)V");
                case "wait(J)V" -> hook(MonitorsRt.class, "objWait", "(Ljava/lang/Object;J)V");
                case "wait(JI)V" -> hook(MonitorsRt.class, "objWait", "(Ljava/lang/Object;JI)V");
                default -> null;
            };
        } else if (call.owner.equals("java/lang/Thread")) {
            replacement = switch (sig) {
                case "currentThread()Ljava/lang/Thread;" -> hook(ThreadsRt.class, "currentThread", call.desc);
                case "interrupted()Z" -> hook(ThreadsRt.class, "copyInterrupted", call.desc);
                case "isInterrupted()Z" -> virtual
                        ? hook(ThreadsRt.class, "copyIsInterrupted", "(Ljava/lang/Thread;)Z")
                        : null;
                case "interrupt()V" -> virtual
                        ? hook(ThreadsRt.class, "threadInterruptVirtual", "(Ljava/lang/Thread;)V")
                        : null;
                default -> null;
            };
        } else if (call.getOpcode() == Opcodes.INVOKESTATIC
                && call.owner.equals(LOCK_SUPPORT)
                && Hooks.has(ParkingRt.class, "lockSupport_" + call.name, call.desc)) {
            replacement = hook(ParkingRt.class, "lockSupport_" + call.name, call.desc);
        } else if (virtual && call.owner.equals(AtomicCalls.INTERNAL_UNSAFE) && sig.equals("park(ZJ)V")) {
            // Unsafe's own park, where the JDK's code retries after an Error (JDK 21's AbstractQueuedSynchronizer
            // .reacquire catches any, the run's unwinding too): the run's, so the run's end unwinds it.
            replacement = hook(UnsafeRt.class, "unsafe_park", "(Ljava/lang/Object;ZJ)V");
        } else if (virtual
                && call.owner.equals(AtomicCalls.INTERNAL_UNSAFE)
                && sig.equals("unpark(Ljava/lang/Object;)V")) {
            replacement = hook(UnsafeRt.class, "unsafe_unpark", "(Ljava/lang/Object;Ljava/lang/Object;)V");
        }
        if (replacement == null) {
            return false;
        }
        m.instructions.set(call, replacement);
        return true;
    }

    /** The run's hooks in a copy's code that are a step, by class: every method that begins so. */
    private static final Map<String, List<String>> STEPS = Map.of(
            Type.getInternalName(TimeRt.class), List.of(""),
            Type.getInternalName(ParkingRt.class), List.of("lockSupport_park", "lockSupport_unpark"),
            Type.getInternalName(UnsafeRt.class), List.of("unsafe_park", "unsafe_unpark"),
            Type.getInternalName(MonitorsRt.class), List.of("objWait"),
            Type.getInternalName(ThreadsRt.class), List.of("spin", "yield", "threadStart", "threadJoin", "threadIsAlive"));

    /**
     * Another thread may run at a step the copy's code takes in the middle of a call, a clock's read as much as a park, and
     * change the copy's state, which the code then reads: a timed {@code poll} that finds, once it has worked out its
     * deadline, the element that was put meanwhile. So after each, it acquires as if it were called again.
     */
    static void resumes(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call
                        && STEPS.getOrDefault(call.owner, List.of()).stream().anyMatch(call.name::startsWith)) {
                    m.instructions.insert(call, hook(JdkCallsRt.class, "jdkResumed", "()V"));
                }
            }
        }
    }

    /** A synchronized method of a copy's: no longer one, the run's monitor taken on entry and left on every way out. */
    static void synchronizedMethod(ClassNode cn, MethodNode m) {
        if ((m.access & Opcodes.ACC_SYNCHRONIZED) == 0 || m.instructions.size() == 0) {
            return;
        }
        m.access &= ~Opcodes.ACC_SYNCHRONIZED;
        boolean isStatic = (m.access & Opcodes.ACC_STATIC) != 0;
        Hooks.wrap(cn, m, !isStatic, () -> monitor(cn, isStatic, "jdkEnter"), () -> monitor(cn, isStatic, "jdkExit"));
    }

    private static InsnList monitor(ClassNode cn, boolean isStatic, String hook) {
        InsnList code = new InsnList();
        code.add(isStatic ? new LdcInsnNode(Type.getObjectType(cn.name)) : new VarInsnNode(Opcodes.ALOAD, 0));
        code.add(hook(MonitorsRt.class, hook, "(Ljava/lang/Object;)V"));
        return code;
    }
}
