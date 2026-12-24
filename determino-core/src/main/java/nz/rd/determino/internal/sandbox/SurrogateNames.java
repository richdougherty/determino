package nz.rd.determino.internal.sandbox;

import nz.rd.determino.internal.jdk.JdkClasses;
import org.objectweb.asm.commons.Remapper;

/**
 * Renames the JDK classes that run inside the sandbox to their surrogate names ({@link Program#SURROGATE}), wherever a class
 * file names them: in the program's own code and in the surrogates' own. The sandbox's stand-ins (from
 * {@link Program#REPLACEMENT}) take the surrogate name of the JDK class they replace, and the JDK classes whose stand-in
 * every run shares ({@link JdkClasses#isSharedStandIn}) are renamed to it.
 */
final class SurrogateNames extends Remapper {
    private final Program program;

    SurrogateNames(Program program) {
        this.program = program;
    }

    /**
     * Each name's answer, once: the remappers ask for every type named anywhere in every class file, again and again
     * for the same few, and each answer is two or three scope lookups. Fixed for the program (its scopes are).
     */
    private final java.util.concurrent.ConcurrentHashMap<String, String> mapped =
            new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public String map(String internalName) {
        String m = mapped.get(internalName);
        if (m == null) {
            m = mapAnew(internalName);
            mapped.put(internalName, m);
        }
        return m;
    }

    /** Descriptors remapped, once each: the same few come up in every class file, and each remap builds a string. */
    private final java.util.concurrent.ConcurrentHashMap<String, String> descs =
            new java.util.concurrent.ConcurrentHashMap<>();

    private final java.util.concurrent.ConcurrentHashMap<String, String> methodDescs =
            new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public String mapDesc(String descriptor) {
        String m = descs.get(descriptor);
        if (m == null) {
            m = super.mapDesc(descriptor);
            descs.put(descriptor, m);
        }
        return m;
    }

    @Override
    public String mapMethodDesc(String methodDescriptor) {
        String m = methodDescs.get(methodDescriptor);
        if (m == null) {
            m = super.mapMethodDesc(methodDescriptor);
            methodDescs.put(methodDescriptor, m);
        }
        return m;
    }

    private String mapAnew(String internalName) {
        if (internalName.startsWith(Program.REPLACEMENT)) {
            return Program.SURROGATE + internalName.substring(Program.REPLACEMENT.length());
        }
        String standIn = JdkClasses.standIn(internalName);
        if (standIn != null && JdkClasses.isSharedStandIn(standIn)) {
            return standIn.replace('.', '/');
        }
        return program.hasSurrogate(internalName) ? Program.SURROGATE + internalName : internalName;
    }
}
