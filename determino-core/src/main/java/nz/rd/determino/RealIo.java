package nz.rd.determino;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * What happens when a run's thread reaches the outside world for real: a native method of the JDK that opens a file,
 * a socket, asks the host's resolver, starts a process, loads native code or reads the host machine's state (see
 * {@code JdkNatives}, which lists and classifies every one). The run's own disks, network and clocks answer the
 * program's calls; this catches what rewriting the program can't: JDK code calling the JDK.
 *
 * <p>The check sits in front of the native call, in the JDK itself (a Java agent that determino installs rewrites
 * the JDK methods that call each one), so nothing has happened yet when it fails: no packet sent, no file touched.
 * It applies on a run's threads only, and not when determino itself is the caller (its class loader reading the class
 * path, say). A site is the native method with the JDK method the program called and the program's frame that called
 * it. A failed check ends the run {@code UNSUPPORTED}, naming the site.
 *
 * @param fail kinds that end the run, before the call
 * @param report kinds reported once per site (stderr), then allowed
 * @param allowed sites allowed without a report: a prefix of the JDK method the program called (e.g.
 *     {@code "java.util.TimeZone."}) or of the program's frame (e.g. {@code "com.example.storage."})
 */
public record RealIo(Set<Kind> fail, Set<Kind> report, List<String> allowed) {
    /** Fail on files, network, DNS, processes and native code; report reads of the host's state. */
    public static final RealIo DEFAULT = new RealIo(
            EnumSet.of(Kind.FILES, Kind.NETWORK, Kind.DNS, Kind.PROCESS, Kind.NATIVE_CODE),
            EnumSet.of(Kind.HOST),
            List.of());

    /** Report everything once per site, fail on nothing: for surveying what a program reaches. */
    public static final RealIo REPORT = new RealIo(Set.of(), trapped(), List.of());

    /** Fail on everything trapped, the host's state included. */
    public static final RealIo STRICT = new RealIo(trapped(), Set.of(), List.of());

    /** No checks. The host agent is loaded all the same, for what else it models (a lambda's name, the JDK's clock). */
    public static final RealIo OFF = new RealIo(Set.of(), Set.of(), List.of());

    /**
     * A scenario's default: {@link #DEFAULT}, or as the system property {@code determino.realIo} says
     * ({@code off}, {@code default}, {@code report} or {@code strict}, in any case), to check or survey a whole test run.
     */
    public static RealIo fromProperty() {
        return switch (nz.rd.determino.internal.engine.SystemProperties.choice(
                nz.rd.determino.internal.engine.SystemProperties.REAL_IO,
                "default",
                "off",
                "default",
                "report",
                "strict")) {
            case "report" -> REPORT;
            case "strict" -> STRICT;
            case "off" -> OFF;
            default -> DEFAULT;
        };
    }

    public RealIo {
        fail = fail.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(fail));
        report = report.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(report));
        allowed = List.copyOf(allowed);
        for (Set<Kind> kinds : List.of(fail, report)) {
            for (Kind k : kinds) {
                if (!k.trapped) {
                    throw new IllegalArgumentException(k + " is not trapped");
                }
            }
        }
    }

    /** The same, also allowing these sites (prefixes of the JDK method called, or of the program's frame calling it). */
    public RealIo allow(String... prefixes) {
        List<String> a = new java.util.ArrayList<>(allowed);
        a.addAll(List.of(prefixes));
        return new RealIo(fail, report, a);
    }

    public boolean off() {
        return fail.isEmpty() && report.isEmpty();
    }

    /** What to do at a site of this kind: fail, report, or nothing. */
    public Action action(Kind kind, String api, String caller) {
        Objects.requireNonNull(kind);
        if (!fail.contains(kind) && !report.contains(kind)) {
            return Action.ALLOW;
        }
        for (String a : allowed) {
            if ((api != null && api.startsWith(a)) || (caller != null && caller.startsWith(a))) {
                return Action.ALLOW;
            }
        }
        return fail.contains(kind) ? Action.FAIL : Action.REPORT;
    }

    /** What a native method of the JDK does, as {@code JdkNatives} lists them: the kinds of real I/O a run can reach. */
    public enum Kind {
        /** Opens, reads, writes, stats or lists real files, or the file descriptors behind them. */
        FILES(true),
        /** Real sockets, datagrams, pipes and selectors. */
        NETWORK(true),
        /** The host's resolver: forward and reverse lookups. */
        DNS(true),
        /** Starts, waits for, signals or inspects real processes. */
        PROCESS(true),
        /** Loads or calls native code (libraries, the foreign function interface, PKCS#11 tokens). */
        NATIVE_CODE(true),
        /** Reads the host machine's state: its pid, environment, network interfaces, containers, load, randomness. */
        HOST(true),
        /**
         * An operation on a file descriptor or socket that is already open (read, write, seek, close, poll...). Not
         * trapped: whatever opened it was (an open, connect, bind or accept of a listening socket), so the program
         * can only hold one that determino, class loading or an allowed site opened.
         */
        FD(false),
        /** The host's clocks. Not trapped: the JDK reads them everywhere; the program's own calls are rewritten instead. */
        CLOCK(false),
        /** Within the JVM: memory, reflection, threads, class loading, maths, compression. */
        NONE(false),
        /** Not reviewed (desktop, JVMCI, the serviceability agent, ...): not trapped. */
        UNREVIEWED(false);

        /** Whether determino's Java agent puts a check in front of these. */
        public final boolean trapped;

        Kind(boolean trapped) {
            this.trapped = trapped;
        }
    }

    public enum Action {
        ALLOW,
        REPORT,
        FAIL
    }

    private static Set<Kind> trapped() {
        EnumSet<Kind> s = EnumSet.noneOf(Kind.class);
        for (Kind k : Kind.values()) {
            if (k.trapped) {
                s.add(k);
            }
        }
        return s;
    }
}
