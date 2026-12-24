package nz.rd.determino.internal.scope;

import java.util.List;
import java.util.stream.Stream;

/**
 * What the release knows about which JDK classes the run has copies of, as settings per scope: java.util's group, what
 * comes inside with the run's own common pool, and the JDK classes a scenario brings inside. Facts of the release, not
 * of an edition: how the copies step and synchronise is the edition's table's ({@code JdkTable}). A run's own settings
 * go over these ({@link ScopeTable#over}).
 */
public final class JdkScopes {
    /**
     * {@code ClassView.ownCopy}, for a JDK class: the run has its own copy of it ({@code treat(Treatment.UNDER_TEST, ...)}), besides those
     * {@code JdkClasses} always copies. Keyed on the JDK class's name.
     */
    public static final ScopeKey<Boolean> OWN_COPY = ScopeKey.of("ownCopy");
    /**
     * {@code ClassView.steppedInside}, for a JDK class the run has a copy of: unset, it is (a copy is stepped inside
     * unless a scope says not). Keyed on the JDK class's name, nested classes going with their outer class.
     */
    public static final ScopeKey<Boolean> STEPPED_INSIDE = ScopeKey.of("steppedInside");
    /** Whether a JDK class runs its work on the common pool (streams, {@code Arrays.parallelSort}), with the pool inside. */
    public static final ScopeKey<Boolean> POOL_HELPER = ScopeKey.of("poolHelper");

    private JdkScopes() {}

    /** java.util.stream's public interfaces: what the JDK's own methods take and return, so never copies. */
    private static final List<String> STREAM_TYPES = List.of(
            "java.util.stream.BaseStream",
            "java.util.stream.Stream",
            "java.util.stream.IntStream",
            "java.util.stream.LongStream",
            "java.util.stream.DoubleStream",
            "java.util.stream.Collector");

    /** The JDK's code that runs its work on the common pool (besides java.util.concurrent's own): Arrays.parallelSort's and parallelPrefix's. */
    private static final List<String> POOL_HELPERS =
            List.of("java.util.stream.*", "java.util.ArraysParallelSortHelpers", "java.util.ArrayPrefixHelpers");

    /**
     * With the run's own common pool (java.util.concurrent inside), over the edition's table: java.util.stream's
     * implementation (every class but its public interfaces) and the helpers of Arrays' parallel methods are copied,
     * not stepped inside, so that their tasks run on the run's pool.
     */
    public static final ScopeTable WITH_COMMON_POOL = ScopeTable.builder()
            .put(POOL_HELPERS, OWN_COPY, true)
            .put(POOL_HELPERS, STEPPED_INSIDE, false)
            .put(POOL_HELPERS, POOL_HELPER, true)
            .put(STREAM_TYPES, OWN_COPY, false)
            .put(STREAM_TYPES, STEPPED_INSIDE, true)
            .put(STREAM_TYPES, POOL_HELPER, false)
            .build();

    /**
     * java.util's collections and what makes and passes them, as one closed group: the first group to be copied by
     * default. Every class of java.util, its
     * interfaces included, and of java.util.function and java.util.stream; {@code java.lang.Iterable}, whose
     * {@code iterator()} returns one of them; java.util.concurrent's collections, which implement them; and its locks,
     * which the blocking queues wait on (all but {@code LockSupport}, whose parks are the run's anyway). Values
     * that cross between the group and the JDK's code outside it are converted where they cross ({@code Seams}).
     */
    private static final List<String> JAVA_UTIL = List.of(
            "java.util.*",
            "java.util.function.*",
            "java.util.stream.*",
            "java.lang.Iterable",
            "java.util.concurrent.ConcurrentMap",
            "java.util.concurrent.ConcurrentNavigableMap",
            "java.util.concurrent.BlockingQueue",
            "java.util.concurrent.BlockingDeque",
            "java.util.concurrent.TransferQueue",
            "java.util.concurrent.ArrayBlockingQueue",
            "java.util.concurrent.ConcurrentLinkedDeque",
            "java.util.concurrent.ConcurrentLinkedQueue",
            "java.util.concurrent.ConcurrentSkipListMap",
            "java.util.concurrent.ConcurrentSkipListSet",
            "java.util.concurrent.CopyOnWriteArrayList",
            "java.util.concurrent.CopyOnWriteArraySet",
            "java.util.concurrent.DelayQueue",
            "java.util.concurrent.LinkedBlockingDeque",
            "java.util.concurrent.LinkedBlockingQueue",
            "java.util.concurrent.LinkedTransferQueue",
            "java.util.concurrent.PriorityBlockingQueue",
            "java.util.concurrent.SynchronousQueue",
            // The locks the blocking queues wait on, so that they wait in the run (CopyBlocking).
            "java.util.concurrent.locks.*");

    /**
     * The classes of java.util left out of {@link #JAVA_UTIL}, each because the JDK's code outside makes or extends
     * it, or a hook of the sandbox's names it: dates, zones, locales, currencies and bundles (their own scopes, later);
     * {@code Random} and {@code SplittableRandom} ({@code SecureRandom} extends one; seeded by a hook); {@code
     * Properties} ({@code System.getProperties}, and {@code Provider} extends it); {@code ServiceLoader}; {@code UUID}
     * (seeded by a hook); {@code Scanner} and {@code Formatter} with its helpers ({@code String.format} takes a
     * {@code Formattable}); events; {@code Base64}, {@code HexFormat} and the digit tables ({@code String} uses them);
     * permissions; and the exceptions, which the JDK's code everywhere throws and catches.
     */
    private static final List<String> JAVA_UTIL_LEFT_OUT = List.of(
            "java.util.Base64",
            "java.util.Calendar",
            "java.util.Currency",
            "java.util.Date",
            "java.util.DecimalDigits",
            "java.util.Digits",
            "java.util.EventListener",
            "java.util.EventListenerProxy",
            "java.util.EventObject",
            "java.util.FormatItem",
            "java.util.FormatProcessor",
            "java.util.Formattable",
            "java.util.FormattableFlags",
            "java.util.Formatter",
            "java.util.FormatterBuilder",
            "java.util.GregorianCalendar",
            "java.util.HexDigits",
            "java.util.HexFormat",
            "java.util.JapaneseImperialCalendar",
            "java.util.ListResourceBundle",
            "java.util.Locale",
            "java.util.LocaleISOData",
            "java.util.Observable",
            "java.util.Observer",
            "java.util.OctalDigits",
            "java.util.Properties",
            "java.util.PropertyPermission",
            "java.util.PropertyPermissionCollection",
            "java.util.PropertyResourceBundle",
            "java.util.Random",
            "java.util.ResourceBundle",
            "java.util.Scanner",
            "java.util.ServiceLoader",
            "java.util.SimpleTimeZone",
            "java.util.SplittableRandom",
            "java.util.TimeZone",
            "java.util.UUID",
            // Its parks are the run's in a copy's code (CopyBlocking) and in the program's (ParkingRt).
            "java.util.concurrent.locks.LockSupport",
            "java.util.ConcurrentModificationException",
            "java.util.DuplicateFormatFlagsException",
            "java.util.EmptyStackException",
            "java.util.FormatFlagsConversionMismatchException",
            "java.util.FormatterClosedException",
            "java.util.IllegalFormat*",
            "java.util.IllformedLocaleException",
            "java.util.InputMismatchException",
            "java.util.InvalidPropertiesFormatException",
            "java.util.MissingFormat*",
            "java.util.MissingResourceException",
            "java.util.NoSuchElementException",
            "java.util.ServiceConfigurationError",
            "java.util.TooManyListenersException",
            "java.util.UnknownFormat*");

    /**
     * {@link #JAVA_UTIL} copied, and the classes it leaves out not: their own statics, the sandbox's hashes. How the
     * copies step is the edition's ({@code E2026_12.JAVA_UTIL}): the hash collections' fields aren't locations and their
     * code takes no steps, so a run's outcome and steps are what they were with them outside.
     */
    public static final ScopeTable JAVA_UTIL_SURROGATES = ScopeTable.builder()
            .put(JAVA_UTIL, OWN_COPY, true)
            .put(JAVA_UTIL_LEFT_OUT, OWN_COPY, false)
            .build();

    /**
     * The JDK classes a scenario brings inside ({@code treat(UNDER_TEST, scope)}, and the edition's), over the
     * built-in tables: {@link nz.rd.determino.Treatment#UNDER_TEST}, copied and stepped inside. A scope is a class (with its nested classes),
     * {@code pkg.*} or {@code pkg.**}.
     */
    public static ScopeTable underTest(List<String> jdkClasses) {
        ScopeTable.Builder b = ScopeTable.builder();
        for (String c : jdkClasses) {
            Scope s = c.endsWith(".**") ? Scope.parse(c) : Scope.jdkClasses(c);
            b.put(s, OWN_COPY, true).put(s, STEPPED_INSIDE, true);
        }
        return b.build();
    }

    /**
     * The scopes brought inside by one a scenario gives. Of java.util as a whole that is {@link #JAVA_UTIL_STEPPED}, and of
     * {@code java.util.**} java.util.concurrent and its packages too: the rest stays as the built-in tables have it.
     */
    public static List<String> broughtInside(String scope) {
        return switch (scope) {
            case "java.util.*" -> JAVA_UTIL_STEPPED;
            case "java.util.**" -> Stream.concat(JAVA_UTIL_STEPPED.stream(), Stream.of("java.util.concurrent.**"))
                    .toList();
            default -> List.of(scope);
        };
    }

    /**
     * What can be stepped inside of java.util: the collections, and what else keeps state that threads may share. Not its
     * interfaces, nor the functional ones, optionals and streams: the JDK's code outside takes and returns them ({@code
     * String.CASE_INSENSITIVE_ORDER}, {@code ServiceLoader.iterator}), which a copy that is stepped inside can't cross to. Nor
     * {@link #JAVA_UTIL_LEFT_OUT}. A scenario can still name one.
     */
    private static final List<String> JAVA_UTIL_STEPPED = List.of(
            "java.util.AbstractCollection",
            "java.util.AbstractList",
            "java.util.AbstractMap",
            "java.util.AbstractQueue",
            "java.util.AbstractSequentialList",
            "java.util.AbstractSet",
            "java.util.ArrayDeque",
            "java.util.ArrayList",
            "java.util.Arrays",
            "java.util.BitSet",
            "java.util.Collections",
            "java.util.ComparableTimSort",
            "java.util.Dictionary",
            "java.util.DoubleSummaryStatistics",
            "java.util.EnumMap",
            "java.util.EnumSet",
            "java.util.HashMap",
            "java.util.HashSet",
            "java.util.Hashtable",
            "java.util.IdentityHashMap",
            "java.util.IntSummaryStatistics",
            "java.util.JumboEnumSet",
            "java.util.LinkedHashMap",
            "java.util.LinkedHashSet",
            "java.util.LinkedList",
            "java.util.LongSummaryStatistics",
            "java.util.PriorityQueue",
            "java.util.RegularEnumSet",
            "java.util.ReverseOrderDequeView",
            "java.util.ReverseOrderListView",
            "java.util.ReverseOrderSortedMapView",
            "java.util.ReverseOrderSortedSetView",
            "java.util.Stack",
            "java.util.StringJoiner",
            "java.util.StringTokenizer",
            "java.util.TimSort",
            "java.util.TreeMap",
            "java.util.TreeSet",
            "java.util.Vector",
            "java.util.WeakHashMap");
}
