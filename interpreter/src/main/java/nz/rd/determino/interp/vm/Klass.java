package nz.rd.determino.interp.vm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import nz.rd.determino.interp.cpu.Loc;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;

/** A class as one run has it: linked to its supers, with its fields laid out, its statics and how far its initialization is. */
public final class Klass implements Loc.Holder {
    public static final class Field {
        public final Klass owner;
        public final String name;
        public final String desc;
        public final int access;
        public int slot;

        Field(Klass owner, FieldNode n) {
            this.owner = owner;
            this.name = n.name;
            this.desc = n.desc;
            this.access = n.access;
        }

        public boolean isStatic() {
            return (access & Opcodes.ACC_STATIC) != 0;
        }

        public boolean isVolatile() {
            return (access & Opcodes.ACC_VOLATILE) != 0;
        }

        public boolean isFinal() {
            return (access & Opcodes.ACC_FINAL) != 0;
        }

        public Loc.Holder holder(Obj instance) {
            return isStatic() ? owner : instance;
        }

        @Override
        public String toString() {
            return owner.name + "." + name;
        }
    }

    public static final class Method {
        public final Klass owner;
        public final MethodNode node;
        public final String name;
        public final String desc;
        public final Type[] args;
        public final Type ret;
        /** Values taken from the stack by a call, the receiver included. */
        public final int argCount;
        final AbstractInsnNode[] code;
        final int[] tryStart;
        final int[] tryEnd;
        final int[] tryHandler;
        final String[] tryType;
        /** What the machine resolved at each instruction. */
        final Object[] resolved;
        /** A model that runs in place of the method's code, or of its missing native code. */
        Natives.Model model;
        boolean modelLooked;
        /** A signature-polymorphic method (VarHandle's, MethodHandle's): the call's own descriptor, and no selection by class. */
        boolean polymorphic;

        Method(Klass owner, MethodNode n) {
            this.owner = owner;
            this.node = n;
            this.name = n.name;
            this.desc = n.desc;
            this.args = Type.getArgumentTypes(n.desc);
            this.ret = Type.getReturnType(n.desc);
            this.argCount = args.length + (isStatic() ? 0 : 1);
            this.code = n.instructions.toArray();
            this.resolved = new Object[code.length];
            int k = n.tryCatchBlocks.size();
            tryStart = new int[k];
            tryEnd = new int[k];
            tryHandler = new int[k];
            tryType = new String[k];
            for (int i = 0; i < k; i++) {
                TryCatchBlockNode b = n.tryCatchBlocks.get(i);
                tryStart[i] = n.instructions.indexOf(b.start);
                tryEnd[i] = n.instructions.indexOf(b.end);
                tryHandler[i] = n.instructions.indexOf(b.handler);
                tryType[i] = b.type;
            }
        }

        public boolean isStatic() {
            return (node.access & Opcodes.ACC_STATIC) != 0;
        }

        public boolean isNative() {
            return (node.access & Opcodes.ACC_NATIVE) != 0;
        }

        public boolean isAbstract() {
            return (node.access & Opcodes.ACC_ABSTRACT) != 0;
        }

        public boolean isSynchronized() {
            return (node.access & Opcodes.ACC_SYNCHRONIZED) != 0;
        }

        public String key() {
            return owner.name + "." + name + desc;
        }

        @Override
        public String toString() {
            return key();
        }
    }

    enum Init { NOT, RUNNING, DONE, FAILED }

    public final String name;
    public final ClassNode node;
    public final Klass superKlass;
    public final List<Klass> interfaces = new ArrayList<>();
    /** For an array class: its elements' class. For a primitive's class the name is the keyword. */
    public final Klass component;
    public final boolean primitive;
    final Map<String, Field> fields = new LinkedHashMap<>();
    final Map<String, Method> methods = new LinkedHashMap<>();
    private final Map<String, Method> virtuals = new HashMap<>();
    /** Every instance field, the supers' first: slot by slot. */
    final List<Field> instanceFields = new ArrayList<>();
    Object[] fieldDefaults;
    Object[] statics;
    boolean hasFinalInstanceFields;
    Init init = Init.NOT;
    GuestThread initThread;
    /** If its initializer failed: what later uses of the class are told, and by what it failed; or null, and the cause that a use has made of these. */
    String failure;
    Obj failedWith;
    /** If it was initialized while other threads ran: the memory's stamp of what its initializer had done by the end. */
    long initStamp;
    /** What the initializing thread came after when it finished, for the search's ordering of accesses. */
    int[] initClock;
    Obj mirror;
    /** The file of a class that the program defined while it ran (ClassLoader.defineClass); null for the others. */
    nz.rd.determino.interp.classes.ClassFile file;
    /** Stable over runs: for naming places. */
    public final long id;
    /** Initialized before the first thread started, for the search, and not yet used by the program: see {@link EarlyWatch}. */
    boolean earlyUnused;
    /** Its initialization began inside such an early one. */
    boolean initInEarly;

    Klass(String name, ClassNode node, Klass superKlass, Klass component, boolean primitive, long id) {
        this.name = name;
        this.node = node;
        this.superKlass = superKlass;
        this.component = component;
        this.primitive = primitive;
        this.id = id;
        if (superKlass != null) {
            instanceFields.addAll(superKlass.instanceFields);
            hasFinalInstanceFields = superKlass.hasFinalInstanceFields;
        }
        List<Object> staticDefaults = new ArrayList<>();
        if (node != null) {
            for (FieldNode f : node.fields) {
                Field field = new Field(this, f);
                fields.put(f.name, field);
                if (field.isStatic()) {
                    field.slot = staticDefaults.size();
                    staticDefaults.add(zero(f.desc));
                } else {
                    field.slot = instanceFields.size();
                    instanceFields.add(field);
                    hasFinalInstanceFields |= field.isFinal();
                }
            }
            for (MethodNode m : node.methods) {
                methods.put(m.name + m.desc, new Method(this, m));
            }
        }
        statics = staticDefaults.toArray();
        fieldDefaults = new Object[instanceFields.size()];
        for (int i = 0; i < fieldDefaults.length; i++) {
            fieldDefaults[i] = zero(instanceFields.get(i).desc);
        }
        if (component != null || primitive) {
            init = Init.DONE;
        }
    }

    public java.util.Collection<Field> declaredFields() {
        return fields.values();
    }

    public Field instanceField(int slot) {
        return instanceFields.get(slot);
    }

    static Object zero(String desc) {
        return switch (desc.charAt(0)) {
            case 'Z', 'B', 'C', 'S', 'I' -> 0;
            case 'J' -> 0L;
            case 'F' -> 0f;
            case 'D' -> 0d;
            default -> null;
        };
    }

    /** Whether a JVM would run a finalizer for an object of this class that is collected: a finalize() that does something. */
    public boolean hasFinalizer() {
        Method m = select("finalize", "()V");
        return m != null && !m.owner.name.equals("java/lang/Object") && java.util.Arrays.stream(m.code).filter(i -> i.getOpcode() >= 0).count() > 1;
    }

    public boolean isInterface() {
        return node != null && (node.access & Opcodes.ACC_INTERFACE) != 0;
    }

    public boolean isArray() {
        return component != null;
    }

    @Override
    public Object peek(int index) {
        Ledger.touched(this, index, false);
        return statics[index];
    }

    @Override
    public void poke(int index, Object value) {
        Ledger.touched(this, index, true);
        statics[index] = value;
    }

    /** The field of this name here, in a superinterface or in a superclass (JVMS 5.4.3.2). */
    public Field field(String fieldName) {
        Field f = fields.get(fieldName);
        if (f != null) {
            return f;
        }
        for (Klass i : interfaces) {
            f = i.field(fieldName);
            if (f != null) {
                return f;
            }
        }
        return superKlass == null ? null : superKlass.field(fieldName);
    }

    /** The method a reference to this class resolves to, or null. */
    public Method method(String methodName, String desc) {
        String key = methodName + desc;
        for (Klass k = this; k != null; k = k.superKlass) {
            Method m = k.methods.get(key);
            if (m != null) {
                return m;
            }
        }
        return interfaceMethod(key, false);
    }

    private Method interfaceMethod(String key, boolean concreteOnly) {
        Method found = null;
        for (Klass k = this; k != null; k = k.superKlass) {
            for (Klass i : k.interfaces) {
                Method m = i.methods.get(key);
                if (m == null || (concreteOnly && m.isAbstract())) {
                    m = i.interfaceMethod(key, concreteOnly);
                }
                if (m != null && (found == null || (found.isAbstract() && !m.isAbstract()) || (m.owner != found.owner && m.owner.isSubclassOf(found.owner) && !m.isAbstract()))) {
                    found = m;
                }
            }
        }
        return found;
    }

    /** The method that a virtual or interface call of this name selects on an object of this class. */
    public Method select(String methodName, String desc) {
        String key = methodName + desc;
        Method m = virtuals.get(key);
        if (m == null && !virtuals.containsKey(key)) {
            for (Klass k = this; k != null && m == null; k = k.superKlass) {
                Method c = k.methods.get(key);
                if (c != null && !c.isStatic() && (c.node.access & Opcodes.ACC_PRIVATE) == 0) {
                    m = c;
                }
            }
            if (m == null || m.isAbstract()) {
                Method d = interfaceMethod(key, true);
                if (d != null) {
                    m = d;
                }
            }
            virtuals.put(key, m);
        }
        return m;
    }

    public boolean isSubclassOf(Klass other) {
        if (this == other) {
            return true;
        }
        if (other.isInterface() || isInterface()) {
            for (Klass k = this; k != null; k = k.superKlass) {
                for (Klass i : k.interfaces) {
                    if (i.isSubclassOf(other)) {
                        return true;
                    }
                }
            }
            return !other.isInterface() && other.superKlass == null && other.node != null && !other.primitive; // Object
        }
        if (isArray()) {
            if (other.isArray()) {
                return !component.primitive && !other.component.primitive && component.isSubclassOf(other.component);
            }
            return superKlass.isSubclassOf(other);
        }
        return superKlass != null && superKlass.isSubclassOf(other);
    }

    /** Whether a method whose name and parameters begin so returns this type. */
    public boolean gives(String method, String type) {
        return methods.keySet().stream().anyMatch(m -> m.startsWith(method) && m.endsWith(")" + type));
    }

    @Override
    public String toString() {
        return name;
    }
}
