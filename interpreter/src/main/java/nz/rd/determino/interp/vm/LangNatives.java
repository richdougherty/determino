package nz.rd.determino.interp.vm;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import org.objectweb.asm.tree.LineNumberNode;

/**
 * An exception's stack trace, from the machine's frames.
 *
 * <p>When a Throwable is filled in, the machine notes the thread's frames (below the exception's own constructors), as
 * the JVM keeps a backtrace; the JDK's code turns that into StackTraceElements when the program asks, calling the
 * native modelled here. Body replaced by a model: StackTraceElement.computeFormat (it reads each class's loader and
 * module to decide how the element prints; the machine's classes have neither, so elements print as class, method,
 * file and line).
 *
 * <p>Also here, a body replaced because the machine's memory has no place for what it does:
 * ArraysSupport.vectorizedMismatch compares arrays eight bytes at a time by reading longs out of them through Unsafe.
 * Its contract lets it check no elements and say so (it returns the complement of how many are left for its caller's
 * own element-by-element loop), and that is what the model does.
 *
 * <p>And a shorter way: DecimalFormatSymbols.getInstance for English and the root locale (digits from '0', '.', ',',
 * '-'), which String.format asks for at every number. The JDK's own way through its locale providers and resource
 * bundles, some six million steps the first time, is the one every other use of locale data takes. And one for whether
 * there is a calendar for English, which every new SimpleDateFormat asks: the JDK makes a Locale of each of some 750
 * names to look it up among them, twelve million steps.
 */
final class LangNatives {
    private LangNatives() {}

    /** One frame of a trace. */
    record At(Klass klass, String method, int line) {}

    static void register(Machine vm, BiConsumer<String, Natives.Model> reg) {
        reg.accept("java/lang/Shutdown.beforeHalt()V", (t, a) -> {
            throw vm.unmodelled("ending the JVM (System.exit)");
        });
        reg.accept("java/lang/StackTraceElement.initStackTraceElements([Ljava/lang/StackTraceElement;Ljava/lang/Object;I)V", (t, a) -> {
            Arr elements = (Arr) a[0];
            if (!(((Obj) a[1]).vmData instanceof List<?> trace)) {
                return null;
            }
            for (int i = 0; i < elements.length && i < trace.size(); i++) {
                tell(vm, (Obj) elements.peek(i), (At) trace.get(i));
            }
            return null;
        });
        reg.accept("jdk/internal/util/ArraysSupport.vectorizedMismatch(Ljava/lang/Object;JLjava/lang/Object;JII)I", (t, a) -> ~(Integer) a[4]);
        reg.accept("java/text/DecimalFormatSymbols.getInstance(Ljava/util/Locale;)Ljava/text/DecimalFormatSymbols;", (t, a) -> {
            String language = vm.hostString(vm.getField((Obj) vm.getField((Obj) a[0], "baseLocale"), "language"));
            Klass symbols = vm.klass("java/text/DecimalFormatSymbols");
            Obj s = vm.newObject(t, symbols);
            if (!language.isEmpty() && !language.equals("en")) {
                t.top().push(s, 0); // the call's value, once the constructor has run
                vm.invoke.push(t, symbols.methods.get("<init>(Ljava/util/Locale;)V"), new Object[] {s, a[0]}, null);
                return Natives.CALLED;
            }
            Object[][] fields = {{"zeroDigit", '0'}, {"groupingSeparator", ','}, {"decimalSeparator", '.'}, {"perMill", '\u2030'}, {"percent", '%'}, {"digit", '#'},
                {"patternSeparator", ';'}, {"minusSign", '-'}, {"monetarySeparator", '.'}, {"monetaryGroupingSeparator", ','}, {"exponential", 'E'},
                {"infinity", "\u221e"}, {"NaN", "NaN"}, {"exponentialSeparator", "E"}, {"perMillText", "\u2030"}, {"percentText", "%"}, {"minusSignText", "-"}};
            for (Object[] f : fields) {
                vm.setField(s, (String) f[0], f[1] instanceof Character c ? (Object) (int) c : vm.intern((String) f[1]));
            }
            vm.setField(s, "locale", a[0]);
            vm.setField(s, "serialVersionOnStream", 5);
            return s;
        });
        String supported = "isSupportedLocale(Ljava/util/Locale;)Z", provider = "java/util/spi/LocaleServiceProvider";
        reg.accept(provider + "." + supported, (t, a) -> {
            Obj locale = (Obj) a[1], base = (Obj) vm.getField(locale, "baseLocale");
            StringBuilder name = new StringBuilder(vm.getField(locale, "localeExtensions") == null ? "" : "?");
            for (String part : new String[] {"language", "script", "region", "variant"}) {
                name.append(vm.hostString(vm.getField(base, part))).append('_');
            }
            if (((Obj) a[0]).klass.name.equals("sun/util/cldr/CLDRCalendarDataProviderImpl") && java.util.Set.of("____", "en____", "en__US__", "en__GB__").contains(name.toString())) {
                return 1;
            }
            vm.invoke.push(t, vm.klass(provider).methods.get(supported), a, null);
            return Natives.CALLED;
        });
        // In place of its body, which asks the class for its loader and module; tell, below, has done its work.
        reg.accept("java/lang/StackTraceElement.computeFormat()V", (t, a) -> {
            vm.setField((Obj) a[0], "declaringClassObject", null);
            return null;
        });
    }

    /** Puts a frame into its StackTraceElement. */
    static void tell(Machine vm, Obj e, At at) {
        vm.setField(e, "declaringClassObject", vm.mirror(at.klass));
        vm.setField(e, "declaringClass", vm.intern(at.klass.name.replace('/', '.')));
        vm.setField(e, "methodName", vm.intern(at.method));
        vm.setField(e, "fileName", at.klass.node == null || at.klass.node.sourceFile == null ? null : vm.intern(at.klass.node.sourceFile));
        vm.setField(e, "lineNumber", at.line);
        // What the JDK's own StackTraceElement.computeFormat finds out by the class's loader and module: whether they are to be printed.
        String written = LoaderNatives.sourceName(vm, at.klass);
        if (at.klass.file == null && vm.source.isJdks(written)) {
            vm.setField(e, "moduleName", vm.intern(vm.source.module(written)));
            vm.setField(e, "moduleVersion", vm.intern(vm.source.version(written)));
            vm.setField(e, "format", 3); // a built-in loader, a module of the JDK's
        } else if (at.klass.file == null) {
            vm.setField(e, "classLoaderName", vm.intern("app"));
            vm.setField(e, "format", 1);
        }
    }

    /** Where a thread is, as new StackTraceElements, the latest frame first, no more than {@code most}. */
    static Arr trace(Machine vm, GuestThread by, GuestThread of, int most) {
        List<At> trace = where(of, null);
        Klass element = vm.klass("java/lang/StackTraceElement");
        Arr out = vm.newArray(by, vm.arrayOf(element), Math.min(most, trace.size()));
        for (int i = 0; i < out.length; i++) {
            Obj e = vm.newObject(by, element);
            tell(vm, e, trace.get(i));
            out.poke(i, e);
        }
        return out;
    }

    /** Notes where the thread is, for the Throwable being filled in. */
    static void fill(Machine vm, GuestThread t, Obj throwable) {
        List<At> trace = where(t, throwable);
        throwable.vmData = trace;
        vm.setField(throwable, "backtrace", throwable);
        vm.setField(throwable, "depth", trace.size());
    }

    /** Whether a JVM leaves a method out of stack traces: the classes made for lambdas and method handles, and what the JDK marks. */
    static boolean hidden(Klass.Method m) {
        return m.owner.name.contains("$$Written$") || Indy.made(m.owner.name) || m.owner.name.equals("nz/rd/determino/guest/Initializing") || m.owner.name.equals("nz/rd/determino/guest/Unboxing")
                || m.node.visibleAnnotations != null && m.node.visibleAnnotations.stream().anyMatch(a -> a.desc.equals("Ljdk/internal/vm/annotation/Hidden;"));
    }

    /** The frames of a thread, without those that are making the throwable, if there is one. */
    private static List<At> where(GuestThread t, Obj throwable) {
        List<At> trace = new ArrayList<>();
        boolean own = throwable != null;
        for (int i = t.frames.size() - 1; i >= 0; i--) {
            Frame f = t.frames.get(i);
            if (own && (f.m.name.equals("fillInStackTrace") || f.m.name.equals("<init>") && f.locals[0] == throwable)) {
                continue;
            }
            own = false;
            if (hidden(f.m)) {
                continue;
            }
            trace.add(new At(f.m.owner, f.m.name, line(f.m, at(f))));
        }
        return trace;
    }

    /** The instruction a frame is at, or whose call it waits for. */
    static int at(Frame f) {
        return Math.min(f.inCall ? f.pc - 1 : f.pc, f.m.code.length - 1);
    }

    static int line(Klass.Method m, int pc) {
        for (; pc >= 0; pc--) {
            if (m.code[pc] instanceof LineNumberNode n) {
                return n.line;
            }
        }
        return -1;
    }
}
