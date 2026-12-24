package nz.rd.determino.internal.sandbox;

import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import nz.rd.determino.internal.host.HostUnsafe;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Whether a run's loader may be given to another run ({@link Program#giveBack}): the one place that decides. It holds
 * what the rewriter found of each class that bears on it, and asks, when the run is over, what the run did with the
 * loader's classes. Nothing else in the sandbox knows that classes are pooled.
 *
 * <p>A loader is not given back if one of its classes:
 *
 * <ul>
 *   <li>has a call site or dynamic constant that may keep run state once linked ({@link #linkageHazard});
 *   <li>has a static initialiser the JVM runs, and the JVM has run it: a JDK copy's interface's, or a program's
 *       interface's from before Java 8 (one that can't be a method of it), a stand-in's (run as written), a copy's, not stepped inside, that has a static that
 *       isn't final. It won't run again, and what it did stays ({@code StaticInits.statics});
 * </ul>
 *
 * or if one reads a static of an interface's as the JVM does ({@link #jvmReads}); or if the program defined a named class in it from bytes of its own: defined again by the next run, it would clash.
 * Per-loader work is incremental: each class is looked at once, the first time its loader is given back after it was
 * defined.
 */
final class ClassReuse {
    /** Classes (binary names, as defined) with a call site or dynamic constant that may keep run state, and why. */
    private final Map<String, String> hazards = new ConcurrentHashMap<>();

    /** Classes (binary names, as defined) whose static initialiser the JVM runs, which does something. */
    private final Set<String> jvmInitialisers = ConcurrentHashMap.newKeySet();

    /**
     * The rewriter's facts of a class, as it rewrites {@code cn}: whether {@code jvmInitialiser} is left to the JVM,
     * and whether its class file has any call site or dynamic constant ({@code dynamic}: else no hazard to look for).
     */
    void rewritten(ClassNode cn, boolean jvmInitialiser, boolean dynamic) {
        String name = cn.name.replace('/', '.');
        String hazard = dynamic ? linkageHazard(cn) : null;
        if (hazard != null) {
            hazards.put(name, hazard);
        }
        if (jvmInitialiser) {
            jvmInitialisers.add(name);
        }
    }

    /** {@code name} (internal) reads an interface's {@code field} as the JVM does: compiled code may keep its value. */
    void jvmReads(String name, String field) {
        hazards.put(name.replace('/', '.'), "the JVM reads the final static " + field.replace('/', '.'));
    }

    /** Classes (binary names, as defined) with a {@link StaticInits#RESET} method. */
    private final Set<String> resettable = ConcurrentHashMap.newKeySet();

    /** {@code cn} has a {@link StaticInits#RESET} method. */
    void resettable(ClassNode cn) {
        resettable.add(cn.name.replace('/', '.'));
    }

    /** Whether a class (by its binary name, as defined) has a {@link StaticInits#RESET} method. */
    boolean resettable(String name) {
        return resettable.contains(name);
    }

    /** What one loader's check has got to: the classes looked at, and those of them to look at again each time. */
    static final class Seen {
        int looked;
        /** The classes looked at: those the loader made, of the program's class files. */
        final Set<Class<?>> loaded = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        /** How many of all the loader's classes, those others made in it too, have been looked at. */
        int held;

        String hazard;
        final List<Class<?>> jvmInitialised = new ArrayList<>();
    }

    /** Null if {@code l}'s classes may be used by another run, now that its run is over; else why not. */
    String whyNot(Program.Loader l) {
        Seen s = l.seen;
        List<Class<?>> defined = l.defined;
        while (s.looked < defined.size()) {
            Class<?> c = defined.get(s.looked++);
            s.loaded.add(c);
            String name = Program.definedName(c);
            String hazard = hazards.get(name);
            if (hazard != null && s.hazard == null) {
                s.hazard = hazard;
            }
            if (jvmInitialisers.contains(name)) {
                s.jvmInitialised.add(c);
            }
        }
        if (s.hazard != null) {
            return s.hazard;
        }
        for (Class<?> c : s.jvmInitialised) {
            if (!Edges.uninitialised(c)) {
                return "the JVM ran the static initialiser of " + Program.definedName(c);
            }
        }
        return generated(l, s);
    }

    /** {@code ClassLoader.classes}: the classes the JVM has made in a loader, but hidden ones; null if not found. */
    private static final VarHandle CLASSES = classes();

    private static VarHandle classes() {
        try {
            return HostUnsafe.TRUSTED == null
                    ? null
                    : HostUnsafe.TRUSTED.findVarHandle(ClassLoader.class, "classes", ArrayList.class);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    /**
     * Why not, if a class of a name of its own was made in the loader by the program: by a lookup, or by any other way
     * a library finds (the run may not have seen it, nor the class been initialised). A proxy's class may stay: the JDK
     * gives the next run the same one; and so may the seams' ({@link SeamProxy}).
     */
    private static String generated(Program.Loader l, Seen s) {
        if (CLASSES == null) {
            return "can't see which classes a loader holds";
        }
        ArrayList<?> all = (ArrayList<?>) CLASSES.get((ClassLoader) l);
        synchronized (all) {
            for (; s.held < all.size(); s.held++) {
                Class<?> c = (Class<?>) all.get(s.held);
                if (!s.loaded.contains(c)
                        && !java.lang.reflect.Proxy.isProxyClass(c)
                        && !c.getName().startsWith(SeamProxy.class.getName() + "$")) {
                    s.hazard = "the program defined " + c.getName() + " in its own loader";
                    return s.hazard;
                }
            }
        }
        return null;
    }

    /**
     * Bootstraps whose call sites hold nothing of the run that linked them: what they link is the same in every run.
     * The sandbox's own Bridges link a copy's call to the JDK's internals: a constant method handle.
     */
    private static final Set<String> PURE_BOOTSTRAPS = Set.of(
            "java/lang/invoke/LambdaMetafactory",
            "java/lang/invoke/StringConcatFactory",
            "java/lang/runtime/ObjectMethods",
            "nz/rd/determino/internal/jdk/Bridges");

    /**
     * Why a call site or dynamic constant of a class's code, once linked, could hold something of the run that linked
     * it, which a later run on the same class would find there (a bootstrap of the program's own, run once, its steps
     * never taken again; a pattern switch's resolved enum constants, the last run's); else null. A lambda's, a string
     * concatenation's, a record's methods' and a type switch on types hold only code.
     */
    static String linkageHazard(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode insn : m.instructions) {
                if (insn instanceof LdcInsnNode l && l.cst instanceof org.objectweb.asm.ConstantDynamic) {
                    return "a dynamic constant in " + cn.name;
                }
                if (!(insn instanceof InvokeDynamicInsnNode indy)) {
                    continue;
                }
                boolean plain = true;
                for (Object a : indy.bsmArgs) {
                    plain &= a instanceof Type || a instanceof String || a instanceof Integer || a instanceof Handle;
                }
                String owner = indy.bsm.getOwner();
                if (plain
                        && (PURE_BOOTSTRAPS.contains(owner)
                                || owner.equals("java/lang/runtime/SwitchBootstraps")
                                        && indy.bsm.getName().equals("typeSwitch")
                                || owner.equals(Type.getInternalName(LinkageRt.class))
                                        // ObjectMethods', with a step; a switch on types with a copy among them.
                                        && (indy.bsm.getName().startsWith("record")
                                                || indy.bsm.getName().equals("typeSwitch")))) {
                    continue;
                }
                return "a call site linked by " + owner + "." + indy.bsm.getName() + " in " + cn.name;
            }
        }
        return null;
    }
}
