package nz.rd.determino.interp.vm;

import java.util.HashMap;
import java.util.Map;
import java.util.function.UnaryOperator;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.sched.Places;
import nz.rd.determino.interp.cpu.Memory;
import nz.rd.determino.interp.jit.AccessCode.Fence;
import nz.rd.determino.interp.jit.AccessCode.Mode;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.MethodNode;

/**
 * The boundary: every native method of the JDK that a run meets, and every method the JVM itself would replace (an
 * intrinsic whose Java body is not what runs), has a model here or ends the run by name. A model works on the
 * machine's own state only: the heap, the memory through the JIT's access code, the runtime, the clock, the files.
 */
final class Natives {
    interface Model {
        /** The arguments, the receiver first for an instance method. Returns the result, {@link #RETRY} or {@link #CALLED}. */
        Object call(GuestThread t, Object[] args);
    }

    /** Nothing was done: do the call again when the thread next runs (it waits, or its access isn't scheduled yet). */
    static final Object RETRY = new Object();
    /** A frame was pushed whose return value is the call's. */
    static final Object CALLED = new Object();

    private final Machine vm;
    private final Map<String, Model> models = new HashMap<>();

    Natives(Machine vm) {
        this.vm = vm;
        lang();
        unsafe();
        threads();
        misc();
        VarHandles.register(vm, this::reg);
        MoreNatives.register(vm, this::reg);
        OsNatives.register(vm, this::reg);
        NetNatives.register(vm, this::reg);
        InvokeNatives.register(vm, this::reg);
        ReflectNatives.register(vm, this::reg);
        LangNatives.register(vm, this::reg);
        StackWalkNatives.register(vm, this::reg);
        ClassNatives.register(vm, this::reg);
        LoaderNatives.register(vm, this::reg);
        ThreadNatives.register(vm, this::reg);
    }

    /** The models that are there only for some operating systems or some JDKs, registered once the machine has its system and its classes' source. */
    void systemIsKnown() {
        OsNatives.registerForSystem(vm, this::reg);
        ClassNatives.registerForJdk(vm, this::reg);
    }

    Model model(Klass.Method m) {
        if (!m.modelLooked) {
            m.modelLooked = true;
            m.model = models.get(m.key());
            if (m.model == null && m.isNative() && m.name.equals("registerNatives")) {
                m.model = (t, a) -> null;
            }
            if (m.model != null) {
                Model inner = m.model;
                String key = m.key();
                m.model = (t, a) -> {
                    vm.met(key);
                    return inner.call(t, a);
                };
            }
        }
        return m.model;
    }

    private void reg(String key, Model m) {
        models.put(key, m);
    }

    private static int bool(boolean b) {
        return b ? 1 : 0;
    }

    private Klass klassOf(Object mirror) {
        return (Klass) ((Obj) mirror).vmData;
    }

    // ---- java.lang ----

    private void lang() {
        reg("java/lang/Object.getClass()Ljava/lang/Class;", (t, a) -> vm.mirror(((Ref) a[0]).klass));
        reg("java/lang/Object.hashCode()I", (t, a) -> identityHash(t, (Ref) a[0]));
        reg("java/lang/System.identityHashCode(Ljava/lang/Object;)I", (t, a) -> a[0] == null ? (Object) 0 : identityHash(t, (Ref) a[0]));
        reg("java/lang/Object.clone()Ljava/lang/Object;", (t, a) -> {
            Ref from = (Ref) a[0];
            if (!(from instanceof Arr) && !from.klass.isSubclassOf(vm.klass("java/lang/Cloneable"))) {
                vm.throwNew(t, "java/lang/CloneNotSupportedException", from.klass.name.replace('/', '.'));
                return null;
            }
            int n = from instanceof Arr arr ? arr.length : ((Obj) from).fields.length;
            Loc.Holder src = (Loc.Holder) from;
            // The copy is new and nobody else's; what is copied is read as the thread's own plain loads.
            Object[] values = new Object[n];
            vm.early.range(t, src, 0, n, false);
            if (vm.concurrent) {
                boolean loud = false;
                for (int i = 0; i < n && !loud; i++) {
                    loud = vm.places.loud(src, i);
                }
                if (loud && !vm.visible(t, nz.rd.determino.interp.sched.Sleep.Footprint.ALL)) {
                    return RETRY;
                }
                for (int i = 0; i < n; i++) {
                    if (loud) {
                        Ledger.accounted(src, i, false);
                        vm.places.loudAccess(t, src, i, false);
                    } else {
                        Ledger.accounted(src, i, false);
                        vm.places.quietAccess(t, src, i, false);
                    }
                    values[i] = nz.rd.determino.interp.cpu.Late.value(vm.access.read(t.id, new Loc(src, i), 0, Mode.PLAIN));
                }
            } else {
                for (int i = 0; i < n; i++) {
                    values[i] = src.peek(i);
                }
            }
            Loc.Holder copy = from instanceof Arr arr ? vm.newArray(t, arr.klass, n) : vm.newObject(t, from.klass);
            for (int i = 0; i < n; i++) {
                copy.poke(i, values[i]);
            }
            return copy;
        });
        reg("java/lang/Object.notify()V", (t, a) -> notify(t, (Ref) a[0], false));
        reg("java/lang/Object.notifyAll()V", (t, a) -> notify(t, (Ref) a[0], true));
        reg("java/lang/Object.wait0(J)V", (t, a) -> waitOn(t, (Ref) a[0], (Long) a[1]));

        reg("java/lang/Class.desiredAssertionStatus0(Ljava/lang/Class;)Z", (t, a) -> 0);
        reg("java/lang/Class.getPermittedSubclasses0()[Ljava/lang/Class;", (t, a) -> {
            Klass k = klassOf(a[0]);
            if (k.node == null || k.node.permittedSubclasses == null || k.node.permittedSubclasses.isEmpty()) {
                return null;
            }
            Arr out = vm.newArray(t, vm.klass("[Ljava/lang/Class;"), k.node.permittedSubclasses.size());
            for (int i = 0; i < out.length; i++) {
                out.poke(i, vm.mirror(vm.klass(k.node.permittedSubclasses.get(i))));
            }
            return out;
        });
        reg("java/lang/Class.getInterfaces0()[Ljava/lang/Class;", (t, a) -> {
            Klass k = klassOf(a[0]);
            Arr out = vm.newArray(t, vm.klass("[Ljava/lang/Class;"), k.interfaces.size());
            for (int i = 0; i < k.interfaces.size(); i++) {
                out.poke(i, vm.mirror(k.interfaces.get(i)));
            }
            return out;
        });
        reg("java/lang/Class.desiredAssertionStatus()Z", (t, a) -> 0);
        reg("java/lang/Class.getPrimitiveClass(Ljava/lang/String;)Ljava/lang/Class;", (t, a) -> {
            String n = vm.hostString(a[0]);
            char d = switch (n) {
                case "boolean" -> 'Z';
                case "byte" -> 'B';
                case "char" -> 'C';
                case "short" -> 'S';
                case "int" -> 'I';
                case "long" -> 'J';
                case "float" -> 'F';
                case "double" -> 'D';
                default -> 'V';
            };
            return vm.mirror(vm.primitive(d));
        });
        reg("java/lang/Class.isArray()Z", (t, a) -> bool(klassOf(a[0]).isArray()));
        reg("java/lang/Class.isPrimitive()Z", (t, a) -> bool(klassOf(a[0]).primitive));
        reg("java/lang/Class.isInterface()Z", (t, a) -> bool(klassOf(a[0]).isInterface()));
        reg("java/lang/Class.isHidden()Z", (t, a) -> bool(klassOf(a[0]).name.contains("$$Lambda+0x"))); // a lambda's class
        reg("java/lang/Class.isRecord0()Z", (t, a) -> bool(klassOf(a[0]).node != null && klassOf(a[0]).node.recordComponents != null));
        reg("java/lang/Class.getRecordComponents0()[Ljava/lang/reflect/RecordComponent;", (t, a) -> {
            Klass k = klassOf(a[0]);
            var parts = k.node.recordComponents;
            Arr out = vm.newArray(t, vm.arrayOf(vm.klass("java/lang/reflect/RecordComponent")), parts.size());
            for (int i = 0; i < parts.size(); i++) {
                Obj o = vm.newObject(t, vm.klass("java/lang/reflect/RecordComponent"));
                vm.setField(o, "clazz", vm.mirror(k));
                vm.setField(o, "name", vm.intern(parts.get(i).name));
                vm.setField(o, "type", vm.mirror(vm.klassOfDescriptor(parts.get(i).descriptor)));
                ClassNatives.ofComponent(vm, t, o, k, parts.get(i).name);
                ((Object[]) out.data)[i] = o;
            }
            return out;
        });
        reg("java/lang/Class.getSuperclass()Ljava/lang/Class;", (t, a) -> {
            Klass k = klassOf(a[0]);
            return k.superKlass == null || k.isInterface() ? null : vm.mirror(k.superKlass);
        });
        reg("java/lang/Class.getModifiers()I", (t, a) -> {
            Klass k = klassOf(a[0]);
            // A member class's modifiers are those its declaration has, kept in the InnerClasses attribute (JVMS 4.7.6): static, private and protected are only there.
            if (k.isArray()) {
                // An array is as visible as the class of its elements, and is final and abstract.
                Klass element = k;
                while (element.isArray()) {
                    element = element.component;
                }
                var of = innerClass(element);
                int visible = element.node == null ? Opcodes.ACC_PUBLIC : (of != null ? of.access : element.node.access) & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED);
                return visible | Opcodes.ACC_FINAL | Opcodes.ACC_ABSTRACT;
            }
            var inner = innerClass(k);
            return k.node == null ? Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_ABSTRACT : inner != null ? inner.access & 0x761f : k.node.access & 0x7611; // without ACC_SUPER, which is no modifier
        });
        reg("java/lang/Class.isAssignableFrom(Ljava/lang/Class;)Z", (t, a) -> bool(klassOf(a[1]).isSubclassOf(klassOf(a[0]))));
        reg("java/lang/Class.isInstance(Ljava/lang/Object;)Z", (t, a) -> bool(a[1] != null && ((Ref) a[1]).klass.isSubclassOf(klassOf(a[0]))));
        reg("java/lang/Class.initClassName()Ljava/lang/String;", (t, a) -> {
            Klass k = klassOf(a[0]);
            Obj s = vm.intern(k.name.replace('/', '.').replace("$$Lambda+0x", "$$Lambda/0x")); // as a hidden class's name is told
            vm.setField((Obj) a[0], "name", s);
            return s;
        });
        // A local or anonymous class says where it was written (the EnclosingMethod attribute, JVMS 4.7.7): the class,
        // and the method's name and descriptor when it was written inside a method and not an initializer.
        reg("java/lang/Class.getEnclosingMethod0()[Ljava/lang/Object;", (t, a) -> {
            Klass k = klassOf(a[0]);
            if (k.node == null || k.node.outerClass == null) {
                return null;
            }
            Arr out = vm.newArray(t, vm.klass("[Ljava/lang/Object;"), 3);
            Object[] parts = (Object[]) out.data;
            parts[0] = vm.mirror(vm.klass(k.node.outerClass));
            parts[1] = k.node.outerMethod == null ? null : vm.intern(k.node.outerMethod);
            parts[2] = k.node.outerMethodDesc == null ? null : vm.intern(k.node.outerMethodDesc);
            return out;
        });
        reg("java/lang/Class.getDeclaringClass0()Ljava/lang/Class;", (t, a) -> {
            Klass k = klassOf(a[0]);
            var inner = innerClass(k);
            return inner == null || inner.outerName == null ? null : vm.mirror(vm.klass(inner.outerName));
        });
        reg("java/lang/Class.getSimpleBinaryName0()Ljava/lang/String;", (t, a) -> {
            var inner = innerClass(klassOf(a[0]));
            return inner == null || inner.innerName == null ? null : vm.intern(inner.innerName);
        });
        reg("java/lang/Class.forName0(Ljava/lang/String;ZLjava/lang/ClassLoader;Ljava/lang/Class;)Ljava/lang/Class;", (t, a) -> {
            // What a JVM takes for a name here (the grid probe.grid.Objects holds each case to a real one): a class's
            // binary name with dots, or an array's descriptor with dots. A name with a slash is refused as it was
            // given; one that is no name once its dots are slashes is refused in that form; a primitive type's name
            // is a name no loader has a class for; an array whose element class is missing is refused by that
            // class's name; with no loader given, by the whole name in its form with slashes.
            String given = vm.hostString(a[0]);
            String name = given.replace('.', '/');
            String element = name.replaceFirst("^\\[+", "");
            boolean array = element.length() < name.length();
            boolean legal = array
                    ? element.matches("[ZBCSIJFD]|L[^;\\[]+;")
                    : !name.isEmpty() && !name.contains(";") && !name.contains("[");
            if (given.contains("/") || !legal) {
                vm.throwNew(t, "java/lang/ClassNotFoundException", given.contains("/") ? given : name);
                return null;
            }
            boolean ofClasses = !array || element.length() > 1;
            String wanted = !array ? name : ofClasses ? element.substring(1, element.length() - 1) : null;
            if (ofClasses && LoaderNatives.kind(a[2]) == null) {
                LoaderNatives.ask(vm, t, (Obj) a[2], wanted.replace('/', '.'), name.length() - element.length(), (Integer) a[1] != 0);
                return CALLED;
            }
            Klass k;
            try {
                if (ofClasses && (vm.klasses.get(wanted) != null || vm.source.find(wanted) != null) && !LoaderNatives.reaches(vm, a[2], wanted)) {
                    throw new Machine.GuestError("java/lang/NoClassDefFoundError", wanted);
                }
                if (array && ofClasses) {
                    vm.klass(wanted);
                }
                k = vm.klass(name);
            } catch (Machine.GuestError e) {
                // A class asked for by name and not found is the checked exception, not the linkage error.
                vm.throwNew(t, "java/lang/ClassNotFoundException", a[2] == null ? name : array ? wanted.replace('/', '.') : given);
                return null;
            }
            if (k.primitive) {
                vm.throwNew(t, "java/lang/ClassNotFoundException", given);
                return null;
            }
            if ((Integer) a[1] != 0 && !vm.ensureInit(t, k)) {
                return RETRY;
            }
            return vm.mirror(k);
        });

        reg("java/lang/System.arraycopy(Ljava/lang/Object;ILjava/lang/Object;II)V", (t, a) -> arraycopy(t, a));
        reg("nz/rd/determino/guest/Search.from()V", (t, a) -> {
            vm.chooser.open(true);
            // In a world where things happen by themselves, the stretch begins with a point at which they can.
            if (vm.events.on() && !vm.visible(t)) {
                return RETRY;
            }
            return null;
        });
        reg("nz/rd/determino/guest/Search.until()V", (t, a) -> {
            vm.chooser.open(false);
            return null;
        });
        reg("java/lang/System.nanoTime()J", (t, a) -> vm.events.readsClock(t) ? (Object) vm.os.clock.nanoTime() : RETRY);
        reg("java/lang/System.currentTimeMillis()J", (t, a) -> vm.events.readsClock(t) ? (Object) vm.os.clock.currentTimeMillis() : RETRY);
        reg("jdk/internal/misc/VM.getNanoTimeAdjustment(J)J", (t, a) -> vm.events.readsClock(t) ? (Object) vm.os.clock.wallNanosFrom((Long) a[0]) : RETRY);
        reg("sun/management/VMManagementImpl.getStartupTime()J", (t, a) -> nz.rd.determino.interp.os.Clock.startMillis());
        reg("sun/management/VMManagementImpl.getUptime0()J", (t, a) -> vm.events.readsClock(t) ? (Object) (vm.os.clock.nanoTime() / 1_000_000) : RETRY);
        reg("java/lang/System.gc()V", (t, a) -> {
            if (vm.chooser.choose("collect", 2) == 1) {
                vm.collector.collect();
            }
            return null;
        });
        reg("java/lang/Runtime.gc()V", models.get("java/lang/System.gc()V"));
        reg("java/lang/String.intern()Ljava/lang/String;", (t, a) -> vm.mayIntern(t, vm.hostString(a[0]), false) ? vm.internObj((Obj) a[0]) : RETRY);
        reg("java/lang/StringUTF16.isBigEndian()Z", (t, a) -> 0);
        reg("java/lang/Float.floatToRawIntBits(F)I", (t, a) -> Float.floatToRawIntBits((Float) a[0]));
        reg("java/lang/Float.intBitsToFloat(I)F", (t, a) -> Float.intBitsToFloat((Integer) a[0]));
        reg("java/lang/Double.doubleToRawLongBits(D)J", (t, a) -> Double.doubleToRawLongBits((Double) a[0]));
        reg("java/lang/Double.longBitsToDouble(J)D", (t, a) -> Double.longBitsToDouble((Long) a[0]));
        // The text a JVM works out from the code at the place of the throw ("Cannot invoke ... because ... is null").
        // The machine has none yet: it is HotSpot with -XX:-ShowCodeDetailsInExceptionMessages, where the message of
        // a NullPointerException the JVM throws is null.
        reg("java/lang/NullPointerException.getExtendedNPEMessage()Ljava/lang/String;", (t, a) -> null);
        reg("java/lang/Throwable.fillInStackTrace(I)Ljava/lang/Throwable;", (t, a) -> {
            vm.thrownAt.put((Ref) a[0], vm.stack(t, 14));
            LangNatives.fill(vm, t, (Obj) a[0]);
            if (Boolean.getBoolean("interp.throws")) {
                System.err.println("thrown: " + a[0] + "\n" + vm.stack(t, 14));
            }
            return a[0];
        });
        reg("java/lang/StackTraceElement.initStackTraceElements([Ljava/lang/StackTraceElement;Ljava/lang/Object;I)V", (t, a) -> null);
        reg("java/lang/StrictMath.sqrt(D)D", (t, a) -> StrictMath.sqrt((Double) a[0]));
        reg("java/lang/StrictMath.log(D)D", (t, a) -> StrictMath.log((Double) a[0]));
        reg("java/lang/StrictMath.pow(DD)D", (t, a) -> StrictMath.pow((Double) a[0], (Double) a[1]));
        reg("java/lang/reflect/Array.newArray(Ljava/lang/Class;I)Ljava/lang/Object;", (t, a) -> {
            if (klassOf(a[0]).name.equals("void")) {
                vm.throwNew(t, "java/lang/IllegalArgumentException", null);
                return null;
            }
            if ((Integer) a[1] < 0) {
                vm.throwNew(t, "java/lang/NegativeArraySizeException", "" + a[1]);
                return null;
            }
            return vm.newArray(t, vm.arrayOf(klassOf(a[0])), (Integer) a[1]);
        });
    }

    static org.objectweb.asm.tree.InnerClassNode innerClass(Klass k) {
        if (k.node != null) {
            for (var i : k.node.innerClasses) {
                if (i.name.equals(k.name)) {
                    return i;
                }
            }
        }
        return null;
    }

    private Object identityHash(GuestThread t, Ref r) {
        if (!vm.mayTakeHash(t, r)) {
            return RETRY;
        }
        if (r.hash == 0) {
            r.hash = vm.identityHashes++ * 0x9E3779B1 >>> 1 | 1;
        }
        return r.hash;
    }

    /** An array's kind as HotSpot's arraycopy messages give it: "int[]" for an array of ints, "object array[]" for one of references. */
    private static String copyKind(Arr a, String inBrackets) {
        String n = a.klass.name;
        String element = n.length() == 2 ? org.objectweb.asm.Type.getType(n.substring(1)).getClassName() : "object array";
        return element + "[" + inBrackets + "]";
    }

    /** A class's name as the Java language writes it: java.lang.String, int[][]. */
    private static String languageName(Klass k) {
        return k.name.startsWith("[") ? org.objectweb.asm.Type.getType(k.name).getClassName() : k.name.replace('/', '.');
    }

    private Object arraycopy(GuestThread t, Object[] a) {
        // The checks, in the order a JVM makes them, with its words (the grid probe.grid.Objects holds them to a real one).
        if (a[0] == null || a[2] == null) {
            vm.throwNew(t, "java/lang/NullPointerException", null);
            return null;
        }
        for (int which : new int[] {0, 2}) {
            if (!(a[which] instanceof Arr)) {
                vm.throwNew(t, "java/lang/ArrayStoreException", "arraycopy: " + (which == 0 ? "source" : "destination") + " type " + languageName(((Ref) a[which]).klass) + " is not an array");
                return null;
            }
        }
        Arr src = (Arr) a[0];
        Arr dst = (Arr) a[2];
        int sp = (Integer) a[1];
        int dp = (Integer) a[3];
        int n = (Integer) a[4];
        boolean references = src.data instanceof Object[];
        if (references != dst.data instanceof Object[] || (!references && !src.klass.name.equals(dst.klass.name))) {
            vm.throwNew(t, "java/lang/ArrayStoreException", "arraycopy: type mismatch: can not copy " + copyKind(src, "") + " into " + copyKind(dst, ""));
            return null;
        }
        String out = sp < 0 ? "source index " + sp + " out of bounds for " + copyKind(src, "" + src.length)
                : dp < 0 ? "destination index " + dp + " out of bounds for " + copyKind(dst, "" + dst.length)
                : n < 0 ? "length " + n + " is negative"
                : (long) sp + n > src.length ? "last source index " + ((long) sp + n) + " out of bounds for " + copyKind(src, "" + src.length)
                : (long) dp + n > dst.length ? "last destination index " + ((long) dp + n) + " out of bounds for " + copyKind(dst, "" + dst.length) : null;
        if (out != null) {
            vm.throwNew(t, "java/lang/ArrayIndexOutOfBoundsException", "arraycopy: " + out);
            return null;
        }
        // An element that the destination may not hold stops the copy there; those before it stay copied.
        boolean checked = references && !src.klass.component.isSubclassOf(dst.klass.component);
        String mismatch = "arraycopy: element type mismatch: can not cast one of the elements of " + languageName(src.klass) + " to the type of the destination array, " + languageName(dst.klass.component);
        if (!vm.concurrent) {
            vm.early.range(t, src, sp, n, false);
            vm.early.range(t, dst, dp, n, true);
            if (checked) {
                for (int i = 0; i < n; i++) {
                    Ref r = (Ref) ((Object[]) src.data)[sp + i];
                    if (r != null && !r.klass.isSubclassOf(dst.klass.component)) {
                        System.arraycopy(src.data, sp, dst.data, dp, i);
                        vm.throwNew(t, "java/lang/ArrayStoreException", mismatch);
                        return null;
                    }
                }
            }
            System.arraycopy(src.data, sp, dst.data, dp, n);
            return null;
        }
        // With other threads about, the copy is the loads and stores its code makes, in that code's order
        // (jit.CopyCode), each one an access another thread may come before or after.
        if (t.copy == null) {
            t.copy = new GuestThread.Copy(vm.copies.plan(src.klass.name.charAt(1), n, src == dst && dp > sp && dp < sp + n), new Object[2 * n + 1]);
        }
        GuestThread.Copy copy = t.copy;
        while (copy.at < copy.plan.size()) {
            nz.rd.determino.interp.jit.CopyCode.Access x = copy.plan.get(copy.at);
            Arr array = x.store() ? dst : src;
            int index = (x.store() ? dp : sp) + x.index();
            if (!vm.visible(t, array, index, x.store())) {
                return RETRY;
            }
            if (x.store()) {
                if (checked && copy.loaded[x.slot()] instanceof Ref r && !r.klass.isSubclassOf(dst.klass.component)) {
                    t.copy = null;
                    vm.throwNew(t, "java/lang/ArrayStoreException", mismatch);
                    return null;
                }
                vm.access.write(t.id, new Loc(dst, index), copy.loaded[x.slot()], 0, 0, Mode.PLAIN);
            } else {
                copy.loaded[x.slot()] = vm.access.read(t.id, new Loc(src, index), 0, Mode.PLAIN);
            }
            copy.at++;
        }
        t.copy = null;
        return null;
    }

    // ---- monitors' wait and notify (the spec's java-monitors-threads.md) ----

    private Object notify(GuestThread t, Ref r, boolean all) {
        if (!vm.visible(t, r, -1, true)) {
            return RETRY;
        }
        Monitor m = vm.monitor(r);
        if (m.owner != t) {
            vm.throwNew(t, "java/lang/IllegalMonitorStateException", "current thread is not owner");
            return null;
        }
        Ledger.touched(r, Places.MONITOR, true);
        while (!m.waiters.isEmpty()) {
            int pick = all || m.waiters.size() == 1 ? 0 : vm.chooser.choose("notify", m.waiters.size());
            m.waiters.remove(pick).notified = true;
            if (!all) {
                break;
            }
        }
        return null;
    }

    private Object waitOn(GuestThread t, Ref r, long millis) {
        if (millis < 0) {
            vm.throwNew(t, "java/lang/IllegalArgumentException", "timeout value is negative");
            return null;
        }
        Monitor m = vm.monitor(r);
        if (t.waitingOn == null) {
            // Interrupted already, the wait throws at once and clears the status: the step touches that too.
            if (!(t.interrupted ? vm.visible(t, java.util.List.of(new Loc(r, Places.MONITOR), interruptStatus(t)), true) : vm.visible(t, r, Places.MONITOR, true))) {
                return RETRY;
            }
            if (m.owner != t) {
                vm.throwNew(t, "java/lang/IllegalMonitorStateException", "current thread is not owner");
                return null;
            }
            if (t.interrupted) {
                clearInterrupt(t);
                vm.throwNew(t, "java/lang/InterruptedException", null);
                return null;
            }
            // Give the monitor up whole, and wait: for a notify, an interrupt or the time.
            t.waitingOn = m;
            t.waitCount = m.count;
            t.notified = false;
            m.count = 1;
            m.inflated = true;
            vm.exit(t, r);
            Ledger.touched(r, Places.MONITOR, true);
            m.waiters.add(t);
            t.deadline = millis > 0 ? vm.os.clock.peekNanos() + millis * 1_000_000 : -1;
            vm.block(t, "a notify on " + r, GuestThread.Waits.WAIT, () -> (t.notified || t.interrupted) && vm.canBeTaken(m));
            vm.goingOnTouches(t, t.object, interruptStatus(t).index, true); // ended by an interrupt, it clears the status
            return RETRY;
        }
        // Woken: the monitor is free (the blocker saw to it, or the time ran out and it may not be).
        Ledger.touched(r, Places.MONITOR, true);
        if (!vm.canBeTaken(m)) {
            t.timedOut = false;
            t.deadline = -1;
            m.waiters.remove(t); // whether by a notify is kept: one that was interrupted is told so once it has the monitor
            vm.block(t, "monitor of " + r, GuestThread.Waits.MONITOR, () -> vm.canBeTaken(m));
            vm.goingOnTouches(t, t.object, interruptStatus(t).index, true);
            return RETRY;
        }
        m.waiters.remove(t);
        t.timedOut = false;
        t.deadline = -1;
        vm.enter(t, r); // while waitingOn still says so: back from a wait is through the runtime
        t.waitingOn = null;
        m.count = t.waitCount;
        if (t.interrupted && !t.notified) {
            vm.touch(t, t.object, interruptStatus(t).index, true);
            clearInterrupt(t);
            vm.throwNew(t, "java/lang/InterruptedException", null);
        }
        return null;
    }

    // ---- threads ----

    private void threads() {
        reg("java/lang/Thread.currentThread()Ljava/lang/Thread;", (t, a) -> t.object);
        reg("java/lang/Thread.currentCarrierThread()Ljava/lang/Thread;", (t, a) -> t.object);
        // Virtual threads are the JDK's own for a JVM without continuations: each has a thread of the machine to itself.
        reg("jdk/internal/vm/ContinuationSupport.isSupported0()Z", (t, a) -> 0);
        reg("java/lang/Thread.start0()V", (t, a) -> {
            if (!vm.earlyDone(t)) {
                return RETRY;
            }
            Obj thread = (Obj) a[0];
            vm.setField(thread, "eetop", 1L);
            vm.start(t, thread);
            return null;
        });
        // Thread.join() without a time, in place of its body (a wait on the Thread object until isAlive() is false):
        // the joiner goes on once the thread has ended, and has then seen all that the thread did. Its waiting shows to
        // nobody, so it is no step of the schedule; -Dinterp.stepJoin=true steps the JDK's own body instead.
        if (!Boolean.getBoolean("interp.stepJoin")) {
            reg("java/lang/Thread.join()V", (t, a) -> {
                GuestThread target = (GuestThread) ((Obj) a[0]).vmData;
                if (target == null || !target.started) {
                    return null;
                }
                // A thread that has ended is not waited for, and only a wait asks for an interrupt. One that has ended by
                // the time an interrupted joiner goes on: the joiner may as well have come only now.
                if (t.interrupted) {
                    // Which of the two it is hangs on the other's end, and the status may be cleared: a step that touches both,
                    // whatever comes of it. Without the end named, no search tried the other order (GridTest.anInterruptedJoinHasTwoAnswers).
                    Loc end = new Loc(target.object, target.object.klass.field("eetop").slot);
                    if (!vm.visible(t, java.util.List.of(end, interruptStatus(t)), true)) {
                        return RETRY;
                    }
                }
                if (t.interrupted && !target.ended) {
                    clearInterrupt(t);
                    vm.throwNew(t, "java/lang/InterruptedException", null);
                    return null;
                }
                if (!target.ended) {
                    vm.block(t, "the end of " + target, GuestThread.Waits.WAIT, () -> target.ended || t.interrupted);
                    return RETRY;
                }
                vm.joined(t, target);
                return null;
            });
        }
        reg("java/lang/Thread.yield0()V", (t, a) -> vm.letsOthersGo(t) ? null : RETRY);
        // Thread.getState: what the thread is doing now, read off the machine. A real JVM keeps a word that the thread
        // writes as it begins and ends each wait, and this reads it; here the reading is a step that is ordered
        // against every other step (it touches everything), so each state the other thread passes through at one of
        // its own steps can be seen. The JDK's own body would read the word, which is only kept for started and ended.
        reg("java/lang/Thread.getState()Ljava/lang/Thread$State;", (t, a) -> {
            Klass states = vm.klass("java/lang/Thread$State");
            if (!vm.ensureInit(t, states)) {
                return RETRY;
            }
            GuestThread of = (GuestThread) ((Obj) a[0]).vmData;
            if (of != null && of != t && !vm.visible(t, nz.rd.determino.interp.sched.Sleep.Footprint.ALL)) {
                return RETRY;
            }
            if (of != null && of.ended) {
                vm.joined(t, of); // who finds a thread ended comes after all it did (JLS 17.4.4)
            }
            return states.statics[states.field(of == null ? "NEW" : of.state()).slot];
        });
        reg("java/lang/Thread.onSpinWait()V", (t, a) -> vm.letsOthersGo(t) ? null : RETRY);
        reg("java/lang/Thread.holdsLock(Ljava/lang/Object;)Z", (t, a) -> {
            if (a[0] == null) {
                vm.throwNew(t, "java/lang/NullPointerException", null);
                return CALLED;
            }
            return bool(vm.monitor((Ref) a[0]).owner == t);
        });
        reg("java/lang/Thread.setPriority0(I)V", (t, a) -> null);
        reg("java/lang/Thread.setNativeName(Ljava/lang/String;)V", (t, a) -> null);
        reg("java/lang/Thread.ensureMaterializedForStackWalk(Ljava/lang/Object;)V", (t, a) -> null);
        reg("java/lang/Thread.getNextThreadIdOffset()J", (t, a) -> 0L);
        reg("java/lang/Thread$ThreadIdentifiers.next()J", (t, a) -> t.stableId == 0 ? 1000L + ++t.named : (long) t.stableId << 32 | ++t.named); // no two alike, and the same in whatever order threads run
        reg("java/lang/Thread.scopedValueCache()[Ljava/lang/Object;", (t, a) -> null);
        reg("java/lang/Thread.setScopedValueCache([Ljava/lang/Object;)V", (t, a) -> null);
        reg("java/lang/Thread.interrupt0()V", (t, a) -> {
            GuestThread target = (GuestThread) ((Obj) a[0]).vmData;
            if (target != null) {
                Ledger.touched(target.permitWord, 0, true); // the interrupt wakes a parked, sleeping or waiting thread
                target.interrupted = true;
                target.permit = true;
            }
            return null;
        });
        reg("java/lang/Thread.clearInterruptEvent()V", (t, a) -> {
            t.interrupted = false;
            return null;
        });
        reg("java/lang/Thread.sleep0(J)V", (t, a) -> sleep(t, (Long) a[0]));
        reg("java/lang/Thread.sleepNanos0(J)V", (t, a) -> sleep(t, (Long) a[0]));
        reg("jdk/internal/misc/Unsafe.park(ZJ)V", (t, a) -> park(t, (Integer) a[1] != 0, (Long) a[2]));
        reg("jdk/internal/misc/Unsafe.unpark(Ljava/lang/Object;)V", (t, a) -> {
            GuestThread target = a[1] == null ? null : (GuestThread) ((Obj) a[1]).vmData;
            if (target != null && !vm.visible(t, target.permitWord, 0, true)) {
                return RETRY;
            }
            if (target != null) {
                Ledger.touched(target.permitWord, 0, true);
                target.permit = true;
                vm.access.write(t.id, target.permitWord.loc(), 1, 0, 0, Mode.VOLATILE);
            }
            return null;
        });
        reg("java/security/AccessController.getStackAccessControlContext()Ljava/security/AccessControlContext;", (t, a) -> null);
        reg("java/security/AccessController.getInheritedAccessControlContext()Ljava/security/AccessControlContext;", (t, a) -> null);
        reg("java/security/AccessController.ensureMaterializedForStackWalk(Ljava/lang/Object;)V", (t, a) -> null);
    }

    /** A sleep ends when its time has passed, and time passes when nothing else can happen. */
    /** The interrupt status is cleared where InterruptedException is thrown: the machine's note of it, and the Thread's own volatile field. */
    /** A thread's interrupt status as a place: the Thread's own volatile field, which other threads read and write. */
    private static Loc interruptStatus(GuestThread t) {
        return new Loc(t.object, t.object.klass.field("interrupted").slot);
    }

    private void clearInterrupt(GuestThread t) {
        t.interrupted = false;
        vm.access.write(t.id, new Loc(t.object, t.object.klass.field("interrupted").slot), 0, 0, 0, Mode.VOLATILE);
    }

    private Object sleep(GuestThread t, long nanos) {
        Ledger.touched(t.permitWord, 0, false); // whether it has been interrupted
        if (t.interrupted) {
            // An interrupt, before the sleep or during it, ends it (Thread.sleep's contract): the status is cleared,
            // which is a write of the Thread's field that another thread may be reading (isInterrupted).
            if (!vm.visible(t, t.object, interruptStatus(t).index, true)) {
                return RETRY;
            }
            clearInterrupt(t);
            t.timedOut = false;
            t.deadline = -1;
            vm.throwNew(t, "java/lang/InterruptedException", t.virtual() ? null : "sleep interrupted");
            return null;
        }
        if (t.timedOut) {
            t.timedOut = false;
            t.deadline = -1;
            return null;
        }
        if (!vm.visible(t)) {
            return RETRY;
        }
        t.deadline = vm.os.clock.peekNanos() + Math.max(nanos, 1);
        vm.block(t, "its sleep to end", GuestThread.Waits.SLEEP, () -> t.interrupted);
        return RETRY;
    }

    /**
     * Parking (the spec's waiting.md): a thread with a permit takes it and goes on; one without waits for an unpark,
     * an interrupt or its time limit. A return for no reason, which the API allows, is one of the world's moves
     * (World.wakes, Events.offer): it goes the way a time limit running out goes, with no time passed.
     */
    private Object park(GuestThread t, boolean absolute, long time) {
        if (t.timedOut) {
            t.timedOut = false;
            t.deadline = -1;
            return null;
        }
        if (!vm.visible(t, t.permitWord, 0, true)) {
            return RETRY;
        }
        Ledger.touched(t.permitWord, 0, true);
        if (t.permit || t.interrupted) {
            t.permit = false;
            t.deadline = -1;
            vm.access.update(t.id, t.permitWord.loc(), 0, 0, old -> 0, Mode.VOLATILE);
            return null;
        }
        t.deadline = time == 0 && !absolute ? -1 : absolute ? vm.os.clock.nanosAtWall(time) : vm.os.clock.peekNanos() + time;
        vm.block(t, GuestThread.AN_UNPARK, GuestThread.Waits.PARK, () -> t.permit || t.interrupted);
        return RETRY;
    }

    // ---- Unsafe: every access mode, through the JIT's code for it ----

    private static final long STATIC = 1L << 40;

    private long offsetOf(Klass.Field f) {
        return 16 + 8L * f.slot + (f.isStatic() ? STATIC : 0);
    }

    /** A copy between arrays of different types, lowest byte first, as one step: a real one is made of parts, which another thread may come between. */
    /** {@code turned}: the bytes are taken in groups of so many, each group back to front; 1: as they are. */
    private Object copyBytes(GuestThread t, Arr from, long at, Arr to, long into, long length, int turned) {
        int read = scale(from.klass);
        int written = scale(to.klass);
        if (into % written != 0 || length % written != 0 || length % turned != 0) {
            throw vm.unmodelled("a copy of part of an array's element (Unsafe.copyMemory)");
        }
        if (!vm.visible(t, nz.rd.determino.interp.sched.Sleep.Footprint.ALL)) {
            return RETRY;
        }
        for (long i = 0; i < length; i += written) {
            long bits = 0;
            for (int j = 0; j < written; j++) {
                long k = i + j; // the byte of the copy; taken from its group's other end where groups are turned
                long from1 = at + k - k % turned + (turned - 1 - k % turned);
                long element = bits(vm.access.read(t.id, new Loc(from, (int) (from1 / read)), 0, Mode.PLAIN));
                bits |= (element >>> 8 * (from1 % read) & 0xff) << 8 * j;
            }
            vm.access.write(t.id, new Loc(to, (int) ((into + i) / written)), value(to.klass.name.charAt(1), bits), 0, 0, Mode.PLAIN);
        }
        return null;
    }

    private static long bits(Object v) {
        return v instanceof Float f ? Float.floatToRawIntBits(f) : v instanceof Double d ? Double.doubleToRawLongBits(d) : ((Number) v).longValue();
    }

    private static Object value(char type, long bits) {
        return switch (type) {
            case 'J' -> bits;
            case 'D' -> Double.longBitsToDouble(bits);
            case 'F' -> Float.intBitsToFloat((int) bits);
            default -> Interp.narrow(String.valueOf(type), (int) bits);
        };
    }

    private static int scale(Klass arrayKlass) {
        return switch (arrayKlass.name.charAt(1)) {
            case 'Z', 'B' -> 1;
            case 'C', 'S' -> 2;
            case 'I', 'F' -> 4;
            case 'J', 'D' -> 8;
            default -> 4;
        };
    }

    /** Whether an Unsafe access is of a wider value over the bytes of a byte array (java.nio's heap buffers read and write so; every platform here is little-endian). */
    private static boolean widerThanItsBytes(Object base, String desc) {
        return base instanceof Arr arr && arr.klass.name.equals("[B") && "SCIJFD".contains(desc);
    }

    /** The machine's places are array elements: an Unsafe access of another width is no one place. But for {@link #widerThanItsBytes plain ones over bytes} it ends the run by name. */
    private void elementWide(Object base, long offset, String desc) {
        if (base instanceof Arr arr && arr.klass.name.charAt(1) != 'L' && arr.klass.name.charAt(1) != '[' && scale(arr.klass) != scale(vm.klass("[" + desc))) {
            throw vm.unmodelled("Unsafe access of a " + desc + " in a " + arr.klass.name);
        }
        if (base instanceof Arr arr && ((offset - 16) % scale(arr.klass) != 0 || offset < 16 || (offset - 16) / scale(arr.klass) >= arr.length)) {
            throw vm.unmodelled("Unsafe access at offset " + offset + " of a " + arr.klass.name + " of length " + arr.length + ", where no element begins");
        }
        if (base != null && !(base instanceof Arr) && (offset & 7) != 0) {
            throw vm.unmodelled("Unsafe access at offset " + offset + " of an object, where no field begins");
        }
    }

    /** The holder and index that Unsafe's (object, offset) pair names. */
    private Loc place(Object base, long offset) {
        if (base instanceof Arr arr) {
            return new Loc(arr, (int) ((offset - 16) / scale(arr.klass)));
        }
        if ((offset & STATIC) != 0) {
            return new Loc(klassOf(base), (int) ((offset - STATIC - 16) / 8));
        }
        if (base == null) {
            throw vm.unmodelled("Unsafe access to memory outside the heap (address " + offset + ")");
        }
        return new Loc((Obj) base, (int) ((offset - 16) / 8));
    }

    private void unsafe() {
        String u = "jdk/internal/misc/Unsafe.";
        reg(u + "arrayBaseOffset0(Ljava/lang/Class;)I", (t, a) -> 16);
        reg(u + "arrayIndexScale0(Ljava/lang/Class;)I", (t, a) -> scale(klassOf(a[1])));
        reg(u + "addressSize0()I", (t, a) -> 8);
        reg(u + "isBigEndian0()Z", (t, a) -> 0);
        reg(u + "unalignedAccess0()Z", (t, a) -> 1);
        reg(u + "objectFieldOffset1(Ljava/lang/Class;Ljava/lang/String;)J", (t, a) -> {
            Klass.Field f = klassOf(a[1]).field(vm.hostString(a[2]));
            if (f == null) {
                vm.throwNew(t, "java/lang/InternalError", vm.hostString(a[2]));
                return null;
            }
            return offsetOf(f);
        });
        Model byField = (t, a) -> offsetOf(fieldOf((Obj) a[1]));
        reg(u + "objectFieldOffset0(Ljava/lang/reflect/Field;)J", byField);
        reg(u + "staticFieldOffset0(Ljava/lang/reflect/Field;)J", byField);
        reg(u + "staticFieldBase0(Ljava/lang/reflect/Field;)Ljava/lang/Object;", (t, a) -> vm.getField((Obj) a[1], "clazz"));
        reg(u + "shouldBeInitialized0(Ljava/lang/Class;)Z", (t, a) -> bool(klassOf(a[1]).init != Klass.Init.DONE));
        reg(u + "ensureClassInitialized0(Ljava/lang/Class;)V", (t, a) -> vm.ensureInit(t, klassOf(a[1])) ? null : RETRY);
        reg(u + "allocateInstance(Ljava/lang/Class;)Ljava/lang/Object;", (t, a) -> vm.newObject(t, klassOf(a[1])));
        reg(u + "fullFence()V", (t, a) -> fence(t, Fence.FULL));
        reg(u + "loadFence()V", (t, a) -> fence(t, Fence.ACQUIRE));
        reg(u + "storeFence()V", (t, a) -> fence(t, Fence.RELEASE));
        reg(u + "storeStoreFence()V", (t, a) -> fence(t, Fence.STORE_STORE));
        reg("java/lang/invoke/VarHandle.fullFence()V", (t, a) -> fence(t, Fence.FULL));
        reg("java/lang/invoke/VarHandle.acquireFence()V", (t, a) -> fence(t, Fence.ACQUIRE));
        reg("java/lang/invoke/VarHandle.releaseFence()V", (t, a) -> fence(t, Fence.RELEASE));
        reg("java/lang/invoke/VarHandle.loadLoadFence()V", (t, a) -> fence(t, Fence.LOAD_LOAD));
        reg("java/lang/invoke/VarHandle.storeStoreFence()V", (t, a) -> fence(t, Fence.STORE_STORE));

        // Between the program's arrays. One of memory outside the heap has no base object, and is not modelled.
        reg(u + "copyMemory0(Ljava/lang/Object;JLjava/lang/Object;JJ)V", (t, a) -> {
            if (!(a[1] instanceof Arr from) || !(a[3] instanceof Arr to)) {
                throw vm.unmodelled("memory outside the heap (Unsafe.copyMemory)");
            }
            long at = (Long) a[2] - 16;
            long into = (Long) a[4] - 16;
            long length = (Long) a[5];
            int size = scale(to.klass);
            if (from.klass == to.klass && at % size == 0 && into % size == 0 && length % size == 0) {
                return arraycopy(t, new Object[] {from, (int) (at / size), to, (int) (into / size), (int) (length / size)});
            }
            return copyBytes(t, from, at, to, into, length, 1);
        });
        // The same with the bytes of each value turned round: a buffer of the other byte order, filled from or into an array.
        reg(u + "copySwapMemory0(Ljava/lang/Object;JLjava/lang/Object;JJJ)V", (t, a) -> {
            if (!(a[1] instanceof Arr from) || !(a[3] instanceof Arr to)) {
                throw vm.unmodelled("memory outside the heap (Unsafe.copySwapMemory)");
            }
            return copyBytes(t, from, (Long) a[2] - 16, to, (Long) a[4] - 16, (Long) a[5], (int) (long) (Long) a[6]);
        });

        String[][] types = {{"Int", "I"}, {"Long", "J"}, {"Reference", "Ljava/lang/Object;"}, {"Boolean", "Z"}, {"Byte", "B"}, {"Short", "S"}, {"Char", "C"}, {"Float", "F"}, {"Double", "D"}};
        for (String[] ty : types) {
            String n = ty[0];
            String d = ty[1];
            String at = "(Ljava/lang/Object;J";
            Object[][] reads = {{"", Mode.PLAIN}, {"Opaque", Mode.OPAQUE}, {"Acquire", Mode.ACQUIRE}, {"Volatile", Mode.VOLATILE}};
            for (Object[] r : reads) {
                Mode mode = (Mode) r[1];
                reg(u + "get" + n + r[0] + at + ")" + d, (t, a) -> {
                    if (mode == Mode.PLAIN && widerThanItsBytes(a[1], d)) {
                        return VarHandles.bytes(vm, t, (Arr) a[1], (int) ((Long) a[2] - 16), d.charAt(0), false, false, null);
                    }
                    elementWide(a[1], (Long) a[2], d);
                    Loc loc = place(a[1], (Long) a[2]);
                    if (!vm.visible(t, loc.base, loc.index, false)) {
                        return RETRY;
                    }
                    Object v = vm.access.read(t.id, loc, t.callDep, mode);
                    t.callDep = vm.mem.join(t.callDep, vm.mem.lastDep());
                    return v;
                });
            }
            Object[][] writes = {{"", Mode.PLAIN}, {"Opaque", Mode.OPAQUE}, {"Release", Mode.RELEASE}, {"Volatile", Mode.VOLATILE}};
            for (Object[] w : writes) {
                Mode mode = (Mode) w[1];
                reg(u + "put" + n + w[0] + at + d + ")V", (t, a) -> {
                    if (mode == Mode.PLAIN && widerThanItsBytes(a[1], d)) {
                        return VarHandles.bytes(vm, t, (Arr) a[1], (int) ((Long) a[2] - 16), d.charAt(0), false, true, a[3]);
                    }
                    elementWide(a[1], (Long) a[2], d);
                    Loc loc = place(a[1], (Long) a[2]);
                    if (!vm.visible(t, loc.base, loc.index, true)) {
                        return RETRY;
                    }
                    vm.access.write(t.id, loc, Interp.narrow(d, a[3]), t.callDep, t.callDep, mode);
                    return null;
                });
            }
            Object[][] cas = {{"compareAndSet" + n, Mode.VOLATILE, true}, {"weakCompareAndSet" + n, Mode.VOLATILE, true}, {"weakCompareAndSet" + n + "Plain", Mode.PLAIN, true},
                {"weakCompareAndSet" + n + "Acquire", Mode.ACQUIRE, true}, {"weakCompareAndSet" + n + "Release", Mode.RELEASE, true},
                {"compareAndExchange" + n, Mode.VOLATILE, false}, {"compareAndExchange" + n + "Acquire", Mode.ACQUIRE, false}, {"compareAndExchange" + n + "Release", Mode.RELEASE, false}};
            for (Object[] c : cas) {
                Mode mode = (Mode) c[1];
                boolean asBoolean = (Boolean) c[2];
                reg(u + c[0] + at + d + d + ")" + (asBoolean ? "Z" : d), (t, a) -> {
                    Object expected = Interp.narrow(d, a[3]);
                    Object update = Interp.narrow(d, a[4]);
                    Object old = update(t, a, d, mode, v -> same(v, expected) ? update : Memory.NO_WRITE);
                    return old == RETRY ? RETRY : asBoolean ? (Object) bool(same(old, expected)) : old;
                });
            }
            for (Object[] m : new Object[][] {{"", Mode.VOLATILE}, {"Acquire", Mode.ACQUIRE}, {"Release", Mode.RELEASE}}) {
                Mode mode = (Mode) m[1];
                reg(u + "getAndSet" + n + m[0] + at + d + ")" + d, (t, a) -> update(t, a, d, mode, v -> Interp.narrow(d, a[3]), true));
                if (d.length() == 1 && !d.equals("Z")) {
                    reg(u + "getAndAdd" + n + m[0] + at + d + ")" + d, (t, a) -> update(t, a, d, mode, v -> Interp.narrow(d, add(v, a[3])), true));
                }
            }
        }
    }

    private static Object add(Object a, Object b) {
        return switch (a) {
            case Integer i -> i + (Integer) b;
            case Long l -> l + (Long) b;
            case Float f -> f + (Float) b;
            default -> (Double) a + (Double) b;
        };
    }

    /** As compareAndSet compares: references by identity, numbers by value (floats by their bits). */
    static boolean same(Object a, Object b) {
        if (a instanceof Ref || b instanceof Ref || a == null || b == null) {
            return a == b;
        }
        return a.equals(b);
    }

    private Object update(GuestThread t, Object[] a, String desc, Mode mode, UnaryOperator<Object> f) {
        return update(t, a, desc, mode, f, false);
    }

    private Object update(GuestThread t, Object[] a, String desc, Mode mode, UnaryOperator<Object> f, boolean swap) {
        elementWide(a[1], (Long) a[2], desc);
        Loc loc = place(a[1], (Long) a[2]);
        if (!vm.visible(t, loc.base, loc.index, true)) {
            return RETRY;
        }
        Object old = swap ? vm.access.swap(t.id, loc, t.callDep, t.callDep, f, mode) : vm.access.update(t.id, loc, t.callDep, t.callDep, f, mode);
        t.callDep = vm.mem.join(t.callDep, vm.mem.lastDep());
        return old;
    }

    private Object fence(GuestThread t, Fence f) {
        if (!vm.visible(t)) {
            return RETRY;
        }
        vm.access.fence(t.id, f);
        return null;
    }

    Klass.Field fieldOf(Obj reflectField) {
        Klass k = klassOf(vm.getField(reflectField, "clazz"));
        return k.field(vm.hostString(vm.getField(reflectField, "name")));
    }

    // ---- the rest of what booting and small programs meet ----

    /** A system property: the operating system's to say, but for the processor, which is the platform's. */
    private String property(String key) {
        return key.equals("os.arch") ? switch (vm.platform.arch()) {
            case SEQUENTIAL, WEAKEST, X86_64 -> vm.platform.os() == nz.rd.determino.interp.Platform.Os.MACOS ? "x86_64" : "amd64";
            case AARCH64 -> "aarch64";
            case PPC64 -> "ppc64le";
            case X86_32 -> vm.platform.os() == nz.rd.determino.interp.Platform.Os.WINDOWS ? "x86" : "i386";
            case ARM32 -> "arm";
        } : key.equals("sun.arch.data.model") && (vm.platform.arch() == nz.rd.determino.interp.Platform.Arch.X86_32 || vm.platform.arch() == nz.rd.determino.interp.Platform.Arch.ARM32)
                ? "32" : vm.os.property(key);
    }

    private void misc() {
        reg("jdk/internal/misc/CDS.isDumpingClassList0()Z", (t, a) -> 0);
        reg("jdk/internal/misc/CDS.isDumpingArchive0()Z", (t, a) -> 0);
        reg("jdk/internal/misc/CDS.isSharingEnabled0()Z", (t, a) -> 0);
        reg("jdk/internal/misc/CDS.getRandomSeedForDumping()J", (t, a) -> 0L);
        reg("jdk/internal/misc/CDS.initializeFromArchive(Ljava/lang/Class;)V", (t, a) -> null);
        reg("jdk/internal/misc/CDS.getCDSConfigStatus()I", (t, a) -> 0);
        reg("jdk/internal/misc/VM.initialize()V", (t, a) -> null);
        // Virtual threads' carriers are not modelled: a blocking call has no carrier to make up for.
        reg("jdk/internal/misc/Blocker.begin()J", (t, a) -> 0L);
        reg("jdk/internal/misc/Blocker.begin(Z)J", (t, a) -> 0L);
        reg("jdk/internal/misc/Blocker.end(J)V", (t, a) -> null);
        // System properties are the pretended operating system's, from the machine: the JDK's start-up that would set them isn't run.
        Model property = (t, a) -> {
            String v = property(vm.hostString(a[0]));
            return v == null ? (a.length > 1 ? a[1] : null) : vm.intern(v);
        };
        // The machine is a JVM started with --sun-misc-unsafe-memory-access=allow: the warning that JDK 24 and later
        // print at the first use of sun.misc.Unsafe's memory methods (found by a walk of the stack) is not printed.
        reg("jdk/internal/misc/VM.getSavedProperty(Ljava/lang/String;)Ljava/lang/String;", (t, a) ->
            "sun.misc.unsafe.memory.access".equals(vm.hostString(a[0])) ? vm.intern("allow") : property.call(t, a));
        // Once the table of properties is there the program may change it, and the JDK's own body reads it.
        for (String get : new String[] {"getProperty(Ljava/lang/String;)Ljava/lang/String;", "getProperty(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;"}) {
            reg("java/lang/System." + get, (t, a) -> {
                Klass system = vm.klass("java/lang/System");
                if (system.statics[system.field("props").slot] == null) {
                    return property.call(t, a);
                }
                vm.invoke.push(t, system.methods.get(get), a, null);
                return CALLED;
            });
        }
        reg("jdk/internal/util/StaticProperty.getProperty(Ljava/util/Properties;Ljava/lang/String;)Ljava/lang/String;", (t, a) -> {
            String v = property(vm.hostString(a[1]));
            return vm.intern(v == null ? "" : v);
        });
        reg("jdk/internal/util/StaticProperty.getProperty(Ljava/util/Properties;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", (t, a) -> {
            String v = property(vm.hostString(a[1]));
            return v == null ? a[2] : vm.intern(v);
        });
        reg("java/lang/System.lineSeparator()Ljava/lang/String;", (t, a) -> vm.intern(property("line.separator")));
        reg("jdk/internal/misc/VM.initLevel()I", (t, a) -> 4);
        reg("jdk/internal/misc/VM.isBooted()Z", (t, a) -> 1);
        reg("jdk/internal/misc/VM.isModuleSystemInited()Z", (t, a) -> 1);
        reg("java/lang/System.getSecurityManager()Ljava/lang/SecurityManager;", (t, a) -> null);
        reg("java/lang/System.allowSecurityManager()Z", (t, a) -> 0);
        reg("jdk/internal/misc/PreviewFeatures.isPreviewEnabled()Z", (t, a) -> 0);
        reg("jdk/internal/misc/VM.initializeFromArchive(Ljava/lang/Class;)V", (t, a) -> null);
        reg("jdk/internal/reflect/Reflection.getCallerClass()Ljava/lang/Class;", (t, a) -> {
            // The caller of the method that asks: two frames down from the asking method's frame, frames of reflection not counted.
            int i = t.frames.size() - 2;
            while (i > 0 && ofReflection(t.frames.get(i).m)) {
                i--;
            }
            return vm.mirror(t.frames.get(Math.max(i, 0)).m.owner);
        });
        reg("jdk/internal/reflect/Reflection.getClassAccessFlags(Ljava/lang/Class;)I", (t, a) -> klassOf(a[0]).node == null ? 1 : klassOf(a[0]).node.access);
        reg("jdk/internal/misc/ScopedMemoryAccess.registerNatives()V", (t, a) -> null);
        reg("jdk/internal/misc/Signal.findSignal0(Ljava/lang/String;)I", (t, a) -> -1);
        reg("java/lang/ref/Reference.refersTo0(Ljava/lang/Object;)Z", (t, a) -> bool(vm.getField((Obj) a[0], "referent") == a[1]));
        Model clear = (t, a) -> {
            vm.setField((Obj) a[0], "referent", null);
            return null;
        };
        reg("java/lang/ref/Reference.clear0()V", clear);
        // Later JDKs (seen in 25) have the same three as natives of PhantomReference and of Reference itself.
        reg("java/lang/ref/PhantomReference.clear0()V", clear);
        reg("java/lang/ref/PhantomReference.refersTo0(Ljava/lang/Object;)Z", (t, a) -> bool(vm.getField((Obj) a[0], "referent") == a[1]));
        reg("java/lang/ref/Reference.get0()Ljava/lang/Object;", (t, a) -> vm.getField((Obj) a[0], "referent"));
        reg("java/lang/Class.getDeclaredFields0(Z)[Ljava/lang/reflect/Field;", (t, a) -> declaredFields(t, klassOf(a[0]), (Integer) a[1] != 0));
    }

    /** Whether a method is reflection's own way to another, which a JVM leaves out when it is asked who the caller is. */
    private static boolean ofReflection(Klass.Method m) {
        return m.owner.name.startsWith("java/lang/invoke/") || m.owner.name.startsWith("jdk/internal/reflect/")
                || m.owner.name.equals("java/lang/reflect/Method") && m.name.equals("invoke");
    }

    /** Field objects made by the machine, as the JVM makes them: only what reflection's own code reads of them. */
    private Object declaredFields(GuestThread t, Klass k, boolean publicOnly) {
        Klass fieldKlass = vm.klass("java/lang/reflect/Field");
        java.util.List<Klass.Field> fs = k.node == null ? java.util.List.of()
                : k.fields.values().stream().filter(f -> !publicOnly || (f.access & Opcodes.ACC_PUBLIC) != 0).toList();
        Arr out = vm.newArray(t, vm.arrayOf(fieldKlass), fs.size());
        for (int i = 0; i < fs.size(); i++) {
            ((Object[]) out.data)[i] = reflectField(t, fs.get(i));
        }
        return out;
    }

    private Obj reflectField(GuestThread t, Klass.Field f) {
        Obj o = vm.newObject(t, vm.klass("java/lang/reflect/Field"));
        vm.setField(o, "clazz", vm.mirror(f.owner));
        vm.setField(o, "name", vm.intern(f.name));
        vm.setField(o, "type", vm.mirror(vm.klassOfDescriptor(f.desc)));
        vm.setField(o, "modifiers", f.access & 0xffff);
        vm.setField(o, "slot", f.slot);
        // A final that not even setAccessible lets be written: a static one, a record's.
        vm.setField(o, "trustedFinal", bool((f.access & Opcodes.ACC_FINAL) != 0 && (f.isStatic() || "java/lang/Record".equals(f.owner.node.superName))));
        ClassNatives.ofMember(vm, t, o, f.owner, f.name, f.desc);
        return o;
    }

    /** VarHandle's and MethodHandle's methods that take any arguments: linked by the machine to the handle's own code. */
    Klass.Method polymorphic(Klass owner, String name, String desc) {
        boolean methodHandle = !owner.name.equals("java/lang/invoke/VarHandle");
        if (methodHandle && !name.equals("invokeExact") && !name.equals("invoke")) {
            throw vm.unmodelled("MethodHandle." + name + desc + " (the JVM's own linkage of method handles is not run: see InvokeNatives)");
        }
        MethodNode n = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_NATIVE, name, desc, null, null);
        Klass.Method m = new Klass.Method(owner, n);
        m.polymorphic = true;
        m.modelLooked = true;
        m.model = methodHandle ? (t, a) -> vm.invoke.call(t, name, desc, a) : VarHandles.at(vm, name, desc);
        return m;
    }
}
