package nz.rd.determino.internal.scope;

/**
 * A part of a program, named by a pattern: a package, a class, a method or a loop. Classes are named by their binary
 * names ({@code pkg.Outer$Inner}); a JDK class in its internal form ({@code java/util/HashMap}) is the same class.
 *
 * <p>The forms, from the broadest:
 * <ul>
 *   <li>{@code **}: every class;
 *   <li>{@code jdk}: the JDK's classes, by their own names (those of the {@code java.*} and {@code jdk.*} modules), and
 *       the run's copies of them, by the copies' names;
 *   <li>{@code pkg.**}: every class in the package and its subpackages;
 *   <li>{@code pkg.*}: every class in the package, nested ones included, not its subpackages';
 *   <li>{@code pkg.Class*}: every class whose name starts so ({@code java.lang.Thread*} has {@code ThreadGroup});
 *   <li>{@code pkg.Class}: the class and its nested classes;
 *   <li>{@code pkg.Class#*}: the class alone, not its nested classes;
 *   <li>{@code pkg.Class#method}: the class's methods of that name, every overload;
 *   <li>{@code pkg.Class#method:line}, {@code pkg.Class#method[n]}: a loop, by the line its head is on or by its place
 *       among the method's loops (from 1, in bytecode order).
 * </ul>
 *
 * <p>Where several scopes name a place, the closest wins ({@link #compareTo}): a loop over a method, a method over a
 * class, a class over a package; between two of the same level, the longer name (a nested class over its outer class,
 * {@code java.util.Collections$Synchronized*} over {@code java.util.Collections}); then a package over a tree.
 */
public final class Scope implements Comparable<Scope> {
    /** What a pattern names, broadest first. */
    enum Form {
        TREE,
        JDK,
        PACKAGE,
        CLASS_PREFIX,
        CLASS,
        EXACT_CLASS,
        METHOD,
        LINE,
        NTH
    }

    /** Where the sandbox's copies of JDK classes are, by binary name. */
    public static final String SURROGATE = "determino.surrogate.";

    /**
     * {@code jdk}: the JDK's classes, by their own names (a class of a package of the boot layer's {@code java.*} and
     * {@code jdk.*} modules) and by their copies' (whatever is under {@link #SURROGATE}). Closer than {@code **} only.
     */
    public static final Scope JDK = new Scope(Form.JDK, "", null, -1, "jdk");

    /** The packages of the JDK's modules, with a trailing dot. */
    private static final class JdkPackages {
        static final java.util.Set<String> ALL = ModuleLayer.boot().modules().stream()
                .filter(m -> m.getName().startsWith("java.") || m.getName().startsWith("jdk."))
                .flatMap(m -> m.getPackages().stream())
                .map(p -> p + ".")
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /** Whether {@code name} is a package of the JDK's modules. */
    public static boolean isJdkPackage(String name) {
        return JdkPackages.ALL.contains(name + ".");
    }

    /** Whether a class (binary name) is the JDK's, by its own name or its copy's ({@link #JDK}). */
    public static boolean isJdk(String className) {
        if (className.startsWith(SURROGATE)) {
            return true;
        }
        String n = className.startsWith("[") ? className.replaceFirst("^\\[+L?", "") : className;
        int dot = n.lastIndexOf('.');
        return dot > 0 && JdkPackages.ALL.contains(n.substring(0, dot + 1));
    }

    final Form form;
    /** The class, or the package or name prefix (with its last dot for a package or tree). */
    final String name;

    final String method;
    /** The line or the place, for {@link Form#LINE} and {@link Form#NTH}. */
    final int number;

    private final String text;

    private Scope(Form form, String name, String method, int number, String text) {
        this.form = form;
        this.name = name;
        this.method = method;
        this.number = number;
        this.text = text;
    }

    /** A scope in any of the forms the class documents; '/' is read as '.'. */
    public static Scope parse(String text) {
        String t = text.trim().replace('/', '.');
        int hash = t.indexOf('#');
        if (hash < 0) {
            if (t.equals("**")) {
                return new Scope(Form.TREE, "", null, -1, text); // Every class.
            }
            if (t.equals("jdk")) {
                return JDK;
            }
            if (t.endsWith(".**")) {
                return new Scope(Form.TREE, checked(t.substring(0, t.length() - 2), text), null, -1, text);
            }
            if (t.endsWith(".*")) {
                return new Scope(Form.PACKAGE, checked(t.substring(0, t.length() - 1), text), null, -1, text);
            }
            if (t.endsWith("*")) {
                return new Scope(Form.CLASS_PREFIX, checked(t.substring(0, t.length() - 1), text), null, -1, text);
            }
            return new Scope(Form.CLASS, checked(t, text), null, -1, text);
        }
        String c = checked(t.substring(0, hash), text);
        String m = t.substring(hash + 1);
        if (m.equals("*")) {
            return new Scope(Form.EXACT_CLASS, c, null, -1, text);
        }
        int colon = m.indexOf(':'), bracket = m.indexOf('[');
        if (colon > 0 && bracket < 0) {
            return new Scope(
                    Form.LINE, c, method(m.substring(0, colon), text), number(m.substring(colon + 1), text), text);
        }
        if (bracket > 0 && colon < 0 && m.endsWith("]")) {
            return new Scope(
                    Form.NTH,
                    c,
                    method(m.substring(0, bracket), text),
                    number(m.substring(bracket + 1, m.length() - 1), text),
                    text);
        }
        return new Scope(Form.METHOD, c, method(m, text), -1, text);
    }

    /**
     * A scope of classes, as a scenario's settings per scope take it: {@code pkg.**}, {@code pkg.*} or
     * {@code pkg.Class} (a JDK class by its own name), and nothing narrower. {@code option} names the setting, for
     * the exception that says what is wrong.
     */
    public static Scope classes(String text, String option) {
        return classes(text, option, null);
    }

    /** {@link #classes(String, String)}, the exception saying too what the scope is matched against ({@code against}, if given). */
    public static Scope classes(String text, String option, String against) {
        String t = text == null ? "" : text.trim();
        if (t.equals("**") || t.equals("jdk")) {
            return parse(t);
        }
        String name = t.endsWith(".**")
                ? t.substring(0, t.length() - 3)
                : t.endsWith(".*") ? t.substring(0, t.length() - 2) : t;
        boolean ok = !name.isEmpty();
        for (String part : name.split("\\.", -1)) {
            ok &= !part.isEmpty()
                    && Character.isJavaIdentifierStart(part.charAt(0))
                    && part.chars().allMatch(Character::isJavaIdentifierPart);
        }
        if (!ok) {
            throw new IllegalArgumentException(option
                    + ": a scope of classes is \"pkg.**\" (the package and its subpackages), \"pkg.*\" (the package),"
                    + " \"pkg.Class\" (the class and its nested classes), \"jdk\" (the JDK's classes) or \"**\" (every class), not \""
                    + text + "\""
                    + (against == null ? "" : "; it is matched against " + against));
        }
        if (name.startsWith("java.") && !t.equals(name) && !packageInJdk(name, t)) {
            // The JDK alone may define classes there. A program's own package can't be checked, as its classes aren't loaded;
            // and a class may be another JDK's: its scope is warned of when a run is made.
            throw new IllegalArgumentException(
                    option + ": this JDK has no package " + name + ", which \"" + text + "\" names");
        }
        return parse(t);
    }

    /** Whether the running JDK has the package that {@code scope} names, or for {@code pkg.**} one below it. */
    private static boolean packageInJdk(String name, String scope) {
        return ModuleLayer.boot().modules().stream()
                .flatMap(m -> m.getPackages().stream())
                .anyMatch(p -> p.equals(name) || scope.endsWith(".**") && p.startsWith(name + "."));
    }

    /**
     * A JDK class or package as {@code treat} takes it: {@code pkg.*} is the package; anything else is a class
     * with its nested classes, by that exact name (so {@code pkg.**} names no class).
     */
    public static Scope jdkClasses(String text) {
        return text.endsWith(".*")
                ? new Scope(Form.PACKAGE, text.substring(0, text.length() - 1), null, -1, text)
                : new Scope(Form.CLASS, text, null, -1, text);
    }

    /**
     * A scope of methods, as the options that name methods take it ({@code faultPoint}, {@code probe},
     * {@code spinWaits}): {@code pkg.Class#method} (every overload) or {@code pkg.Class#*} (every method the class
     * declares). {@code option} names the setting, for the exception that says what is wrong.
     */
    public static Scope methods(String text, String option) {
        Scope s;
        try {
            s = parse(text == null ? "" : text);
        } catch (IllegalArgumentException e) {
            s = null;
        }
        if (s == null || s.form != Form.METHOD && s.form != Form.EXACT_CLASS) {
            throw new IllegalArgumentException(
                    option + ": methods are \"pkg.Class#method\" (every overload) or \"pkg.Class#*\" (every method the"
                            + " class declares), not \"" + text + "\"");
        }
        return s;
    }

    private static String checked(String name, String text) {
        if (name.isEmpty() || name.equals(".")) {
            throw new IllegalArgumentException(FORMS + text);
        }
        return name;
    }

    private static String method(String m, String text) {
        if (m.isEmpty()) {
            throw new IllegalArgumentException(FORMS + text);
        }
        return m;
    }

    private static int number(String n, String text) {
        if (n.isEmpty() || n.length() > 9 || !n.chars().allMatch(Character::isDigit)) {
            throw new IllegalArgumentException(FORMS + text);
        }
        return Integer.parseInt(n);
    }

    private static final String FORMS =
            "a scope is \"pkg.**\", \"pkg.*\", \"pkg.Class*\", \"pkg.Class\", \"pkg.Class#*\", \"pkg.Class#method\","
                    + " \"pkg.Class#method:line\" or \"pkg.Class#method[n]\": ";

    /** Whether it names the class {@code className} (binary name, '.' separated) as a whole, or code in it. */
    public boolean matchesClass(String className) {
        return matches(className, null, -1, -1);
    }

    /**
     * Whether it names a place in {@code className}: the class itself ({@code method} null), a method, or the
     * {@code nth} loop (from 1; -1 not known) of {@code method}, whose head is at {@code line}. A scope of a method
     * or a loop names no class as a whole.
     */
    public boolean matches(String className, String method, int line, int nth) {
        return switch (form) {
            case TREE, CLASS_PREFIX -> className.startsWith(name);
            case PACKAGE -> className.startsWith(name) && className.indexOf('.', name.length()) < 0;
            case JDK -> isJdk(className);
            case CLASS -> className.startsWith(name)
                    && (className.length() == name.length() || className.charAt(name.length()) == '$');
            case EXACT_CLASS -> className.equals(name);
            case METHOD -> className.equals(name) && this.method.equals(method);
            case LINE -> className.equals(name) && this.method.equals(method) && number == line;
            case NTH -> className.equals(name) && this.method.equals(method) && number == nth;
        };
    }

    /** 0 a package or a tree, 1 a class, 2 a method, 3 a loop. */
    int level() {
        return switch (form) {
            case TREE, JDK, PACKAGE -> 0;
            case CLASS_PREFIX, CLASS, EXACT_CLASS -> 1;
            case METHOD -> 2;
            case LINE, NTH -> 3;
        };
    }

    /**
     * How closely it names a place, against another scope that names it too: positive if this one is closer. By
     * level, then by the length of the class or package name (for a package or class level only: a method's or
     * loop's class is one class), then by form.
     */
    @Override
    public int compareTo(Scope o) {
        int c = Integer.compare(level(), o.level());
        if (c != 0) {
            return c;
        }
        if (level() <= 1) {
            c = Integer.compare(name.length(), o.name.length());
            if (c != 0) {
                return c;
            }
            return Integer.compare(form.ordinal(), o.form.ordinal());
        }
        return 0;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Scope s
                && s.form == form
                && s.name.equals(name)
                && java.util.Objects.equals(s.method, method)
                && s.number == number;
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(form, name, method, number);
    }

    /** The class, package or prefix it names, binary, a package's with its last dot ({@code "java.util."}). */
    public String named() {
        return name;
    }

    /** Whether it is {@code **}: every class. */
    public boolean everything() {
        return form == Form.TREE && name.isEmpty();
    }

    /** The class it names exactly ({@code pkg.Class}, binary), or null for a pattern of several or a narrower scope. */
    public String exactClass() {
        return form == Form.CLASS || form == Form.EXACT_CLASS ? name : null;
    }

    /** As it was given. */
    @Override
    public String toString() {
        return text;
    }
}
