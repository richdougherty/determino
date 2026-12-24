package nz.rd.determino.internal.sandbox;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;

/**
 * Casts of what a read hook gives, an {@code Object}, to the type of the field or element read. A class can read a field
 * whose type it can't name: one that is package-private in another package. The JVM lets it, as nothing is asked of the
 * type; a cast there would be an {@code IllegalAccessError}. So a public class beside the type makes that cast, one that
 * the run's loader makes up when it is asked for ({@link #classFile}).
 */
final class Casts {
    private Casts() {}

    private static final String BESIDE = "$determino$cast";
    /** Of arrays, those of up to so many dimensions. */
    private static final int MOST_DIMENSIONS = 4;

    /** The cast to {@code type} as {@code ctx}'s class can make it, or null if there is none. */
    static AbstractInsnNode to(RewriteContext ctx, Type type) {
        if (ctx.castable(type)) {
            return new TypeInsnNode(Opcodes.CHECKCAST, type.getInternalName());
        }
        Type of = type.getSort() == Type.ARRAY ? type.getElementType() : type;
        String name = of.getInternalName();
        if (ctx.isDefined() // Its loader may have a class of its own by that name, and the one made up here
                // has the run's.
                || !ClassFacts.isGuest(name)
                || name.startsWith(Program.SURROGATE)
                || type.getSort() == Type.ARRAY && type.getDimensions() > MOST_DIMENSIONS) {
            return null;
        }
        return new MethodInsnNode(Opcodes.INVOKESTATIC, name + BESIDE, "to", descriptor(type), false);
    }

    private static String descriptor(Type type) {
        return "(Ljava/lang/Object;)" + type.getDescriptor();
    }

    /** The class file of {@code internalName}, if that is a class {@link #to} calls; else null. */
    static byte[] classFile(String internalName) {
        if (!internalName.endsWith(BESIDE)) {
            return null;
        }
        String type = "L" + internalName.substring(0, internalName.length() - BESIDE.length()) + ";";
        ClassWriter w = new ClassWriter(0);
        w.visit(
                Opcodes.V17,
                Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SUPER | Opcodes.ACC_SYNTHETIC,
                internalName,
                null,
                "java/lang/Object",
                null);
        for (int dimensions = 0; dimensions <= MOST_DIMENSIONS; dimensions++) {
            Type to = Type.getType("[".repeat(dimensions) + type);
            MethodVisitor m = w.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "to", descriptor(to), null, null);
            m.visitCode();
            m.visitVarInsn(Opcodes.ALOAD, 0);
            m.visitTypeInsn(Opcodes.CHECKCAST, to.getInternalName());
            m.visitInsn(Opcodes.ARETURN);
            m.visitMaxs(1, 1);
            m.visitEnd();
        }
        w.visitEnd();
        return w.toByteArray();
    }
}
