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

    private VarHandles() {}

    static void register(Machine vm, java.util.function.BiConsumer<String, Natives.Model> reg) {
        String mh = "java/lang/invoke/MethodHandles";
        String lookup = mh + "$Lookup";
        reg.accept(mh + ".lookup()L" + lookup + ";", (t, a) -> {
            Obj l = vm.newObject(t, vm.klass(lookup));
            vm.setField(l, "lookupClass", vm.mirror(t.frames.get(t.frames.size() - 1).m.owner));
            return l;
        });
        reg.accept(mh + ".privateLookupIn(Ljava/lang/Class;L" + lookup + ";)L" + lookup + ";", (t, a) -> {
            Obj l = vm.newObject(t, vm.klass(lookup));
            vm.setField(l, "lookupClass", a[0]);
            return l;
        });
        Natives.Model find = (t, a) -> {
            Klass k = (Klass) ((Obj) a[1]).vmData;
            Klass.Field f = k.field(vm.hostString(a[2]));
            if (f == null) {
                vm.throwNew(t, "java/lang/NoSuchFieldException", vm.hostString(a[2]));
                return null;
            }
            if (f.isStatic() && !vm.ensureInit(t, f.owner)) {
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
        for (String same : new String[] {"withInvokeExactBehavior", "withInvokeBehavior"}) {
            reg.accept("java/lang/invoke/VarHandle." + same + "()Ljava/lang/invoke/VarHandle;", (t, a) -> a[0]);
        }
    }

    private static Obj handle(Machine vm, GuestThread t, Target target) {
        Obj h = vm.newObject(t, vm.klass("java/lang/invoke/VarHandle"));
        h.vmData = target;
        return h;
    }

    static Object call(Machine vm, GuestThread t, String name, String desc, Object[] a) {
        Target target = (Target) ((Obj) a[0]).vmData;
        if (target == null) {
            throw vm.unmodelled("a VarHandle made in a way the machine has no model of, used by " + name);
        }
        if (target.view != 0) {
            return view(vm, t, target, name, a);
        }
        int i = 1;
        Loc loc;
        String type;
        if (target.field != null) {
            Klass.Field f = target.field;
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
            f = v -> Interp.narrow(type, v instanceof Integer n ? (Object) (n + (Integer) x) : (Object) ((Long) v + (Long) x));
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
        int n = switch (target.view) { case 'S', 'C' -> 2; case 'I', 'F' -> 4; default -> 8; };
        if (index < 0 || index > arr.length - n) {
            vm.throwNew(t, "java/lang/IndexOutOfBoundsException", "Index " + index + " out of bounds for length " + arr.length);
            return null;
        }
        if (!vm.visible(t, arr, index, write)) {
            return Natives.RETRY;
        }
        for (int j = 1; j < n; j++) { // the other bytes, for the search's knowledge of who touches what
            if (vm.places.loud(arr, index + j)) {
                vm.places.loudAccess(t, arr, index + j, write);
            } else {
                vm.places.quietAccess(t, arr, index + j, write);
            }
        }
        if (write) {
            long bits = switch (a[3]) {
                case Float x -> Float.floatToRawIntBits(x);
                case Double x -> Double.doubleToRawLongBits(x);
                case Long x -> x;
                default -> (Integer) a[3];
            };
            for (int j = 0; j < n; j++) {
                int b = (byte) (bits >>> 8 * (target.big ? n - 1 - j : j));
                vm.access.write(t.id, new Loc(arr, index + j), b, t.callDep, t.callDep, Mode.PLAIN);
            }
            return null;
        }
        long bits = 0;
        for (int j = 0; j < n; j++) {
            long b = (Integer) vm.access.read(t.id, new Loc(arr, index + j), t.callDep, Mode.PLAIN) & 0xff;
            bits |= b << 8 * (target.big ? n - 1 - j : j);
        }
        return switch (target.view) {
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
