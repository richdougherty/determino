import com.sun.jdi.*;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.connect.LaunchingConnector;
import com.sun.jdi.event.*;
import com.sun.jdi.request.*;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.*;

/**
 * Runs a program in a JVM of its own and takes its threads through one schedule, with breakpoints. The program's class files run as they are. Needs a JDK:
 * <pre>java Replay.java CLASSPATH</pre>
 * If the program can't end, it is stopped after a while. Exits with 0 if the program printed what it printed when the schedule was recorded, with 1 if something else, and with 2 if a step
 * wasn't reached. Written by determino's examples/export-schedule.
 */
public class Replay {
    /** GO: the thread comes to a place and is held there. PASS: it comes to a place and goes on. END: it ends.
     * WAIT: it waits for something, and is held there if it is woken. RELEASE: it goes on. */
    enum Kind { GO, PASS, END, WAIT, RELEASE }

    /** For GO and PASS: the thread comes to this bytecode of the method for the n-th time since it left the place of its own step before. */
    record Step(Kind kind, String thread, String type, String method, String descriptor, long bytecode, int times) {
        Step(Kind kind, String thread) {
            this(kind, thread, null, null, null, 0, 0);
        }

        @Override
        public String toString() {
            return kind + " " + thread + (type == null ? "" : " " + type + "." + method + ", bytecode " + bytecode);
        }
    }

    // The schedule.
    static final String MAIN = "";
    static final Set<String> THREADS = Set.of();
    static final List<Step> STEPS = List.of();
    static final String PRINTED = "";
    static final boolean STUCK = false;
    static final boolean WHOLE = true;
    static final String RIGHT = null;
    // The end of the schedule.

    /** How long to wait for each step, and for the program's end after the last. */
    static final long MILLISECONDS = Long.getLong("replay.seconds", 10) * 1000;

    final VirtualMachine vm;
    final EventRequestManager requests;
    /** The threads that are held. */
    final Map<String, ThreadReference> held = new HashMap<>();
    final Set<String> begun = new HashSet<>();
    /** The steps whose thread stands at its place. One that comes there early waits for its turn. */
    final Set<Integer> arrived = new HashSet<>();
    /** How often each thread came to the place of its next step. */
    final Map<String, Integer> times = new HashMap<>();
    /** The steps before this one are over. */
    int next;
    boolean gaveUp, isStuck;
    /** The thread of a WAIT step while it is under way, and how often in a row it was seen waiting. */
    ThreadReference waiting;
    int seen;

    Replay(VirtualMachine vm) {
        this.vm = vm;
        requests = vm.eventRequestManager();
    }

    public static void main(String[] args) throws Exception {
        LaunchingConnector launcher = Bootstrap.virtualMachineManager().defaultConnector();
        Map<String, Connector.Argument> settings = launcher.defaultArguments();
        settings.get("options").setValue("-cp \"" + args[0] + "\"");
        settings.get("main").setValue(MAIN);
        VirtualMachine vm = launcher.launch(settings);
        ByteArrayOutputStream printed = new ByteArrayOutputStream();
        Thread out = copy(vm.process().getInputStream(), printed), err = copy(vm.process().getErrorStream(), System.err);
        Replay replay = new Replay(vm);
        try {
            replay.run();
        } catch (VMDisconnectedException e) {
            // The program has ended.
        }
        out.join();
        err.join();
        String console = printed.toString().replace("\r\n", "\n");
        System.out.print(console);
        if (RIGHT != null) System.out.println("it should print: " + RIGHT.strip());
        if (replay.next < STEPS.size()) {
            System.out.println("not reached: " + STEPS.get(replay.next));
            System.exit(2);
        }
        String recorded = PRINTED.replace("\r\n", "\n");
        boolean same = WHOLE ? console.equals(recorded) : console.contains(recorded);
        if (replay.isStuck) System.out.println("it did not end");
        same &= replay.isStuck == STUCK;
        System.out.println(same ? "the same as recorded" : "recorded was: " + PRINTED.strip() + (STUCK ? ", and it did not end" : ""));
        System.exit(same ? 0 : 1);
    }

    void run() throws Exception {
        ThreadStartRequest starts = requests.createThreadStartRequest();
        starts.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
        starts.enable();
        ThreadDeathRequest ends = requests.createThreadDeathRequest();
        ends.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
        ends.enable();
        Set<String> types = new HashSet<>();
        for (Step step : STEPS) if (step.type != null) types.add(step.type);
        for (String type : types) {
            ClassPrepareRequest prepared = requests.createClassPrepareRequest();
            prepared.addClassFilter(type);
            prepared.setSuspendPolicy(EventRequest.SUSPEND_ALL);
            prepared.enable();
            for (ReferenceType loaded : vm.classesByName(type)) if (loaded.isPrepared()) stopIn(loaded);
        }
        long deadline = System.currentTimeMillis() + MILLISECONDS;
        while (true) {
            int before = next;
            goOn();
            if (next > before) deadline = System.currentTimeMillis() + MILLISECONDS;
            if (!over() && System.currentTimeMillis() > deadline) {
                gaveUp = true;
                release();
            }
            if (over() && System.currentTimeMillis() > deadline + MILLISECONDS) {
                isStuck = true;
                vm.exit(0);
            }
            EventSet events = vm.eventQueue().remove(waiting == null ? 200 : 20);
            if (events == null) continue;
            boolean resume = true;
            for (Event event : events) {
                if (over()) break;
                if (event instanceof ThreadStartEvent e && THREADS.contains(e.thread().name()) && begun.add(e.thread().name())) {
                    held.put(e.thread().name(), e.thread());
                    resume = false;
                } else if (event instanceof ThreadDeathEvent e && STEPS.get(next).equals(new Step(Kind.END, e.thread().name()))) {
                    next++;
                    deadline = System.currentTimeMillis() + MILLISECONDS;
                } else if (event instanceof ClassPrepareEvent e) {
                    stopIn(e.referenceType());
                } else if (event instanceof BreakpointEvent e && arrives(e.thread().name(), e.location())) {
                    held.put(e.thread().name(), e.thread());
                    resume = false;
                }
            }
            if (resume) events.resume();
        }
    }

    boolean over() {
        return gaveUp || next == STEPS.size();
    }

    /** Whether the thread has come to the place of its next step. */
    boolean arrives(String thread, Location here) {
        for (int n = next; n < STEPS.size(); n++) {
            Step step = STEPS.get(n);
            if (step.type == null || !step.thread.equals(thread) || arrived.contains(n)) continue;
            Method method = here.method();
            if (here.codeIndex() != step.bytecode || !method.name().equals(step.method) || !method.signature().equals(step.descriptor)
                    || !here.declaringType().name().equals(step.type) || times.merge(thread, 1, Integer::sum) < step.times) return false;
            times.remove(thread);
            return arrived.add(n);
        }
        return false;
    }

    /** Ends the steps that can end now, and lets the thread of the one after them go on. */
    void goOn() {
        while (!over()) {
            Step step = STEPS.get(next);
            boolean there = arrived.contains(next);
            if (there && step.kind == Kind.GO) {
                next++;
                continue;
            }
            if (THREADS.contains(step.thread) && !begun.contains(step.thread)) return;
            ThreadReference thread = held.remove(step.thread);
            if (there || step.kind == Kind.RELEASE) next++;
            if (thread != null) thread.resume();
            if (step.kind == Kind.WAIT) {
                if (!waits(step.thread, thread)) return;
                next++;
                continue;
            }
            if (!there && step.kind != Kind.RELEASE) return;
        }
        release();
    }

    /** Whether the thread waits: seen so several times in a row, as it may also wait shortly for the JVM. */
    boolean waits(String name, ThreadReference resumed) {
        if (waiting == null) {
            for (ThreadReference thread : vm.allThreads()) if (thread.name().equals(name)) waiting = resumed != null ? resumed : thread;
            seen = 0;
            return false;
        }
        int status = waiting.status();
        boolean now = status == ThreadReference.THREAD_STATUS_WAIT || status == ThreadReference.THREAD_STATUS_MONITOR
                || status == ThreadReference.THREAD_STATUS_SLEEPING;
        seen = now ? seen + 1 : 0;
        if (seen < 5) return false;
        waiting.suspend();
        held.put(name, waiting);
        waiting = null;
        return true;
    }

    void stopIn(ReferenceType type) {
        Set<Location> places = new HashSet<>();
        for (Step step : STEPS) {
            if (!type.name().equals(step.type)) continue;
            for (Method method : type.methodsByName(step.method, step.descriptor)) places.add(method.locationOfCodeIndex(step.bytecode));
        }
        for (Location place : places) {
            BreakpointRequest stop = requests.createBreakpointRequest(place);
            stop.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
            stop.enable();
        }
    }

    /** Lets all threads go on. */
    void release() {
        requests.deleteAllBreakpoints();
        for (ThreadReference thread : held.values()) thread.resume();
        held.clear();
    }

    static Thread copy(InputStream from, java.io.OutputStream to) {
        Thread thread = new Thread(() -> {
            try {
                from.transferTo(to);
            } catch (java.io.IOException e) {
                // The program has ended.
            }
        });
        thread.start();
        return thread;
    }
}
