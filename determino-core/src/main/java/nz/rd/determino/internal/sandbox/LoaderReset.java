package nz.rd.determino.internal.sandbox;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.internal.host.HostUnsafe;

/**
 * Sets a loader's classes back to how a new loader's would be, for another run ({@link Program#giveBack}): every
 * static field that isn't final to its default value, by the class's own {@link StaticInits#RESET} method, which
 * the rewriter wrote; and the caches the JDK keeps on an enum's {@code Class} (its constants, by position and by
 * name), which would hold the last run's constants, and its reflection and annotation data ({@link #REDEFINED});
 * and the host's caches keyed by the loader (the JDK's {@code ResourceBundle} cache). A class's static initialiser is
 * the run's to call
 * ({@link ClassInit}), so the next run calls it again at the class's first active use. Its static finals were made
 * plain when it was rewritten, all but the compile-time constants ({@code ConstantValue}) and the few the JDK reads by
 * their modifiers ({@link KeptStatics}), whose values hold nothing of a run. A class whose initialiser the JVM runs
 * can't be initialised again: {@link ClassReuse} doesn't give back a loader in which the JVM ran one that matters.
 *
 * <p>Each class's reset is found once per loader, by name (nothing else of the class is loaded or linked), the first
 * time its loader is given back after the class was defined; each reset after that only calls them. A class the JVM
 * hasn't initialised has its defaults already, and isn't asked (asking would initialise it).
 */
final class LoaderReset {
    /** The offsets of {@code Class.enumConstants} and {@code Class.enumConstantDirectory}, or -1 if not found. */
    private static final long ENUM_CONSTANTS = classField("enumConstants"),
            ENUM_DIRECTORY = classField("enumConstantDirectory");

    /**
     * The offsets of {@code Class.classRedefinedCount} and {@code Class.annotationType}, or -1. A {@code Class} keeps
     * its reflection data, its annotations (whose values may be the last run's enum constants, or its classes'
     * objects) and the root {@code Field}s and {@code Method}s it hands out copies of, each with the count it was
     * made at: a count moved on makes it all again, as a redefinition would. An annotation type's
     * {@code annotationType} (its members' defaults) is kept apart from the count, so it is cleared.
     */
    private static final long REDEFINED = classField("classRedefinedCount"),
            ANNOTATION_TYPE = classField("annotationType");

    /** False only in a test of the check that catches what a reset misses ({@link Program#verifyReuse}). */
    static volatile boolean classCaches = true;

    /** False only in a test of that check: the host's caches keyed by the loader aren't cleared. */
    static volatile boolean hostCaches = true;

    /** How many of the loader's classes ({@link Program.Loader#defined}) have been looked at. */
    private int planned;

    /** The classes with a reset, and their resets. */
    private final List<Class<?>> classes = new ArrayList<>();

    private final List<MethodHandle> resets = new ArrayList<>();

    /** The enum classes among the loader's. */
    private final List<Class<?>> enums = new ArrayList<>();

    /**
     * Makes {@code l} fresh for another run: its own record of the last run cleared, its classes' statics set back.
     * Null if done; else why it can't be (then nothing more of it is used).
     */
    String reset(Program.Loader l) {
        l.machine = null;
        l.copies = null;
        if (!l.definedClasses.isEmpty()) {
            l.accesses = new Memory.Access[0]; // Some name a class of the run's own, which the next run defines again.
        }
        l.definedClasses.clear();
        l.definedNames.clear();
        l.linked.clear();
        l.definitions.clear();
        List<Class<?>> defined = l.defined;
        ClassReuse facts = l.program().classReuse;
        if (REDEFINED < 0 || ANNOTATION_TYPE < 0) {
            return "can't clear what a Class keeps of its last run";
        }
        while (planned < defined.size()) {
            Class<?> c = defined.get(planned++);
            if (c.isEnum()) {
                if (ENUM_CONSTANTS < 0 || ENUM_DIRECTORY < 0) {
                    return "can't clear the enum caches of " + c.getName();
                }
                enums.add(c);
            }
            if (facts.resettable(Program.definedName(c))) {
                try {
                    resets.add(MethodHandles.privateLookupIn(c, MethodHandles.lookup())
                            .findStatic(c, StaticInits.RESET, MethodType.methodType(void.class)));
                    classes.add(c);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    return "can't reset the statics of " + c.getName() + ": " + e;
                }
            }
        }
        for (int i = 0; i < resets.size(); i++) {
            if (!Edges.uninitialised(classes.get(i))) {
                try {
                    resets.get(i).invokeExact();
                } catch (Throwable e) {
                    return "the statics of " + classes.get(i).getName() + " weren't reset: " + e;
                }
            }
        }
        if (hostCaches) {
            // The host's caches keyed by a loader, as far as known: a bundle of the program's, made by the JDK outside.
            java.util.ResourceBundle.clearCache(l);
        }
        for (Class<?> e : enums) {
            HostUnsafe.putReferenceVolatile(e, ENUM_CONSTANTS, null);
            HostUnsafe.putReferenceVolatile(e, ENUM_DIRECTORY, null);
        }
        for (int i = 0; i < defined.size() && classCaches; i++) {
            Class<?> c = defined.get(i);
            HostUnsafe.getAndAddInt(c, REDEFINED, 1);
            if (c.isAnnotation()) {
                HostUnsafe.putReferenceVolatile(c, ANNOTATION_TYPE, null);
            }
        }
        return null;
    }

    /** How many classes a reset calls the reset of: for tests. */
    int statics() {
        return resets.size();
    }

    private static long classField(String name) {
        if (!HostUnsafe.available()) {
            return -1;
        }
        try {
            return HostUnsafe.objectFieldOffset(Class.class.getDeclaredField(name));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return -1;
        }
    }
}
