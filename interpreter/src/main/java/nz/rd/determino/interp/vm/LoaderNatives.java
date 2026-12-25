package nz.rd.determino.interp.vm;

import java.util.function.BiConsumer;
import nz.rd.determino.interp.classes.ClassFile;
import nz.rd.determino.interp.sched.Sleep.Footprint;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

/**
 * Class loaders, modules, and classes that the program defines while it runs.
 *
 * <p>The machine itself finds a class by its name alone ({@link Machine#klass}): the program's from the referee's
 * source, the JDK's from its image. What a program sees of loaders and modules is the JDK's own objects, made by the
 * JDK's own code, stepped. A JVM makes them as it starts; here it is done when a program first asks, for a run that
 * never asks would pay for it: the three built-in loaders ({@code ClassLoaders}'s initializer) some thirty thousand
 * instructions, the modules two million (guest.Modules). A Class object's two fields for them are filled in then.
 *
 * <p>Not here: two classes of one name in two loaders, which ends the run by name; a class that the machine must find
 * for the code of a class of the program's own loader is not asked of that loader; hidden classes. The rules of
 * modules for access are not kept: every access is allowed.
 */
final class LoaderNatives {
    private static final String BUILTIN = "jdk/internal/loader/ClassLoaders";
    private static final String MODULES = "nz/rd/determino/guest/Modules";

    private final Machine vm;

    /** The module that each package of a loader is in, for the modules that the JDK's code has defined. */
    private final java.util.Map<String, Obj> packages = new java.util.HashMap<>();

    private static String place(Object loader, String pkg) {
        return (loader == null ? "" : ((Obj) loader).id) + "/" + pkg;
    }

    private LoaderNatives(Machine vm) {
        this.vm = vm;
    }

    static void register(Machine vm, BiConsumer<String, Natives.Model> reg) {
        LoaderNatives n = new LoaderNatives(vm);
        n.mirrors(reg);
        n.loaders(reg);
        n.modules(reg);
        n.files(reg);
        n.urls(reg);
        n.defining(reg);
    }

    private static Klass klass(Object mirror) {
        return (Klass) ((Obj) mirror).vmData;
    }

    // ---- which loader and module a class has ----

    private interface Before {
        boolean ready(GuestThread t, Object[] a);
    }

    /** The JDK's own body of a method, once {@code before} is ready. */
    private void body(BiConsumer<String, Natives.Model> reg, String owner, String method, Before before) {
        reg.accept(owner + "." + method, (t, a) -> {
            if (!before.ready(t, a)) {
                return Natives.RETRY;
            }
            vm.invoke.push(t, vm.klass(owner).methods.get(method), a, null);
            return Natives.CALLED;
        });
    }

    private void mirrors(BiConsumer<String, Natives.Model> reg) {
        for (String method : new String[] {"getClassLoader()Ljava/lang/ClassLoader;", "getClassLoader0()Ljava/lang/ClassLoader;", "getPackage()Ljava/lang/Package;"}) {
            body(reg, "java/lang/Class", method, (t, a) -> loaderKnown(t, (Obj) a[0]));
        }
        for (String method : new String[] {"getResource(Ljava/lang/String;)Ljava/net/URL;", "getResourceAsStream(Ljava/lang/String;)Ljava/io/InputStream;"}) {
            body(reg, "java/lang/Class", method, (t, a) -> loaderKnown(t, (Obj) a[0]) && moduleKnown(t, (Obj) a[0]));
        }
        body(reg, "java/lang/Class", "getModule()Ljava/lang/Module;", (t, a) -> moduleKnown(t, (Obj) a[0]));
    }

    /** What a class is by for its loader and module: an array is where its elements' class is, a lambda's class where the lambda is written. */
    private static Klass element(Klass k) {
        while (k.isArray()) {
            k = k.component;
        }
        return k;
    }

    static String sourceName(Machine vm, Klass k) {
        int written = k.name.indexOf("$$");
        return written > 0 && vm.source.find(k.name) == null ? k.name.substring(0, written) : k.name;
    }

    /** Fills in the Class object's loader, if it has one and that isn't there yet. False: not yet, the built-in loaders are being made. */
    boolean loaderKnown(GuestThread t, Obj mirror) {
        Klass k = element(klass(mirror));
        if (vm.getField(mirror, "classLoader") != null || k.primitive) {
            return true;
        }
        if (k.file != null) { // the program's own loader defined it, and that may have been null
            vm.setField(mirror, "classLoader", vm.getField(vm.mirror(k), "classLoader"));
            return true;
        }
        String loader = vm.source.loader(sourceName(vm, k));
        if (loader.equals("bootstrap")) {
            return true;
        }
        Obj object = builtin(t, loader);
        if (object == null) {
            return false;
        }
        vm.setField(mirror, "classLoader", object);
        return true;
    }

    /** The built-in loader, "platform" or "app"; or null while it is being made. */
    private Obj builtin(GuestThread t, String loader) {
        Klass k = vm.klass(BUILTIN);
        return vm.ensureInit(t, k) ? (Obj) k.statics[k.field(loader.equals("app") ? "APP_LOADER" : "PLATFORM_LOADER").slot] : null;
    }

    private boolean moduleKnown(GuestThread t, Obj mirror) {
        Klass k = element(klass(mirror));
        if (vm.getField(mirror, "module") != null) {
            return true;
        }
        if (k.primitive || k.file == null && vm.source.isJdks(sourceName(vm, k))) {
            if (!vm.ensureInit(t, vm.klass(MODULES))) {
                return false;
            }
            // Null still, as in a JVM, for the code that is setting the modules up.
            vm.setField(mirror, "module", defined(k.primitive ? "java.base" : vm.source.module(sourceName(vm, k))));
            return true;
        }
        if (!loaderKnown(t, mirror)) {
            return false;
        }
        // Of a class that was defined: the module that its loader has the package in (a proxy's), else the loader's unnamed one.
        Obj loader = (Obj) vm.getField(mirror, "classLoader");
        Obj module = packages.get(place(loader, k.name.substring(0, Math.max(0, k.name.lastIndexOf('/')))));
        if (module == null && loader == null) {
            Klass boot = vm.klass("jdk/internal/loader/BootLoader");
            if (!vm.ensureInit(t, boot)) {
                return false;
            }
            module = (Obj) boot.statics[boot.field("UNNAMED_MODULE").slot];
        }
        vm.setField(mirror, "module", module != null ? module : vm.getField(loader, "unnamedModule"));
        return true;
    }

    /** The module of this name among those the JDK's code has defined, or null. */
    private Obj defined(String name) {
        for (Object o : vm.held) {
            if (o instanceof Obj m && m.klass.name.equals("java/lang/Module") && name.equals(vm.hostString(vm.getField(m, "name")))) {
                return m;
            }
        }
        return null;
    }

    private void modules(BiConsumer<String, Natives.Model> reg) {
        reg.accept(MODULES + ".boot()Ljava/lang/ModuleLayer;", (t, a) -> {
            Klass boot = vm.klass("jdk/internal/module/ModuleBootstrap");
            if (!vm.ensureInit(t, boot)) {
                return Natives.RETRY;
            }
            vm.invoke.push(t, boot.methods.get("boot()Ljava/lang/ModuleLayer;"), new Object[0], null);
            return Natives.CALLED;
        });
        reg.accept(MODULES + ".ready(Ljava/lang/ModuleLayer;)V", (t, a) -> {
            Klass system = vm.klass("java/lang/System");
            system.poke(system.field("bootLayer").slot, a[0]);
            return null;
        });
        reg.accept("jdk/internal/loader/BootLoader.getSystemPackageLocation(Ljava/lang/String;)Ljava/lang/String;", (t, a) -> {
            String module = vm.source.moduleOfPackage(vm.hostString(a[0]));
            return module == null ? null : vm.string(t, "jrt:/" + module);
        });
        body(reg, "java/lang/ModuleLayer", "boot()Ljava/lang/ModuleLayer;", (t, a) -> vm.ensureInit(t, vm.klass(MODULES)));
        body(reg, "java/lang/System$2", "getBootLayer()Ljava/lang/ModuleLayer;", (t, a) -> vm.ensureInit(t, vm.klass(MODULES)));
        String m = "java/lang/Module.";
        reg.accept(m + "defineModule0(Ljava/lang/Module;ZLjava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)V", (t, a) -> {
            vm.held.add(a[0]);
            for (Object pkg : (Object[]) ((Arr) a[4]).data) {
                packages.put(place(vm.getField((Obj) a[0], "loader"), vm.hostString(pkg).replace('.', '/')), (Obj) a[0]);
            }
            return null;
        });
        // What a module reads and exports is the JVM's to check when a class is linked; the JDK's own record of it is in Module.
        for (String told : new String[] {"addReads0(Ljava/lang/Module;Ljava/lang/Module;)V", "addExports0(Ljava/lang/Module;Ljava/lang/String;Ljava/lang/Module;)V",
            "addExportsToAll0(Ljava/lang/Module;Ljava/lang/String;)V", "addExportsToAllUnnamed0(Ljava/lang/Module;Ljava/lang/String;)V"}) {
            reg.accept(m + told, (t, a) -> null);
        }
    }

    /** The files of the JDK's modules, which the JDK's code maps into memory from its image (lib/modules): the referee's source reads that image. */
    private void files(BiConsumer<String, Natives.Model> reg) {
        String reader = "jdk/internal/module/SystemModuleFinders$SystemModuleReader";
        reg.accept(reader + ".containsImageLocation(Ljava/lang/String;)Z", (t, a) -> inModule(a) == null ? 0 : 1);
        reg.accept(reader + ".open(Ljava/lang/String;)Ljava/util/Optional;", (t, a) -> {
            byte[] b = inModule(a);
            Klass files = vm.klass("nz/rd/determino/guest/ModuleFile");
            if (!vm.ensureInit(t, files)) {
                return Natives.RETRY;
            }
            vm.invoke.push(t, files.methods.get("opened([B)Ljava/util/Optional;"), new Object[] {b == null ? null : ClassNatives.bytes(vm, t, b)}, null);
            return Natives.CALLED;
        });
    }

    /** What a URL of the JDK's own (jrt:/java.base/java/lang/Object.class) opens. */
    private void urls(BiConsumer<String, Natives.Model> reg) {
        reg.accept("sun/net/www/protocol/jrt/Handler.openConnection(Ljava/net/URL;)Ljava/net/URLConnection;", (t, a) -> {
            String path = vm.hostString(vm.getField((Obj) a[1], "path"));
            int slash = path.indexOf('/', 1);
            byte[] b = slash < 0 ? null : vm.source.inModule(path.substring(1, slash), path.substring(slash + 1));
            Klass files = vm.klass("nz/rd/determino/guest/ModuleFile");
            vm.invoke.push(t, files.methods.get("connection(Ljava/net/URL;[B)Ljava/net/URLConnection;"), new Object[] {a[1], b == null ? null : ClassNatives.bytes(vm, t, b)}, null);
            return Natives.CALLED;
        });
    }

    private byte[] inModule(Object[] a) {
        return vm.source.inModule(vm.hostString(vm.getField((Obj) a[0], "module")), vm.hostString(a[1]));
    }

    // ---- loaders ----

    /** Which built-in loader this is, as a JVM names it, or null for one of the program's own. */
    static String kind(Object loader) {
        return loader == null ? "bootstrap" : switch (((Obj) loader).klass.name) {
            case BUILTIN + "$BootClassLoader" -> "bootstrap";
            case BUILTIN + "$PlatformClassLoader" -> "platform";
            case BUILTIN + "$AppClassLoader" -> "app";
            default -> null;
        };
    }

    /** Whether a class that the machine finds by itself is this built-in loader's or one's above it. */
    static boolean reaches(Machine vm, Object loader, String name) {
        Klass k = vm.klasses.get(name);
        if (k != null && k.file != null) {
            return vm.getField(vm.mirror(k), "classLoader") == loader;
        }
        String has = vm.source.loader(name);
        return switch (kind(loader)) {
            case "bootstrap" -> has.equals("bootstrap");
            case "platform" -> !has.equals("app");
            default -> true;
        };
    }

    /**
     * Calls the program's own loader's loadClass, whose answer is then the value of the call the thread is in: that
     * class, or the array class of so many dimensions of it, initialized if so asked (Class.forName).
     */
    static void ask(Machine vm, GuestThread t, Obj loader, String dotted, int dimensions, boolean initialize) {
        Klass.Method load = loader.klass.select("loadClass", "(Ljava/lang/String;)Ljava/lang/Class;");
        vm.invoke.push(t, load, new Object[] {loader, vm.string(t, dotted)}, found -> {
            if (found == null) {
                vm.throwNew(t, "java/lang/ClassNotFoundException", dotted);
                return;
            }
            Klass k = klass(found);
            for (int i = 0; i < dimensions; i++) {
                k = vm.arrayOf(k);
            }
            t.top().push(vm.mirror(k), 0);
            if (initialize) {
                vm.ensureInit(t, k); // an initializer to run is now above the caller, which goes on when it is done
            }
        });
    }

    private void loaders(BiConsumer<String, Natives.Model> reg) {
        // Counters of the JVM's own (jvmstat), kept in memory that others can look into: here in memory of the program's.
        reg.accept("jdk/internal/perf/Perf.createLong(Ljava/lang/String;IIJ)Ljava/nio/ByteBuffer;", (t, a) -> {
            Klass buffer = vm.klass("java/nio/ByteBuffer");
            if (!vm.ensureInit(t, buffer)) {
                return Natives.RETRY;
            }
            vm.invoke.push(t, buffer.methods.get("allocate(I)Ljava/nio/ByteBuffer;"), new Object[] {8}, null);
            return Natives.CALLED;
        });
        String c = "java/lang/ClassLoader.";
        reg.accept(c + "getSystemClassLoader()Ljava/lang/ClassLoader;", (t, a) -> builtin(t, "app") == null ? Natives.RETRY : builtin(t, "app"));
        reg.accept(c + "findBootstrapClass(Ljava/lang/String;)Ljava/lang/Class;", (t, a) -> found(null, a[0]));
        reg.accept(c + "findLoadedClass0(Ljava/lang/String;)Ljava/lang/Class;", (t, a) -> kind(a[0]) != null || vm.visible(t, Footprint.ALL) ? found(a[0], a[1]) : Natives.RETRY); // of a loader of the program's: who came first?
        // In place of the body, which looks through the files of the class path: the program's classes are the referee's to find, above.
        String builtin = "jdk/internal/loader/BuiltinClassLoader.";
        reg.accept(builtin + "findClassOnClassPathOrNull(Ljava/lang/String;)Ljava/lang/Class;", (t, a) -> null);
        reg.accept(builtin + "findClassInModuleOrNull(Ljdk/internal/loader/BuiltinClassLoader$LoadedModule;Ljava/lang/String;)Ljava/lang/Class;", (t, a) -> found(a[0], a[2]));
        resources(reg, "findResourceOnClassPath(Ljava/lang/String;)Ljava/net/URL;", "first([Ljava/lang/String;)Ljava/net/URL;");
        resources(reg, "findResourcesOnClassPath(Ljava/lang/String;)Ljava/util/Enumeration;", "all([Ljava/lang/String;)Ljava/util/Enumeration;");
        // The main thread's context loader is the application's; the threads it starts have it from it. Until one is
        // asked for, the field has Thread's Class object in its place (Machine.bootMainThread).
        reg.accept("java/lang/Thread.getContextClassLoader()Ljava/lang/ClassLoader;", (t, a) -> {
            Obj thread = (Obj) a[0];
            if (vm.getField(thread, "contextClassLoader") == vm.mirror(vm.klass("java/lang/Thread"))) {
                // A new thread takes its parent's loader, whichever it is: Thread's constructor asks nothing of the
                // loader itself, so what stands for it is handed on as it stands. (Else every run that makes a thread
                // would set up the loaders, some fifty thousand steps, for a field nobody reads.)
                Klass.Method asks = t.frames.isEmpty() ? null : t.top().m;
                if (asks != null && asks.owner.name.equals("java/lang/Thread") && (asks.name.equals("<init>") || asks.name.equals("contextClassLoader"))) {
                    return vm.getField(thread, "contextClassLoader");
                }
                Obj app = builtin(t, "app");
                if (app == null) {
                    return Natives.RETRY;
                }
                vm.setField(thread, "contextClassLoader", app);
            }
            return vm.getField(thread, "contextClassLoader");
        });
        // The loader of the latest frame whose class is the program's own (ObjectInputStream finds its classes by it).
        reg.accept("jdk/internal/misc/VM.latestUserDefinedLoader0()Ljava/lang/ClassLoader;", (t, a) -> {
            for (int i = t.frames.size() - 1; i >= 0; i--) {
                Klass k = t.frames.get(i).m.owner;
                if (k.name.startsWith("java/lang/invoke/") || k.name.startsWith("jdk/internal/reflect/") || k.file == null && !vm.source.loader(sourceName(vm, k)).equals("app")) {
                    continue;
                }
                Obj mirror = vm.mirror(k);
                return loaderKnown(t, mirror) ? vm.getField(mirror, "classLoader") : Natives.RETRY;
            }
            return null;
        });
    }

    /**
     * A file that comes with the program's classes is a file of the run's own system, in a directory for each place
     * the referee has classes from; the loader answers with its URL, and the JDK reads it as it does any file.
     */
    private void resources(BiConsumer<String, Natives.Model> reg, String asked, String answer) {
        String loader = "jdk/internal/loader/BuiltinClassLoader";
        reg.accept(loader + "." + asked, (t, a) -> {
            String name = vm.hostString(a[1]);
            java.util.Map<Integer, byte[]> found = vm.source.resources(name);
            boolean here = "app".equals(kind(a[0])); // the two others have no class path
            if (found.isEmpty() || !here) {
                if (here && vm.source.hasDirectory(name)) {
                    throw vm.unmodelled("a directory of the program's own as a resource (" + name + ")");
                }
                vm.invoke.push(t, vm.klass(loader).methods.get(asked), a, null); // the JDK's own body, which finds none
                return Natives.CALLED;
            }
            Klass files = vm.klass("nz/rd/determino/guest/ProgramFiles");
            if (!vm.ensureInit(t, files)) {
                return Natives.RETRY;
            }
            Arr paths = vm.newArray(t, vm.klass("[Ljava/lang/String;"), found.size());
            int i = 0;
            for (java.util.Map.Entry<Integer, byte[]> f : found.entrySet()) {
                paths.poke(i++, vm.string(t, vm.os.programFile(f.getKey(), name, f.getValue())));
            }
            vm.invoke.push(t, files.methods.get(answer), new Object[] {paths}, null);
            return Natives.CALLED;
        });
    }

    /** The class of this name that this very loader has defined, or null. A class of a built-in loader counts as defined before it is first used. */
    private Object found(Object loader, Object dotted) {
        String name = vm.hostString(dotted).replace('.', '/');
        String kind = kind(loader);
        if (kind == null) {
            Klass k = vm.klasses.get(name);
            return k != null && k.file != null && vm.getField(vm.mirror(k), "classLoader") == loader ? vm.mirror(k) : null;
        }
        return name.startsWith("[") || vm.source.find(name) == null || !vm.source.loader(name).equals(kind) ? null : vm.mirror(vm.klass(name));
    }

    // ---- classes defined while the program runs ----

    private void defining(BiConsumer<String, Natives.Model> reg) {
        reg.accept("java/lang/ClassLoader.defineClass1(Ljava/lang/ClassLoader;Ljava/lang/String;[BIILjava/security/ProtectionDomain;Ljava/lang/String;)Ljava/lang/Class;",
                (t, a) -> define(t, (Obj) a[0], vm.hostString(a[1]), (Arr) a[2], (Integer) a[3], (Integer) a[4]));
        reg.accept("java/lang/ClassLoader.defineClass0(Ljava/lang/ClassLoader;Ljava/lang/Class;Ljava/lang/String;[BIILjava/security/ProtectionDomain;ZILjava/lang/Object;)Ljava/lang/Class;", (t, a) -> {
            if (((Integer) a[8] & 2) != 0) {
                throw vm.unmodelled("a hidden class (" + vm.hostString(a[2]) + ")");
            }
            return define(t, (Obj) a[0], vm.hostString(a[2]), (Arr) a[3], (Integer) a[4], (Integer) a[5]);
        });
    }

    private Object define(GuestThread t, Obj loader, String wanted, Arr from, int offset, int length) {
        if (!vm.visible(t, Footprint.ALL)) { // the second to define a class is refused
            return Natives.RETRY;
        }
        byte[] b = java.util.Arrays.copyOfRange((byte[]) from.data, offset, offset + length);
        String called = wanted == null ? "<Unknown>" : wanted.replace('.', '/');
        if (b.length < 4 || java.nio.ByteBuffer.wrap(b).getInt() != 0xCAFEBABE) {
            vm.throwNew(t, "java/lang/ClassFormatError", b.length < 4 ? "Truncated class file"
                    : "Incompatible magic value " + (java.nio.ByteBuffer.wrap(b).getInt() & 0xffffffffL) + " in class file " + called);
            return null;
        }
        ClassNode node = new ClassNode();
        ClassFile file;
        try {
            new ClassReader(b).accept(node, ClassReader.SKIP_FRAMES);
            file = new ClassFile(b);
        } catch (RuntimeException e) {
            vm.throwNew(t, "java/lang/ClassFormatError", "Truncated class file");
            return null;
        }
        if (wanted != null && !node.name.equals(called)) {
            vm.throwNew(t, "java/lang/NoClassDefFoundError", called + " (wrong name: " + node.name + ")");
            return null;
        }
        Klass had = vm.klasses.get(node.name);
        if (had != null && had.file != null && vm.getField(vm.mirror(had), "classLoader") == loader) {
            vm.throwNew(t, "java/lang/LinkageError", "loader " + named(loader) + " attempted duplicate class definition for " + node.name.replace('/', '.') + ". (" + node.name.replace('/', '.') + " is in " + whereIs(vm, had) + ")");
            return null;
        }
        if (had != null || vm.source.find(node.name) != null) {
            throw vm.unmodelled("two classes of one name, by two class loaders (" + node.name + ")");
        }
        Klass k = vm.define(node);
        k.file = file;
        vm.setField(vm.mirror(k), "classLoader", loader);
        return vm.mirror(k);
    }

    private String named(Obj loader) {
        return loader == null ? "'bootstrap'" : vm.hostString(vm.getField(loader, "nameAndId"));
    }

    /** Where a class is, as a JVM's messages say it (see ClassSource.whereIs), also for one that the program defined. */
    static String whereIs(Machine vm, Klass k) {
        if (k.file == null) {
            return vm.source.whereIs(k.name);
        }
        Obj loader = (Obj) vm.getField(vm.mirror(k), "classLoader");
        if (loader == null) {
            return "unnamed module of loader 'bootstrap'";
        }
        if (kind(loader) != null) {
            return "unnamed module of loader '" + kind(loader) + "'";
        }
        Obj parent = (Obj) vm.getField(loader, "parent");
        return "unnamed module of loader " + vm.hostString(vm.getField(loader, "nameAndId")) + ", parent loader "
                + (kind(parent) != null ? "'" + kind(parent) + "'" : vm.hostString(vm.getField(parent, "nameAndId")));
    }
}
