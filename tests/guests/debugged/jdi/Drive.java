import com.sun.jdi.*;
import com.sun.jdi.connect.*;
import com.sun.jdi.event.*;
import com.sun.jdi.request.*;
import java.util.*;
import java.util.function.*;
import java.util.stream.*;

/**
 * A debugger that runs a fixed session over the Java Debug Interface and prints what it is told: java Drive.java PORT.
 * What it prints doesn't depend on addresses, ids or time, so that two JVMs can be compared line by line.
 */
public class Drive {
    static VirtualMachine vm;
    static EventRequestManager requests;
    static EventSet last;

    interface Asks { Object of() throws Exception; }

    /** One line: the answer, or the exception that the debugger is given. */
    static void say(String what, Asks asks) {
        String answer;
        try {
            answer = shown(asks.of());
        } catch (InvocationException e) {
            answer = "threw " + e.exception().referenceType().name() + " " + shown(e.exception().getValue(field(e.exception().referenceType(), "detailMessage")));
        } catch (Exception | LinkageError | InternalError e) {
            answer = "! " + e.getClass().getSimpleName();
        }
        System.out.println(what + ": " + answer);
    }

    static Field field(ReferenceType of, String name) { return of.fieldByName(name); }

    static String shown(Object o) {
        if (o == null) return "null";
        if (o instanceof StringReference s) return '"' + s.value() + '"';
        if (o instanceof ArrayReference a) return a.type().name() + a.getValues().stream().map(Drive::shown).toList();
        if (o instanceof ThreadReference t) return "thread " + t.name();
        if (o instanceof ClassObjectReference c) return "class " + c.reflectedType().name();
        if (o instanceof ObjectReference r) return "a " + r.referenceType().name();
        if (o instanceof Location l) return l.declaringType().name() + "." + l.method().name() + l.method().signature() + ":" + l.lineNumber() + "@" + l.codeIndex();
        if (o instanceof Method m) return m.name() + m.signature() + " " + m.modifiers();
        if (o instanceof Field f) return f.name() + " " + f.signature() + " " + f.modifiers();
        if (o instanceof ReferenceType t) return t.name();
        if (o instanceof LocalVariable v) return v.name() + " " + v.signature() + (v.isArgument() ? " argument" : "");
        if (o instanceof StackFrame f) return shown(f.location());
        if (o instanceof byte[] b) return HexFormat.of().formatHex(b);
        if (o instanceof Collection<?> c) return c.stream().map(Drive::shown).toList().toString();
        if (o instanceof Map<?, ?> m) return m.entrySet().stream().map(e -> shown(e.getKey()) + "=" + shown(e.getValue())).sorted().toList().toString();
        return o.toString();
    }

    /** Lets the program go on to the next event of a request of ours, and tells of it. */
    static Event next(String why) throws Exception {
        while (true) {
            vm.resume();
            last = vm.eventQueue().remove(60_000);
            if (last == null) throw new IllegalStateException("no event within a minute: " + why);
            Event e = last.eventIterator().nextEvent();
            String kinds = last.stream().map(Drive::told).collect(Collectors.joining(" + "));
            System.out.println(why + " -> " + kinds + " (suspends " + last.suspendPolicy() + ")");
            return e;
        }
    }

    static String told(Event e) {
        String kind = e.getClass().getSimpleName().replaceAll(".*\\$|Impl$", "");
        String more = switch (e) {
            case ExceptionEvent x -> " " + x.exception().referenceType().name() + ", caught " + shown(x.catchLocation());
            case ModificationWatchpointEvent w -> " " + w.field().name() + " " + shown(w.valueCurrent()) + " to " + shown(w.valueToBe());
            case AccessWatchpointEvent w -> " " + w.field().name() + " " + shown(w.valueCurrent());
            case ClassPrepareEvent p -> " " + p.referenceType().name();
            case ThreadStartEvent t -> " " + t.thread().name();
            case ThreadDeathEvent t -> " " + t.thread().name();
            default -> "";
        };
        return kind + more + (e instanceof LocatableEvent l ? " at " + shown(l.location()) + " in " + l.thread().name() : "");
    }

    static <R extends EventRequest> R on(R request) {
        request.enable();
        return request;
    }

    static ReferenceType type(String name) { return vm.classesByName(name).get(0); }

    static Location starts(String method) { return type("Driven").methodsByName(method).get(0).location(); }

    static BreakpointRequest at(String method) { return on(requests.createBreakpointRequest(starts(method))); }

    static ThreadReference thread() { return ((LocatableEvent) last.eventIterator().nextEvent()).thread(); }

    static void off(EventRequest request) { requests.deleteEventRequest(request); }

    static Event step(int size, int depth, String why) throws Exception {
        StepRequest s = requests.createStepRequest(thread(), size, depth);
        s.addCountFilter(1);
        s.enable();
        Event e = next(why);
        off(s);
        return e;
    }

    static StackFrame top() throws Exception { return thread().frame(0); }

    static Value local(String name) throws Exception { return top().getValue(top().visibleVariableByName(name)); }

    public static void main(String[] args) throws Exception {
        AttachingConnector socket = Bootstrap.virtualMachineManager().attachingConnectors().stream()
                .filter(c -> c.name().equals("com.sun.jdi.SocketAttach")).findFirst().orElseThrow();
        Map<String, Connector.Argument> with = socket.defaultArguments();
        with.get("hostname").setValue("127.0.0.1");
        with.get("port").setValue(args[0]);
        for (int tries = 0; vm == null; tries++) {
            try {
                vm = socket.attach(with);
            } catch (java.io.IOException e) {
                if (tries == 300) throw e;
                Thread.sleep(100);
            }
        }
        requests = vm.eventRequestManager();
        System.out.println("begin -> " + vm.eventQueue().remove(60_000).stream().map(Drive::told).toList());
        capabilities();
        ClassPrepareRequest prepares = requests.createClassPrepareRequest();
        prepares.addClassFilter("Driven*");
        on(prepares);
        next("class Driven");
        off(prepares);
        classes();
        stops();
        inspects();
        changes();
        watches();
        exceptions();
        locks();
        threads();
        refused();
        ends();
    }

    static void capabilities() {
        for (var m : Stream.of(VirtualMachine.class.getMethods()).filter(m -> m.getName().startsWith("can") && m.getParameterCount() == 0)
                .sorted(Comparator.comparing(java.lang.reflect.Method::getName)).toList())
            say("capability " + m.getName(), () -> m.invoke(vm));
    }

    static void classes() {
        ReferenceType t = type("Driven");
        say("name", t::name);
        say("signature", t::signature);
        say("generic signature", t::genericSignature);
        say("modifiers", t::modifiers);
        say("source", t::sourceName);
        say("source debug extension", t::sourceDebugExtension);
        say("version", () -> t.majorVersion() + "." + t.minorVersion());
        say("status", () -> t.isPrepared() + " " + t.isVerified() + " " + t.isInitialized());
        say("superclass", () -> ((ClassType) t).superclass());
        say("interfaces", () -> ((ClassType) t).interfaces());
        say("fields", t::fields);
        say("methods", t::methods);
        say("constant pool", () -> t.constantPoolCount() > 10);
        say("loader", () -> t.classLoader());
        say("module", () -> t.module().name() + " of " + shown(t.module().classLoader()));
        say("module of String", () -> type("java.lang.String").module().name());
        say("loader of String", () -> type("java.lang.String").classLoader());
        say("lines of adds", () -> t.methodsByName("adds").get(0).allLineLocations());
        say("locals of adds", () -> t.methodsByName("adds").get(0).variables());
        say("bytecodes of adds", () -> t.methodsByName("adds").get(0).bytecodes());
        say("lines of an abstract method", () -> type("java.util.List").methodsByName("size").get(0).allLineLocations());
        say("class of String", () -> type("java.lang.String").classObject());
        say("interfaces of String", () -> ((ClassType) type("java.lang.String")).interfaces());
        say("array type", () -> ((ArrayType) type("int[]")).componentType());
        say("no such class", () -> vm.classesByName("Nowhere"));
        say("groups", () -> vm.topLevelThreadGroups().stream().map(g -> g.name() + g.threadGroups().stream().map(ThreadGroupReference::name).toList()).toList());
    }

    static void stops() throws Exception {
        BreakpointRequest adds = at("adds");
        next("breakpoint in adds");
        off(adds);
        say("frames", () -> thread().frames());
        say("frame count", () -> thread().frameCount());
        say("status", () -> thread().status() + " " + thread().isAtBreakpoint() + " " + thread().isSuspended() + " " + thread().suspendCount());
        step(StepRequest.STEP_LINE, StepRequest.STEP_OVER, "next line");
        step(StepRequest.STEP_MIN, StepRequest.STEP_INTO, "next instruction");
        step(StepRequest.STEP_LINE, StepRequest.STEP_OUT, "out");
        step(StepRequest.STEP_LINE, StepRequest.STEP_OVER, "next line");
        step(StepRequest.STEP_LINE, StepRequest.STEP_INTO, "into counts");
        Location inLoop = null;
        for (Location l : type("Driven").methodsByName("counts").get(0).allLineLocations()) if (inLoop == null && l.codeIndex() > 5) inLoop = l;
        BreakpointRequest third = requests.createBreakpointRequest(inLoop);
        third.addCountFilter(3);
        third.enable();
        next("third time");
        say("i", () -> local("i"));
        off(third);
        BreakpointRequest other = requests.createBreakpointRequest(starts("primitives"));
        // One of the JVM's own, whichever it has.
        ThreadReference another = vm.allThreads().stream().filter(t -> !t.name().equals("main")).findFirst().orElse(null);
        System.out.println("another thread: " + (another != null));
        if (another != null) {
            other.addThreadFilter(another);
            other.enable();
        }
        BreakpointRequest primitives = at("primitives");
        next("primitives, in main alone");
        off(other);
        off(primitives);
    }

    static void inspects() throws Exception {
        say("arguments", () -> top().getArgumentValues());
        say("variables", () -> top().visibleVariables());
        say("values", () -> { Map<Object, Object> all = new HashMap<>(); top().getValues(top().visibleVariables()).forEach((k, v) -> all.put(k.name(), v)); return all; });
        say("this of a static method", () -> top().thisObject());
        StackFrame main = thread().frame(1);
        say("one", () -> main.getValue(main.visibleVariableByName("one")));
        ObjectReference one = (ObjectReference) main.getValue(main.visibleVariableByName("one"));
        say("fields of one", () -> { Map<Object, Object> all = new HashMap<>(); one.getValues(one.referenceType().allFields()).forEach((k, v) -> all.put(k.name(), v)); return all; });
        say("type of one", () -> ((ClassType) one.referenceType()).allInterfaces());
        say("methods of one", () -> one.referenceType().visibleMethods().stream().map(Method::name).sorted().toList());
        ReferenceType t = type("Driven");
        say("statics", () -> { Map<Object, Object> all = new HashMap<>(); t.getValues(t.fields()).forEach((k, v) -> all.put(k.name(), v)); return all; });
        ArrayReference numbers = (ArrayReference) t.getValue(field(t, "NUMBERS"));
        say("array", () -> numbers.length() + " " + numbers.getValue(2) + " " + numbers.getValues(1, 2));
        say("past the array", () -> numbers.getValue(3));
        say("instances", () -> type("Driven$Square").instances(0).size());
        say("instance counts", () -> Arrays.stream(vm.instanceCounts(List.of(type("Driven$Square"), t))).boxed().toList());
        say("referrers", () -> one.referringObjects(0).stream().map(Drive::shown).sorted().toList());
        say("nested", () -> t.nestedTypes().stream().map(ReferenceType::name).sorted().toList());
        say("implementors", () -> ((InterfaceType) type("Driven$Shape")).implementors());
        say("subclasses", () -> ((ClassType) type("java.lang.Number")).subclasses().stream().map(ReferenceType::name).filter(n -> n.equals("java.lang.Integer")).toList());
    }

    static void changes() throws Exception {
        ThreadReference main = thread();
        ClassType t = (ClassType) type("Driven"), square = (ClassType) type("Driven$Square");
        int none = ObjectReference.INVOKE_SINGLE_THREADED;
        say("set a local", () -> { top().setValue(top().visibleVariableByName("i"), vm.mirrorOf(7)); return local("i"); });
        say("set a long", () -> { top().setValue(top().visibleVariableByName("j"), vm.mirrorOf(-7L)); return local("j"); });
        say("set a wrong type", () -> { top().setValue(top().visibleVariableByName("i"), vm.mirrorOf("no")); return local("i"); });
        say("set a static field", () -> { t.setValue(field(t, "count"), vm.mirrorOf(100)); return t.getValue(field(t, "count")); });
        ObjectReference one = (ObjectReference) thread().frame(1).getValue(thread().frame(1).visibleVariableByName("one"));
        say("set a field", () -> { one.setValue(field(square, "label"), vm.mirrorOf("changed")); return one.getValue(field(square, "label")); });
        say("set a final field", () -> { one.setValue(field(square, "side"), vm.mirrorOf(3)); return one.getValue(field(square, "side")); });
        ArrayReference numbers = (ArrayReference) t.getValue(field(t, "NUMBERS"));
        say("set an element", () -> { numbers.setValue(0, vm.mirrorOf(42)); return numbers; });
        say("call a method", () -> one.invokeMethod(main, square.methodsByName("grown").get(0), List.of(vm.mirrorOf(5)), none));
        say("call an interface's", () -> one.invokeMethod(main, type("Driven$Shape").methodsByName("name").get(0), List.of(), none));
        say("call toString", () -> vm.mirrorOf("abc").invokeMethod(main, type("java.lang.String").methodsByName("toUpperCase", "()Ljava/lang/String;").get(0), List.of(), none));
        say("call a static method", () -> square.invokeMethod(main, square.methodsByName("twice").get(0), List.of(vm.mirrorOf(21)), none));
        say("call one that throws", () -> one.invokeMethod(main, square.methodsByName("fails").get(0), List.of(vm.mirrorOf("why")), none));
        say("call with a wrong argument", () -> one.invokeMethod(main, square.methodsByName("grown").get(0), List.of(vm.mirrorOf("x")), none));
        say("new", () -> { ObjectReference made = square.newInstance(main, square.methodsByName("<init>").get(0), List.of(vm.mirrorOf(9), vm.mirrorOf("new")), none); return List.of(made, made.getValue(field(square, "side"))); });
        say("new array", () -> ((ArrayType) type("int[]")).newInstance(2));
        say("after calls", () -> top().location());
    }

    static void watches() throws Exception {
        ReferenceType t = type("Driven");
        ModificationWatchpointRequest writes = on(requests.createModificationWatchpointRequest(field(t, "text")));
        next("text is written");
        next("text is written");
        off(writes);
    }

    /** Once the class is there: a JVM may load a class of the JDK's early, or when it is first used. */
    static ReferenceType awaited(String name) throws Exception {
        if (vm.classesByName(name).isEmpty()) {
            ClassPrepareRequest prepares = requests.createClassPrepareRequest();
            prepares.addClassFilter(name);
            on(prepares);
            vm.resume();
            last = vm.eventQueue().remove(60_000);
            off(prepares);
        }
        return type(name);
    }

    static void exceptions() throws Exception {
        ExceptionRequest nulls = on(requests.createExceptionRequest(awaited("java.lang.NullPointerException"), true, false));
        next("a NullPointerException");
        say("its message", () -> ((ExceptionEvent) last.eventIterator().nextEvent()).exception().getValue(field(type("java.lang.Throwable"), "detailMessage")));
        off(nulls);
    }

    static void locks() throws Exception {
        ReferenceType t = type("Driven");
        AccessWatchpointRequest reads = requests.createAccessWatchpointRequest(field(t, "count"));
        reads.addClassFilter("Driven");
        next(on(reads), "count is read");
        off(reads);
        say("owned", () -> thread().ownedMonitors());
        say("owned, by frame", () -> thread().ownedMonitorsAndFrames().stream().map(m -> shown(m.monitor()) + " " + m.stackDepth()).toList());
        say("contended", () -> thread().currentContendedMonitor());
        ObjectReference lock = (ObjectReference) t.getValue(field(t, "LOCK"));
        say("owner", () -> lock.owningThread().name() + " " + lock.entryCount() + " " + lock.waitingThreads());
    }

    static Event next(EventRequest ignored, String why) throws Exception { return next(why); }

    static void threads() throws Exception {
        ThreadStartRequest starts = on(requests.createThreadStartRequest());
        next("a thread starts");
        off(starts);
        BreakpointRequest works = at("works");
        next("in the worker");
        off(works);
        ThreadReference worker = thread();
        say("frames of main", () -> vm.allThreads().stream().filter(x -> x.name().equals("main")).findFirst().orElseThrow().frame(0).location().method().name());
        say("group", () -> worker.threadGroup().name());
        ThreadDeathRequest dies = on(requests.createThreadDeathRequest());
        next("it ends");
        off(dies);
    }

    static void refused() throws Exception {
        ReferenceType t = type("Driven");
        ExceptionRequest thrown = on(requests.createExceptionRequest(awaited("java.lang.IllegalStateException"), false, true));
        next("an uncaught exception");
        off(thrown);
        say("this", () -> top().thisObject());
        ThreadReference main = thread();
        say("redefine", () -> { vm.redefineClasses(Map.of(t, new byte[0])); return "done"; });
        say("pop", () -> { main.popFrames(top()); return main.frames(); });
        say("method entry", () -> { MethodEntryRequest r = on(requests.createMethodEntryRequest()); off(r); return "set"; });
        say("method exit", () -> { MethodExitRequest r = on(requests.createMethodExitRequest()); off(r); return "set"; });
        say("monitor contended", () -> { var r = on(requests.createMonitorContendedEnterRequest()); off(r); return "set"; });
        say("breakpoint where no line is", () -> type("Driven").locationsOfLine(1));
    }

    static void ends() throws Exception {
        next("the end");
        vm.resume();
        try {
            System.out.println("last -> " + vm.eventQueue().remove(60_000).stream().map(Drive::told).toList());
        } catch (VMDisconnectedException e) {
            System.out.println("last -> disconnected");
        }
    }
}
