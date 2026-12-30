import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import jdk.internal.org.objectweb.asm.ClassReader;
import jdk.internal.org.objectweb.asm.ClassVisitor;
import jdk.internal.org.objectweb.asm.ClassWriter;
import jdk.internal.org.objectweb.asm.MethodVisitor;
import jdk.internal.org.objectweb.asm.Opcodes;
import jdk.internal.org.objectweb.asm.Type;

/**
 * An agent that gives each native method of two classes another name, and calls it from a method of the old name. It is
 * started by -javaagent, or by the program's own jar.
 */
public class Wraps implements ClassFileTransformer {
    static final String PREFIX = "wrapped_";
    static Instrumentation its;

    public static void premain(String options, Instrumentation i) { starts("premain", options, i); }
    public static void agentmain(String options, Instrumentation i) { starts("agentmain", options, i); }

    static void starts(String how, String options, Instrumentation i) {
        its = i;
        Class<?> boot = null;
        try {
            boot = Class.forName("beside.Boot");
        } catch (ClassNotFoundException e) { }
        System.out.println(how + " \"" + options + "\" " + (boot == null ? "no Boot" : boot + " of " + boot.getClassLoader()));
        Wraps one = new Wraps(), other = new Wraps();
        i.addTransformer(one);
        if (i.isNativeMethodPrefixSupported()) {
            // The first is of a transformer that changes nothing: its prefix counts as well, if it is there.
            i.addTransformer(new ClassFileTransformer() { }, true);
            i.setNativeMethodPrefix(one, PREFIX);
        }
        try {
            i.setNativeMethodPrefix(other, "x");
        } catch (IllegalArgumentException | UnsupportedOperationException e) {
            System.out.println(e.getClass().getName());
        }
    }

    public byte[] transform(ClassLoader l, String name, Class<?> c, ProtectionDomain d, byte[] bytes) {
        if (!name.equals("java/util/zip/Adler32") && !name.equals("Wrapped$Own")) return null;
        ClassWriter out = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM8, out) {
            public MethodVisitor visitMethod(int access, String m, String type, String signature, String[] throwing) {
                if ((access & Opcodes.ACC_NATIVE) == 0) return super.visitMethod(access, m, type, signature, throwing);
                MethodVisitor v = super.visitMethod(access & ~Opcodes.ACC_NATIVE, m, type, null, throwing);
                v.visitCode();
                v.visitFieldInsn(Opcodes.GETSTATIC, "java/lang/System", "out", "Ljava/io/PrintStream;");
                v.visitLdcInsn("calls " + m);
                v.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/io/PrintStream", "println", "(Ljava/lang/String;)V", false);
                int at = 0;
                for (Type t : Type.getArgumentTypes(type)) {
                    v.visitVarInsn(t.getOpcode(Opcodes.ILOAD), at);
                    at += t.getSize();
                }
                v.visitMethodInsn(Opcodes.INVOKESTATIC, name, PREFIX + m, type, false);
                v.visitInsn(Type.getReturnType(type).getOpcode(Opcodes.IRETURN));
                v.visitMaxs(0, 0);
                v.visitEnd();
                return super.visitMethod(access, PREFIX + m, type, signature, throwing);
            }
        }, 0);
        return out.toByteArray();
    }
}
