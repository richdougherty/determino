package nz.rd.determino.interp.vm;

import static org.objectweb.asm.Opcodes.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Method handles, and through them reflective calls and invokedynamic's bootstrap methods.
 *
 * <p><b>The boundary.</b> What a program can tell of a method handle is its type and what calling it does. How HotSpot
 * gets there (LambdaForms, spun classes, MemberNames, the linkTo* natives) is this JVM's machinery and no part of the
 * program's meaning, so none of it is run. Here a MethodHandle object is a small thing of the machine's: a
 * {@link Handle} saying what kind it is, the member it is of, and what is bound into it. Calling one
 * ({@code invokeExact}, {@code invoke}: instructions whose descriptor is the call's own) steps into a small method the
 * machine writes for the handle's shape: bytecode, stepped like any other, that ends in the ordinary instruction for the
 * member (invokevirtual, getfield, new...). So the call itself, class initialization, boxing, casts, monitors and every
 * memory access are the interpreter's ordinary ones. A handle over another handle (bound arguments, asType) is written as a
 * call of the inner one's invokeExact.
 *
 * <p>The API's value classes are the JDK's own code, stepped: MethodType, CallSite and ConstantCallSite, Method,
 * Constructor, and any bootstrap method. An invokedynamic whose bootstrap the machine doesn't link itself (see
 * {@link Indy}) <em>calls</em> the bootstrap method with a Lookup, the name, the type and the static arguments, and
 * the call site then calls the target of the CallSite it returned.
 *
 * <p>Bodies replaced by models here, each because the JDK's body builds LambdaForms or MemberNames:
 * Lookup.findStatic, findVirtual, findSpecial, findConstructor, findGetter, findSetter, findStaticGetter,
 * findStaticSetter, unreflect, unreflectConstructor, unreflectGetter, unreflectSetter; MethodHandles.insertArguments,
 * identity, constant; MethodHandle.bindTo, asType, invokeWithArguments(Object[]); Reflection.isCallerSensitive
 * (it reads an annotation). Not modelled, ending the run by name or
 * by the JDK's own code failing: the other combinators of MethodHandles (dropArguments, guardWithTest, filter*,
 * permuteArguments, collectors and spreaders), MutableCallSite and VolatileCallSite's setTarget after linking,
 * Lookup's access checks (every lookup here has full access), constant dynamics.
 */
final class InvokeNatives {
    enum Kind { STATIC, VIRTUAL, SPECIAL, CONSTRUCTOR, GETTER, SETTER, IDENTITY, CONSTANT, BOUND, ASTYPE }

    /** What the machine keeps for a MethodHandle object. {@code desc} is the handle's type. */
    static final class Handle implements Machine.Holds {
        final Kind kind;
        final String desc;
        Klass refc;
        Klass.Method method;
        Klass.Field field;
        Obj inner;
        int pos;
        Object[] bound = {};

        Handle(Kind kind, String desc) {
            this.kind = kind;
            this.desc = desc;
        }

        @Override
        public void refs(java.util.Collection<Object> into) {
            into.add(inner);
            java.util.Collections.addAll(into, bound);
        }

        String shape() {
            return kind + " " + desc + " " + (method != null ? method.key() : field != null ? field.owner.name + "." + field.name : "") + " "
                + (refc != null ? refc.name : "") + " " + pos + " " + bound.length + " " + (inner != null ? ((Handle) inner.vmData).desc : "");
        }
    }

    static final String MH = "java/lang/invoke/MethodHandle";
    private static final String MT = "java/lang/invoke/MethodType";
    private static final String PARTS = "java/lang/invoke/MethodHandle$Parts";
    private static final Type OBJECT = Type.getObjectType("java/lang/Object");

    private final Machine vm;
    private final Map<String, Obj> types = new HashMap<>();
    final Map<String, Klass.Method> written = new HashMap<>();
    int made;

    InvokeNatives(Machine vm) {
        this.vm = vm;
    }

    static void register(Machine vm, BiConsumer<String, Natives.Model> reg) {
        InvokeNatives n = new InvokeNatives(vm);
        vm.invoke = n;
        String lookup = "java/lang/invoke/MethodHandles$Lookup.";
        String byType = "(Ljava/lang/Class;Ljava/lang/String;L" + MT + ";)L" + MH + ";";
        reg.accept(lookup + "findStatic" + byType, (t, a) -> n.findMethod(t, Kind.STATIC, a[1], a[2], a[3]));
        reg.accept(lookup + "findVirtual" + byType, (t, a) -> n.findMethod(t, Kind.VIRTUAL, a[1], a[2], a[3]));
        reg.accept(lookup + "findSpecial(Ljava/lang/Class;Ljava/lang/String;L" + MT + ";Ljava/lang/Class;)L" + MH + ";", (t, a) -> n.findMethod(t, Kind.SPECIAL, a[1], a[2], a[3]));
        reg.accept(lookup + "findConstructor(Ljava/lang/Class;L" + MT + ";)L" + MH + ";", (t, a) -> n.findMethod(t, Kind.CONSTRUCTOR, a[1], vm.intern("<init>"), a[2]));
        String byClass = "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)L" + MH + ";";
        reg.accept(lookup + "findGetter" + byClass, (t, a) -> n.findField(t, Kind.GETTER, klass(a[1]).field(vm.hostString(a[2])), vm.hostString(a[2])));
        reg.accept(lookup + "findStaticGetter" + byClass, (t, a) -> n.findField(t, Kind.GETTER, klass(a[1]).field(vm.hostString(a[2])), vm.hostString(a[2])));
        reg.accept(lookup + "findSetter" + byClass, (t, a) -> n.findField(t, Kind.SETTER, klass(a[1]).field(vm.hostString(a[2])), vm.hostString(a[2])));
        reg.accept(lookup + "findStaticSetter" + byClass, (t, a) -> n.findField(t, Kind.SETTER, klass(a[1]).field(vm.hostString(a[2])), vm.hostString(a[2])));
        reg.accept(lookup + "unreflect(Ljava/lang/reflect/Method;)L" + MH + ";", (t, a) -> n.of(t, n.member((Obj) a[1])));
        reg.accept(lookup + "unreflectConstructor(Ljava/lang/reflect/Constructor;)L" + MH + ";", (t, a) -> n.of(t, n.member((Obj) a[1])));
        reg.accept(lookup + "unreflectGetter(Ljava/lang/reflect/Field;)L" + MH + ";", (t, a) -> n.findField(t, Kind.GETTER, vm.natives.fieldOf((Obj) a[1]), "?"));
        reg.accept(lookup + "unreflectSetter(Ljava/lang/reflect/Field;)L" + MH + ";", (t, a) -> n.findField(t, Kind.SETTER, vm.natives.fieldOf((Obj) a[1]), "?"));
        // The same two, as java.lang.reflect.Field's accessors ask for them.
        reg.accept("java/lang/invoke/MethodHandleImpl$1.unreflectField(Ljava/lang/reflect/Field;Z)L" + MH + ";",
                (t, a) -> n.findField(t, (Integer) a[2] != 0 ? Kind.SETTER : Kind.GETTER, vm.natives.fieldOf((Obj) a[1]), "?"));
        // How a later JDK (seen in 25) makes an object that comes back from a stream: a handle that makes one of the
        // class and runs on it the constructor of its first superclass that isn't serializable. (JDK 21 writes a
        // class for that, which is stepped as it is.)
        reg.accept("java/lang/invoke/MethodHandleImpl$1.serializableConstructor(Ljava/lang/Class;Ljava/lang/reflect/Constructor;)L" + MH + ";",
                (t, a) -> n.make(t, of(Kind.CONSTRUCTOR, klass(a[1]), n.member((Obj) a[2]).method)));
        // How a record comes back from a stream: its body puts together a handle of the canonical constructor from
        // others of the stream's data. A method of the machine's own does the same in plain Java.
        reg.accept("java/io/ObjectStreamClass$RecordSupport.deserializationCtr(Ljava/io/ObjectStreamClass;)L" + MH + ";", (t, a) -> {
            Klass records = vm.klass("nz/rd/determino/guest/Records");
            Klass.Method make = records.methods.get("make(Ljava/io/ObjectStreamClass;[B[Ljava/lang/Object;)Ljava/lang/Object;");
            Object handle = n.make(t, n.of(Kind.STATIC, records, make));
            return handle == Natives.RETRY ? handle : n.bind(t, (Obj) handle, 0, new Object[] {a[0]});
        });
        String mhs = "java/lang/invoke/MethodHandles.";
        reg.accept(mhs + "insertArguments(L" + MH + ";I[Ljava/lang/Object;)L" + MH + ";", (t, a) -> {
            Arr values = (Arr) a[2];
            Object[] bound = new Object[values.length];
            for (int i = 0; i < bound.length; i++) {
                bound[i] = values.peek(i);
            }
            return n.bind(t, (Obj) a[0], (Integer) a[1], bound);
        });
        reg.accept(MH + ".bindTo(Ljava/lang/Object;)L" + MH + ";", (t, a) -> n.bind(t, (Obj) a[0], 0, new Object[] {a[1]}));
        reg.accept("java/lang/invoke/MethodHandles$Lookup.revealDirect(L" + MH + ";)Ljava/lang/invoke/MethodHandleInfo;", (t, a) -> {
            throw vm.unmodelled("MethodHandles.Lookup.revealDirect");
        });
        for (String m : new String[] {"metafactory", "altMetafactory"}) { // an invokedynamic is linked without them: here a program calls them
            String last = m.equals("metafactory") ? "L" + MT + ";L" + MH + ";L" + MT + ";" : "[Ljava/lang/Object;";
            reg.accept("java/lang/invoke/LambdaMetafactory." + m + "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;L" + MT + ";" + last + ")Ljava/lang/invoke/CallSite;", (t, a) -> {
                throw vm.unmodelled("a call of LambdaMetafactory." + m);
            });
        }
        reg.accept(MH + ".asType(L" + MT + ";)L" + MH + ";", (t, a) -> {
            String to = n.desc((Obj) a[1]);
            Handle from = handle(vm, a[0]);
            if (to.equals(from.desc)) {
                return a[0];
            }
            if (!Conversions.allowed(vm, to, from.desc)) {
                vm.throwNew(t, "java/lang/invoke/WrongMethodTypeException", "cannot convert MethodHandle" + Conversions.words(from.desc) + " to " + Conversions.words(to));
                return null;
            }
            Handle h = new Handle(Kind.ASTYPE, to);
            h.inner = (Obj) a[0];
            return n.make(t, h);
        });
        // A handle of an array's elements is one of a method of the JDK's that loads or stores one.
        for (boolean set : new boolean[] {false, true}) {
            reg.accept(mhs + (set ? "arrayElementSetter" : "arrayElementGetter") + "(Ljava/lang/Class;)L" + MH + ";", (t, a) -> {
                Klass array = klass(a[0]);
                if (!array.isArray()) {
                    vm.throwNew(t, "java/lang/IllegalArgumentException", "not an array type: " + array.name.replace('/', '.'));
                    return null;
                }
                String e = array.name.substring(1);
                boolean object = !array.component.primitive;
                Klass accessor = vm.klass("java/lang/invoke/MethodHandleImpl$ArrayAccessor");
                String of = object ? "Ljava/lang/Object;" : e;
                Klass.Method m = accessor.methods.get((set ? "setElement" : "getElement") + (object ? "L" : e) + "([" + of + "I" + (set ? of + ")V" : ")" + of));
                Object handle = n.make(t, n.of(Kind.STATIC, accessor, m));
                if (!object || handle == Natives.RETRY) {
                    return handle;
                }
                Handle typed = new Handle(Kind.ASTYPE, "([" + e + "I" + (set ? e + ")V" : ")" + e));
                typed.inner = (Obj) handle;
                return n.make(t, typed);
            });
        }
        reg.accept(mhs + "identity(Ljava/lang/Class;)L" + MH + ";", (t, a) -> {
            String d = desc(klass(a[0]));
            return n.make(t, new Handle(Kind.IDENTITY, "(" + d + ")" + d));
        });
        reg.accept(mhs + "constant(Ljava/lang/Class;Ljava/lang/Object;)L" + MH + ";", (t, a) -> {
            Handle h = new Handle(Kind.CONSTANT, "()" + desc(klass(a[0])));
            h.bound = new Object[] {a[1]};
            return n.make(t, h);
        });
        Natives.Model exact = (t, a) -> n.call(t, "invokeExact", "([Ljava/lang/Object;)Ljava/lang/Object;", a);
        reg.accept(MH + ".invokeExact([Ljava/lang/Object;)Ljava/lang/Object;", exact);
        reg.accept(MH + ".invoke([Ljava/lang/Object;)Ljava/lang/Object;", (t, a) -> n.call(t, "invoke", "([Ljava/lang/Object;)Ljava/lang/Object;", a));
        reg.accept(MH + ".invokeWithArguments([Ljava/lang/Object;)Ljava/lang/Object;", (t, a) -> n.spread(t, (Obj) a[0], (Arr) a[1], false));
        // Reflective calls: the JDK's own code (who may call what, the accessors, the receiver's checks for a field)
        // down to the call itself. It has two kinds of accessors: over method handles, and one that goes into the JVM,
        // which it takes under -Djdk.reflect.useNativeAccessorOnly=true. This is that second one.
        reg.accept("jdk/internal/reflect/ReflectionFactory.useNativeAccessorOnly()Z", (t, a) -> 1);
        reg.accept("jdk/internal/misc/VM.isJavaLangInvokeInited()Z", (t, a) -> 1); // method handles are the machine's, and always ready
        String accessor = "jdk/internal/reflect/DirectMethodHandleAccessor$NativeAccessor.";
        reg.accept(accessor + "invoke0(Ljava/lang/reflect/Method;Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;",
                (t, a) -> n.reflective(t, (Obj) a[0], a[1], (Arr) a[2]));
        // A method that asks who calls it finds the caller past the frames of reflection (Reflection.getCallerClass), and need not be told.
        reg.accept(accessor + "invoke(Ljava/lang/Object;[Ljava/lang/Object;Ljava/lang/Class;)Ljava/lang/Object;",
                (t, a) -> n.reflective(t, (Obj) vm.getField((Obj) a[0], "method"), a[1], (Arr) a[2]));
        reg.accept("jdk/internal/reflect/DirectConstructorHandleAccessor$NativeAccessor.newInstance0(Ljava/lang/reflect/Constructor;[Ljava/lang/Object;)Ljava/lang/Object;",
                (t, a) -> n.reflective(t, (Obj) a[0], null, (Arr) a[1]));
        // In place of its body, which reads the annotations of a method of the JDK's: whether it has this one.
        reg.accept("jdk/internal/reflect/Reflection.isCallerSensitive(Ljava/lang/reflect/Method;)Z", (t, a) -> {
            Klass.Method m = n.member((Obj) a[0]).method;
            return vm.source.isJdks(m.owner.name) && m.node.visibleAnnotations != null
                    && m.node.visibleAnnotations.stream().anyMatch(x -> x.desc.equals("Ljdk/internal/reflect/CallerSensitive;")) ? 1 : 0;
        });
        reg.accept(PARTS + ".inner(L" + MH + ";)L" + MH + ";", (t, a) -> handle(vm, a[0]).inner);
        reg.accept(PARTS + ".bound(L" + MH + ";I)Ljava/lang/Object;", (t, a) -> handle(vm, a[0]).bound[(Integer) a[1]]);
    }

    private static final String[] WORKINGS = {"BoundMethodHandle", "ClassSpecializer", "DelegatingMethodHandle", "DirectMethodHandle", "InnerClassLambdaMetafactory", "InvokerBytecodeGenerator",
        "Invokers", "LambdaForm", "MethodHandleImpl", "MethodHandleNatives", "MethodHandles$Lookup$Class", "VarForm", "VarHandle"};

    /**
     * Whether a class is one of those the JDK makes handles of. The machine's handles have nothing of what these keep in
     * them, so that their code meets nulls where a JVM's has none.
     */
    static boolean workings(String className) {
        return className.startsWith("java/lang/invoke/") && !className.equals("java/lang/invoke/MethodHandleImpl$ArrayAccessor")
                && java.util.Arrays.stream(WORKINGS).anyMatch(w -> className.startsWith(w, "java/lang/invoke/".length()));
    }

    /** The class whose two methods the written code reads a handle's parts by. */
    private void parts() {
        ClassNode c = new ClassNode();
        c.version = V21;
        c.access = ACC_FINAL | ACC_SYNTHETIC;
        c.name = PARTS;
        c.superName = "java/lang/Object";
        c.methods.add(new MethodNode(ACC_STATIC | ACC_NATIVE, "inner", "(L" + MH + ";)L" + MH + ";", null, null));
        c.methods.add(new MethodNode(ACC_STATIC | ACC_NATIVE, "bound", "(L" + MH + ";I)Ljava/lang/Object;", null, null));
        vm.define(c).init = Klass.Init.DONE;
    }

    private static Klass klass(Object mirror) {
        return (Klass) ((Obj) mirror).vmData;
    }

    static Handle handle(Machine vm, Object methodHandle) {
        if (!(((Obj) methodHandle).vmData instanceof Handle h)) {
            throw vm.unmodelled("a method handle the machine did not make (" + methodHandle + ")");
        }
        return h;
    }

    static String desc(Klass k) {
        if (k.primitive) {
            return switch (k.name) {
                case "boolean" -> "Z";
                case "byte" -> "B";
                case "char" -> "C";
                case "short" -> "S";
                case "int" -> "I";
                case "long" -> "J";
                case "float" -> "F";
                case "double" -> "D";
                default -> "V";
            };
        }
        return k.isArray() ? k.name : "L" + k.name + ";";
    }

    /** A MethodType object's descriptor. */
    String desc(Obj methodType) {
        StringBuilder b = new StringBuilder("(");
        Arr ps = (Arr) vm.getField(methodType, "ptypes");
        for (int i = 0; i < ps.length; i++) {
            b.append(desc(klass(ps.peek(i))));
        }
        return b.append(')').append(desc(klass(vm.getField(methodType, "rtype")))).toString();
    }

    /** Runs {@code m} on the thread with these arguments (the receiver first); what it returns goes to {@code then}, or to the frame below if that is null. */
    void push(GuestThread t, Klass.Method m, Object[] args, Consumer<Object> then) {
        Frame f = new Frame(m, vm.mem);
        int local = 0;
        int a = 0;
        if (!m.isStatic()) {
            f.locals[local++] = args[a++];
        }
        for (Type ty : m.args) {
            f.locals[local] = args[a++];
            local += ty.getSize();
        }
        f.onReturn = then;
        vm.push(t, f);
    }

    /** The MethodType object of a descriptor, or null when the thread must first run the JDK's code that makes it (the caller answers RETRY). */
    Obj type(GuestThread t, String desc) {
        Obj mt = types.get(desc);
        if (mt != null) {
            return mt;
        }
        Klass k = vm.klass(MT);
        if (!vm.ensureInit(t, k)) {
            return null;
        }
        Type[] ps = Type.getArgumentTypes(desc);
        Arr classes = vm.newArray(t, vm.klass("[Ljava/lang/Class;"), ps.length);
        for (int i = 0; i < ps.length; i++) {
            classes.poke(i, vm.mirror(vm.klassOfDescriptor(ps[i].getDescriptor())));
        }
        Obj r = vm.mirror(vm.klassOfDescriptor(Type.getReturnType(desc).getDescriptor()));
        push(t, k.methods.get("methodType(Ljava/lang/Class;[Ljava/lang/Class;)L" + MT + ";"), new Object[] {r, classes}, v -> {
            types.put(desc, (Obj) v);
            vm.held.add(v);
        });
        return null;
    }

    /** The MethodHandle object for a handle, or RETRY while its type is being made. */
    Object make(GuestThread t, Handle h) {
        Obj type = type(t, h.desc);
        if (type == null) {
            return Natives.RETRY;
        }
        Obj o = vm.newObject(t, vm.klass(MH));
        o.vmData = h;
        vm.setField(o, "type", type);
        return o;
    }

    private Object of(GuestThread t, Handle h) {
        return make(t, h);
    }

    private Object findMethod(GuestThread t, Kind kind, Object refc, Object name, Object type) {
        Klass k = klass(refc);
        String d = desc((Obj) type);
        String n = vm.hostString(name);
        Klass.Method m = kind == Kind.CONSTRUCTOR ? k.methods.get("<init>" + d) : k.method(n, d);
        if (m == null || m.isStatic() != (kind == Kind.STATIC)) {
            vm.throwNew(t, m == null ? "java/lang/NoSuchMethodException" : "java/lang/IllegalAccessException", "no such method: " + k.name.replace('/', '.') + "." + n + d);
            return null;
        }
        return make(t, of(kind, k, m));
    }

    private static Handle of(Kind kind, Klass refc, Klass.Method m) {
        String self = "L" + refc.name + ";";
        Handle h = new Handle(kind, switch (kind) {
            case STATIC -> m.node.desc;
            case CONSTRUCTOR -> m.node.desc.substring(0, m.node.desc.length() - 1) + self;
            default -> "(" + self + m.node.desc.substring(1);
        });
        h.refc = refc;
        h.method = m;
        return h;
    }

    /** The handle of a reflected Method or Constructor: the machine numbers a class's members by their place in it. */
    Handle member(Obj reflected) {
        Klass k = klass(vm.getField(reflected, "clazz"));
        Klass.Method m = List.copyOf(k.methods.values()).get((Integer) vm.getField(reflected, "slot"));
        return of(m.name.equals("<init>") ? Kind.CONSTRUCTOR : m.isStatic() ? Kind.STATIC : Kind.VIRTUAL, k, m);
    }

    private Object findField(GuestThread t, Kind kind, Klass.Field f, String name) {
        if (f == null) {
            vm.throwNew(t, "java/lang/NoSuchFieldException", name);
            return null;
        }
        String holder = f.isStatic() ? "" : "L" + f.owner.name + ";";
        Handle h = new Handle(kind, kind == Kind.GETTER ? "(" + holder + ")" + f.desc : "(" + holder + f.desc + ")V");
        h.field = f;
        return make(t, h);
    }

    private Object bind(GuestThread t, Obj target, int pos, Object[] bound) {
        Handle inner = handle(vm, target);
        Type[] ps = Type.getArgumentTypes(inner.desc);
        if (pos < 0 || pos + bound.length > ps.length) {
            vm.throwNew(t, "java/lang/IllegalArgumentException", "no argument type to append");
            return null;
        }
        StringBuilder d = new StringBuilder("(");
        for (int i = 0; i < ps.length; i++) {
            if (i < pos || i >= pos + bound.length) {
                d.append(ps[i].getDescriptor());
            }
        }
        Handle h = new Handle(Kind.BOUND, d.append(')').append(Type.getReturnType(inner.desc).getDescriptor()).toString());
        h.inner = target;
        h.pos = pos;
        h.bound = bound;
        return make(t, h);
    }

    // ---- calling ----

    /** A call of invokeExact or invoke: {@code a[0]} is the handle, {@code desc} the call's own descriptor. */
    Object call(GuestThread t, String name, String desc, Object[] a) {
        if (desc.equals("([Ljava/lang/Object;)Ljava/lang/Object;") && a.length == 2 && a[1] instanceof Arr arr && !handle(vm, a[0]).desc.equals(desc)) {
            // Reached by reflection or from the JDK's own code with the arguments in an array.
            return spread(t, (Obj) a[0], arr, false);
        }
        Handle h = handle(vm, a[0]);
        Klass.Method code;
        if (desc.equals(h.desc)) {
            code = written.computeIfAbsent(h.shape(), s -> write(h));
        } else if (name.equals("invokeExact")) {
            vm.throwNew(t, "java/lang/invoke/WrongMethodTypeException", "handle's method type " + Conversions.words(h.desc) + " but found " + Conversions.words(desc));
            return null;
        } else if (!Conversions.allowed(vm, desc, h.desc)) {
            vm.throwNew(t, "java/lang/invoke/WrongMethodTypeException", "cannot convert MethodHandle" + Conversions.words(h.desc) + " to " + Conversions.words(desc));
            return null;
        } else {
            code = written.computeIfAbsent("convert " + desc + " " + h.desc, s -> convert(desc, h.desc, false));
        }
        push(t, code, a, null);
        return Natives.CALLED;
    }

    /** Calls the handle with the array's elements, as Objects in and out. */
    private Object spread(GuestThread t, Obj target, Arr args, boolean wrap) {
        Handle h = handle(vm, target);
        int n = args == null ? 0 : args.length;
        if (n != Type.getArgumentTypes(h.desc).length) {
            vm.throwNew(t, wrap ? "java/lang/IllegalArgumentException" : "java/lang/invoke/WrongMethodTypeException", wrap ? "wrong number of arguments: " + n
                    : "cannot convert MethodHandle" + Conversions.words(h.desc) + " to " + Conversions.words("(" + "Ljava/lang/Object;".repeat(n) + ")Ljava/lang/Object;"));
            return null;
        }
        String d = "(" + "Ljava/lang/Object;".repeat(n) + ")Ljava/lang/Object;";
        Klass.Method code = written.computeIfAbsent((wrap ? "reflect " : "convert ") + d + " " + h.desc, s -> convert(d, h.desc, wrap));
        Object[] a = new Object[n + 1];
        a[0] = target;
        for (int i = 0; i < n; i++) {
            a[i + 1] = args.peek(i);
        }
        push(t, code, a, null);
        return Natives.CALLED;
    }

    /**
     * The call of a reflected method or constructor: the receiver and the arguments checked and unboxed as the
     * parameters ask, then a handle of the member called, with what it throws wrapped in InvocationTargetException.
     */
    private Object reflective(GuestThread t, Obj member, Object receiver, Arr args) {
        Handle h = member(member);
        if (!vm.ensureInit(t, h.method.owner)) {
            return Natives.RETRY; // what the initializer throws is not the member's to throw
        }
        boolean instance = h.kind == Kind.VIRTUAL;
        if (instance && receiver == null) {
            vm.throwNew(t, "java/lang/NullPointerException", null);
            return null;
        }
        if (instance && !((Ref) receiver).klass.isSubclassOf(h.refc)) {
            // The words of the JDK's own check, which this stands for: a later JDK (seen in 25) names both classes.
            vm.throwNew(t, "java/lang/IllegalArgumentException", vm.source.jdk() > 21
                    ? "object of type " + ((Ref) receiver).klass.name.replace('/', '.') + " is not an instance of " + h.refc.name.replace('/', '.')
                    : "object is not an instance of declaring class");
            return null;
        }
        Type[] ps = h.method.args;
        int n = args == null ? 0 : args.length;
        if (n != ps.length) {
            vm.throwNew(t, "java/lang/IllegalArgumentException", "wrong number of arguments: " + n + " expected: " + ps.length);
            return null;
        }
        Arr all = vm.newArray(t, vm.klass("[Ljava/lang/Object;"), instance ? n + 1 : n);
        if (instance) {
            all.poke(0, receiver);
        }
        for (int i = 0; i < n; i++) {
            Ref x = (Ref) args.peek(i);
            if (!ReflectNatives.fits(vm, x, ps[i].getDescriptor())) {
                vm.throwNew(t, "java/lang/IllegalArgumentException", "argument type mismatch");
                return null;
            }
            String type = ps[i].getDescriptor();
            all.poke(instance ? i + 1 : i, type.length() == 1 ? ReflectNatives.boxOf(vm, t, (Obj) x, type.charAt(0)) : x);
        }
        Object o = make(t, h);
        return o == Natives.RETRY ? o : spread(t, (Obj) o, all, true);
    }

    private MethodNode start(String desc) {
        if (made == 0) {
            parts();
        }
        ClassNode c = new ClassNode();
        c.version = V21;
        c.access = ACC_FINAL | ACC_SYNTHETIC;
        c.name = MH + "$$Written$" + made++;
        c.superName = "java/lang/Object";
        MethodNode m = new MethodNode(ACC_STATIC, "invoke", "(L" + MH + ";" + desc.substring(1), null, null);
        int slots = Type.getArgumentsAndReturnSizes(desc) >> 2;
        m.maxLocals = slots + 3;
        m.maxStack = 2 * slots + 12;
        c.methods.add(m);
        pending = c;
        return m;
    }

    private ClassNode pending;

    private Klass.Method finish(MethodNode m) {
        Klass k = vm.define(pending);
        k.init = Klass.Init.DONE;
        return k.methods.get(m.name + m.desc);
    }

    private static void load(MethodNode m, Type[] ps, int i) {
        int local = 1;
        for (int j = 0; j < i; j++) {
            local += ps[j].getSize();
        }
        m.instructions.add(new VarInsnNode(ps[i].getOpcode(ILOAD), local));
    }

    /** The code of a handle: its arguments as its type says, after the handle itself. */
    private Klass.Method write(Handle h) {
        Type[] ps = Type.getArgumentTypes(h.desc);
        Type r = Type.getReturnType(h.desc);
        MethodNode m = start(h.desc);
        m.maxStack += 2 * h.bound.length;
        if (h.kind == Kind.CONSTRUCTOR) {
            // The class made is the handle's own; the constructor may be a superclass's (serialization's way, below).
            m.instructions.add(new TypeInsnNode(NEW, h.refc.name));
            m.instructions.add(new InsnNode(DUP));
        }
        if (h.kind == Kind.BOUND || h.kind == Kind.ASTYPE) {
            m.instructions.add(new VarInsnNode(ALOAD, 0));
            m.instructions.add(new MethodInsnNode(INVOKESTATIC, PARTS, "inner", "(L" + MH + ";)L" + MH + ";"));
        }
        if (h.kind != Kind.BOUND && h.kind != Kind.ASTYPE && h.kind != Kind.CONSTANT) {
            for (int i = 0; i < ps.length; i++) {
                load(m, ps, i);
            }
        }
        switch (h.kind) {
            case STATIC -> m.instructions.add(new MethodInsnNode(INVOKESTATIC, h.method.owner.name, h.method.name, h.method.node.desc, h.method.owner.isInterface()));
            case VIRTUAL -> m.instructions.add(new MethodInsnNode(h.refc.isInterface() ? INVOKEINTERFACE : INVOKEVIRTUAL, h.refc.name, h.method.name, h.method.node.desc, h.refc.isInterface()));
            case SPECIAL -> m.instructions.add(new MethodInsnNode(INVOKESPECIAL, h.method.owner.name, h.method.name, h.method.node.desc, h.method.owner.isInterface()));
            case CONSTRUCTOR -> m.instructions.add(new MethodInsnNode(INVOKESPECIAL, h.method.owner.name, "<init>", h.method.node.desc));
            case GETTER -> m.instructions.add(new FieldInsnNode(h.field.isStatic() ? GETSTATIC : GETFIELD, h.field.owner.name, h.field.name, h.field.desc));
            case SETTER -> m.instructions.add(new FieldInsnNode(h.field.isStatic() ? PUTSTATIC : PUTFIELD, h.field.owner.name, h.field.name, h.field.desc));
            case IDENTITY -> { }
            case CONSTANT -> {
                bound(m, 0);
                Indy.adapt(m, OBJECT, OBJECT, r);
            }
            case BOUND -> {
                String innerDesc = ((Handle) h.inner.vmData).desc;
                Type[] inner = Type.getArgumentTypes(innerDesc);
                int outer = 0;
                for (int j = 0; j < inner.length; j++) {
                    if (j >= h.pos && j < h.pos + h.bound.length) {
                        bound(m, j - h.pos);
                        Indy.adapt(m, OBJECT, OBJECT, inner[j]);
                    } else {
                        load(m, ps, outer++);
                    }
                }
                m.instructions.add(new MethodInsnNode(INVOKEVIRTUAL, MH, "invokeExact", innerDesc));
            }
            case ASTYPE -> {
                String innerDesc = ((Handle) h.inner.vmData).desc;
                converted(m, ps, r, new MethodInsnNode(INVOKEVIRTUAL, MH, "invokeExact", innerDesc));
            }
        }
        m.instructions.add(new InsnNode(r.getOpcode(IRETURN)));
        return finish(m);
    }

    private static void bound(MethodNode m, int i) {
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        m.instructions.add(new IntInsnNode(SIPUSH, i));
        m.instructions.add(new MethodInsnNode(INVOKESTATIC, PARTS, "bound", "(L" + MH + ";I)Ljava/lang/Object;"));
    }

    /** With the inner handle on the stack: its {@code call} with the arguments {@code ps} converted to its own, and its result converted to {@code r}. */
    private void converted(MethodNode m, Type[] ps, Type r, MethodInsnNode call) {
        Type[] inner = Type.getArgumentTypes(call.desc);
        Type innerR = Type.getReturnType(call.desc);
        for (int i = 0; i < ps.length; i++) {
            load(m, ps, i);
            Conversions.convert(vm, m, ps[i], inner[i]);
        }
        m.instructions.add(call);
        if (r.getSort() == Type.VOID) {
            if (innerR.getSort() != Type.VOID) {
                m.instructions.add(new InsnNode(innerR.getSize() == 2 ? POP2 : POP));
            }
        } else if (innerR.getSort() == Type.VOID) {
            m.instructions.add(new InsnNode(switch (r.getSort()) {
                case Type.OBJECT, Type.ARRAY -> ACONST_NULL;
                case Type.LONG -> LCONST_0;
                case Type.FLOAT -> FCONST_0;
                case Type.DOUBLE -> DCONST_0;
                default -> ICONST_0;
            }));
        } else {
            Conversions.convert(vm, m, innerR, r);
        }
    }

    /** A VarHandle's access with one descriptor by a call with another, whose values must be converted. */
    void access(GuestThread t, String name, String desc, String own, Object[] a) {
        push(t, written.computeIfAbsent("access " + name + " " + desc + " " + own, s -> {
            MethodNode m = start(desc);
            m.instructions.add(new VarInsnNode(ALOAD, 0));
            Type r = Type.getReturnType(desc);
            converted(m, Type.getArgumentTypes(desc), r, new MethodInsnNode(INVOKEVIRTUAL, "java/lang/invoke/VarHandle", name, own));
            m.instructions.add(new InsnNode(r.getOpcode(IRETURN)));
            return finish(m);
        }), a, null);
    }

    /** A call with one descriptor of a handle with another; for reflection, what the member throws is wrapped. */
    private Klass.Method convert(String from, String to, boolean wrap) {
        MethodNode m = start(from);
        LabelNode start = new LabelNode();
        LabelNode end = new LabelNode();
        LabelNode handler = new LabelNode();
        Type r = Type.getReturnType(from);
        m.instructions.add(start);
        m.instructions.add(new VarInsnNode(ALOAD, 0));
        converted(m, Type.getArgumentTypes(from), r, new MethodInsnNode(INVOKEVIRTUAL, MH, "invokeExact", to));
        m.instructions.add(end);
        m.instructions.add(new InsnNode(r.getOpcode(IRETURN)));
        if (wrap) {
            // Only what the member itself throws is wrapped: that the arguments fit has been seen to.
            String ite = "java/lang/reflect/InvocationTargetException";
            m.instructions.add(handler);
            m.instructions.add(new VarInsnNode(ASTORE, 0));
            m.instructions.add(new TypeInsnNode(NEW, ite));
            m.instructions.add(new InsnNode(DUP));
            m.instructions.add(new VarInsnNode(ALOAD, 0));
            m.instructions.add(new MethodInsnNode(INVOKESPECIAL, ite, "<init>", "(Ljava/lang/Throwable;)V"));
            m.instructions.add(new InsnNode(ATHROW));
            m.tryCatchBlocks = new ArrayList<>(List.of(new TryCatchBlockNode(start, end, handler, "java/lang/Throwable")));
        }
        return finish(m);
    }

    // ---- invokedynamic by the bootstrap method itself ----

    /** A call site linked by calling its bootstrap method: the first call runs it; every call then calls the CallSite's target. */
    Klass.Method site(Klass caller, InvokeDynamicInsnNode in) {
        MethodNode node = new MethodNode(ACC_STATIC | ACC_NATIVE, in.name, in.desc, null, null);
        Klass.Method site = new Klass.Method(caller, node);
        Obj[] target = new Obj[1];
        Object[] statics = new Object[in.bsmArgs.length];
        site.modelLooked = true;
        site.model = (t, a) -> {
            if (target[0] == null) {
                return bootstrap(t, caller, in, statics, target);
            }
            Object[] all = new Object[a.length + 1];
            all[0] = target[0];
            System.arraycopy(a, 0, all, 1, a.length);
            return call(t, "invokeExact", in.desc, all);
        };
        return site;
    }

    private Object bootstrap(GuestThread t, Klass caller, InvokeDynamicInsnNode in, Object[] statics, Obj[] target) {
        Klass owner = vm.klass(in.bsm.getOwner());
        Klass.Method bsm = owner.methods.get(in.bsm.getName() + in.bsm.getDesc());
        if (bsm == null || !bsm.isStatic() || bsm.isNative()) {
            throw vm.unmodelled("bootstrap method " + in.bsm);
        }
        if (!vm.ensureInit(t, owner)) {
            return Natives.RETRY;
        }
        Obj type = type(t, in.desc);
        if (type == null) {
            return Natives.RETRY;
        }
        for (int i = 0; i < statics.length; i++) {
            if (statics[i] == null) {
                Object c = constant(t, in.bsmArgs[i]);
                if (c == Natives.RETRY) {
                    return c;
                }
                statics[i] = c;
                vm.held.add(c);
            }
        }
        Type[] ps = bsm.args;
        List<Object> args = new ArrayList<>();
        Obj lookup = vm.newObject(t, vm.klass("java/lang/invoke/MethodHandles$Lookup"));
        vm.setField(lookup, "lookupClass", vm.mirror(caller));
        args.add(lookup);
        args.add(vm.intern(in.name));
        args.add(type);
        boolean varargs = (bsm.node.access & ACC_VARARGS) != 0;
        int fixed = varargs ? ps.length - 4 : statics.length;
        for (int i = 0; i < fixed; i++) {
            args.add(ps[i + 3].getSort() <= Type.DOUBLE ? vm.getField((Obj) statics[i], "value") : statics[i]);
        }
        if (varargs) {
            Arr rest = vm.newArray(t, vm.klass(ps[ps.length - 1].getDescriptor()), statics.length - fixed);
            for (int i = fixed; i < statics.length; i++) {
                rest.poke(i - fixed, statics[i]);
            }
            args.add(rest);
        }
        vm.met("bootstrap method called: " + in.bsm.getOwner() + "." + in.bsm.getName());
        push(t, bsm, args.toArray(), site -> {
            target[0] = (Obj) vm.getField((Obj) site, "target");
            vm.held.add(target[0]);
        });
        return Natives.RETRY;
    }

    /** A static argument as an object: boxes are made by the machine as the JVM makes them when it resolves a constant. */
    private Object constant(GuestThread t, Object c) {
        if (c instanceof String s) {
            return vm.intern(s);
        }
        if (c instanceof Type ty) {
            return ty.getSort() == Type.METHOD ? (type(t, ty.getDescriptor()) == null ? Natives.RETRY : type(t, ty.getDescriptor())) : vm.mirror(vm.klassOfDescriptor(ty.getDescriptor()));
        }
        if (c instanceof org.objectweb.asm.Handle h) {
            Klass k = vm.klass(h.getOwner());
            return switch (h.getTag()) {
                case H_INVOKESTATIC -> make(t, of(Kind.STATIC, k, k.method(h.getName(), h.getDesc())));
                case H_INVOKEVIRTUAL, H_INVOKEINTERFACE -> make(t, of(Kind.VIRTUAL, k, k.method(h.getName(), h.getDesc())));
                case H_INVOKESPECIAL -> make(t, of(Kind.SPECIAL, k, k.method(h.getName(), h.getDesc())));
                case H_NEWINVOKESPECIAL -> make(t, of(Kind.CONSTRUCTOR, k, k.methods.get("<init>" + h.getDesc())));
                case H_GETFIELD, H_GETSTATIC -> findField(t, Kind.GETTER, k.field(h.getName()), h.getName());
                default -> findField(t, Kind.SETTER, k.field(h.getName()), h.getName());
            };
        }
        String box = switch (c) {
            case Integer i -> "java/lang/Integer";
            case Long l -> "java/lang/Long";
            case Float f -> "java/lang/Float";
            case Double d -> "java/lang/Double";
            default -> throw vm.unmodelled("a bootstrap method's static argument " + c.getClass().getSimpleName());
        };
        Obj o = vm.newObject(t, vm.klass(box));
        vm.setField(o, "value", c);
        return o;
    }
}
