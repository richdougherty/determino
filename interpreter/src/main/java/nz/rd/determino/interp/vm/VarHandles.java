package nz.rd.determino.interp.vm;

import java.util.function.UnaryOperator;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.cpu.Memory;
import nz.rd.determino.interp.jit.AccessCode.Mode;
import org.objectweb.asm.Type;

/**
 * VarHandles, as the JIT leaves them: an access in a mode, to a field or an array element. The JDK's own classes for
 * them (java.lang.invoke) are the JVM's business as much as the program's, and are not stepped: a handle here is an
 * object that the machine knows the place of.
 */
final class VarHandles {
    /** What a handle is of: a field (static or not), or the elements of arrays. */
    /**
     * What a VarHandle is for: a field, the elements of arrays of a class, or ({@code view} not 0) a byte array's bytes
     * read as wider values of that type, most significant byte first or last.
     */
    record Target(Klass.Field field, Klass array, char view, boolean big) {
        Target(Klass.Field field, Klass array) {
            this(field, array, (char) 0, false);
        }
    }

    /** A Lookup's modes: public, private, protected, package and module. */
    private static final int EVERY_MODE = 31;

    private VarHandles() {}

    static void register(Machine vm, java.util.function.BiConsumer<String, Natives.Model> reg) {
        String mh = "java/lang/invoke/MethodHandles";
        String lookup = mh + "$Lookup";
        reg.accept(mh + ".lookup()L" + lookup + ";", (t, a) -> {
            Obj l = vm.newObject(t, vm.klass(lookup));
            vm.setField(l, "lookupClass", vm.mirror(t.frames.get(t.frames.size() - 1).m.owner));
            vm.setField(l, "allowedModes", EVERY_MODE | 64); // and ORIGINAL
            return l;
        });
        reg.accept(mh + ".privateLookupIn(Ljava/lang/Class;L" + lookup + ";)L" + lookup + ";", (t, a) -> {
            Obj l = vm.newObject(t, vm.klass(lookup));
            vm.setField(l, "lookupClass", a[0]);
            vm.setField(l, "allowedModes", EVERY_MODE);
            return l;
        });
        // The static of Lookup that holds this one is not set, as Lookup's initializer isn't run (see Machine.klass): made at the first call.
        reg.accept(mh + ".publicLookup()L" + lookup + ";", (t, a) -> {
            Klass k = vm.klass(lookup);
            int slot = k.field("PUBLIC_LOOKUP").slot;
            if (k.statics[slot] == null) {
                Obj l = vm.newObject(t, k);
                vm.setField(l, "lookupClass", vm.mirror(vm.klass("java/lang/Object")));
                vm.setField(l, "allowedModes", 32); // UNCONDITIONAL
                k.statics[slot] = l;
            }
            return k.statics[slot];
        });
        Natives.Model find = (t, a) -> {
            Klass k = (Klass) ((Obj) a[1]).vmData;
            Klass.Field f = k.field(vm.hostString(a[2]));
            if (f == null) {
                vm.throwNew(t, "java/lang/NoSuchFieldException", vm.hostString(a[2]));
                return null;
            }
            // Up to JDK 21 making the handle of a static field initializes the field's class; a later JDK leaves that
            // to the handle's first use. Which it is, the JDK that is stepped says by having the class for it.
            if (f.isStatic() && !lazyStatics(vm) && !vm.ensureInit(t, f.owner)) {
                return Natives.RETRY;
            }
            return handle(vm, t, new Target(f, null));
        };
        String sig = "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/VarHandle;";
        reg.accept(lookup + ".findVarHandle" + sig, find);
        reg.accept(lookup + ".findStaticVarHandle" + sig, find);
        reg.accept(mh + ".arrayElementVarHandle(Ljava/lang/Class;)Ljava/lang/invoke/VarHandle;", (t, a) -> handle(vm, t, new Target(null, (Klass) ((Obj) a[0]).vmData)));
        reg.accept(mh + ".byteArrayViewVarHandle(Ljava/lang/Class;Ljava/nio/ByteOrder;)Ljava/lang/invoke/VarHandle;", (t, a) -> {
            String element = ((Klass) ((Obj) a[0]).vmData).name.substring(1);
            boolean big = vm.hostString(vm.getField((Obj) a[1], "name")).equals("BIG_ENDIAN");
            return handle(vm, t, new Target(null, null, element.charAt(0), big));
        });
        for (boolean exact : new boolean[] {true, false}) {
            reg.accept("java/lang/invoke/VarHandle." + (exact ? "withInvokeExactBehavior" : "withInvokeBehavior") + "()Ljava/lang/invoke/VarHandle;", (t, a) -> {
                Obj h = (Obj) a[0];
                if (exact(vm, h) == exact) {
                    return h;
                }
                Obj other = handle(vm, t, (Target) h.vmData);
                vm.setField(other, "exact", exact ? 1 : 0);
                return other;
            });
        }
        reg.accept("java/lang/invoke/VarHandle.isAccessModeSupported(Ljava/lang/invoke/VarHandle$AccessMode;)Z",
                (t, a) -> supports(vm, (Target) ((Obj) a[0]).vmData, vm.hostString(vm.getField((Obj) a[1], "name"))) ? 1 : 0);
        reg.accept("java/lang/invoke/VarHandle.accessModeTypeUncached(Ljava/lang/invoke/VarHandle$AccessType;)Ljava/lang/invoke/MethodType;", (t, a) -> {
            Obj type = vm.invoke.type(t, type((Target) ((Obj) a[0]).vmData, vm.hostString(vm.getField((Obj) a[1], "name"))));
            return type == null ? Natives.RETRY : type;
        });
    }

    /** The type of a handle's accesses of one kind, a VarHandle.AccessType: its place, then what the access is given, and what it returns. */
    private static String type(Target of, String kind) {
        String value = of.view != 0 ? String.valueOf(of.view) : of.field != null ? of.field.desc : of.array.name.substring(1);
        String place = of.view != 0 ? "[BI" : of.field == null ? of.array.name + "I" : of.field.isStatic() ? "" : "L" + of.field.owner.name + ";";
        return switch (kind) {
            case "GET" -> "(" + place + ")" + value;
            case "SET" -> "(" + place + value + ")V";
            case "COMPARE_AND_SET" -> "(" + place + value + value + ")Z";
            case "COMPARE_AND_EXCHANGE" -> "(" + place + value + value + ")" + value;
            case "GET_AND_UPDATE" -> "(" + place + value + ")" + value;
            default -> throw new IllegalArgumentException(kind);
        };
    }

    /** Whether a handle has accesses of a mode, a VarHandle.AccessMode: a final field is only read, and each kind of arithmetic goes by the type. */
    private static boolean supports(Machine vm, Target of, String mode) {
        if (of.view != 0 && plainViewsOnly(vm)) {
            return mode.equals("GET") || mode.equals("SET");
        }
        char value = of.view != 0 ? of.view : of.field != null ? of.field.desc.charAt(0) : of.array.name.charAt(1);
        boolean isFinal = of.field != null && (of.field.access & org.objectweb.asm.Opcodes.ACC_FINAL) != 0;
        if (mode.startsWith("GET_AND_ADD")) {
            return !isFinal && (of.view != 0 ? "IJ" : "BSCIJFD").indexOf(value) >= 0;
        }
        if (mode.startsWith("GET_AND_BITWISE")) {
            return !isFinal && (of.view != 0 ? "IJ" : "ZBSCIJ").indexOf(value) >= 0;
        }
        if (mode.startsWith("GET_AND_SET") || mode.contains("COMPARE_AND")) {
            return !isFinal && (of.view == 0 || "IJFD".indexOf(value) >= 0);
        }
        return mode.startsWith("GET") || !isFinal;
    }

    /** A view of a byte[] as wider values has only plain reads and writes in a later JDK (seen in 25); in JDK 21 it has the others at aligned indexes. */
    private static boolean plainViewsOnly(Machine vm) {
        return vm.source.jdk() > 21;
    }

    private static boolean lazyStatics(Machine vm) {
        return vm.source.isJdks("java/lang/invoke/LazyInitializingVarHandle");
    }

    private static Obj handle(Machine vm, GuestThread t, Target target) {
        Obj h = vm.newObject(t, vm.klass("java/lang/invoke/VarHandle"));
        h.vmData = target;
        return h;
    }

    private static boolean exact(Machine vm, Obj handle) {
        return vm.getField(handle, "exact") instanceof Integer n && n != 0;
    }

    /** How a call's type goes with a handle's: {@code own}, the handle's for this access; whether it has the access at all, and whether values must be converted, or can't be. */
    private record Fit(Target target, String own, boolean supported, boolean sameValues, boolean allowed) {}

    /** The access {@code name} as called at one place with the type {@code desc}. */
    static Natives.Model at(Machine vm, String name, String desc) {
        Fit[] last = new Fit[1]; // nearly every place sees one handle only
        return (t, a) -> {
            Obj h = (Obj) a[0];
            if (!(h.vmData instanceof Target target)) {
                throw vm.unmodelled("a VarHandle made in a way the machine has no model of, used by " + name);
            }
            Fit fit = last[0];
            if (fit == null || fit.target != target) {
                String own = type(target, name.startsWith("get") ? name.startsWith("getAnd") ? "GET_AND_UPDATE" : "GET"
                        : name.startsWith("set") ? "SET" : name.startsWith("compareAndExchange") ? "COMPARE_AND_EXCHANGE" : "COMPARE_AND_SET");
                boolean same = Conversions.sameValues(desc, own);
                fit = new Fit(target, own, supports(vm, target, name.replaceAll("([A-Z])", "_$1").toUpperCase(java.util.Locale.ROOT)), same, same || Conversions.allowed(vm, desc, own));
                last[0] = fit;
            }
            String refused = null;
            if (!desc.equals(fit.own) && exact(vm, h)) {
                refused = "handle's method type " + Conversions.words(fit.own) + " but found " + Conversions.words(desc);
            } else if (!fit.supported) {
                vm.throwNew(t, "java/lang/UnsupportedOperationException", name);
                return null;
            } else if (!fit.allowed) {
                refused = "cannot convert MethodHandle" + withHandle(fit.own) + " to " + withHandle(desc);
            }
            if (refused != null) {
                vm.throwNew(t, "java/lang/invoke/WrongMethodTypeException", refused);
                return null;
            }
            if (!fit.sameValues) {
                vm.invoke.access(t, name, desc, fit.own, a);
                return Natives.CALLED;
            }
            if (desc.equals(fit.own)) {
                return call(vm, t, target, name, desc, a);
            }
            Type[] ps = Type.getArgumentTypes(fit.own);
            for (int i = 0; i < ps.length; i++) {
                if (!cast(vm, t, a[i + 1], ps[i])) {
                    return null;
                }
            }
            Object v = call(vm, t, target, name, fit.own, a);
            return v == Natives.RETRY || t.pendingThrow != null || cast(vm, t, v, Type.getReturnType(desc)) ? v : null;
        };
    }

    private static String withHandle(String desc) {
        return Conversions.words("(Ljava/lang/invoke/VarHandle;" + desc.substring(1));
    }

    /** Whether a reference is of a type that a call or a handle has for it; if not, that is thrown. */
    private static boolean cast(Machine vm, GuestThread t, Object v, Type to) {
        if (!(v instanceof Ref r) || to.getSort() < Type.ARRAY || r.klass.isSubclassOf(vm.klass(to.getInternalName()))) {
            return true;
        }
        vm.throwNew(t, "java/lang/ClassCastException", "Cannot cast " + r.klass.name.replace('/', '.') + " to " + to.getInternalName().replace('/', '.'));
        return false;
    }

    private static Object call(Machine vm, GuestThread t, Target target, String name, String desc, Object[] a) {
        if (target.view != 0) {
            if (plainViewsOnly(vm) && !name.equals("get") && !name.equals("set")) {
                vm.throwNew(t, "java/lang/UnsupportedOperationException", null);
                return null;
            }
            return view(vm, t, target, name, a);
        }
        int i = 1;
        Loc loc;
        String type;
        if (target.field != null) {
            Klass.Field f = target.field;
            if (f.isStatic() && lazyStatics(vm) && !vm.ensureInit(t, f.owner)) {
                return Natives.RETRY;
            }
            Obj holder = f.isStatic() ? null : (Obj) a[i++];
            if (!f.isStatic() && holder == null) {
                vm.throwNew(t, "java/lang/NullPointerException", null);
                return null;
            }
            loc = new Loc(f.holder(holder), f.slot);
            type = f.desc;
        } else {
            Arr arr = (Arr) a[i++];
            int index = (Integer) a[i++];
            if (arr == null) {
                vm.throwNew(t, "java/lang/NullPointerException", null);
                return null;
            }
            if (index < 0 || index >= arr.length) {
                vm.throwNew(t, "java/lang/ArrayIndexOutOfBoundsException", "Index " + index + " out of bounds for length " + arr.length);
                return null;
            }
            loc = new Loc(arr, index);
            type = arr.klass.name.substring(1);
            int stored = name.startsWith("set") || name.startsWith("getAndSet") ? i : i + 1;
            if (stored < a.length && a[stored] instanceof Ref r && !r.klass.isSubclassOf(arr.klass.component)) {
                vm.throwNew(t, "java/lang/ArrayStoreException", name.equals("set") ? r.klass.name.replace('/', '.') : null);
                return null;
            }
        }
        Mode mode = name.endsWith("Volatile") ? Mode.VOLATILE : name.endsWith("Opaque") ? Mode.OPAQUE : name.endsWith("Acquire") ? Mode.ACQUIRE
            : name.endsWith("Release") ? Mode.RELEASE : name.endsWith("Plain") || name.equals("get") || name.equals("set") ? Mode.PLAIN : Mode.VOLATILE;
        boolean write = !name.equals("get") && !(name.startsWith("get") && !name.startsWith("getAnd"));
        if (!vm.visible(t, loc.base, loc.index, write)) {
            return Natives.RETRY;
        }
        Object x = i < a.length ? Interp.narrow(type, a[i]) : null;
        Object y = i + 1 < a.length ? Interp.narrow(type, a[i + 1]) : null;
        if (!write) {
            Object v = vm.access.read(t.id, loc, t.callDep, mode);
            t.callDep = vm.mem.join(t.callDep, vm.mem.lastDep());
            return v;
        }
        if (name.startsWith("set")) {
            vm.access.write(t.id, loc, x, t.callDep, t.callDep, mode);
            return null;
        }
        UnaryOperator<Object> f;
        if (name.contains("ompareAnd")) {
            f = v -> same(v, x) ? y : Memory.NO_WRITE;
        } else if (name.startsWith("getAndSet")) {
            f = v -> x;
        } else if (name.startsWith("getAndAdd")) {
            f = v -> switch (v) {
                case Integer n -> Interp.narrow(type, n + (Integer) x);
                case Long n -> n + (Long) x;
                case Float n -> n + (Float) x;
                default -> (Double) v + (Double) x;
            };
        } else if (name.startsWith("getAndBitwiseOr")) {
            f = v -> v instanceof Integer n ? (Object) (n | (Integer) x) : (Object) ((Long) v | (Long) x);
        } else if (name.startsWith("getAndBitwiseAnd")) {
            f = v -> v instanceof Integer n ? (Object) (n & (Integer) x) : (Object) ((Long) v & (Long) x);
        } else if (name.startsWith("getAndBitwiseXor")) {
            f = v -> v instanceof Integer n ? (Object) (n ^ (Integer) x) : (Object) ((Long) v ^ (Long) x);
        } else {
            throw new nz.rd.determino.interp.Unmodelled("VarHandle." + name);
        }
        Object old = name.contains("ompareAnd") ? vm.access.update(t.id, loc, t.callDep, t.callDep, f, mode) : vm.access.swap(t.id, loc, t.callDep, t.callDep, f, mode);
        t.callDep = vm.mem.join(t.callDep, vm.mem.lastDep());
        if (Type.getReturnType(desc).getSort() == Type.BOOLEAN && name.contains("ompareAndSet")) {
            return same(old, x) ? 1 : 0;
        }
        return old;
    }

    /**
     * A plain get or set through a view of a byte array (the JDK's own DataInputStream and its kin read ints so).
     * The bytes are read or written together, as one step. A real access of this kind may be made of parts with no
     * order among them; where two threads race on such bytes the machine doesn't show a value torn between them
     * (a known limit).
     */
    private static Object view(Machine vm, GuestThread t, Target target, String name, Object[] a) {
        boolean write = name.equals("set");
        if (!write && !name.equals("get")) {
            throw vm.unmodelled("VarHandle." + name + " on a view of a byte array");
        }
        Arr arr = (Arr) a[1];
        if (arr == null) {
            vm.throwNew(t, "java/lang/NullPointerException", null);
            return null;
        }
        int index = (Integer) a[2];
        int n = width(target.view);
        if (index < 0 || index > arr.length - n) {
            vm.throwNew(t, "java/lang/IndexOutOfBoundsException", "Index " + index + " out of bounds for length " + arr.length);
            return null;
        }
        return bytes(vm, t, arr, index, target.view, target.big, write, write ? a[3] : null);
    }

    private static int width(char type) {
        return switch (type) { case 'S', 'C' -> 2; case 'I', 'F' -> 4; default -> 8; };
    }

    /** The plain load or store of a wider value over the bytes from {@code index} on (the caller has checked they are there); or RETRY. */
    static Object bytes(Machine vm, GuestThread t, Arr arr, int index, char type, boolean big, boolean write, Object value) {
        int n = width(type);
        if (!vm.visible(t, arr, index, write)) {
            return Natives.RETRY;
        }
        for (int j = 1; j < n; j++) { // the other bytes, for the search's knowledge of who touches what
            if (vm.places.loud(arr, index + j)) {
                Ledger.accounted(arr, index + j, write);
                vm.places.loudAccess(t, arr, index + j, write);
            } else {
                Ledger.accounted(arr, index + j, write);
                vm.places.quietAccess(t, arr, index + j, write);
            }
        }
        if (write) {
            long bits = switch (value) {
                case Float x -> Float.floatToRawIntBits(x);
                case Double x -> Double.doubleToRawLongBits(x);
                case Long x -> x;
                default -> (Integer) value;
            };
            for (int j = 0; j < n; j++) {
                int b = (byte) (bits >>> 8 * (big ? n - 1 - j : j));
                vm.access.write(t.id, new Loc(arr, index + j), b, t.callDep, t.callDep, Mode.PLAIN);
            }
            return null;
        }
        long bits = 0;
        for (int j = 0; j < n; j++) {
            long b = (Integer) vm.access.read(t.id, new Loc(arr, index + j), t.callDep, Mode.PLAIN) & 0xff;
            bits |= b << 8 * (big ? n - 1 - j : j);
        }
        return switch (type) {
            case 'S' -> (Object) (int) (short) bits;
            case 'C' -> (int) (char) bits;
            case 'I' -> (int) bits;
            case 'F' -> Float.intBitsToFloat((int) bits);
            case 'D' -> Double.longBitsToDouble(bits);
            default -> bits;
        };
    }

    private static boolean same(Object a, Object b) {
        if (a instanceof Ref || b instanceof Ref || a == null || b == null) {
            return a == b;
        }
        return a.equals(b);
    }
}
