package nz.rd.determino.interp.vm;

import java.util.List;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/** The conversions between the type a handle is called with and its own: the rules of MethodHandle.asType. */
final class Conversions {
    /** The primitive types in the order they widen in; char goes to int and on, boolean nowhere. */
    private static final String WIDER = "BSIJFD";
    private static final String GUEST = "nz/rd/determino/guest/Unboxing";

    private Conversions() {}

    /** Whether a handle of type {@code own} can be called with the type {@code called}. */
    static boolean allowed(Machine vm, String called, String own) {
        Type[] from = Type.getArgumentTypes(called);
        Type[] to = Type.getArgumentTypes(own);
        if (from.length != to.length) {
            return false;
        }
        for (int i = 0; i < from.length; i++) {
            if (!allowed(vm, from[i], to[i])) {
                return false;
            }
        }
        return allowed(vm, Type.getReturnType(own), Type.getReturnType(called));
    }

    private static boolean allowed(Machine vm, Type from, Type to) {
        if (from.getSort() == Type.VOID || to.getSort() == Type.VOID || !primitive(from) && !primitive(to)) {
            return true;
        }
        if (primitive(from) && primitive(to)) {
            return widens(from, to);
        }
        if (primitive(from)) {
            return over(vm, to, from);
        }
        Type inside = Indy.unboxed(from);
        if (inside != null) {
            return widens(inside, to);
        }
        return over(vm, from, to); // an Object, a Number...: seen at the call
    }

    /** Whether a box of {@code primitive} is a {@code reference}. */
    private static boolean over(Machine vm, Type reference, Type primitive) {
        return vm.klass(Indy.box(primitive)).isSubclassOf(vm.klass(reference.getInternalName()));
    }

    private static boolean widens(Type from, Type to) {
        char f = from.getDescriptor().charAt(0);
        char t = to.getDescriptor().charAt(0);
        return f == t || t != 'C' && f != 'Z' && t != 'Z' && WIDER.indexOf(f == 'C' ? 'S' : f) < WIDER.indexOf(t);
    }

    private static boolean primitive(Type t) {
        return t.getSort() < Type.ARRAY;
    }

    /** Whether the two types differ in nothing but which references they have, or in a result that is dropped: the values stay what they are. */
    static boolean sameValues(String called, String own) {
        Type[] from = Type.getArgumentTypes(called);
        Type[] to = Type.getArgumentTypes(own);
        if (from.length != to.length) {
            return false;
        }
        for (int i = 0; i < from.length; i++) {
            if (!sameValue(from[i], to[i])) {
                return false;
            }
        }
        Type r = Type.getReturnType(called);
        return r.getSort() == Type.VOID || sameValue(Type.getReturnType(own), r);
    }

    private static boolean sameValue(Type from, Type to) {
        return from.equals(to) || !primitive(from) && !primitive(to);
    }

    /** Code that turns the value on the stack from one type into the other. */
    static void convert(Machine vm, MethodNode m, Type from, Type to) {
        if (primitive(from)) {
            Indy.adapt(m, from, from, to);
        } else if (primitive(to)) {
            m.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, GUEST, "to" + Character.toUpperCase(to.getClassName().charAt(0)) + to.getClassName().substring(1),
                    "(Ljava/lang/Object;)" + to.getDescriptor()));
        } else if (!vm.klass(from.getInternalName()).isSubclassOf(vm.klass(to.getInternalName()))) {
            m.instructions.add(new LdcInsnNode(to));
            m.instructions.add(new InsnNode(Opcodes.SWAP));
            m.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Class", "cast", "(Ljava/lang/Object;)Ljava/lang/Object;"));
        }
    }

    /** A type in MethodType's words: {@code (String,int)void}. */
    static String words(String desc) {
        List<String> ps = java.util.Arrays.stream(Type.getArgumentTypes(desc)).map(Conversions::simple).toList();
        return "(" + String.join(",", ps) + ")" + simple(Type.getReturnType(desc));
    }

    private static String simple(Type t) {
        String name = t.getClassName();
        return name.substring(Math.max(name.lastIndexOf('.'), name.lastIndexOf('$')) + 1).replaceFirst("^[0-9]+", ""); // a local class's number
    }
}
