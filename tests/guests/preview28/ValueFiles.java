import java.lang.classfile.*;
import java.lang.classfile.attribute.*;
import java.lang.constant.*;
import java.lang.reflect.AccessFlag;
import java.util.function.*;
import static java.lang.constant.ConstantDescs.*;

/** Class files that break the rules for value classes. */
public class ValueFiles extends ClassLoader {
    static final int STRICT = 0x800, FINAL = 0x10, STATIC = 8;
    static final ClassDesc V = ClassDesc.of("V"), OBJECT = CD_Object;
    static void tries(String what, int flags, ClassDesc above, Consumer<ClassBuilder> more, boolean previews) {
        byte[] b = ClassFile.of(ClassFile.StackMapsOption.DROP_STACK_MAPS).build(V, c -> {
            c.withVersion(72, previews ? 65535 : 0).withFlags(flags).withSuperclass(above);
            more.accept(c);
        });
        String out;
        try {
            Class<?> c = new ValueFiles().defineClass("V", b, 0, b.length);
            out = "defined " + c.isValue();
            Object o = c.getDeclaredConstructor().newInstance();
            out += ", made " + (o != null);
        } catch (Throwable t) {
            Throwable u = t.getCause() != null ? t.getCause() : t;
            out = u.getClass().getName() + ": " + String.valueOf(u.getMessage()).lines().limit(1).toList();
        }
        System.out.println(what + ": " + out);
    }
    static Consumer<ClassBuilder> init(Consumer<CodeBuilder> code) {
        return c -> c.withMethodBody("<init>", MTD_void, ClassFile.ACC_PUBLIC, code);
    }
    static Consumer<ClassBuilder> plain(ClassDesc above) {
        return init(x -> x.aload(0).invokespecial(above, "<init>", MTD_void).return_());
    }
    static Consumer<ClassBuilder> noNulls(ClassDesc type) {
        Annotation never = Annotation.of(ClassDesc.of("jdk.internal.vm.annotation.NullRestricted"));
        return c -> c.withField("f", type, f -> f.with(RuntimeVisibleAnnotationsAttribute.of(never)));
    }
    static Consumer<ClassBuilder> field(int flags) { return c -> c.withField("f", CD_int, flags); }
    static Consumer<ClassBuilder> sets(CodeBuilder[] none, boolean before, boolean after) {
        return init(x -> {
            if (before) x.aload(0).iconst_1().putfield(V, "f", CD_int);
            x.aload(0).invokespecial(OBJECT, "<init>", MTD_void);
            if (after) x.aload(0).iconst_1().putfield(V, "f", CD_int);
            x.return_();
        });
    }
    public static void main(String[] args) {
        int value = ClassFile.ACC_PUBLIC | FINAL, identity = value | 0x20;
        tries("an empty one", value, OBJECT, plain(OBJECT), true);
        tries("without previews", value, OBJECT, plain(OBJECT), false);
        tries("with identity", identity, OBJECT, plain(OBJECT), true);
        tries("neither final nor abstract", 1, OBJECT, plain(OBJECT), true);
        tries("abstract", 0x401, OBJECT, plain(OBJECT), true);
        tries("over one with identity", value, ClassDesc.of("ValueFiles$Open"), plain(ClassDesc.of("ValueFiles$Open")), true);
        tries("over an abstract one with identity", value, ClassDesc.of("ValueFiles$Half"), plain(ClassDesc.of("ValueFiles$Half")), true);
        tries("over an abstract one", value, ClassDesc.of("ValueFiles$Shape"), plain(ClassDesc.of("ValueFiles$Shape")), true);
        tries("field strict and final", value, OBJECT, field(FINAL | STRICT).andThen(sets(null, true, false)), true);
        tries("field not strict", value, OBJECT, field(FINAL).andThen(sets(null, true, false)), true);
        tries("field not final", value, OBJECT, field(STRICT).andThen(sets(null, true, false)), true);
        tries("field strict in one with identity", identity, OBJECT, field(FINAL | STRICT).andThen(sets(null, true, false)), true);
        tries("field strict without previews", identity, OBJECT, field(FINAL | STRICT).andThen(sets(null, false, true)), false);
        tries("strict and not final", identity, OBJECT, field(STRICT).andThen(sets(null, true, true)), true);
        tries("strict and volatile", identity, OBJECT, field(STRICT | 0x40).andThen(sets(null, true, true)), true);
        tries("static", value, OBJECT, field(STATIC).andThen(plain(OBJECT)), true);
        tries("never set", value, OBJECT, field(FINAL | STRICT).andThen(sets(null, false, false)), true);
        tries("set after", value, OBJECT, field(FINAL | STRICT).andThen(sets(null, false, true)), true);
        tries("set twice", value, OBJECT, field(FINAL | STRICT).andThen(sets(null, true, true)), true);
        tries("synchronized", value, OBJECT, plain(OBJECT).andThen(c -> c.withMethodBody("m", MTD_void, 0x21, CodeBuilder::return_)), true);
        tries("synchronized and static", value, OBJECT, plain(OBJECT).andThen(c -> c.withMethodBody("m", MTD_void, 0x29, CodeBuilder::return_)), true);
        tries("synchronized, abstract", 0x401, OBJECT, plain(OBJECT).andThen(c -> c.withMethodBody("m", MTD_void, 0x21, CodeBuilder::return_)), true);
        tries("interface with identity", 0x621, OBJECT, c -> {}, true);
        tries("interface", 0x601, OBJECT, c -> {}, true);
        tries("an int that can't be null", identity, OBJECT, noNulls(CD_int).andThen(plain(OBJECT)), true);
        tries("never null without previews", identity, OBJECT, noNulls(CD_String).andThen(plain(OBJECT)), false);
        tries("holds itself", value, OBJECT, c -> { c.withField("f", V, FINAL | STRICT); init(x -> x.aload(0).aconst_null().putfield(V, "f", V).aload(0).invokespecial(OBJECT, "<init>", MTD_void).return_()).accept(c); }, true);
    }
    public static class Open {}
    public static abstract class Half { int at; }
    public static abstract value class Shape {}
}
