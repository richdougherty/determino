package probe.cov;

import java.lang.invoke.*;

/** Bootstrap methods of the program's own, for the call sites of the generated class probe.cov.Bsm (see {@link BsmGen}). */
public class BsmBoot {
    public static int calls;

    public static CallSite link(MethodHandles.Lookup l, String name, MethodType type, String tag, int add) throws Exception {
        calls++;
        MethodHandle h = l.findStatic(BsmBoot.class, name, type.insertParameterTypes(0, String.class, int.class));
        return new ConstantCallSite(MethodHandles.insertArguments(h, 0, tag, add));
    }

    public static CallSite vary(MethodHandles.Lookup l, String name, MethodType type, Object... rest) {
        calls++;
        return new ConstantCallSite(MethodHandles.constant(String.class, name + rest.length + rest[0] + l.lookupClass().getSimpleName() + type.returnType().getSimpleName()));
    }

    static int twice(String tag, int add, int x) {
        return 2 * x + add + tag.length();
    }
}
