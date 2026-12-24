package nz.rd.determino.internal.edition;

import java.util.List;

/**
 * The 2026-12 editions' JDK table: what each JDK class is in a run, where that changes outcomes. Every 2026-12 edition
 * reads it as is, with {@link #SYNCHRONISERS} inside; the maximal one brings all of {@link #CONCURRENCY}, {@link
 * #RACY_COLLECTIONS} and {@link #RACY_TEXT} inside. A dated table never changes meaning: a fix goes in the next edition's. What is tied to the release, not the edition (the kernel, the copies, the stand-ins,
 * the audits), is {@code JdkClasses}'.
 *
 * <p>Each line names classes as a scope does, or {@code jdk} (the JDK's classes), and gives them any of:
 *
 * <ul>
 *   <li>{@code sync} or {@code no-sync}: {@code ordering}: a call into the class, where its code isn't stepped, may
 *       synchronise between threads ({@code SYNCHRONISED}), or doesn't ({@code NONE}); a class neither names isn't
 *       reviewed, and a call into it is taken to synchronise (or ends the run, with {@code strictJdk});
 *   <li>{@code unstepped} or {@code stepped}: {@code steps} of a copy: {@code AT_CALLS} (its fields aren't locations,
 *       its code takes no steps) or {@code INSIDE};
 *   <li>{@code immutable}: no call changes an object of the class: {@code concurrentUse=EXPLORED};
 *   <li>{@code dependency-ordering}: {@code dependencyOrdering}: reads of a copy's object's fields are ordered after the
 *       load that gave the reference, as the JDK's code was written to expect;
 *   <li>{@code since=}N: names classes that only JDK N and later have; {@code before=}N: classes that JDK N and later
 *       don't have. Neither is meaning: which JDKs have a class is a fact of the JDK.
 * </ul>
 *
 * The closest line that gives a setting gives it, setting by setting; {@link #JAVA_UTIL}'s lines go over
 * {@link #CLASSES}'.
 */
public final class E2026_12 {
    private E2026_12() {}

    /** The classes' lines. */
    public static final String CLASSES =
            """
            # The JDK's copies were written for what every JVM gives: "linked objects are transitively acquired via
            # dependent reads" (ConcurrentSkipListMap).
            jdk                                 dependency-ordering
            # Kernel. From the closure measurement's "cannot be a surrogate" candidates, by name only: a line doesn't
            # follow what its classes hold or implement (Thread.threadLocals is a ThreadLocal.ThreadLocalMap). To be
            # audited line by line.
            # Classes the JVM knows by identity.
            java.lang.Object                    no-sync
            java.lang.String                    no-sync
            java.lang.Class                     no-sync
            java.lang.Throwable                 no-sync
            java.lang.Record                    no-sync
            java.lang.Enum                      no-sync
            # The boxes and Void.
            java.lang.Boolean                   no-sync
            java.lang.Byte                      no-sync
            java.lang.Character                 no-sync
            java.lang.Short                     no-sync
            java.lang.Integer                   no-sync
            java.lang.Long                      no-sync
            java.lang.Float                     no-sync
            java.lang.Double                    no-sync
            java.lang.Void                      no-sync
            # Linkage, reflection and the VM's own plumbing, with every package under them.
            java.lang.invoke.**                 sync
            java.lang.ref.**                    sync
            # java.lang's exceptions and errors: the JVM throws them.
            java.lang.Exception                 no-sync
            java.lang.RuntimeException          no-sync
            java.lang.Error                     no-sync
            # Copied, whatever the scenario says.
            # The hash collections, loaded as surrogates but not stepped inside: so that their own calls to a key's hashCode reach the sandbox's (for a key
            # the JVM hashes by identity, a different order in every run otherwise).
            java.util.HashMap                   unstepped no-sync
            java.util.HashSet                   unstepped no-sync
            java.util.LinkedHashMap             unstepped no-sync
            java.util.LinkedHashSet             unstepped no-sync
            java.util.Hashtable                 unstepped
            java.util.IdentityHashMap           unstepped no-sync
            # Its keys are held by references, which must be the run's own: the host's are cleared when the host likes.
            java.util.WeakHashMap               unstepped no-sync
            # Left outside it would hash a key by the host's identity hash, and iterate in a different order every run.
            java.util.concurrent.ConcurrentHashMap unstepped
            # Outside, reviewed: a call into one doesn't synchronise between threads, and is made as it is.
            java.lang.StringBuilder             no-sync
            java.lang.AbstractStringBuilder     no-sync
            java.lang.CharSequence              no-sync
            java.lang.Number                    no-sync
            java.lang.Math                      no-sync
            java.lang.StrictMath                no-sync
            java.lang.Comparable                no-sync
            java.lang.Iterable                  no-sync
            java.lang.Runnable                  no-sync
            java.util.Objects                   no-sync
            java.util.ArrayList                 no-sync
            java.util.LinkedList                no-sync
            java.util.TreeMap                   no-sync
            java.util.TreeSet                   no-sync
            java.util.ArrayDeque                no-sync
            java.util.PriorityQueue             no-sync
            java.util.EnumMap                   no-sync
            java.util.EnumSet                   no-sync
            java.util.RegularEnumSet            no-sync
            java.util.JumboEnumSet              no-sync
            java.util.BitSet                    no-sync
            java.util.Optional                  no-sync
            java.util.OptionalInt               no-sync
            java.util.OptionalLong              no-sync
            java.util.OptionalDouble            no-sync
            java.util.StringJoiner              no-sync
            java.util.IntSummaryStatistics      no-sync
            java.util.LongSummaryStatistics     no-sync
            java.util.DoubleSummaryStatistics   no-sync
            java.util.Arrays                    no-sync
            java.util.Collections               no-sync
            java.util.List                      no-sync
            java.util.Map                       no-sync
            java.util.Set                       no-sync
            java.util.Collection                no-sync
            java.util.Iterator                  no-sync
            java.util.ListIterator              no-sync
            java.util.Comparator                no-sync
            java.util.Deque                     no-sync
            java.util.Queue                     no-sync
            java.util.NavigableMap              no-sync
            java.util.NavigableSet              no-sync
            java.util.SortedMap                 no-sync
            java.util.SortedSet                 no-sync
            java.util.AbstractList              no-sync
            java.util.AbstractMap               no-sync
            java.util.AbstractSet               no-sync
            java.util.AbstractCollection        no-sync
            java.util.AbstractQueue             no-sync
            java.util.AbstractSequentialList    no-sync
            java.util.ImmutableCollections      no-sync
            java.util.Spliterator               no-sync
            java.util.Spliterators              no-sync
            jdk.internal.util.ArraysSupport     no-sync
            # Arrays.sort and List.sort's merge sort: constants only.
            java.util.TimSort                   no-sync
            java.util.ComparableTimSort         no-sync
            # Character's tables: static final, written only by their initialisers.
            java.lang.CharacterData*            no-sync
            # Abstract, no state: Hashtable's own methods synchronise.
            java.util.Dictionary                no-sync
            # Immutable: no call changes one (a call that would throws, or finds nothing to do), so their concurrent use
            # isn't checked. A wrapper over one (an unmodifiable view of an empty list) is a use of it.
            java.util.Collections$Empty*        immutable
            java.util.Collections$Singleton*    immutable
            java.util.ImmutableCollections      immutable
            # Thread-confined: a thread's own map of its locals (each guest thread has a carrier of its own), which no
            # other thread reads. Closer than java.lang.Thread*.
            java.lang.ThreadLocal               no-sync
            java.lang.InheritableThreadLocal    no-sync
            java.util.function.**               no-sync
            java.util.stream.**                 no-sync
            java.util.regex.**                  no-sync
            java.math.**                        no-sync
            java.time.**                        no-sync
            # Outside, reviewed: may synchronise internally (locks, atomics, volatile state), so each call into one is
            # bracketed by a full fence. Collections$Synchronized* is closer than Collections.
            java.util.concurrent.**             sync
            java.io.**                          sync
            java.lang.Thread*                   sync
            java.lang.System*                   sync
            java.lang.Runtime*                  sync
            java.lang.StringBuffer*             sync
            java.util.Vector*                   sync
            java.util.Hashtable*                sync
            java.util.Properties*               sync
            java.util.Random*                   sync
            java.util.Stack*                    sync
            java.util.Collections$Synchronized* sync
            jdk.internal.misc.Unsafe*           sync
            sun.misc.Unsafe*                    sync
            """;

    /** java.util's group: how its copies step. */
    public static final String JAVA_UTIL =
            """
            # java.util's collections and what makes and passes them, copied as one closed group (a fact of the
            # release: JdkScopes), and not stepped inside: their fields aren't locations and their code takes no steps.
            java.util.*                         unstepped
            java.util.function.*                unstepped
            java.util.stream.*                  unstepped
            java.lang.Iterable                  unstepped
            java.util.concurrent.ConcurrentMap  unstepped
            java.util.concurrent.ConcurrentNavigableMap unstepped
            java.util.concurrent.BlockingQueue  unstepped
            java.util.concurrent.BlockingDeque  unstepped
            java.util.concurrent.TransferQueue  unstepped
            java.util.concurrent.ArrayBlockingQueue unstepped
            java.util.concurrent.ConcurrentLinkedDeque unstepped
            java.util.concurrent.ConcurrentLinkedQueue unstepped
            java.util.concurrent.ConcurrentSkipListMap unstepped
            java.util.concurrent.ConcurrentSkipListSet unstepped
            java.util.concurrent.CopyOnWriteArrayList unstepped
            java.util.concurrent.CopyOnWriteArraySet unstepped
            java.util.concurrent.DelayQueue     unstepped
            java.util.concurrent.LinkedBlockingDeque unstepped
            java.util.concurrent.LinkedBlockingQueue unstepped
            java.util.concurrent.LinkedTransferQueue unstepped
            java.util.concurrent.PriorityBlockingQueue unstepped
            java.util.concurrent.SynchronousQueue unstepped
            # The locks the blocking queues wait on, so that they wait in the run (CopyBlocking).
            java.util.concurrent.locks.*        unstepped
            # Left out of the group, each because the JDK's code outside makes or extends it, or a hook names it.
            java.util.Base64                    stepped
            java.util.Calendar                  stepped
            java.util.Currency                  stepped
            java.util.Date                      stepped
            java.util.DecimalDigits             stepped before=25
            java.util.Digits                    stepped before=25
            java.util.EventListener             stepped
            java.util.EventListenerProxy        stepped
            java.util.EventObject               stepped
            java.util.FormatItem                stepped before=25
            java.util.FormatProcessor           stepped before=25
            java.util.Formattable               stepped
            java.util.FormattableFlags          stepped
            java.util.Formatter                 stepped
            java.util.FormatterBuilder          stepped before=25
            java.util.GregorianCalendar         stepped
            java.util.HexDigits                 stepped before=25
            java.util.HexFormat                 stepped
            java.util.JapaneseImperialCalendar  stepped
            java.util.ListResourceBundle        stepped
            java.util.Locale                    stepped
            java.util.LocaleISOData             stepped
            java.util.Observable                stepped
            java.util.Observer                  stepped
            java.util.OctalDigits               stepped before=25
            java.util.Properties                stepped
            java.util.PropertyPermission        stepped
            java.util.PropertyPermissionCollection stepped
            java.util.PropertyResourceBundle    stepped
            java.util.Random                    stepped
            java.util.ResourceBundle            stepped
            java.util.Scanner                   stepped
            java.util.ServiceLoader             stepped
            java.util.SimpleTimeZone            stepped
            java.util.SplittableRandom          stepped
            java.util.TimeZone                  stepped
            java.util.UUID                      stepped
            # Its parks are the run's in a copy's code (CopyBlocking) and in the program's (ParkingRt).
            java.util.concurrent.locks.LockSupport stepped
            java.util.ConcurrentModificationException stepped
            java.util.DuplicateFormatFlagsException stepped
            java.util.EmptyStackException       stepped
            java.util.FormatFlagsConversionMismatchException stepped
            java.util.FormatterClosedException  stepped
            java.util.IllegalFormat*            stepped
            java.util.IllformedLocaleException  stepped
            java.util.InputMismatchException    stepped
            java.util.InvalidPropertiesFormatException stepped
            java.util.MissingFormat*            stepped
            java.util.MissingResourceException  stepped
            java.util.NoSuchElementException    stepped
            java.util.ServiceConfigurationError stepped
            java.util.TooManyListenersException stepped
            java.util.UnknownFormat*            stepped
            # The copies of java.util stepped inside, as the program is: the timer's.
            java.util.Timer                     stepped
            java.util.TimerThread               stepped
            java.util.TaskQueue                 stepped
            java.util.TimerTask                 stepped
            # And java.io's: the two ends of a pipe.
            java.io.PipedInputStream            stepped
            java.io.PipedOutputStream           stepped
            java.io.PipedReader                 stepped
            java.io.PipedWriter                 stepped
            """;

    /**
     * The synchronisers, futures and executors of java.util.concurrent. Left outside they would block or start threads where
     * the run can't see, which ends it; so every edition has them inside. Its collections, queues and locks are copies
     * already ({@link #CLASSES}), a call one step.
     */
    public static final List<String> SYNCHRONISERS = List.of(
            "java.util.concurrent.CountDownLatch",
            "java.util.concurrent.CyclicBarrier",
            "java.util.concurrent.Semaphore",
            "java.util.concurrent.Phaser",
            "java.util.concurrent.Exchanger",
            "java.util.concurrent.FutureTask",
            "java.util.concurrent.CompletableFuture",
            "java.util.concurrent.ForkJoinPool",
            "java.util.concurrent.ForkJoinTask",
            "java.util.concurrent.ForkJoinWorkerThread",
            "java.util.concurrent.DelayScheduler", // JDK 25
            "java.util.concurrent.RecursiveTask",
            "java.util.concurrent.RecursiveAction",
            "java.util.concurrent.CountedCompleter",
            "java.util.concurrent.ThreadPoolExecutor",
            "java.util.concurrent.ScheduledThreadPoolExecutor",
            "java.util.concurrent.Executors",
            "java.util.concurrent.ExecutorCompletionService",
            "java.util.concurrent.AbstractExecutorService",
            "java.util.concurrent.StructuredTaskScope",
            "java.util.concurrent.StructuredTaskScopeImpl", // JDK 25
            "java.util.concurrent.Joiners", // JDK 25
            "java.util.concurrent.ThreadPerTaskExecutor",
            "java.util.concurrent.SubmissionPublisher");

    /** java.util.concurrent, its locks and atomics, and JDBC's API: inside under the maximal edition. */
    public static final List<String> CONCURRENCY = List.of(
            "java.util.concurrent.*",
            "java.util.concurrent.locks.*",
            "java.util.concurrent.atomic.*",
            // JDBC's API takes executors (Connection.setNetworkTimeout, abort): inside with them.
            "java.sql.*",
            "javax.sql.*");

    /** The collections that aren't thread-safe: inside under the maximal edition. */
    public static final List<String> RACY_COLLECTIONS = List.of(
            "java.util.ArrayList",
            "java.util.AbstractList",
            "java.util.LinkedList",
            "java.util.ArrayDeque",
            "java.util.PriorityQueue",
            "java.util.HashMap",
            "java.util.HashSet",
            "java.util.LinkedHashMap",
            "java.util.LinkedHashSet",
            "java.util.TreeMap",
            "java.util.TreeSet");

    /** The text classes that aren't thread-safe: inside under the maximal edition. */
    public static final List<String> RACY_TEXT = List.of(
            "java.lang.StringBuilder",
            "java.lang.AbstractStringBuilder",
            // SimpleDateFormat.parse's own helper: package-private, so a copy reaches it only as a copy too.
            "java.text.SimpleDateFormat",
            "java.text.CalendarBuilder");
}
