package nz.rd.determino.interp.vm;

import java.util.function.BiConsumer;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.jit.AccessCode.Mode;
import nz.rd.determino.interp.sched.Sleep.Footprint;

/**
 * Reflection's reads and writes of array elements, and the program's console.
 *
 * <p>java.lang.reflect.Array's natives (get, set, their primitive forms, getLength) are an array element's load or
 * store, through the processor like the instructions', with reflection's conversions; a primitive read by get(Object)
 * is boxed by the box's own valueOf, stepped. Field's get and set are the JDK's own code, which goes by method handles of the field;
 * Method.invoke and Constructor.newInstance end in {@link InvokeNatives}.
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
            if (sizes.length == 0 || k.name.equals("void")) {
                vm.throwNew(t, "java/lang/IllegalArgumentException", null);
                return null;
            }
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
        String console = "nz/rd/determino/guest/Console.";
        reg.accept(console + "write0(I[BII)V", (t, a) -> {
            Klass files = vm.klass("java/io/FileDescriptor");
            Object fd = files.peek(files.field((Integer) a[0] == 1 ? "out" : "err").slot); // null: nobody has asked for it
            if (fd != null && (Integer) vm.getField((Obj) fd, "fd") == -1) {
                return null; // the program has closed it: a PrintStream swallows the error
            }
            byte[] b = new byte[(Integer) a[3]];
            for (int i = 0; i < b.length; i++) {
                b[i] = (byte) (int) (Integer) vm.access.read(t.id, new Loc((Arr) a[1], (Integer) a[2] + i), 0, Mode.PLAIN);
            }
            vm.stdout.append(new String(b, java.nio.charset.StandardCharsets.UTF_8));
            return null;
        });
        for (String stream : new String[] {"in", "out", "err"}) { // System.setIn, setOut, setErr: natives, as the fields are final
            String set = "set" + Character.toUpperCase(stream.charAt(0)) + stream.substring(1) + "0(Ljava/io/" + (stream.equals("in") ? "InputStream" : "PrintStream") + ";)V";
            reg.accept("java/lang/System." + set, (t, a) -> {
                if (!vm.visible(t, Footprint.ALL)) {
                    return Natives.RETRY;
                }
                Klass system = vm.klass("java/lang/System");
                system.poke(system.field(stream).slot, a[0]);
                return null;
            });
        }
        reg.accept(console + "in0(Ljava/io/InputStream;)V", (t, a) -> {
            Klass system = vm.klass("java/lang/System");
            system.poke(system.field("in").slot, a[0]);
            return null;
        });
        reg.accept(console + "set0(Ljava/io/PrintStream;Ljava/io/PrintStream;)V", (t, a) -> {
            Klass system = vm.klass("java/lang/System");
            system.poke(system.field("out").slot, a[0]);
            system.poke(system.field("err").slot, a[1]);
            if (system.field("initialErr") != null) {
                // Later JDKs (seen in 25) keep the first error stream too, for warnings of their own.
                system.poke(system.field("initialErr").slot, a[1]);
            }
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

    /** Whether an object is a value of this type for reflection: an instance, or a box whose value widens to a primitive type. */
    static boolean fits(Machine vm, Ref v, String desc) {
        if (desc.length() > 1) {
            return v == null || v.klass.isSubclassOf(vm.klassOfDescriptor(desc));
        }
        char from = v == null ? 'V' : unboxed(v.klass.name);
        return from != 'V' && widen(vm.getField((Obj) v, "value"), from, desc.charAt(0)) != null;
    }

    /** The box of just this primitive type with a box's value, widened: what a parameter of the type takes. */
    static Obj boxOf(Machine vm, GuestThread t, Obj v, char type) {
        Obj out = vm.newObject(t, vm.klass(box(type)));
        vm.setField(out, "value", widen(vm.getField(v, "value"), unboxed(v.klass.name), type));
        return out;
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
        // HotSpot's order: what is wrong whatever the element is told before the index.
        char type = arr.klass.name.charAt(1) == '[' ? 'L' : arr.klass.name.charAt(1);
        if (type == 'L' && form != 'L') {
            vm.throwNew(t, "java/lang/IllegalArgumentException", "Argument is not an array of primitive type");
            return null;
        }
        if (write && type != 'L' && form == 'L' && a[2] == null) {
            vm.throwNew(t, "java/lang/IllegalArgumentException", null);
            return null;
        }
        int i = (Integer) a[1];
        if (i < 0 || i >= arr.length) {
            vm.throwNew(t, "java/lang/ArrayIndexOutOfBoundsException", null);
            return null;
        }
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
            if (type == 'L' ? x != null && !((Ref) x).klass.isSubclassOf(arr.klass.component) : x == null) {
                vm.throwNew(t, "java/lang/IllegalArgumentException", type == 'L' ? "array element type mismatch" : "argument type mismatch");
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
        Object x = widen(v, type, form);
        if (x == null) {
            vm.throwNew(t, "java/lang/IllegalArgumentException", "argument type mismatch");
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
