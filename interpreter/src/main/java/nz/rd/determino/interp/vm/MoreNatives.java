package nz.rd.determino.interp.vm;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BiConsumer;
import nz.rd.determino.interp.cpu.Loc;
import nz.rd.determino.interp.jit.AccessCode.Mode;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * More of the boundary: what java.util.concurrent and its neighbours meet. Each model works on the machine's own
 * state only, as {@link Natives}' do.
 */
final class MoreNatives {
    private MoreNatives() {}

    static void register(Machine vm, BiConsumer<String, Natives.Model> reg) {
        // The processor has a 64-bit compare-and-swap on every platform modelled here.
        reg.accept("java/util/concurrent/atomic/AtomicLong.VMSupportsCS8()Z", (t, a) -> 1);

        // Reflection's Method and Constructor objects, made as the JVM makes them: what reflection's own code reads of them.
        reg.accept("java/lang/Class.getDeclaredMethods0(Z)[Ljava/lang/reflect/Method;", (t, a) -> members(vm, t, (Obj) a[0], (Integer) a[1] != 0, false));
        reg.accept("java/lang/Class.getDeclaredConstructors0(Z)[Ljava/lang/reflect/Constructor;", (t, a) -> members(vm, t, (Obj) a[0], (Integer) a[1] != 0, true));

        // A reference's referent, read as a plain load of the field (JDK 21's Reference.get calls this where no JIT replaced it).
        reg.accept("java/lang/ref/Reference.get0()Ljava/lang/Object;", (t, a) -> {
            Obj ref = (Obj) a[0];
            int slot = ref.klass.field("referent").slot;
            if (!vm.visible(t, ref, slot, false)) {
                return Natives.RETRY;
            }
            return vm.access.read(t.id, new Loc(ref, slot), 0, Mode.PLAIN);
        });
    }

    private static Arr members(Machine vm, GuestThread t, Obj mirror, boolean publicOnly, boolean constructors) {
        Klass k = (Klass) mirror.vmData;
        Klass memberKlass = vm.klass(constructors ? "java/lang/reflect/Constructor" : "java/lang/reflect/Method");
        List<Obj> out = new ArrayList<>();
        int slot = 0;
        for (Klass.Method m : k.node == null ? List.<Klass.Method>of() : List.copyOf(k.methods.values())) {
            slot++;
            if (m.name.equals("<clinit>") || m.name.equals("<init>") != constructors || publicOnly && (m.node.access & Opcodes.ACC_PUBLIC) == 0) {
                continue;
            }
            out.add(reflected(vm, t, mirror, m, slot - 1));
        }
        Arr arr = vm.newArray(t, vm.arrayOf(memberKlass), out.size());
        for (int i = 0; i < out.size(); i++) {
            arr.poke(i, out.get(i));
        }
        return arr;
    }

    /** The Method or Constructor object of a method. */
    static Obj reflected(Machine vm, GuestThread t, Obj mirror, Klass.Method m, int slot) {
        boolean constructor = m.name.equals("<init>");
        Obj o = vm.newObject(t, vm.klass(constructor ? "java/lang/reflect/Constructor" : "java/lang/reflect/Method"));
        vm.setField(o, "clazz", mirror);
        vm.setField(o, "slot", slot);
        vm.setField(o, "modifiers", m.node.access & 0xffff);
        vm.setField(o, "parameterTypes", mirrors(vm, t, Arrays.stream(m.args).map(Type::getDescriptor).toList()));
        List<String> thrown = m.node.exceptions == null ? List.of() : m.node.exceptions.stream().map(e -> "L" + e + ";").toList();
        vm.setField(o, "exceptionTypes", mirrors(vm, t, thrown));
        if (!constructor) {
            vm.setField(o, "name", vm.intern(m.name));
            vm.setField(o, "returnType", vm.mirror(vm.klassOfDescriptor(m.ret.getDescriptor())));
        }
        ClassNatives.ofMember(vm, t, o, m.owner, m.name, m.desc);
        return o;
    }

    private static Arr mirrors(Machine vm, GuestThread t, List<String> descriptors) {
        Arr arr = vm.newArray(t, vm.arrayOf(vm.klass("java/lang/Class")), descriptors.size());
        for (int i = 0; i < descriptors.size(); i++) {
            arr.poke(i, vm.mirror(vm.klassOfDescriptor(descriptors.get(i))));
        }
        return arr;
    }
}
