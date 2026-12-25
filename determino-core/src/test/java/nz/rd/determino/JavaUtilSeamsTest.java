package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import nz.rd.determino.run.Oracle;
import nz.rd.determino.run.Outcome;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * With java.util inside ({@link JavaUtilInsideTest}), values of the group cross between the run's copies and the
 * JDK's code outside it ({@code Seams}, {@code SeamsRt}): each kind of crossing gives what it gives with java.util
 * outside. The gaps are pinned; {@code JdkSeamsTest} lists every seam.
 */
class JavaUtilSeamsTest {
    /** What each method gave with java.util outside: its label and steps. */
    private static final Map<String, String> OUTSIDE = Map.ofEntries(
            Map.entry("fieldOutside", "[A, b, c] 2"),
            Map.entry("overriddenByTheProgram", "true 4"),
            Map.entry("methodRefOutside", "a,b,c 4"),
            Map.entry("collectionClassesOutside", "d:type=a {x=y, type=a} 0 7"),
            Map.entry("reflectionOutside", "a-b a+b true true 22"),
            Map.entry("keptFromOutside", "[a, b] true 2 true 5"),
            Map.entry("optionalOutside", "x! true 2"),
            Map.entry("implementerIdentity", "true 3"),
            Map.entry("ownIterable", "x0,x1,x2 12"),
            Map.entry("inheritedFromOutside", "[a, b] 6"),
            Map.entry("implementersAsObjects", "x;y; [a, b] z 13"),
            Map.entry("erasedResult", "ab true 2"),
            Map.entry("pathAsIterable", "ab 10"),
            Map.entry("propertiesAsAMap", "1 4"),
            Map.entry("collatorAsAComparator", "[a, b] 3"),
            Map.entry("propertiesCopied", "2 2 true {a=1, b=2} 4"),
            Map.entry("ownProperties", "{a=<1>} 6"),
            Map.entry("pathIterator", "ab 10"),
            Map.entry("passedOut", "a-b xAyBz 2"),
            Map.entry("madeOutside", "[a, b, c] 294 true x+y 2"),
            Map.entry("streamOut", "qq 2"));

    private static Outcome run(String method) {
        return Scenario.of(examples.jdk.UtilSeams.class, method).run(Oracle.usual());
    }

    /**
     * The same label and steps as with java.util outside. That setting is gone (-Ddetermino.jdkInside=none), so
     * {@link #OUTSIDE} keeps what it gave, recorded while the two still agreed.
     */
    private static void same(String method) {
        Outcome inside = run(method);
        assertEquals(Outcome.Kind.FINISHED, inside.kind(), inside.toString());
        String expected = OUTSIDE.get(method);
        assertEquals(expected, inside.label() + " " + inside.steps());
    }

    /** The run's list and lambda go out as the host's interfaces: proxies that call them. */
    @Test
    void theProgramsCollectionsAndLambdasGoOut() {
        same("passedOut");
    }

    /** The program's own Iterable goes out, and so does the Iterator it makes. */
    @Test
    void theProgramsOwnIterableGoesOut() {
        same("ownIterable");
    }

    /** A stream, an IntStream and a Predicate the JDK's code outside made come in as the run's interfaces. */
    @Test
    void whatTheJdkMakesOutsideComesIn() {
        same("madeOutside");
        same("streamOut");
    }

    /**
     * A collection made outside and kept: its calls are judged as calls into the JDK's class it is, so it takes no
     * more steps than it did.
     */
    @Test
    void aCollectionMadeOutsideTakesTheStepsItDid() {
        same("keptFromOutside");
    }

    /** A static field outside of a type of the group (String.CASE_INSENSITIVE_ORDER) crosses as a call's result does. */
    @Test
    void aFieldOutsideCrosses() {
        same("fieldOutside");
    }

    /** An Optional crosses as one of the same value: it is a value class, not an interface. */
    @Test
    void anOptionalCrossesByValue() {
        same("optionalOutside");
    }

    /** A result the JDK's code outside gives as an object crosses too, if it is the JDK's value of a copied class. */
    @Test
    void anErasedResultCrosses() {
        same("erasedResult");
    }

    /** A StackWalker's walk calls the program's function on the program's frames, and gives what it gave. */
    @Test
    void aWalkGivesWhatItsFunctionGave() {
        assertEquals("walked", run("walked").label());
    }

    /** A value that goes out and comes back is the same object: the proxy is unwrapped, not wrapped again. */
    @Test
    void aCollectionThatGoesOutAndBackIsItself() {
        assertEquals("true", run("sameAfterARoundTrip").label());
    }

    /** A method reference to a method outside that returns a stream. */
    @Test
    void aMethodReferenceOutsideCrosses() {
        same("methodRefOutside");
    }

    /** The program's override of a method outside (ClassLoader.findResources) is what the JDK's code calls: bridged. */
    @Test
    void theProgramsOverrideOfAMethodOutsideIsCalled() {
        same("overriddenByTheProgram");
    }

    /**
     * A method the program's class inherits from an interface outside (System.Logger's log with a Supplier) is called
     * under the JDK's descriptor: the HTTP client's Logger failed with NoSuchMethodError before.
     */
    @Test
    void aMethodInheritedFromOutsideCrosses() {
        same("inheritedFromOutside");
    }

    /**
     * A class of collections (Hashtable, ArrayList) crosses as a copy, each way: Tomcat's Registry failed on the
     * ArrayList MBeanServerFactory.findMBeanServer returns before.
     */
    @Test
    void aClassOfCollectionsCrossesAsACopy() {
        same("collectionClassesOutside");
    }

    /**
     * The run's Set.of and Map.of are the run's copy of ImmutableCollections, salted by the scenario: the same order
     * in every run. Not the order of the sandbox's own Set.of with java.util outside ({@code Immutables}).
     */
    @Test
    void setOfIteratesInTheSameOrderEveryRun() {
        String first = run("setOrder").label();
        for (int i = 0; i < 3; i++) {
            assertEquals(first, run("setOrder").label());
        }
    }

    /** A parallel stream of the run's copies would run on the host's common pool: refused, as the JDK's own is. */
    @Test
    void aParallelStreamIsRefusedWithThePoolOutside() {
        assertEquals("6", run("parallelStream").label().strip()); // On the run's own pool, which is inside.
        Outcome o = JdkGroups.outside(Scenario.of(examples.jdk.UtilSeams.class, "parallelStream")).run(Oracle.usual());
        assertEquals(Outcome.Kind.UNSUPPORTED, o.kind(), o.toString());
        assertTrue(o.detail().contains("java.util.List.parallelStream"), o.toString());
    }

    /**
     * A class outside that implements an interface of the group (Path an Iterable, Properties a Map through Hashtable,
     * Collator a Comparator) is the host's interface: where the program uses it as the run's, it crosses as a proxy
     * ({@code Seams.implementers}). Its own methods cross as any call outside does ({@code pathIterator}).
     */
    @Test
    void aClassOutsideIsTheRunsInterfaceToo() {
        for (String m : new String[] {
            "pathAsIterable", "propertiesAsAMap", "collatorAsAComparator", "propertiesCopied", "ownProperties"
        }) {
            same(m);
        }
        same("pathIterator");
    }

    /** One whose type is lost on the way (a list's element) crosses where it is cast or tested, and casts back. */
    @Test
    void aClassOutsideCrossesWhereItIsCast() {
        same("implementersAsObjects");
    }

    /**
     * Values passed to the JDK's code outside by reflection or a method handle, whose calls name no types, cross by
     * the types of the method they reach ({@code Seams.reflective}).
     */
    @Test
    void reflectionOnTheJdkOutsideCrosses() {
        assertEquals("a-b a+b true true", run("reflectionOutside").label());
        same("reflectionOutside");
    }

    /** One value crossing twice is one proxy: {@code ==} holds as it does with java.util outside. */
    @Test
    void aValueCrossesAsOneProxyEachRun() {
        assertEquals("true", run("implementerIdentity").label());
        same("implementerIdentity");
    }

    /**
     * A proxy's class is named for its interfaces, not numbered in the order the JVM made proxies: the same name
     * whatever crossed before it, so the same in every JVM.
     */
    @Test
    void aProxysClassIsNamedForItsInterfaces() {
        String name = run("proxyClass").label();
        assertTrue(name.matches("nz\\.rd\\.determino\\.internal\\.sandbox\\.SeamProxy\\$[0-9a-f]+"), name);
        assertEquals("false " + name, run("proxyClassAfterAnother").label());
    }

    /** The JDK's code calls what a program's class inherits, or overrides of an interface above its superclass. */
    @Test
    @Tag("reproducer")
    void theJdkCallsMethodsImplementedThroughAnotherClass() {
        assertEquals(
                "{Cookie=[a=b]}{Cookie=[a=b]}{Cookie=[a=b]}",
                Scenario.of(examples.jdk.InheritedSeams.class, "all").run(Oracle.usual()).label());
    }

    /** A serialized lambda or method reference is read back, whatever the rewriter called its method and its types. */
    @Test
    @Tag("reproducer")
    void serializableLambdasAndMethodReferencesAreReadBack() {
        Class<?> c = examples.jdk.SerializedLambdas.class;
        assertEquals("5 1 7 true []", Scenario.of(c, "references").run(Oracle.usual()).label());
        assertEquals("4 -1", Scenario.of(c, "lambdas").run(Oracle.usual()).label());
    }

    /** Commons Compress asks a file's time in microseconds: an enum's constant is the host's of its name, and back. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void aConstantOfAnEnumSteppedInsideGoesToTheJdksCode() throws Exception {
        String jvm = examples.jdk.TimesInUnits.run();
        assertEquals(
                jvm,
                Scenario.of(examples.jdk.TimesInUnits.class, "run")
                        .treat(Treatment.UNDER_TEST, "java.util.concurrent.**")
                        .run(nz.rd.determino.run.Oracle.usual())
                        .label());
    }

    /** Derby didn't start: its classes that pass one failed to verify ("not assignable to Dictionary"). */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void propertiesGoWhereTheProgramHasAHashtable() throws Exception {
        assertEquals(
                examples.jdk.PropertiesAsTable.run(),
                Scenario.of(examples.jdk.PropertiesAsTable.class, "run")
                        .run(nz.rd.determino.run.Oracle.usual())
                        .label());
    }

    /** Six of these failed with a VerifyError (a jump, a handler or a switch to where the paths meet), and one wasn't the same object. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"nestedIf", "doWhile", "loopHead", "loopChange", "handler", "finallyBlock", "under", "switches", "same", "dictionary"})
    @org.junit.jupiter.api.Tag("reproducer")
    void propertiesInAHashtableLocalWherePathsMeet(String method) throws Exception {
        assertEquals(
                examples.jdk.TablesWherePathsMeet.class.getMethod(method).invoke(null),
                Scenario.of(examples.jdk.TablesWherePathsMeet.class, method)
                        .run(nz.rd.determino.run.Oracle.usual())
                        .label());
    }

    /** JAXB's {@code com.sun.istack} was taken for the JDK's: its list wasn't the run's {@code List}. */
    @Test
    @org.junit.jupiter.api.Tag("reproducer")
    void aLibrarysClassUnderTheJdksPrefixesIsTheProgramsOwn() {
        assertEquals(
                examples.jdk.PrefixedLibrary.run(),
                Scenario.of(examples.jdk.PrefixedLibrary.class, "run")
                        .run(nz.rd.determino.run.Oracle.usual())
                        .label());
    }

    /** A library that isn't stepped inside got the host's clock and properties, by reflection: 0.4.4 and before. */
    @ParameterizedTest
    @EnumSource(
            value = Treatment.class,
            names = {"UNDER_TEST", "THREAD_SAFE", "NOT_THREAD_SAFE"})
    @Tag("reproducer")
    void reflectionInALibraryNotSteppedInsideFindsTheRuns(Treatment treatment) {
        Outcome o = Scenario.of(examples.jdk.ReflectingLibrary.class, "all")
                .treat(treatment, "examples.jdk.ReflectingLibrary$Library", "examples.jdk.ReflectingLibrary$LibraryLoader")
                .memoryModel(MemoryModel.SEQUENTIAL)
                .run(Oracle.usual());
        assertEquals("0 0 0 guest {k=v} false", o.label());
    }
}
