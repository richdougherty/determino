package nz.rd.determino.interp.vm;

import static org.objectweb.asm.Opcodes.*;

import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * invokedynamic, linked by the machine. The JDK links a lambda or a string concatenation by running its bootstrap
 * method, which spins a hidden class; here the machine writes that class itself, as ordinary bytecode that is then
 * stepped like any other: a lambda is an object with its captured values in fields and one method that calls the
 * body; a concatenation is a method that appends to a StringBuilder. A pattern switch
 * (SwitchBootstraps.typeSwitch, enumSwitch) is linked to the guest's own nz.rd.determino.guest.Switches, stepped: the
 * JDK's bootstrap builds it of method handle combinators the machine doesn't model. Any other bootstrap method is
 * called, as the JVM calls it, and the call site calls the target of the CallSite it returns: see {@link InvokeNatives}.
 */
final class Indy {
    private final Machine vm;
    /** The call sites linked so far, each as its method and place there: the classes made for them are named by their number here. */
    final List<String> linked = new ArrayList<>();

    Indy(Machine vm) {
        this.vm = vm;
    }

    /** Whether a class (its name with slashes or with dots) is one that is made here. */
    static boolean made(String className) {
        return className.contains("$$Linked$") || className.contains("$$Lambda+0x");
    }

    /** {@code at}: the call site, as its method and place there. */
    Klass.Method link(Klass caller, InvokeDynamicInsnNode in, String at) {
        String bsm = in.bsm.getOwner() + "." + in.bsm.getName();
        ClassNode c = new ClassNode();
        c.version = V21;
        c.access = ACC_FINAL | ACC_SYNTHETIC;
        // A lambda's class is hidden, and named as HotSpot names one, a number in the place of an address.
        c.name = caller.name + (bsm.startsWith("java/lang/invoke/LambdaMetafactory.") ? "$$Lambda+0x%016x".formatted(linked.size() + 1) : "$$Linked$" + linked.size());
        linked.add(at);
        c.superName = "java/lang/Object";
        MethodNode site;
        switch (bsm) {
            case "java/lang/invoke/LambdaMetafactory.metafactory", "java/lang/invoke/LambdaMetafactory.altMetafactory" -> site = lambda(c, in);
            case "java/lang/invoke/StringConcatFactory.makeConcatWithConstants" -> site = concat(c, in.desc, (String) in.bsmArgs[0], in.bsmArgs);
            case "java/lang/invoke/StringConcatFactory.makeConcat" -> site = concat(c, in.desc, "\1".repeat(Type.getArgumentTypes(in.desc).length), in.bsmArgs);
            case "java/lang/runtime/ObjectMethods.bootstrap" -> site = record(c, in);
            case "java/lang/runtime/SwitchBootstraps.typeSwitch", "java/lang/runtime/SwitchBootstraps.enumSwitch" -> site = patternSwitch(c, in);
            default -> {
                // Any other bootstrap method is called, as the JVM calls it: see InvokeNatives.
                return vm.invoke.site(caller, in);
            }
        }
        vm.met("invokedynamic " + bsm);
        Klass k = vm.define(c);
        k.init = Klass.Init.DONE;
        return k.methods.get(site.name + site.desc);
    }

    /**
     * A pattern switch's call site: the labels in an array, and the guest's own Switches (stepped) to find the first
     * that matches. The JDK's bootstrap builds the same out of method handle combinators that the machine doesn't model.
     */
    private MethodNode patternSwitch(ClassNode c, InvokeDynamicInsnNode in) {
        MethodNode m = method(c, ACC_STATIC, "select", in.desc);
        m.maxStack += 8;
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new VarInsnNode(ILOAD, 1));
        m.instructions.add(new LdcInsnNode(in.bsmArgs.length));
        m.instructions.add(new TypeInsnNode(ANEWARRAY, "java/lang/Object"));
        for (int i = 0; i < in.bsmArgs.length; i++) {
            Object label = in.bsmArgs[i];
            if (!(label instanceof String || label instanceof Integer || label instanceof Type)) {
                throw vm.unmodelled("a pattern switch's label " + label.getClass().getSimpleName() + " (invokedynamic in " + c.name + ")");
            }
            m.instructions.add(new InsnNode(DUP));
            m.instructions.add(new LdcInsnNode(i));
            m.instructions.add(new LdcInsnNode(label));
            if (label instanceof Integer) {
                m.instructions.add(new MethodInsnNode(INVOKESTATIC, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;"));
            }
            m.instructions.add(new InsnNode(AASTORE));
        }
        boolean enums = in.bsm.getName().equals("enumSwitch");
        m.instructions.add(new MethodInsnNode(INVOKESTATIC, "nz/rd/determino/guest/Switches", in.bsm.getName(),
            "(" + (enums ? "Ljava/lang/Enum;" : "Ljava/lang/Object;") + "I[Ljava/lang/Object;)I"));
        m.instructions.add(new InsnNode(IRETURN));
        return m;
    }

    private static MethodNode method(ClassNode c, int access, String name, String desc) {
        MethodNode m = new MethodNode(access, name, desc, null, null);
        int slots = Type.getArgumentsAndReturnSizes(desc) >> 2;
        m.maxLocals = slots + 2;
        m.maxStack = 2 * slots + 8;
        c.methods.add(m);
        return m;
    }

    private MethodNode concat(ClassNode c, String desc, String recipe, Object[] constants) {
        MethodNode m = method(c, ACC_STATIC, "concat", desc);
        Type[] args = Type.getArgumentTypes(desc);
        String sb = "java/lang/StringBuilder";
        m.instructions.add(new TypeInsnNode(NEW, sb));
        m.instructions.add(new InsnNode(DUP));
        m.instructions.add(new MethodInsnNode(INVOKESPECIAL, sb, "<init>", "()V"));
        int arg = 0;
        int local = 0;
        int constant = 1;
        StringBuilder literal = new StringBuilder();
        for (int i = 0; i <= recipe.length(); i++) {
            char ch = i < recipe.length() ? recipe.charAt(i) : '\1';
            if (ch != '\1' && ch != '\2') {
                literal.append(ch);
                continue;
            }
            if (ch == '\2') {
                literal.append(constants[constant++]);
                continue;
            }
            if (literal.length() > 0) {
                m.instructions.add(new LdcInsnNode(literal.toString()));
                m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, sb, "append", "(Ljava/lang/String;)L" + sb + ";"));
                literal.setLength(0);
            }
            if (i == recipe.length()) {
                break;
            }
            Type ty = args[arg++];
            m.instructions.add(new VarInsnNode(ty.getOpcode(ILOAD), local));
            local += ty.getSize();
            String d = switch (ty.getSort()) {
                case Type.BYTE, Type.SHORT -> "I";
                case Type.OBJECT -> ty.getInternalName().equals("java/lang/String") ? ty.getDescriptor() : "Ljava/lang/Object;";
                case Type.ARRAY -> "Ljava/lang/Object;";
                default -> ty.getDescriptor();
            };
            m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, sb, "append", "(" + d + ")L" + sb + ";"));
        }
        m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, sb, "toString", "()Ljava/lang/String;"));
        m.instructions.add(new InsnNode(ARETURN));
        return m;
    }

    /**
     * A record's equals, hashCode and toString, as bytecode over its fields: each component compared or hashed as its
     * wrapper type would (objects through java.util.Objects), the hash 31 times the hash so far plus the next, the
     * string {@code Name[a=1, b=2]}.
     */
    private MethodNode record(ClassNode c, InvokeDynamicInsnNode in) {
        String owner = ((Type) in.bsmArgs[0]).getInternalName();
        String simple = vm.klass(owner).node.innerClasses.stream().filter(i -> i.name.equals(owner) && i.innerName != null).map(i -> i.innerName).findFirst()
                .orElse(owner.substring(owner.lastIndexOf('/') + 1));
        MethodNode m = method(c, ACC_STATIC, in.name, in.desc);
        InsnList il = m.instructions;
        String sb = "java/lang/StringBuilder";
        LabelNode no = new LabelNode();
        switch (in.name) {
            case "equals" -> {
                il.add(new VarInsnNode(ALOAD, 1));
                il.add(new TypeInsnNode(INSTANCEOF, owner));
                il.add(new JumpInsnNode(IFEQ, no));
            }
            case "hashCode" -> il.add(new InsnNode(ICONST_0));
            default -> {
                il.add(new TypeInsnNode(NEW, sb));
                il.add(new InsnNode(DUP));
                il.add(new MethodInsnNode(INVOKESPECIAL, sb, "<init>", "()V"));
                il.add(new LdcInsnNode(simple + "["));
                il.add(new MethodInsnNode(INVOKEVIRTUAL, sb, "append", "(Ljava/lang/String;)L" + sb + ";"));
            }
        }
        for (int i = 2; i < in.bsmArgs.length; i++) {
            Handle h = (Handle) in.bsmArgs[i];
            Type ty = Type.getType(h.getDesc());
            boolean ref = ty.getSort() == Type.OBJECT || ty.getSort() == Type.ARRAY;
            String d = ref ? "Ljava/lang/Object;" : ty.getDescriptor();
            String box = switch (ty.getSort()) {
                case Type.BOOLEAN -> "java/lang/Boolean";
                case Type.BYTE -> "java/lang/Byte";
                case Type.SHORT -> "java/lang/Short";
                case Type.CHAR -> "java/lang/Character";
                case Type.INT -> "java/lang/Integer";
                case Type.LONG -> "java/lang/Long";
                case Type.FLOAT -> "java/lang/Float";
                case Type.DOUBLE -> "java/lang/Double";
                default -> "java/util/Objects";
            };
            switch (in.name) {
                case "equals" -> {
                    il.add(new VarInsnNode(ALOAD, 0));
                    il.add(new FieldInsnNode(GETFIELD, owner, h.getName(), h.getDesc()));
                    il.add(new VarInsnNode(ALOAD, 1));
                    il.add(new TypeInsnNode(CHECKCAST, owner));
                    il.add(new FieldInsnNode(GETFIELD, owner, h.getName(), h.getDesc()));
                    if (ref) {
                        il.add(new MethodInsnNode(INVOKESTATIC, box, "equals", "(Ljava/lang/Object;Ljava/lang/Object;)Z"));
                        il.add(new JumpInsnNode(IFEQ, no));
                    } else {
                        il.add(new MethodInsnNode(INVOKESTATIC, box, "compare", "(" + d + d + ")I"));
                        il.add(new JumpInsnNode(IFNE, no));
                    }
                }
                case "hashCode" -> {
                    il.add(new IntInsnNode(BIPUSH, 31));
                    il.add(new InsnNode(IMUL));
                    il.add(new VarInsnNode(ALOAD, 0));
                    il.add(new FieldInsnNode(GETFIELD, owner, h.getName(), h.getDesc()));
                    il.add(new MethodInsnNode(INVOKESTATIC, box, "hashCode", "(" + d + ")I"));
                    il.add(new InsnNode(IADD));
                }
                default -> {
                    il.add(new LdcInsnNode((i > 2 ? ", " : "") + h.getName() + "="));
                    il.add(new MethodInsnNode(INVOKEVIRTUAL, sb, "append", "(Ljava/lang/String;)L" + sb + ";"));
                    il.add(new VarInsnNode(ALOAD, 0));
                    il.add(new FieldInsnNode(GETFIELD, owner, h.getName(), h.getDesc()));
                    String a = ty.getSort() == Type.BYTE || ty.getSort() == Type.SHORT ? "I" : d;
                    il.add(new MethodInsnNode(INVOKEVIRTUAL, sb, "append", "(" + a + ")L" + sb + ";"));
                }
            }
        }
        switch (in.name) {
            case "equals" -> {
                il.add(new InsnNode(ICONST_1));
                il.add(new InsnNode(IRETURN));
                il.add(no);
                il.add(new InsnNode(ICONST_0));
                il.add(new InsnNode(IRETURN));
            }
            case "hashCode" -> il.add(new InsnNode(IRETURN));
            default -> {
                il.add(new LdcInsnNode("]"));
                il.add(new MethodInsnNode(INVOKEVIRTUAL, sb, "append", "(Ljava/lang/String;)L" + sb + ";"));
                il.add(new MethodInsnNode(INVOKEVIRTUAL, sb, "toString", "()Ljava/lang/String;"));
                il.add(new InsnNode(ARETURN));
            }
        }
        return m;
    }

    private MethodNode lambda(ClassNode c, InvokeDynamicInsnNode in) {
        Type[] captured = Type.getArgumentTypes(in.desc);
        Type iface = Type.getReturnType(in.desc);
        c.interfaces = new ArrayList<>(List.of(iface.getInternalName()));
        Type sam = (Type) in.bsmArgs[0];
        Handle impl = (Handle) in.bsmArgs[1];
        Type instantiated = (Type) in.bsmArgs[2];
        List<Type> bridges = new ArrayList<>();
        boolean serializable = false;
        if (in.bsm.getName().equals("altMetafactory")) {
            int flags = (Integer) in.bsmArgs[3];
            int i = 4;
            if ((flags & 1) != 0) {
                c.interfaces.add("java/io/Serializable");
                serializable = true;
            }
            if ((flags & 2) != 0) {
                int n = (Integer) in.bsmArgs[i++];
                for (int k = 0; k < n; k++) {
                    c.interfaces.add(((Type) in.bsmArgs[i++]).getInternalName());
                }
            }
            if ((flags & 4) != 0) {
                int n = (Integer) in.bsmArgs[i++];
                for (int k = 0; k < n; k++) {
                    bridges.add((Type) in.bsmArgs[i++]);
                }
            }
        }
        for (int i = 0; i < captured.length; i++) {
            c.fields.add(new FieldNode(ACC_PRIVATE | ACC_FINAL, "c" + i, captured[i].getDescriptor(), null, null));
        }
        if (serializable) {
            writeReplace(c, in, iface, sam, impl, instantiated, captured);
        }
        MethodNode make = method(c, ACC_STATIC, "make", in.desc);
        make.instructions.add(new TypeInsnNode(NEW, c.name));
        int local = 0;
        for (int i = 0; i < captured.length; i++) {
            make.instructions.add(new InsnNode(DUP));
            make.instructions.add(new VarInsnNode(captured[i].getOpcode(ILOAD), local));
            local += captured[i].getSize();
            make.instructions.add(new FieldInsnNode(PUTFIELD, c.name, "c" + i, captured[i].getDescriptor()));
        }
        make.instructions.add(new InsnNode(ARETURN));
        body(c, in.name, sam, instantiated, impl, captured);
        for (Type b : bridges) {
            if (!b.getDescriptor().equals(sam.getDescriptor())) {
                body(c, in.name, b, instantiated, impl, captured);
            }
        }
        return make;
    }

    /** What a stream writes in the place of a serializable lambda: a SerializedLambda, by which the class that made it makes it again. */
    private void writeReplace(ClassNode c, InvokeDynamicInsnNode in, Type iface, Type sam, Handle impl, Type instantiated, Type[] captured) {
        String serialized = "java/lang/invoke/SerializedLambda";
        MethodNode m = method(c, ACC_PRIVATE | ACC_FINAL, "writeReplace", "()Ljava/lang/Object;");
        m.instructions.add(new TypeInsnNode(NEW, serialized));
        m.instructions.add(new InsnNode(DUP));
        Object[] facts = {Type.getObjectType(c.name.substring(0, c.name.indexOf("$$Lambda"))), iface.getInternalName(), in.name, sam.getDescriptor(),
            impl.getTag(), impl.getOwner(), impl.getName(), impl.getDesc(), instantiated.getDescriptor(), captured.length};
        for (Object fact : facts) {
            m.instructions.add(new LdcInsnNode(fact));
        }
        m.instructions.add(new TypeInsnNode(ANEWARRAY, "java/lang/Object"));
        for (int i = 0; i < captured.length; i++) {
            m.instructions.add(new InsnNode(DUP));
            m.instructions.add(new LdcInsnNode(i));
            m.instructions.add(new VarInsnNode(ALOAD, 0));
            m.instructions.add(new FieldInsnNode(GETFIELD, c.name, "c" + i, captured[i].getDescriptor()));
            adapt(m, captured[i], captured[i], Type.getObjectType("java/lang/Object"));
            m.instructions.add(new InsnNode(AASTORE));
        }
        m.instructions.add(new MethodInsnNode(INVOKESPECIAL, serialized, "<init>", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;"
                + "ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)V", false));
        m.instructions.add(new InsnNode(ARETURN));
        m.maxStack = 16; // the two objects, nine facts, and an array with a value being put in it
    }

    /** The interface's method: the captured values, then the arguments made into what the body takes; the call; the result made into what the interface returns. */
    private void body(ClassNode c, String name, Type sam, Type instantiated, Handle impl, Type[] captured) {
        MethodNode m = method(c, ACC_PUBLIC, name, sam.getDescriptor());
        boolean isNew = impl.getTag() == H_NEWINVOKESPECIAL;
        boolean hasReceiver = impl.getTag() != H_INVOKESTATIC && !isNew;
        List<Type> params = new ArrayList<>();
        if (hasReceiver) {
            params.add(Type.getObjectType(impl.getOwner()));
        }
        params.addAll(List.of(Type.getArgumentTypes(impl.getDesc())));
        if (isNew) {
            m.instructions.add(new TypeInsnNode(NEW, impl.getOwner()));
            m.instructions.add(new InsnNode(DUP));
        }
        for (int i = 0; i < captured.length; i++) {
            m.instructions.add(new VarInsnNode(ALOAD, 0));
            m.instructions.add(new FieldInsnNode(GETFIELD, c.name, "c" + i, captured[i].getDescriptor()));
            adapt(m, captured[i], captured[i], params.get(i));
        }
        Type[] samArgs = sam.getArgumentTypes();
        Type[] instArgs = instantiated.getArgumentTypes();
        int local = 1;
        for (int i = 0; i < samArgs.length; i++) {
            m.instructions.add(new VarInsnNode(samArgs[i].getOpcode(ILOAD), local));
            local += samArgs[i].getSize();
            adapt(m, samArgs[i], instArgs[i], params.get(captured.length + i));
        }
        int op = switch (impl.getTag()) {
            case H_INVOKESTATIC -> INVOKESTATIC;
            case H_INVOKEVIRTUAL -> INVOKEVIRTUAL;
            case H_INVOKEINTERFACE -> INVOKEINTERFACE;
            case H_INVOKESPECIAL, H_NEWINVOKESPECIAL -> INVOKESPECIAL;
            default -> throw vm.unmodelled("a lambda over a method handle of kind " + impl.getTag());
        };
        m.instructions.add(new MethodInsnNode(op, impl.getOwner(), impl.getName(), impl.getDesc(), impl.isInterface()));
        Type result = isNew ? Type.getObjectType(impl.getOwner()) : Type.getReturnType(impl.getDesc());
        Type wanted = sam.getReturnType();
        if (wanted.getSort() == Type.VOID) {
            if (result.getSort() != Type.VOID) {
                m.instructions.add(new InsnNode(result.getSize() == 2 ? POP2 : POP));
            }
            m.instructions.add(new InsnNode(RETURN));
        } else {
            adapt(m, result, result, wanted);
            m.instructions.add(new InsnNode(wanted.getOpcode(IRETURN)));
        }
    }

    private static boolean isPrimitive(Type t) {
        return t.getSort() != Type.OBJECT && t.getSort() != Type.ARRAY;
    }

    static String box(Type primitive) {
        return switch (primitive.getSort()) {
            case Type.BOOLEAN -> "java/lang/Boolean";
            case Type.BYTE -> "java/lang/Byte";
            case Type.CHAR -> "java/lang/Character";
            case Type.SHORT -> "java/lang/Short";
            case Type.INT -> "java/lang/Integer";
            case Type.LONG -> "java/lang/Long";
            case Type.FLOAT -> "java/lang/Float";
            default -> "java/lang/Double";
        };
    }

    static Type unboxed(Type box) {
        return switch (box.getInternalName()) {
            case "java/lang/Boolean" -> Type.BOOLEAN_TYPE;
            case "java/lang/Byte" -> Type.BYTE_TYPE;
            case "java/lang/Character" -> Type.CHAR_TYPE;
            case "java/lang/Short" -> Type.SHORT_TYPE;
            case "java/lang/Integer" -> Type.INT_TYPE;
            case "java/lang/Long" -> Type.LONG_TYPE;
            case "java/lang/Float" -> Type.FLOAT_TYPE;
            case "java/lang/Double" -> Type.DOUBLE_TYPE;
            default -> null;
        };
    }

    /** The value on the stack has type {@code from} (known more exactly as {@code exact}); make it a {@code to}. */
    static void adapt(MethodNode m, Type from, Type exact, Type to) {
        if (isPrimitive(from) && isPrimitive(to)) {
            widen(m, from, to);
        } else if (isPrimitive(from)) {
            String b = box(from);
            m.instructions.add(new MethodInsnNode(INVOKESTATIC, b, "valueOf", "(" + from.getDescriptor() + ")L" + b + ";"));
        } else if (isPrimitive(to)) {
            Type p = exact.getSort() == Type.OBJECT && unboxed(exact) != null ? unboxed(exact) : to;
            String b = box(p);
            m.instructions.add(new TypeInsnNode(CHECKCAST, b));
            m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, b, p.getClassName() + "Value", "()" + p.getDescriptor()));
            widen(m, p, to);
        } else if (!to.getInternalName().equals("java/lang/Object") && !to.equals(from)) {
            m.instructions.add(new TypeInsnNode(CHECKCAST, to.getInternalName()));
        }
    }

    private static void widen(MethodNode m, Type from, Type to) {
        int f = Math.max(from.getSort(), Type.INT);
        int t = Math.max(to.getSort(), Type.INT);
        if (from.getSort() == Type.BOOLEAN || f == t) {
            return;
        }
        int op = switch (f * 10 + t) {
            case Type.INT * 10 + Type.LONG -> I2L;
            case Type.INT * 10 + Type.FLOAT -> I2F;
            case Type.INT * 10 + Type.DOUBLE -> I2D;
            case Type.LONG * 10 + Type.FLOAT -> L2F;
            case Type.LONG * 10 + Type.DOUBLE -> L2D;
            case Type.FLOAT * 10 + Type.DOUBLE -> F2D;
            default -> NOP;
        };
        m.instructions.add(new InsnNode(op));
    }
}
