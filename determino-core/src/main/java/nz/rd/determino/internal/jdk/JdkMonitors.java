package nz.rd.determino.internal.jdk;

import java.lang.invoke.MethodHandle;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import nz.rd.determino.internal.host.IoLocks;
import nz.rd.determino.internal.sandbox.ClassView;
import nz.rd.determino.internal.sandbox.Program;

/**
 * The real monitor a guest's call into a real JDK class takes, so the sandbox can take its own monitor on the
 * same object first.
 *
 * <p>The JDK's {@code synchronized} methods take a real monitor, which the sandbox doesn't control. Inside, they can
 * run guest code: a lambda ({@code Properties.computeIfAbsent}, {@code Vector.removeIf}), a key's {@code hashCode}
 * ({@code Collections.synchronizedMap(...).get}), an argument's {@code toString} ({@code StringBuffer.append}). Guest
 * code has scheduling points. If a guest thread gives up the baton there, still holding the real monitor, and the
 * next one calls the same object, the second blocks for real and the first can never run again: the sandbox
 * deadlocks, on every seed.
 *
 * <p>So a guest's call to such a method enters the sandbox's monitor on the object the method locks, and leaves it
 * when the call returns or throws. A second guest thread then waits on the sandbox's monitor, never the real one, which
 * is only ever taken by the thread that holds the sandbox's. Guest {@code synchronized (vector)} already uses the
 * sandbox's monitor (see {@code Hooks.monitorEnter}), so client-side locking agrees. It is also what the real JVM does:
 * the method is synchronized; the sandbox now sees it, with its happens-before edges, instead of a fence.
 *
 * <p>A copy of a JDK class (with java.util inside, {@code Vector}, {@code Hashtable}, the wrappers) takes the run's
 * monitors in its own code ({@code CopyBlocking}), so none of this is needed for it.
 *
 * <p>Which object: the receiver, for its methods that lock it (see {@link #locking}). For {@code Collections.synchronized*} wrappers and their views, every method, on their
 * {@code mutex}; for {@code Vector}'s iterators, every method, on their {@code Vector}. Nothing in the JDK classes this
 * covers calls {@code wait()} while holding the monitor (which would keep the sandbox's held while the real one is
 * released); classes that do ({@code Thread}) or that the sandbox models itself are left out.
 *
 * <p>A guest subclass that overrides such a method takes no monitor by it (unless its own is {@code synchronized}): the
 * JDK's lock is for the JDK's code, also when that is called by {@code super} ({@link Policy#superLock}).
 *
 * <p>Not covered: JDK code calling these methods itself on the guest's behalf ({@code Collections.addAll(vector, x)}), and
 * calls through reflection or method handles. The stall detector names those (see {@code StallDetector}).
 */
public final class JdkMonitors {
    private JdkMonitors() {}

    /**
     * How calls on a JDK class lock: never (most), the receiver for some methods, or a field for every method. {@code
     * overridden}: the methods that the receiver's class, a guest's, has code of its own for.
     */
    public record Policy(Set<String> methods, Set<String> overridden, MethodHandle field) {
        static final Policy NONE = new Policy(Set.of(), Set.of(), null);

        public boolean none() {
            return this == NONE;
        }

        /** The object a call of {@code method} (name + descriptor) locks, or null. */
        public Object lock(Object receiver, String method) {
            if (field != null) {
                try {
                    return field.invoke(receiver);
                } catch (Throwable t) {
                    return receiver;
                }
            }
            return methods.contains(method) && !overridden.contains(method) ? receiver : null;
        }

        /** The object the JDK's own code for {@code method} locks, which a guest's override calls by {@code super}; or null. */
        public Object superLock(Object receiver, String method) {
            return methods.contains(method) ? receiver : null;
        }
    }

    /** Never: modelled by the sandbox itself, or their monitors are waited on. */
    private static final List<String> NEVER = List.of(
            "java.lang.Thread",
            "java.lang.VirtualThread",
            "java.lang.Object",
            "java.lang.ClassLoader",
            "java.lang.ref.",
            "java.util.concurrent.",
            "java.lang.invoke.",
            "java.lang.Process",
            // java.io's streams lock an internal lock, or their monitor when subclassed: the host agent makes both the
            // run's, inside the JDK's code (host.IoLocks). Not their synchronized methods (ioPolicy).
            "java.io.",
            "java.lang.ProcessImpl");

    /** Inner classes that lock another object (by field) in every method. */
    private static final Map<String, String> FIELDS = Map.of(
            "java.util.Vector$Itr", "this$0", "java.util.Vector$ListItr", "this$0", "java.util.Vector$1", "this$0");

    private static final ClassValue<Policy> POLICIES = new ClassValue<>() {
        @Override
        protected Policy computeValue(Class<?> c) {
            // The class whose code a call runs unseen: the JDK's, or a copy not stepped inside (Hashtable, a
            // Collections.synchronized* wrapper), whose own monitors are the run's already (CopyBlocking).
            Class<?> k = c;
            while (!JdkClasses.isJdk(k)) {
                if (Program.view(k) instanceof ClassView t && !t.steppedInside()) {
                    return Policy.NONE;
                }
                k = k.getSuperclass();
            }
            Policy policy = policy(k, Set.of());
            if (k == c || policy.none() || policy.field() != null) {
                return policy;
            }
            Set<String> overridden = declared(c, k);
            return overridden.isEmpty() ? policy : policy(k, overridden);
        }
    };

    /**
     * The methods that the guest's classes from {@code c} up to {@code jdk} have, by the JDK's names for the types. None if a
     * class that they name is missing. Asking loads those classes: only for a class whose JDK superclass locks.
     */
    private static Set<String> declared(Class<?> c, Class<?> jdk) {
        Set<String> methods = new HashSet<>();
        try {
            for (Class<?> k = c; k != jdk; k = k.getSuperclass()) {
                for (java.lang.reflect.Method m : k.getDeclaredMethods()) {
                    StringBuilder method = new StringBuilder(m.getName()).append('(');
                    for (Class<?> p : m.getParameterTypes()) {
                        method.append(p.descriptorString());
                    }
                    method.append(')').append(m.getReturnType().descriptorString());
                    methods.add(method.toString().replace("L" + Program.SURROGATE, "L"));
                }
            }
        } catch (LinkageError e) {
            return Set.of();
        }
        return methods;
    }

    public static Policy of(Class<?> receiverClass) {
        return POLICIES.get(receiverClass);
    }

    /** The policy for a JDK class (its nearest JDK ancestor's, for a guest class, which has {@code overridden} methods). */
    private static Policy policy(Class<?> jdk, Set<String> overridden) {
        String name = jdk.getName();
        for (String n : NEVER) {
            if (name.equals(n) || (n.endsWith(".") && name.startsWith(n))) {
                return name.startsWith("java.io.") ? ioPolicy(jdk, overridden) : Policy.NONE;
            }
        }
        if (name.startsWith("java.util.Collections$Synchronized")) {
            MethodHandle mutex = field(jdk, "mutex");
            return mutex == null ? Policy.NONE : new Policy(Set.of(), Set.of(), mutex);
        }
        String outer = FIELDS.get(name);
        if (outer != null) {
            MethodHandle f = field(jdk, outer);
            return f == null ? Policy.NONE : new Policy(Set.of(), Set.of(), f);
        }
        Set<String> methods = new HashSet<>();
        for (Class<?> k = jdk; k != null; k = k.getSuperclass()) {
            methods.addAll(locking(k, overridden));
        }
        return methods.isEmpty() ? Policy.NONE : new Policy(Set.copyOf(methods), overridden, null);
    }

    /**
     * A class's instance methods that lock {@code this}: synchronized ones, ones with a {@code synchronized (this)}
     * block ({@code Properties.store}), and ones that call one of those in the same class ({@code Vector.removeIf},
     * through the private {@code bulkRemove}), but not by way of an {@code overridden} one. Read from the class file.
     */
    static Set<String> locking(Class<?> k, Set<String> overridden) {
        String internal = k.getName().replace('.', '/');
        org.objectweb.asm.tree.ClassNode cn = new org.objectweb.asm.tree.ClassNode();
        try (java.io.InputStream in = Object.class.getResourceAsStream("/" + internal + ".class")) {
            if (in == null) {
                return Set.of();
            }
            new org.objectweb.asm.ClassReader(in.readAllBytes()).accept(cn, org.objectweb.asm.ClassReader.SKIP_FRAMES);
        } catch (java.io.IOException e) {
            return Set.of();
        }
        Map<String, Set<String>> calls = new java.util.HashMap<>();
        Set<String> locks = new HashSet<>();
        for (org.objectweb.asm.tree.MethodNode m : cn.methods) {
            if ((m.access & org.objectweb.asm.Opcodes.ACC_STATIC) != 0) {
                continue;
            }
            String key = m.name + m.desc;
            Set<String> callees = new HashSet<>();
            boolean blockOnThis = false;
            for (org.objectweb.asm.tree.AbstractInsnNode i : m.instructions) {
                if (i.getOpcode() == org.objectweb.asm.Opcodes.MONITORENTER && onThis(i)) {
                    blockOnThis = true;
                } else if (i instanceof org.objectweb.asm.tree.MethodInsnNode mi
                        && mi.owner.equals(internal)
                        && mi.getOpcode() != org.objectweb.asm.Opcodes.INVOKESTATIC
                        && !(mi.getOpcode() == org.objectweb.asm.Opcodes.INVOKEVIRTUAL
                                && overridden.contains(mi.name + mi.desc))) {
                    callees.add(mi.name + mi.desc);
                }
            }
            if ((m.access & org.objectweb.asm.Opcodes.ACC_SYNCHRONIZED) != 0 || blockOnThis) {
                locks.add(key);
            }
            calls.put(key, callees);
        }
        for (boolean grew = true; grew; ) {
            grew = false;
            for (Map.Entry<String, Set<String>> e : calls.entrySet()) {
                if (!locks.contains(e.getKey()) && e.getValue().stream().anyMatch(locks::contains)) {
                    locks.add(e.getKey());
                    grew = true;
                }
            }
        }
        return locks;
    }

    /**
     * The synchronized methods of a java.io stream the host agent makes the locks of ({@link IoLocks#locks}), which it
     * can't: it rewrites code, and a class it retransforms keeps its methods' modifiers. JDK 25's
     * {@code BufferedInputStream}, {@code BufferedOutputStream} and {@code PushbackInputStream} lock in synchronized
     * methods where JDK 21's took an {@code InternalLock} (which the agent sees), so on 25 a second thread blocked on
     * the real monitor while the first stepped in the program's stream under it, and the run ended LOST_CONTROL. With
     * them, the methods up the superclasses that call one on the same class, as the receiver's class dispatches it
     * ({@code FilterOutputStream.write(byte[])} calls {@code write(byte[], int, int)}). By what the class files have:
     * JDK 21's streams have no such methods, and keep {@link Policy#NONE}. Their monitors are never waited on.
     */
    private static Policy ioPolicy(Class<?> jdk, Set<String> overridden) {
        Set<String> locks = new HashSet<>();
        Map<String, Set<String>> calls = new java.util.HashMap<>();
        for (Class<?> k = jdk; k != null; k = k.getSuperclass()) {
            String internal = k.getName().replace('.', '/');
            org.objectweb.asm.tree.ClassNode cn = classNode(internal);
            if (cn == null) {
                continue;
            }
            for (org.objectweb.asm.tree.MethodNode m : cn.methods) {
                String key = m.name + m.desc;
                if ((m.access & org.objectweb.asm.Opcodes.ACC_STATIC) != 0 || calls.containsKey(key)) {
                    continue; // Static, or overridden below: the receiver's class runs the override.
                }
                Set<String> callees = new HashSet<>();
                for (org.objectweb.asm.tree.AbstractInsnNode i : m.instructions) {
                    if (i instanceof org.objectweb.asm.tree.MethodInsnNode mi
                            && mi.owner.equals(internal)
                            && mi.getOpcode() == org.objectweb.asm.Opcodes.INVOKEVIRTUAL
                            && !overridden.contains(mi.name + mi.desc)) {
                        callees.add(mi.name + mi.desc);
                    }
                }
                calls.put(key, callees);
                if ((m.access & org.objectweb.asm.Opcodes.ACC_SYNCHRONIZED) != 0 && IoLocks.locks(internal)) {
                    locks.add(key);
                }
            }
        }
        if (locks.isEmpty()) {
            return Policy.NONE;
        }
        for (boolean grew = true; grew; ) {
            grew = false;
            for (Map.Entry<String, Set<String>> e : calls.entrySet()) {
                if (!locks.contains(e.getKey()) && e.getValue().stream().anyMatch(locks::contains)) {
                    locks.add(e.getKey());
                    grew = true;
                }
            }
        }
        return new Policy(Set.copyOf(locks), overridden, null);
    }

    private static org.objectweb.asm.tree.ClassNode classNode(String internal) {
        org.objectweb.asm.tree.ClassNode cn = new org.objectweb.asm.tree.ClassNode();
        try (java.io.InputStream in = Object.class.getResourceAsStream("/" + internal + ".class")) {
            if (in == null) {
                return null;
            }
            new org.objectweb.asm.ClassReader(in.readAllBytes()).accept(cn, org.objectweb.asm.ClassReader.SKIP_FRAMES);
        } catch (java.io.IOException e) {
            return null;
        }
        return cn;
    }

    /** Whether a MONITORENTER locks {@code this} ({@code aload_0; dup; astore n; monitorenter}). */
    private static boolean onThis(org.objectweb.asm.tree.AbstractInsnNode monitorEnter) {
        org.objectweb.asm.tree.AbstractInsnNode b = monitorEnter.getPrevious();
        while (b != null
                && (b.getOpcode() < 0
                        || b.getOpcode() == org.objectweb.asm.Opcodes.DUP
                        || b.getOpcode() == org.objectweb.asm.Opcodes.ASTORE)) {
            b = b.getPrevious();
        }
        return b instanceof org.objectweb.asm.tree.VarInsnNode v
                && v.getOpcode() == org.objectweb.asm.Opcodes.ALOAD
                && v.var == 0;
    }

    private static MethodHandle field(Class<?> c, String name) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                java.lang.reflect.Field f = k.getDeclaredField(name);
                return nz.rd.determino.internal.sandbox.Rt.trustedLookup().unreflectGetter(f);
            } catch (NoSuchFieldException e) {
                // look in the superclass
            } catch (IllegalAccessException e) {
                return null;
            }
        }
        return null;
    }
}
