package nz.rd.determino.interp.vm;

import java.util.function.BiConsumer;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.jit.AccessCode.Mode;

/**
 * Reflection's reads and writes of fields, and the program's console.
 *
 * <p>Bodies replaced by models, with the reason: Field.get, set and their eight primitive forms each way (the JDK's
 * go through accessors it makes of method handles or Unsafe offsets; here each is the field's own load or store,
 * through the processor like getfield and putfield, volatile if the field is). A primitive read by get(Object) is
 * boxed by the box's own valueOf, stepped. Not modelled: IllegalAccessException for a final or inaccessible field
 * (every access is allowed); annotations (reading one ends the run by name, at Class.getConstantPool); dynamic
 * proxies (ended by name here).
 * Method.invoke and Constructor.newInstance are in {@link InvokeNatives}. java.lang.reflect.Array's natives (get,
 * set, their primitive forms, getLength) are an array element's load or store with the same conversions.
 *
 * <p>The console: {@code nz.rd.determino.guest.Console}'s two natives. What the program prints, to either stream, is
 * the run's output ({@link Machine#stdout}) and never the host's.
 */
final class ReflectNatives {
    private ReflectNatives() {}

    private static final String[][] FORMS = {{"", "Ljava/lang/Object;"}, {"Boolean", "Z"}, {"Byte", "B"}, {"Char", "C"}, {"Short", "S"}, {"Int", "I"}, {"Long", "J"}, {"Float", "F"}, {"Double", "D"}};

    static void register(Machine vm, BiConsumer<String, Natives.Model> reg) {
        for (String[] form : FORMS) {
            char want = form[1].charAt(0);
            reg.accept("java/lang/reflect/Field.get" + form[0] + "(Ljava/lang/Object;)" + form[1], (t, a) -> access(vm, t, a, want, false));
            reg.accept("java/lang/reflect/Field.set" + form[0] + "(Ljava/lang/Object;" + form[1] + ")V", (t, a) -> access(vm, t, a, want, true));
        }
        for (String[] form : FORMS) {
            char want = form[1].charAt(0);
            reg.accept("java/lang/reflect/Array.get" + form[0] + "(Ljava/lang/Object;I)" + form[1], (t, a) -> element(vm, t, a, want, false));
            reg.accept("java/lang/reflect/Array.set" + form[0] + "(Ljava/lang/Object;I" + form[1] + ")V", (t, a) -> element(vm, t, a, want, true));
        }
        reg.accept("java/lang/reflect/Array.getLength(Ljava/lang/Object;)I", (t, a) -> {
            if (!(a[0] instanceof Arr arr)) {
                vm.throwNew(t, a[0] == null ? "java/lang/NullPointerException" : "java/lang/IllegalArgumentException", a[0] == null ? null : "Argument is not an array");
                return null;
            }
            return arr.length;
        });
        reg.accept("java/lang/reflect/Array.multiNewArray(Ljava/lang/Class;[I)Ljava/lang/Object;", (t, a) -> {
            Arr dims = (Arr) a[1];
            int[] sizes = new int[dims.length];
            Klass k = (Klass) ((Obj) a[0]).vmData;
            for (int i = 0; i < sizes.length; i++) {
                sizes[i] = (Integer) dims.peek(i);
                k = vm.arrayOf(k);
                if (sizes[i] < 0) {
                    vm.throwNew(t, "java/lang/NegativeArraySizeException", "" + sizes[i]);
                    return null;
                }
            }
            return nested(vm, t, k, sizes, 0);
        });
        reg.accept("java/lang/reflect/Proxy.newProxyInstance(Ljava/lang/ClassLoader;[Ljava/lang/Class;Ljava/lang/reflect/InvocationHandler;)Ljava/lang/Object;", (t, a) -> {
            throw vm.unmodelled("dynamic proxies (java.lang.reflect.Proxy: a class defined while the program runs, in a module and a loader)");
        });
        String console = "nz/rd/determino/guest/Console.";
        reg.accept(console + "write0(I[BII)V", (t, a) -> {
            byte[] b = new byte[(Integer) a[3]];
            for (int i = 0; i < b.length; i++) {
                b[i] = (byte) (int) (Integer) vm.access.read(t.id, new Loc((Arr) a[1], (Integer) a[2] + i), 0, Mode.PLAIN);
            }
            vm.stdout.append(new String(b, java.nio.charset.StandardCharsets.UTF_8));
            return null;
        });
        reg.accept(console + "set0(Ljava/io/PrintStream;Ljava/io/PrintStream;)V", (t, a) -> {
            Klass system = vm.klass("java/lang/System");
            system.poke(system.field("out").slot, a[0]);
            system.poke(system.field("err").slot, a[1]);
            return null;
        });
        reg.accept(console + "property0(I)Ljava/lang/String;", (t, a) -> {
            java.util.List<String> names = vm.os.propertyNames();
            return (Integer) a[0] < names.size() ? vm.intern(names.get((Integer) a[0])) : null;
        });
        reg.accept(console + "properties0(Ljava/util/Properties;)V", (t, a) -> {
            Klass system = vm.klass("java/lang/System");
            system.poke(system.field("props").slot, a[0]);
            return null;
        });
    }

    private static Object access(Machine vm, GuestThread t, Object[] a, char form, boolean write) {
        Klass.Field f = vm.natives.fieldOf((Obj) a[0]);
        char type = f.desc.charAt(0) == '[' ? 'L' : f.desc.charAt(0);
        if (f.isStatic() && !vm.ensureInit(t, f.owner)) {
            return Natives.RETRY;
        }
        if (!f.isStatic() && a[1] == null) {
            vm.throwNew(t, "java/lang/NullPointerException", null);
            return null;
        }
        if (!f.isStatic() && !((Ref) a[1]).klass.isSubclassOf(f.owner)) {
            vm.throwNew(t, "java/lang/IllegalArgumentException", "Can not get " + f.name + " on " + ((Ref) a[1]).klass.name.replace('/', '.'));
            return null;
        }
        Loc loc = new Loc(f.holder((Obj) a[1]), f.slot);
        Mode mode = f.isVolatile() ? Mode.VOLATILE : Mode.PLAIN;
        if (!vm.visible(t, loc.base, loc.index, write)) {
            return Natives.RETRY;
        }
        if (write) {
            Object v = a[2];
            char from = form;
            if (form == 'L' && type != 'L') {
                from = v == null ? 'V' : unboxed(((Obj) v).klass.name);
                v = from == 'V' ? null : vm.getField((Obj) v, "value");
            }
            Object x = type == 'L' ? v : widen(v, from, type);
            if (x == null && type != 'L' || type == 'L' && form != 'L' || type == 'L' && x != null && !((Ref) x).klass.isSubclassOf(vm.klassOfDescriptor(f.desc))) {
                vm.throwNew(t, "java/lang/IllegalArgumentException", "Can not set " + f.desc + " field " + f.owner.name.replace('/', '.') + "." + f.name);
                return null;
            }
            vm.access.write(t.id, loc, x, t.callDep, t.callDep, mode);
            return null;
        }
        Object v = vm.access.read(t.id, loc, t.callDep, mode);
        t.callDep = Math.max(t.callDep, vm.mem.lastDep());
        if (form == 'L') {
            if (type == 'L') {
                return v;
            }
            String box = box(type);
            vm.invoke.push(t, vm.klass(box).methods.get("valueOf(" + type + ")L" + box + ";"), new Object[] {v}, null);
            return Natives.CALLED;
        }
        Object x = type == 'L' ? null : widen(v, type, form);
        if (x == null) {
            vm.throwNew(t, "java/lang/IllegalArgumentException", "Attempt to get " + f.desc + " field \"" + f.owner.name.replace('/', '.') + "." + f.name + "\" with illegal data type conversion");
        }
        return x;
    }

    private static Arr nested(Machine vm, GuestThread t, Klass arrayKlass, int[] sizes, int depth) {
        Arr arr = vm.newArray(t, arrayKlass, sizes[depth]);
        for (int i = 0; depth + 1 < sizes.length && i < sizes[depth]; i++) {
            arr.poke(i, nested(vm, t, arrayKlass.component, sizes, depth + 1));
        }
        return arr;
    }

    /** java.lang.reflect.Array's get and set: the element's own load or store, with reflection's conversions. */
    private static Object element(Machine vm, GuestThread t, Object[] a, char form, boolean write) {
        if (!(a[0] instanceof Arr arr)) {
            vm.throwNew(t, a[0] == null ? "java/lang/NullPointerException" : "java/lang/IllegalArgumentException", a[0] == null ? null : "Argument is not an array");
            return null;
        }
        int i = (Integer) a[1];
        if (i < 0 || i >= arr.length) {
            vm.throwNew(t, "java/lang/ArrayIndexOutOfBoundsException", "Index " + i + " out of bounds for length " + arr.length);
            return null;
        }
        char type = arr.klass.name.charAt(1) == '[' ? 'L' : arr.klass.name.charAt(1);
        Loc loc = new Loc(arr, i);
        if (!vm.visible(t, arr, i, write)) {
            return Natives.RETRY;
        }
        if (write) {
            Object v = a[2];
            char from = form;
            if (form == 'L' && type != 'L') {
                from = v == null ? 'V' : unboxed(((Obj) v).klass.name);
                v = from == 'V' ? null : vm.getField((Obj) v, "value");
            }
            Object x = type == 'L' ? v : widen(v, from, type);
            if (x == null && type != 'L' || type == 'L' && form != 'L' || type == 'L' && x != null && !((Ref) x).klass.isSubclassOf(arr.klass.component)) {
                vm.throwNew(t, "java/lang/IllegalArgumentException", "argument type mismatch");
                return null;
            }
            vm.access.write(t.id, loc, x, t.callDep, t.callDep, Mode.PLAIN);
            return null;
        }
        Object v = vm.access.read(t.id, loc, t.callDep, Mode.PLAIN);
        t.callDep = Math.max(t.callDep, vm.mem.lastDep());
        if (form == 'L') {
            if (type == 'L') {
                return v;
            }
            String box = box(type);
            vm.invoke.push(t, vm.klass(box).methods.get("valueOf(" + type + ")L" + box + ";"), new Object[] {v}, null);
            return Natives.CALLED;
        }
        Object x = type == 'L' ? null : widen(v, type, form);
        if (x == null) {
            vm.throwNew(t, "java/lang/IllegalArgumentException", "Argument is not an array of primitive type");
        }
        return x;
    }

    /** JLS 5.1.2's widening, or null where there is none. */
    private static Object widen(Object v, char from, char to) {
        String order = "BSIJFD";
        if (from == to) {
            return v;
        }
        int f = from == 'C' ? 2 : order.indexOf(from);
        int k = order.indexOf(to);
        if (f < 0 || k < 0 || k <= (from == 'C' ? 1 : f) || v == null) {
            return null;
        }
        Number n = (Number) v;
        return switch (to) {
            case 'S', 'I' -> n.intValue();
            case 'J' -> n.longValue();
            case 'F' -> n.floatValue();
            default -> n.doubleValue();
        };
    }

    private static String box(char type) {
        return switch (type) {
            case 'Z' -> "java/lang/Boolean";
            case 'B' -> "java/lang/Byte";
            case 'C' -> "java/lang/Character";
            case 'S' -> "java/lang/Short";
            case 'I' -> "java/lang/Integer";
            case 'J' -> "java/lang/Long";
            case 'F' -> "java/lang/Float";
            default -> "java/lang/Double";
        };
    }

    private static char unboxed(String box) {
        for (char c : "ZBCSIJFD".toCharArray()) {
            if (box(c).equals(box)) {
                return c;
            }
        }
        return 'V';
    }
}
