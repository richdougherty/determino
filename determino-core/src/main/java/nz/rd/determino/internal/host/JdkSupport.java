package nz.rd.determino.internal.host;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import nz.rd.determino.internal.engine.SystemProperties;

/**
 * Whether this JVM is one determino supports, checked before the first sandbox is built, so a run on the wrong JDK
 * fails at once with a reason instead of later, oddly. Supported: the feature versions whose native methods have been
 * reviewed ({@code # JDKs:} in {@code jdk-natives.txt}; see {@link JdkNatives}): on any other the real I/O checks
 * can't vouch for what the JDK does, and the surrogate JDK sources may not match. And a full JDK, not a trimmed
 * runtime: the host agent attaches with {@code jdk.attach}, and the stall detector reads {@code java.management}.
 *
 * <p>And Linux, macOS or Windows, whose JDKs the inventory lists ({@code 21}, {@code 21-macos}, {@code 21-windows}).
 * On Windows a run's paths are still POSIX's: the host agent makes {@code java.io.File} and the default
 * {@code java.nio.file} file system answer as Linux's on a run's thread ({@code PosixPaths}). Not any other system,
 * whose JDK's natives aren't listed.
 *
 * <p>{@code -Ddetermino.anyJdk=true} skips the version and operating-system checks (to try a new JDK or system: then
 * review its natives, see {@code JdkNativesTest}).
 */
public final class JdkSupport {
    private JdkSupport() {}

    private static volatile boolean checked;

    /** The feature versions supported, from the natives inventory: {@code 21} for {@code 21} and {@code 21-macos}. */
    public static List<Integer> supported() {
        List<Integer> out = new ArrayList<>();
        for (String jdk : inventoried()) {
            int feature = feature(jdk);
            if (feature > 0 && !out.contains(feature)) {
                out.add(feature);
            }
        }
        return out;
    }

    /** The JDKs the natives inventory was taken on, as its {@code # JDKs:} line names them ({@code 21}, {@code 21-macos}). */
    static List<String> inventoried() {
        List<String> out = new ArrayList<>();
        try (InputStream in = JdkSupport.class.getResourceAsStream("jdk-natives.txt")) {
            if (in == null) {
                return out;
            }
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            for (String line; (line = r.readLine()) != null && line.startsWith("#"); ) {
                if (line.startsWith("# JDKs: ")) {
                    out.addAll(List.of(line.substring(8).strip().split(" +")));
                }
            }
        } catch (IOException e) {
            // an empty list fails the check below with the reason
        }
        return out;
    }

    /** {@code 21} of {@code 21} or {@code 21-macos}; 0 if it names none. */
    private static int feature(String jdk) {
        int dash = jdk.indexOf('-');
        try {
            return Integer.parseInt(dash < 0 ? jdk : jdk.substring(0, dash));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Throws IllegalStateException, naming what's wrong, unless this JVM is supported. Cheap after the first call. */
    public static void check() {
        if (checked) {
            return;
        }
        String problem = problem(Runtime.version().feature(), SystemProperties.flag(SystemProperties.ANY_JDK, false));
        if (problem == null) {
            problem = asmProblem(thisJdksObject());
        }
        if (problem != null) {
            throw new Unsupported(problem);
        }
        checked = true;
    }

    /** This JDK's own {@code java.lang.Object} class file, or null if it can't be read. */
    private static byte[] thisJdksObject() {
        try (InputStream in = Object.class.getResourceAsStream("Object.class")) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * What's wrong with the ASM on the class path if it can't read {@code classFile}, or null. A project that names an
     * older ASM, or a library that brings one in nearer, replaces the one determino asks for: every rewriting then
     * fails, and the errors would look like the program's.
     */
    static String asmProblem(byte[] classFile) {
        if (classFile == null) {
            return null;
        }
        try {
            new org.objectweb.asm.ClassReader(classFile);
            return null;
        } catch (IllegalArgumentException e) {
            var source =
                    org.objectweb.asm.ClassReader.class.getProtectionDomain().getCodeSource();
            return "determino rewrites classes with ASM, and the ASM on the class path"
                    + (source == null ? "" : " (" + source.getLocation() + ")") + " can't read this JDK's classes: "
                    + e.getMessage() + ". It is older than the one determino asks for: another dependency brings it in"
                    + " (mvn dependency:tree -Dincludes=org.ow2.asm shows which). Set org.ow2.asm:asm to the version"
                    + " determino's own pom names, or later.";
        }
    }

    /**
     * This JVM isn't one determino supports (the JDK, its operating system or its modules, or the ASM beside it): the message says which
     * and what to do. A {@link IllegalStateException}, as callers that catch one expect.
     */
    public static final class Unsupported extends IllegalStateException {
        Unsupported(String message) {
            super(message);
        }
    }

    /**
     * Why determino doesn't run on operating system {@code osName} (as {@code os.name} gives it), or null on Linux,
     * macOS and Windows.
     */
    public static String unsupportedSystem(String osName) {
        String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        if (os.startsWith("linux") || isMac(osName) || isWindows(osName)) {
            return null;
        }
        return "determino runs on Linux, macOS and Windows, and this JVM's operating system is " + osName + ": the"
                + " inventory of the JDK's native methods (jdk-natives.txt) has none of this system's JDK, so the"
                + " real I/O guard would put no check in front of them. Run on Linux, macOS or Windows, or try this"
                + " one with -Ddetermino.anyJdk=true and review its native methods (JdkNativesTest).";
    }

    private static boolean isMac(String osName) {
        return osName != null && osName.toLowerCase(Locale.ROOT).startsWith("mac");
    }

    private static boolean isWindows(String osName) {
        return osName != null && osName.toLowerCase(Locale.ROOT).startsWith("windows");
    }

    /** What's wrong with running on this JVM, or null. */
    static String problem(int feature, boolean anyJdk) {
        return problem(feature, System.getProperty("os.name"), anyJdk);
    }

    /** What's wrong with running on this feature version, operating system and runtime's modules, or null. */
    static String problem(int feature, String osName, boolean anyJdk) {
        List<Integer> supported = supported();
        String java = "Java " + Runtime.version() + " at " + System.getProperty("java.home");
        if (!anyJdk && !supported.contains(feature)) {
            return "determino supports JDK "
                    + supported.stream()
                            .map(String::valueOf)
                            .reduce((a, b) -> a + " and " + b)
                            .orElse("?")
                    + ", and this is " + java + ". Run on a supported JDK (for Maven, JAVA_HOME decides which runs the"
                    + " tests), or try this one with -Ddetermino.anyJdk=true and review its native methods (JdkNativesTest).";
        }
        if (!anyJdk) {
            String system = unsupportedSystem(osName);
            if (system != null) {
                return system;
            }
            String suffix = isMac(osName) ? "-macos" : isWindows(osName) ? "-windows" : null;
            if (suffix != null && !inventoried().contains(feature + suffix)) {
                return "determino supports JDK " + feature + " on Linux, but the inventory of its native methods"
                        + " (jdk-natives.txt) has no " + (isMac(osName) ? "macOS" : "Windows") + " JDK " + feature
                        + ". Run on Linux, or try this one with -Ddetermino.anyJdk=true and review its native methods"
                        + " (JdkNativesTest).";
            }
        }
        for (String module : List.of("jdk.attach", "java.management", "java.instrument")) {
            if (ModuleLayer.boot().findModule(module).isEmpty()) {
                return "determino needs a full JDK, and " + java + " has no " + module
                        + " module (a trimmed runtime, or"
                        + " a JRE): the host agent attaches through jdk.attach and java.instrument, and the stall detector"
                        + " reads java.management.";
            }
        }
        return null;
    }
}
