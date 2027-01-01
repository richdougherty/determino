"""Points by what a call does: its return, who called it, and what is thrown."""
import pathlib
import unittest

from support import world

import determino
from determino import method, returns, throws
from determino._points import as_point, typed

DEBUGGED = pathlib.Path(__file__).resolve().parents[2] / "tests" / "guests" / "debugged"


def till():
    w = determino.World()
    jvm = w.java(str(DEBUGGED / "files"), "shop.Till")
    return w, jvm.threads[0]


class Points(unittest.TestCase):
    def test_a_thread_stops_before_a_method_returns_with_the_value_on_top(self):
        _, main = till()
        main.until(returns("ArrayList.add(Ljava/lang/Object;)Z"))
        add, pay = main.calls[0], main.calls[1]
        self.assertEqual((add.class_name, add.method, add.operands[-1]), ("java.util.ArrayList", "add", 1))
        self.assertEqual((pay.method, pay.line), ("pay", 17))
        # A method without a value returns too, at its last line.
        main.until("returns Till.pay")
        self.assertEqual((main.calls[0].method, main.calls[0].line), ("pay", 18))

    def test_a_method_is_a_point_only_when_the_named_method_called_it(self):
        _, main = till()
        # ArrayList.add(Object) calls a private add of three arguments: by name alone, both are the point.
        main.until(method("ArrayList.add", called_from="Till.pay"))
        self.assertEqual([(c.method, c.descriptor) for c in main.calls[:2]],
                         [("add", "(Ljava/lang/Object;)Z"), ("pay", "(Ljava/lang/String;I)V")])
        main.until("ArrayList.add", next_hit=True)
        self.assertEqual([c.method for c in main.calls[:3]], ["add", "add", "pay"])
        # The next that pay calls itself is in the next turn of the loop.
        main.until("ArrayList.add from shop.Till.pay", next_hit=True)
        self.assertEqual([c.method for c in main.calls[:2]], ["add", "pay"])
        self.assertEqual(main.calls[1].values["amount"], 1)

    def test_a_call_without_variable_names_has_this_and_its_parameters(self):
        w, m = world("Unnamed")
        main = m.thread("main")
        main.until("Thread.onSpinWait")
        call = main.calls[1]
        unnamed, values = call.values["this"], call.values
        self.assertEqual((determino.class_name(unnamed), unnamed.seen), ("Unnamed", 5))
        self.assertEqual([values[f"arg{n}"] for n in (0, 1, 2, 3, 5)], [1 << 40, "four", 2.5, "x", True])
        self.assertEqual(len(values["arg4"]), 3)
        # A long and a double take two slots each.
        self.assertEqual(call.names_and_slots, list(zip(["this", *(f"arg{n}" for n in range(6))], [0, 1, 3, 4, 6, 7, 8])))
        self.assertEqual(main.evaluate("seen + arg1.length()", call=1), 9)
        # What the method stored there since is there, and a change takes effect.
        main.until("Thread.onSpinWait", next_hit=True)
        self.assertEqual(main.calls[1].values, {"arg0": 42})
        main.calls[1].change("arg0", 43)
        # The JDK's classes have names in some builds and none in others.
        main.until("PrintStream.println")
        self.assertEqual(list(main.calls[0].values.values())[1], (1 << 40) + 4 + 2 + ord("x") + 3 + 5 + 43)
        w.run()
        self.assertEqual(m.console.strip(), f"{(1 << 40) + 177}")

    def test_a_thread_stops_before_it_throws_an_exception_of_a_class_or_of_one_below_it(self):
        w, _ = till()
        self.assertFalse(w.copy().run(until=throws("java.io.IOException")))
        # The first is caught in `refuses`; by a class above it, it is found as well.
        for name in ("IllegalArgumentException", "java.lang.RuntimeException", "Throwable"):
            thread = w.copy().run(until=throws(name)).thread
            self.assertEqual((thread.calls[0].method, thread.calls[0].line), ("refuses", 22), name)
        thread = w.run(until="throws IllegalStateException").thread
        self.assertEqual((thread.calls[0].method, thread.calls[0].line), ("main", 40))

    def test_a_run_stops_when_a_thread_blocks_on_a_lock_of_a_class_or_on_anything(self):
        w, _ = world("Embrace")
        ended = w.run(until="blocked on java.lang.Object")
        self.assertEqual(ended.reason, "reached")
        self.assertEqual([t.state for t in w.thread_states() if t.thread == ended.thread], ["BLOCKED"])
        # The other is the second to block; the first still does, and is passed.
        second = w.run(until="blocks Object", next_hit=True)
        self.assertEqual({ended.thread.name, second.thread.name}, {"left-first", "right-first"})
        self.assertEqual(w.stop_reason().kind, "deadlock")
        self.assertFalse(w.run(until="blocks", next_hit=True))
        # Any wait: in `await`, then for the monitors. `main` has returned, and blocks on nothing that the program says.
        w, _ = world("Embrace")
        blocked = [w.run(until="blocks", next_hit=True).thread.name for _ in range(3)]
        self.assertEqual(blocked, ["left-first", "right-first", "left-first"])
        # A latch is a lock too, by the class around the one that waits.
        w, _ = world("Embrace")
        self.assertEqual(w.run(until="blocked on CountDownLatch").thread.name, "left-first")
        # Nobody blocks on a class that isn't there, and the run says so.
        self.assertIn("class Objekt is not loaded", str(world("Embrace")[0].run(until="blocks Objekt").diagnostics))

    def test_each_thread_that_reaches_a_point_is_held_there_while_the_others_go_on(self):
        w, jvm = world("Updates")
        ended = w.run(hold_at="Updates.setApart")
        self.assertEqual((ended.reason, ended.thread), ("idle", None))
        self.assertEqual([(t.name, t.calls[0].method) for t in ended.held], [("a", "setApart"), ("b", "setApart")])
        # Both have read the old value.
        w.run()
        self.assertEqual(jvm.static_field("Updates.apart"), 1)
        # Only this thread; the run still ends at a point of `until`.
        w, jvm = world("Updates")
        a, b = jvm.begin_all("a", "b")
        ended = w.run(until="returns Updates.both", hold_at={a: "Updates.setApart"})
        self.assertEqual((ended.thread, ended.held), (b, [a]))
        # A point of both kinds ends the run.
        w, jvm = world("Updates")
        ended = w.run(until="Updates.setApart", hold_at="Updates.setApart")
        self.assertEqual((ended.reason, ended.held), ("reached", []))
        # A thread that passes the point where it stands is held at the next one, and the steps count as one run.
        ended = w.run(hold_at="Updates.setApart", next_hit=True, max_steps=ended.steps * 3)
        self.assertEqual([t.name for t in ended.held], ["b"])

    def test_the_debugger_takes_them_as_breakpoints_and_checks_their_names(self):
        from determino.debugger import Debugger
        w, _ = till()
        said = []
        d = Debugger(w, None, said.append)
        for line in ("break returns Till.pai", "break ArrayList.add from Till.pai", "break throws IllegalArgumentExceptio"):
            said.clear()
            d.command(line)
            self.assertRegex(" ".join(said), r"near matches: pay|class IllegalArgumentExceptio is not loaded", line)
        self.assertEqual(d.points_in("ArrayList.add from Till.pay throws returns Till.pay".split()),
                         ["ArrayList.add from Till.pay", "throws", "returns Till.pay"])
        d.command("break ArrayList.add from Till.pay")
        d.command("go")
        self.assertEqual([c.method for c in d.thread.calls[:2]], ["add", "pay"])

    def test_a_run_stops_before_a_store_only_if_it_changes_the_value(self):
        def hits(point):
            w, jvm = world("Updates")
            n, ended = 0, w.run(until=point)
            while ended.thread:
                n, ended = n + 1, w.run(until=point, next_hit=[ended.thread])
            return n
        # Both threads store 1.
        self.assertEqual([hits("store Updates.onlySet"), hits("changes Updates.onlySet")], [2, 1])
        self.assertEqual(hits("changes Updates.together"), 2)
        # Atomic updates are swaps.
        self.assertEqual(hits("changes AtomicInteger.value"), 6)

    def test_a_store_changes_what_its_thread_last_put_there_also_in_parts(self):
        for memory in ("plain", "x86"):
            w, jvm = world("Overlap", memory=memory)
            # The first time links each access.
            first = w.run(until="Overlap.stores")
            w.run(until="Overlap.stores", next_hit=[first.thread])
            lines, hit = [], w.run(until="changes byte[]")
            while hit.thread and (own := [str(c) for c in hit.thread.calls if c.method == "stores"]):
                lines += own
                hit = w.run(until="changes byte[]", next_hit=[hit.thread])
            self.assertEqual(lines, [f"Overlap.stores:{n}" for n in (21, 24, 25)], memory)

    def test_the_points_are_written_and_read_as_text(self):
        for text in ("returns Till.pay", "changes Till.balance", "throws", "throws java.io.IOException", "ArrayList.add from Till.pay"):
            self.assertEqual(typed(as_point(text)), text)
        self.assertEqual(as_point("ArrayList.add from Till.pay"), method("ArrayList.add", called_from="Till.pay"))
        # Words of a console are no caller.
        self.assertEqual(as_point("outputs paid from the till"), as_point("says paid from the till"))
        for text, hint in (("read socket 7000", "expected `reads socket`"), ("enter Till.pay", "use the method name alone, \"Till.pay\""),
                           ("call println", "with its class, such as \"PrintStream.println\""),
                           ("Till", "is not a method, a line or a step"), ("a word or two", "is not a method")):
            with self.assertRaisesRegex(ValueError, hint):
                as_point(text)

    def test_a_thread_stops_before_it_enters_a_monitor_that_nobody_has(self):
        for point in ("lock Object", "lock java.lang.Object"):
            _, jvm = world("Embrace")
            first = jvm.begin("left-first").until(point)
            self.assertEqual((first.next_step.split("@")[0], first.calls[0].line), ("try lock java.lang.Object", 18))
        with self.assertRaisesRegex(determino.NotReached, "class java.util.ArrayDeck is not loaded"):
            jvm.begin("right-first").until("lock java.util.ArrayDeck")

    def test_a_recursion_stops_when_the_stack_is_so_deep(self):
        w, jvm = world("Depth", arguments=["one", "main"])
        main = jvm.main.until("Depth.one")
        before = len(main.calls)
        main.until("stack depth 300")
        self.assertEqual((len(main.calls), main.calls[0].method), (300, "one"))
        self.assertLess(before, 300)
        # It is that deep already: the next call stops it.
        main.until(determino.stack_depth(300), next_hit=True)
        self.assertEqual(len(main.calls), 301)
        self.assertEqual(typed(as_point("stack depth 300")), "stack depth 300")


if __name__ == "__main__":
    unittest.main()
