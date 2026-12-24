package nz.rd.determino.internal.sandbox;

import static nz.rd.determino.internal.sandbox.ClassFacts.isGuest;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.internal.host.HostUnsafe;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;

/**
 * The class being rewritten, and what every part of the rewriter shares while it is: the program, its site table,
 * what is known of other classes, and the helper methods the parts add to the class. There is one per
 * {@link Program}, set for each class by {@link #begin}; the parts read it and add helpers, nothing else.
 */
final class RewriteContext {
    final Program program;
    final Sites sites;
    final ClassFacts facts;

    /** The class being rewritten, by internal name. */
    private String className;

    /** Whether the class being rewritten is a surrogate (a copy of a JDK class), not the program's own. */
    private boolean isSurrogate;

    /**
     * Whether it is {@code java.util.logging}'s copy: its files, properties, clock and threads are the process's, as
     * the program's are.
     */
    private boolean isLogging;

    /**
     * Whether the class being rewritten meets the world as the program does: the program's own, or a surrogate that is a
     * client of the JDK's (java.net.http, {@link Program#asProgram}). Its clocks, properties, names, files and sockets
     * are the run's, and an executor or future of the JDK's it reaches while left outside ends the run by name.
     */
    private boolean asProgram;

    /**
     * Whether the class being rewritten is one of the program's whose code isn't stepped inside ({@code steps=AT_CALLS}):
     * a call into it is the step, as into a JDK copy not stepped inside.
     */
    private boolean atCalls;

    /** Whether the class being rewritten is an interface. */
    private boolean isInterface;

    /**
     * Whether the class being rewritten is one of the program's whose initialisation the run does
     * ({@link SiteRewriter#INIT_BODY}).
     */
    private boolean initModelled;

    /** Whether the class being rewritten leaves its array accesses to the JVM ({@link Program#unsteppedArrays}). */
    private boolean unsteppedArrays;

    /** Methods added to the class being rewritten (a call site that needs more than one call gets one of its own). */
    private final List<MethodNode> helpers = new ArrayList<>();

    /**
     * While a class defined at run time is rewritten: the name its own fields' sites give it, which only it knows
     * itself by ({@code Program.Loader.owner}); no loader finds it by its own.
     */
    private String definedAs;

    RewriteContext(Program program, Sites sites, ClassFacts facts) {
        this.program = program;
        this.sites = sites;
        this.facts = facts;
    }

    /** Starts on {@code cn}: what it is, and no helpers yet. */
    void begin(ClassNode cn) {
        helpers.clear();
        className = cn.name;
        unsteppedArrays = program.view(cn.name).unsteppedArrays();
        isSurrogate = cn.name.startsWith(Program.SURROGATE);
        isLogging = isSurrogate && Program.isLogging(cn.name.substring(Program.SURROGATE.length()));
        asProgram = !isSurrogate || Program.asProgram(cn.name);
        atCalls = !isSurrogate && !program.view(cn.name).steppedInside();
        isInterface = (cn.access & Opcodes.ACC_INTERFACE) != 0;
        // A JDK copy's too (run unstepped, as the JVM ran it: ClassInit), so that a class can be initialised again on a
        // reused loader (Program#reuseClasses) and every run initialises it the same way, reused or not. A program's
        // interface's too, though its fields stay final (InterfacesRt); not a JDK copy's interface's.
        initModelled = cn.methods.stream()
                .anyMatch(m -> m.name.equals("<clinit>")
                        && m.instructions.size() > 0
                        && (!isInterface || !isSurrogate && HostUnsafe.available() && mayHaveStaticMethods(cn, m)));
    }

    /**
     * Whether an interface may have static methods, which its initialiser becomes: from Java 8's class files on. An
     * older one is made a Java 8 one, if its initialiser goes straight on: else the verifier would want the stack maps
     * that a class file so old may lack.
     */
    private static boolean mayHaveStaticMethods(ClassNode cn, MethodNode clinit) {
        if ((cn.version & 0xffff) >= Opcodes.V1_8) {
            return true;
        }
        if (!clinit.tryCatchBlocks.isEmpty()) {
            return false;
        }
        for (AbstractInsnNode insn : clinit.instructions) {
            if (insn instanceof JumpInsnNode
                    || insn instanceof TableSwitchInsnNode
                    || insn instanceof LookupSwitchInsnNode) {
                return false;
            }
        }
        cn.version = Opcodes.V1_8;
        return true;
    }

    /** Names the class being rewritten, defined at run time, as its fields' sites give it; null when it is done. */
    void defineAs(String name) {
        definedAs = name;
    }

    String className() {
        return className;
    }

    boolean isSurrogate() {
        return isSurrogate;
    }

    boolean isLogging() {
        return isLogging;
    }

    boolean asProgram() {
        return asProgram;
    }

    boolean isInterface() {
        return isInterface;
    }

    boolean atCalls() {
        return atCalls;
    }

    boolean initModelled() {
        return initModelled;
    }

    boolean unsteppedArrays() {
        return unsteppedArrays;
    }

    /** The helper methods added to the class so far: a part adds its own, once per name and descriptor. */
    List<MethodNode> helpers() {
        return helpers;
    }

    /** The binary name a field's sites give its declaring class: {@link #definedAs} for a defined class's own. */
    String ownerName(String internalName) {
        return definedAs != null && internalName.equals(className) ? definedAs : internalName.replace('/', '.');
    }

    /** Whether the class is one the program defines from bytes, in any of its class loaders, and not one the run loads. */
    boolean isDefined() {
        return definedAs != null;
    }

    /** Whether the class being rewritten may cast to a type: for one of the program's own, public or in its own package. */
    boolean castable(Type type) {
        Type t = type.getSort() == Type.ARRAY ? type.getElementType() : type;
        if (t.getSort() != Type.OBJECT) {
            return true;
        }
        String name = t.getInternalName();
        if (!isGuest(name) && !name.startsWith(Program.SURROGATE)) {
            return facts.typeAccessible(name);
        }
        Integer access = facts.classAccess(name);
        return access == null
                || (access & Opcodes.ACC_PUBLIC) != 0
                || ClassFacts.packageOf(name).equals(ClassFacts.packageOf(className));
    }
}
