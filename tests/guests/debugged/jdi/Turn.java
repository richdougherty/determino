import com.sun.jdi.*;
import com.sun.jdi.connect.*;
import com.sun.jdi.event.*;
import com.sun.jdi.request.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.*;
import java.util.stream.*;

/**
 * A debugger that turns a program another way: it enters and leaves methods, pops frames, returns early, throws, interrupts, and
 * gives classes other code: java Turn.java PORT, in this folder. With another argument: no frames are popped, none returns early,
 * and the constants aren't asked for.
 * What it prints doesn't depend on addresses, ids or time, so that two JVMs can be compared line by line.
 */
public class Turn {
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
        if (o instanceof ArrayReference a) return a.type().name() + a.getValues().stream().map(Turn::shown).toList();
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
        if (o instanceof Collection<?> c) return c.stream().map(Turn::shown).toList().toString();
        if (o instanceof Map<?, ?> m) return m.entrySet().stream().map(e -> shown(e.getKey()) + "=" + shown(e.getValue())).sorted().toList().toString();
        return o.toString();
    }

    /** Lets the program go on to the next event of a request of ours, and tells of it. */
    static Event next(String why) throws Exception {
        while (true) {
            vm.resume();
            last = vm.eventQueue().remove(15_000);
            if (last == null) throw new IllegalStateException("no event within a minute: " + why);
            Event e = last.eventIterator().nextEvent();
            String kinds = last.stream().map(Turn::told).collect(Collectors.joining(" + "));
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
            case MethodExitEvent x -> " " + shown(x.returnValue());
            case MonitorContendedEnterEvent m -> " " + shown(m.monitor());
            case MonitorContendedEnteredEvent m -> " " + shown(m.monitor());
            case MonitorWaitEvent m -> " " + shown(m.monitor()) + " for " + m.timeout();
            case MonitorWaitedEvent m -> " " + shown(m.monitor()) + ", timed out " + m.timedout();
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

    static Location starts(String method) { return type("Turned").methodsByName(method).get(0).location(); }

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
        System.out.println("begin -> " + vm.eventQueue().remove(15_000).stream().map(Turn::told).toList());
        ClassPrepareRequest prepares = requests.createClassPrepareRequest();
        prepares.addClassFilter("Turned$Part");
        on(prepares);
        next("class Part");
        off(prepares);
        boolean all = args.length == 1;
        if (all) constants();
        enters();
        if (all) {
            pops();
            returns();
        }
        stopped();
        monitors();
        changes();
        next("the end");
        vm.resume();
        try {
            vm.eventQueue().remove(15_000);
        } catch (VMDisconnectedException e) {
            System.out.println("disconnected");
        }
    }

    static void stopsAt(String method) throws Exception {
        BreakpointRequest b = at(method);
        next("in " + method);
        off(b);
    }

    static void constants() {
        for (String name : List.of("Turned", "Turned$Part")) {
            ReferenceType t = type(name);
            say("constants of " + name, () -> t.constantPoolCount() + " " + t.constantPool().length + " " + Arrays.hashCode(t.constantPool()));
        }
    }

    static void enters() throws Exception {
        MethodEntryRequest in = requests.createMethodEntryRequest();
        in.addClassFilter("Turned*");
        on(in);
        MethodExitRequest out = requests.createMethodExitRequest();
        out.addClassFilter("Turned*");
        on(out);
        for (int i = 0; i < 8; i++) next("a method");
        off(in);
        next("a method's end");
        off(out);
    }

    static void pops() throws Exception {
        stopsAt("asks");
        step(StepRequest.STEP_LINE, StepRequest.STEP_OVER, "next line");
        say("n", () -> local("n"));
        say("pop", () -> { thread().popFrames(top()); return thread().frames(); });
        step(StepRequest.STEP_LINE, StepRequest.STEP_INTO, "again");
        say("n", () -> local("n"));
        stopsAt("locked");
        say("held", () -> thread().ownedMonitors());
        say("pop a synchronized one", () -> { thread().popFrames(top()); return List.of(thread().ownedMonitors(), thread().frames()); });
        stopsAt("locked");
        say("held", () -> thread().ownedMonitors());
        BreakpointRequest within = on(requests.createBreakpointRequest(type("Turned").methodsByName("inBlocks").get(0).allLineLocations().get(2)));
        next("in both blocks");
        off(within);
        say("held", () -> thread().ownedMonitors());
        say("pop from blocks", () -> { thread().popFrames(top()); return List.of(thread().ownedMonitors(), thread().frames()); });
        stopsAt("inner");
        say("pop two", () -> { thread().popFrames(thread().frame(1)); return thread().frames(); });
        say("pop main", () -> { thread().popFrames(top()); return thread().frames(); });
        stopsAt("outer");
    }

    static void returns() throws Exception {
        stopsAt("asks");
        say("return a text for a number", () -> { thread().forceEarlyReturn(vm.mirrorOf("no")); return "done"; });
        say("return", () -> { thread().forceEarlyReturn(vm.mirrorOf(99)); return thread().frameCount(); });
        step(StepRequest.STEP_MIN, StepRequest.STEP_INTO, "next instruction");
        stopsAt("locked");
        say("return a long", () -> { thread().forceEarlyReturn(vm.mirrorOf(1L << 40)); return "done"; });
        BreakpointRequest within = on(requests.createBreakpointRequest(type("Turned").methodsByName("inBlocks").get(0).allLineLocations().get(2)));
        next("in both blocks");
        off(within);
        say("return a text", () -> { thread().forceEarlyReturn(vm.mirrorOf("early")); return "done"; });
        stopsAt("nothing");
        say("return nothing", () -> { thread().forceEarlyReturn(vm.mirrorOfVoid()); return "done"; });
        step(StepRequest.STEP_LINE, StepRequest.STEP_OVER, "next line");
    }

    static void stopped() throws Exception {
        stopsAt("nothing");
        ClassType c = (ClassType) type("java.lang.IllegalStateException");
        ObjectReference e = c.newInstance(thread(), c.methodsByName("<init>", "(Ljava/lang/String;)V").get(0), List.of(vm.mirrorOf("thrown")), ObjectReference.INVOKE_SINGLE_THREADED);
        say("stop with no exception", () -> { thread().stop(vm.mirrorOf("no")); return "done"; });
        say("stop", () -> { thread().stop(e); return "done"; });
    }

    static void monitors() throws Exception {
        MonitorContendedEnterRequest enter = requests.createMonitorContendedEnterRequest();
        enter.addClassFilter("Turned*");
        on(enter);
        MonitorContendedEnteredRequest entered = requests.createMonitorContendedEnteredRequest();
        entered.addClassFilter("Turned*");
        on(entered);
        next("a lock");
        next("a lock");
        off(enter);
        off(entered);
        stopsAt("rests");
        EventRequest wait = on(requests.createMonitorWaitRequest());
        EventRequest waited = on(requests.createMonitorWaitedRequest());
        next("a wait");
        next("a wait");
        next("a wait");
        off(wait);
        next("a wait");
        off(waited);
        stopsAt("rests");
        say("interrupt", () -> { vm.allThreads().stream().filter(t -> t.name().equals("sleeper")).findFirst().orElseThrow().interrupt(); return "done"; });
    }

    static String why(Throwable e) { return e.getClass().getSimpleName() + " " + e.getMessage(); }

    static String changed(String name, byte[] bytes) {
        try {
            vm.redefineClasses(Map.of(type(name), bytes));
            return "done";
        } catch (Throwable e) {
            return why(e);
        }
    }

    static void changes() throws Exception {
        stopsAt("rests");
        Path files = Path.of(System.getProperty("new", "new"));
        say("no class", () -> changed("Turned$Part", new byte[0]));
        say("another class", () -> changed("Turned$Part", Files.readAllBytes(files.resolve("same/Turned.class"))));
        say("a method more", () -> changed("Turned$Part", Files.readAllBytes(files.resolve("more/Turned$Part.class"))));
        say("other code", () -> changed("Turned$Part", Files.readAllBytes(files.resolve("same/Turned$Part.class"))));
        say("frames", () -> thread().frames());
        say("obsolete", () -> thread().frames().stream().map(f -> f.location().method().isObsolete()).toList());
        stopsAt("rests");
    }
}
