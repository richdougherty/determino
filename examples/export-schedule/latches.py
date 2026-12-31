"""Writes a schedule in plain Java: a patch that adds one call at each place, a class with a latch for each step, and a JUnit test."""
from __future__ import annotations

import difflib
import json
import pathlib
import re
from typing import NamedTuple, Optional

from schedule import Kind, NotWritable, Place, Schedule

ORDER = '''\
{package}import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Takes the threads of {main} through one order:
 * <ol>
{steps}
 * </ol>
 * {name}.patch adds calls of the public methods to the program. They do nothing unless a test has called {{@link #start}}.
 */
public final class {name} {{
    /** How long a thread waits for the step before its own. */
    static final long SECONDS = Long.getLong("order.seconds", 5);

    private static volatile {name} running;

{fields}
    private final Set<Thread> waitHere = ConcurrentHashMap.newKeySet();
    private volatile String gaveUp;

    static {name} start() {{
        return running = new {name}();
    }}

    /** Waits for the last step. Returns null if every step came about, and otherwise what didn't. */
    String finish() throws InterruptedException {{
{ends}
        running = null;
        return gaveUp;
    }}
{methods}
    private void await(CountDownLatch step, String what) {{
        await(what, () -> step.await(SECONDS, TimeUnit.SECONDS));
    }}

{await_end}    private interface Wait {{
        boolean comes() throws Exception;
    }}

    /** If the step doesn't come, all threads go on freely. */
    private void await(String what, Wait wait) {{
        if (gaveUp != null) return;
        boolean came = false;
        waitHere.add(Thread.currentThread());
        try {{
            came = wait.comes();
        }} catch (InterruptedException e) {{
            Thread.currentThread().interrupt();
        }} catch (Exception e) {{
            // A time-out: the thread never began.
        }} finally {{
            waitHere.remove(Thread.currentThread());
        }}
        if (!came && gaveUp == null) gaveUp = "not reached: " + what;
    }}
}}
'''

AWAIT_END = '''\
    private void awaitEnd(CompletableFuture<Thread> thread, String what) {
        await(what, () -> {
            Thread t = thread.get(SECONDS, TimeUnit.SECONDS);
            t.join(SECONDS * 1000);
            return !t.isAlive();
        });
    }

'''

AWAIT_WAITING = '''\
    private final Set<Integer> waited = ConcurrentHashMap.newKeySet();

    /** Until the thread waits for something else than its turn here: seen so several times in a row, as it may also wait shortly for the JVM. */
    private void awaitWaiting(int step, CompletableFuture<Thread> thread, String what) {
        await(what, () -> {
            if (waited.contains(step)) return true;    // It may have been woken since.
            Thread t = thread.get(SECONDS, TimeUnit.SECONDS);
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(SECONDS);
            for (int seen = 0; seen < 5 && System.nanoTime() < end; Thread.sleep(10)) {
                Thread.State state = t.getState();
                boolean waits = state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING || state == Thread.State.BLOCKED;
                seen = waits && !waitHere.contains(t) ? seen + 1 : 0;
                if (seen == 5) {
                    waited.add(step);
                    return true;
                }
            }
            return false;
        });
    }

'''

TEST = '''\
{package}import static org.junit.jupiter.api.Assertions.assertEquals;
{imports}
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class {name}Test {{
    /** {about} */
    @Test
    @Timeout({timeout})
    void {method}() throws Exception {{
        PrintStream console = System.out;
        ByteArrayOutputStream printed = new ByteArrayOutputStream();
        System.setOut(new PrintStream(printed, true));
        {name} order = {name}.start();
        String gaveUp;
        try {{
            {main}.main(new String[] {{{arguments}}});
        }} finally {{
            gaveUp = order.finish();
            System.setOut(console);
        }}
{given_up}
        assertEquals({expected}, printed.toString().replace("\\r\\n", "\\n"),
                gaveUp == null ? "every step of the order came about" : gaveUp);
    }}
}}
'''


class Gate(NamedTuple):
    """What one thread does at a place: waits for its turn, tells that its step is over, and waits for what comes before it goes on."""
    thread: str
    place: Place
    times: int
    #: The step that ends here, or None at the thread's beginning.
    step: Optional[int]
    #: The step before, if another thread's.
    turn: Optional[int]
    #: The last step before the thread goes on, if there is one.
    waits_for: Optional[int]


def write(schedule: Schedule, sources: str, right: Optional[str] = None) -> dict[str, str]:
    """The three files by name.

    sources: the folder of the program's Java files.
    right: what the program should have printed. The test expects it and fails until the bug is fixed. Without it, the test expects what
        the program printed in this schedule."""
    if schedule.console is None:
        raise ValueError("call schedule.done() first")
    kinds = {step.kind for step in schedule.steps}
    package, _, main = schedule.main.rpartition(".")
    name = f"{main}Order"
    gates = _gates(schedule, sources)
    if not package and any("." in gate.place.class_name for gate in gates):
        raise NotWritable(f"{main} is in no package, and the latches would be neither, so code in a package can't call them. Use breakpoints.py")
    named = _names(schedule)
    package = f"package {package};\n\n" if package else ""
    helpers = (AWAIT_END if schedule.names or Kind.END in kinds else "") + (AWAIT_WAITING if Kind.WAIT in kinds else "")
    order = ORDER.format(package=package, await_end=helpers, main=main, name=name, steps="\n".join(f" * <li>{step}</li>" for step in schedule.steps),
                         fields=_fields(schedule, gates, named), methods=_methods(schedule, gates, named, name),
                         ends=_ends(schedule, named))
    about = ("Fails until the bug is fixed. A fix may make the order impossible; the threads then go on freely." if right is not None
             else "Expects what the program prints in this order today, whether that is right or not.")
    given_up = ('        if (gaveUp != null) System.out.println("The order did not come about; " + gaveUp);' if right is not None
                else '        assertNull(gaveUp);')
    imports = "" if right is not None else "import static org.junit.jupiter.api.Assertions.assertNull;\n"
    test = TEST.format(package=package, timeout=10 if schedule.is_stuck else 60, given_up=given_up, imports=imports, name=name, main=main, about=about, method=_word("-".join(dict.fromkeys(step.thread for step in schedule.steps))) + "InThisOrder",
                       arguments=", ".join(map(json.dumps, schedule.arguments)), expected=json.dumps(schedule.console if right is None else right))
    owner = f"{schedule.main.rpartition('.')[0]}.{name}".lstrip(".")
    return {f"{name}.java": order, f"{name}Test.java": test, f"{name}.patch": _patch(gates, sources, owner)}


def _last_event(schedule: Schedule, before: int) -> Optional[int]:
    """The last step before this one that a thread can wait for: a release is over at once."""
    return next((n for n in reversed(range(before)) if schedule.steps[n].kind is not Kind.RELEASE), None)


def _gates(schedule: Schedule, sources: str) -> list[Gate]:
    steps, gates = schedule.steps, []
    for name in schedule.names:
        begins, refusals = None, []
        for place in schedule.lines_of(name):
            if (refusal := _refusal(place, 1, sources)) is None:
                begins = place
                break
            refusals.append(refusal)
        if begins is None:
            raise NotWritable(f"{name} comes to no line of the program's own where a call can be added, before it takes a lock or its first step "
                              f"is over{''.join(f'; {r}' for r in dict.fromkeys(refusals))}. Use breakpoints.py")
        if shared := schedule.before_line(name, begins):
            raise NotWritable(f"{name} can first be held at {begins}, and before that it shares {'; '.join(shared)}. Use breakpoints.py")
        first = next((n for n, step in enumerate(steps) if step.thread == name), len(steps))
        gates.append(Gate(name, begins, 1, None, None, _last_event(schedule, first)))
    for n, step in enumerate(steps):
        if n in schedule.woken:
            raise NotWritable(f"step {n + 1}, {step}: another thread wakes it before its next step, and a latch can't hold it then. Use breakpoints.py")
        if step.place is None:
            continue
        if step.line is None:
            raise NotWritable(f"step {n + 1}, {step}: the thread touches shared memory earlier in the same line, and a latch can only "
                              "stand before the line. Split the line in two, or use breakpoints.py")
        if refusal := _refusal(step.line, step.line_times, sources):
            raise NotWritable(f"step {n + 1}, {step}: {refusal}. Use breakpoints.py")
        waits_for = None
        if step.kind is Kind.GO:
            goes_on = next((m for m in range(n + 1, len(steps)) if steps[m].thread == step.thread), len(steps))
            waits_for = _last_event(schedule, goes_on)
        turn = _last_event(schedule, n)
        gates.append(Gate(step.thread, step.line, step.line_times, n, turn if turn is not None and steps[turn].thread != step.thread else None,
                          waits_for if waits_for != n else None))
    return gates


def _refusal(place: Place, time: int, sources: str) -> Optional[str]:
    """Why no statement can be added before this line, or None."""
    file = pathlib.Path(sources, place.source or "")
    if not place.source or not file.is_file():
        return f"there is no source file for {place.class_name} in {sources}"
    if place.method.startswith("<"):
        return "no statement can be added in front of every line of a constructor or an initializer"
    lines = file.read_text(encoding="utf-8").splitlines()
    first = re.match(r"\W*\w*", lines[place.line - 1].strip())[0]
    if first.startswith("}") or first in ("else", "catch", "finally", "case", "default"):
        return f"line {place.line} belongs to the statement before it"
    if first in ("for", "while", "do") and time > 1:
        return f"line {place.line} begins a loop, and a call before it is outside the loop"
    if place.method.startswith("lambda$") and "->" in lines[place.line - 1]:
        return f"line {place.line} makes the lambda, and also runs in the thread that makes it: give the lambda's body lines of its own"
    code = (re.sub(r"//.*", "", line).strip() for line in reversed(lines[:place.line - 1]))
    if not next((line for line in code if line and not line.startswith("*")), "").endswith((";", "{", "}", ":", "*/")):
        return f"line {place.line} continues the statement of the line before"
    return None


def _word(text: str) -> str:
    first, *rest = re.findall("[A-Za-z0-9]+", text) or ["thread"]
    word = first[0].lower() + first[1:] + "".join(w[0].upper() + w[1:] for w in rest)
    return word if word[0].isalpha() else f"t{word}"


def _at(place: Place) -> str:
    return f"{place.class_name.rpartition('.')[2]}-{place.method}-{place.line}"


def _names(schedule: Schedule) -> dict[int, str]:
    """The latch of each step that ends at a place."""
    named: dict[int, str] = {}
    for n, step in enumerate(schedule.steps):
        if step.line:
            name = _word(f"{step.thread}-is-at-{_at(step.line)}")
            named[n] = name if name not in named.values() else f"{name}Step{n + 1}"
    return named


def _ends(schedule: Schedule, named: dict[int, str]) -> str:
    """The test waits for the last step, and for the threads that were held from their beginnings."""
    last = _last_event(schedule, len(schedule.steps))
    waits = [f'awaitEnd({_word(t)}, "the end of {t}");' for t in schedule.names]
    if last is not None and schedule.steps[last].kind is not Kind.WAIT:
        waits.append(_waits(schedule, named, last))
    return "\n".join(f"        {w}" for w in dict.fromkeys(waits))


def _threads(schedule: Schedule) -> list[str]:
    """The threads that others wait for as threads: until they end, or wait."""
    return list(dict.fromkeys([*schedule.names, *(step.thread for step in schedule.steps if step.kind in (Kind.END, Kind.WAIT))]))


def _counter(gate: Gate, named: dict[int, str]) -> str:
    return _word(f"times-{named[gate.step]}")


def _fields(schedule: Schedule, gates: list[Gate], named: dict[int, str]) -> str:
    return "\n".join([
        *(f"    private final CompletableFuture<Thread> {_word(t)} = new CompletableFuture<>();" for t in _threads(schedule)),
        *(f"    private final CountDownLatch {latch} = new CountDownLatch(1);" for latch in named.values()),
        *(f"    private int {_counter(gate, named)};" for gate in gates if gate.step is not None)])


def _by_place(gates: list[Gate]) -> dict[Place, list[Gate]]:
    places: dict[Place, list[Gate]] = {}
    for gate in gates:
        places.setdefault(gate.place, []).append(gate)
    return dict(sorted(places.items(), key=lambda p: (p[0].class_name, p[0].line)))


def _waits(schedule: Schedule, named: dict[int, str], number: int) -> str:
    step = schedule.steps[number]
    if step.kind is Kind.END:
        return f'awaitEnd({_word(step.thread)}, "the end of {step.thread}");'
    if step.kind is Kind.WAIT:
        return f'awaitWaiting({number + 1}, {_word(step.thread)}, "{step.thread} waits");'
    return f'await({named[number]}, "{step.thread} at {step.line}");'


def _methods(schedule: Schedule, gates: list[Gate], named: dict[int, str], name: str) -> str:
    methods, threads = [], _threads(schedule)
    for place, here in _by_place(gates).items():
        call, body = _word(_at(place)), []
        # The later steps first: what ends one step mustn't count for the next one as well.
        for gate in reversed(here):
            does = [f"{_word(gate.thread)}.complete(Thread.currentThread());"] if gate.thread in threads else []
            condition = f'thread.equals("{gate.thread}")'
            if gate.step is None:
                condition += f" && !{_word(gate.thread)}.isDone()"
            else:
                own = next((n for n in reversed(range(gate.step)) if n in named and schedule.steps[n].thread == gate.thread), None)
                after = "" if own is None else f"{named[own]}.getCount() == 0 && "
                condition += f" && {after}++{_counter(gate, named)} == {gate.times}"
                if gate.turn is not None:
                    does.append(_waits(schedule, named, gate.turn))
                does.append(f"{named[gate.step]}.countDown();")
            if gate.waits_for is not None:
                does.append(_waits(schedule, named, gate.waits_for))
            body.append(f"        if ({condition}) {{\n" + "".join(f"            {d}\n" for d in does) + "        }")
        methods.append(f'''
    /** Called in {place.class_name}.{place.method}, before line {place.line}. */
    public static void {call}() {{
        {name} order = running;
        if (order != null) order.{call}(Thread.currentThread().getName());
    }}

    private void {call}(String thread) {{
''' + "\n".join(body) + "\n    }\n")
    return "".join(methods)


def _patch(gates: list[Gate], sources: str, owner: str) -> str:
    calls: dict[str, dict[int, str]] = {}
    for place in _by_place(gates):
        calls.setdefault(place.source or "", {})[place.line or 0] = _word(_at(place))
    patch = []
    for source, at in sorted(calls.items()):
        old = pathlib.Path(sources, source).read_text(encoding="utf-8").splitlines(keepends=True)
        new = []
        for number, line in enumerate(old, 1):
            if number in at:
                new.append(f"{line[:len(line) - len(line.lstrip())]}{owner}.{at[number]}();\n")
            new.append(line)
        patch += difflib.unified_diff(old, new, f"a/{source}", f"b/{source}")
    return "".join(patch)
