"""What an editor says to determino by the Debug Adapter Protocol, and what it is told."""
import io
import json
import pathlib
import queue
import re
import subprocess
import sys
import tempfile
import threading
import unittest

from support import CLASSES, GUESTS, ROOT, environment

import determino
from determino.dap import Adapter, Wire

DEBUGGED = GUESTS / "debugged"
TILL = str(DEBUGGED / "shop" / "Till.java")


class Pipe(io.RawIOBase):
    """What one thread writes another reads."""

    def __init__(self):
        self.all, self.left = queue.Queue(), b""

    def write(self, data):
        self.all.put(bytes(data))
        return len(data)

    def readable(self):
        return True

    def readinto(self, into):
        self.left = self.left or self.all.get()
        n = min(len(into), len(self.left))
        into[:n], self.left = self.left[:n], self.left[n:]
        return n


class Editor(unittest.TestCase):
    def setUp(self):
        there, here = Pipe(), Pipe()
        adapter = Adapter(Wire(io.BufferedReader(there), here))
        self.runs = threading.Thread(target=adapter.run, daemon=True)
        self.runs.start()
        self.wire, self.messages = Wire(io.BufferedReader(here), there), None
        self.messages = iter(self.wire)
        self.seq, self.events, self.output = 0, [], ""
        self.addCleanup(there.write, b"")

    def asks(self, command, **arguments):
        """The body of the answer. Events that come before it are kept."""
        self.seq += 1
        self.wire.send("request", command=command, arguments=arguments)
        for m in self.messages:
            if m["type"] == "response":
                self.assertEqual((m["request_seq"], m["command"]), (self.seq, command))
                self.assertTrue(m["success"], m)
                return m.get("body")
            self.hears(m)

    def refused(self, command, **arguments):
        with self.assertRaises(AssertionError) as e:
            self.asks(command, **arguments)
        return str(e.exception)

    def hears(self, m):
        self.events.append(m)
        if m["event"] == "output":
            # On Windows a line of the program's ends as Windows has it.
            self.output += m["body"]["output"].replace("\r\n", "\n")

    def until(self, event):
        while True:
            for i, m in enumerate(self.events):
                if m["event"] == event:
                    del self.events[:i + 1]
                    return m.get("body", {})
            self.hears(next(self.messages))

    def begins(self, lines=(), filters=(), **launch):
        self.asks("initialize", adapterID="determino")
        self.until("initialized")
        self.asks("launch", mainClass="shop.Till", classPath=str(DEBUGGED / "files"), sourcePaths=[str(DEBUGGED)], **launch)
        wanted = [n if isinstance(n, dict) else {"line": n} for n in lines]
        answer = self.asks("setBreakpoints", source={"path": TILL}, breakpoints=wanted)["breakpoints"]
        self.asks("setExceptionBreakpoints", filters=list(filters))
        self.asks("configurationDone")
        return answer

    def stops(self):
        """Why, whose, and the frames."""
        body = self.until("stopped")
        self.at = body["threadId"]
        self.frames = self.asks("stackTrace", threadId=self.at)["stackFrames"]
        return body["reason"], self.frames[0]["name"], self.frames[0]["line"]

    def scope(self, name="Locals", frame=0):
        scopes = {s["name"]: s for s in self.asks("scopes", frameId=self.frames[frame]["id"])["scopes"]}
        return self.opened(scopes[name]["variablesReference"])

    def opened(self, reference, **some):
        return {v["name"]: v for v in self.asks("variables", variablesReference=reference, **some)["variables"]}

    def test_it_stops_at_a_line_and_shows_what_is_there(self):
        [there, blank, none] = self.begins([15, 16, 99])
        self.assertEqual((there["verified"], there["line"]), (True, 15))
        # The next line that has code.
        self.assertEqual((blank["verified"], blank["line"]), (True, 17))
        self.assertFalse(none["verified"])
        self.assertEqual(self.stops(), ("breakpoint", "shop.Till.pay", 15))
        self.assertEqual(self.frames[0]["source"], {"name": "Till.java", "path": TILL})
        self.assertEqual([f["name"] for f in self.frames], ["shop.Till.pay", "shop.Till.main"])
        variables = self.scope()
        self.assertEqual({n: v["value"] for n, v in variables.items() if n != "this"},
                         {"who": '"main"', "amount": "0", "before": "0"})
        this = self.opened(variables["this"]["variablesReference"])
        self.assertEqual(this["balance"]["value"], "0")
        self.assertEqual((this["coins"]["value"], this["coins"]["indexedVariables"]), ("int[3]", 3))
        coins = self.opened(this["coins"]["variablesReference"], start=1, count=2)
        self.assertEqual([(n, v["value"]) for n, v in coins.items()], [("[1]", "2"), ("[2]", "5")])
        self.assertEqual(self.scope("Static fields")["opened"]["value"], "1")
        of = self.frames[0]["id"]
        for words, value in {"this.coins[2]": "5", "before": "0", "who": '"main"', "shop.Till.opened": "1",
                             "coins.length + before": "3", "who.toUpperCase()": '"MAIN"', "coins[1] > 1 && who != null": "true"}.items():
            self.assertEqual(self.asks("evaluate", expression=words, frameId=of, context="watch")["result"], value)
        self.assertIn("nothing", self.refused("evaluate", expression="nothing", frameId=of, context="hover"))

    def test_a_variable_gets_another_value(self):
        self.begins([15])
        self.stops()
        [local, statics, memory] = [s["variablesReference"] for s in self.asks("scopes", frameId=self.frames[0]["id"])["scopes"]]
        this = self.opened(local)["this"]["variablesReference"]
        coins = self.opened(this)["coins"]["variablesReference"]
        for of, name, value in [(local, "amount", "7"), (local, "before", "amount"), (local, "who", '"nobody"'), (statics, "opened", "-3"),
                                (coins, "[2]", "10")]:
            told = self.asks("setVariable", variablesReference=of, name=name, value=value)["value"]
            self.assertEqual(told, {"amount": "7"}.get(value, value))
            self.assertEqual(self.opened(of)[name]["value"], told)
        self.assertIn("cannot be", self.refused("setVariable", variablesReference=local, name="who", value="12"))
        self.assertIn("modify the field itself", self.refused("setVariable", variablesReference=memory, name="opened", value="1"))
        # The program goes on with them.
        self.asks("next", threadId=self.at)
        self.assertEqual(self.stops()[2], 17)
        self.assertEqual(self.opened(self.scope()["this"]["variablesReference"])["balance"]["value"], "14")

    def test_a_session_of_a_program_that_has_ended_opens_at_its_last_step(self):
        world = determino.World()
        world.java(str(DEBUGGED / "files"), "shop.Till")
        world.history = True
        world.run()
        with tempfile.TemporaryDirectory() as folder:
            file = str(pathlib.Path(folder) / "ended.determino")
            world.save(file)
            self.begins([14], session=file)
        self.asks("reverseContinue", threadId=self.until("stopped")["threadId"])
        self.assertEqual(self.stops(), ("breakpoint", "shop.Till.pay", 14))

    def test_a_session_is_saved_and_opened_by_another(self):
        self.begins([15], memory="x86")
        self.stops()
        self.asks("setBreakpoints", source={"path": TILL}, breakpoints=[{"line": 17}])
        self.asks("continue", threadId=self.at)
        self.assertEqual(self.stops()[2], 17)
        of = self.frames[0]["id"]
        with tempfile.TemporaryDirectory() as folder:
            file = str(pathlib.Path(folder) / "a session.determino")
            self.asks("evaluate", expression=f'save "{file}"', context="repl", frameId=of)
            self.assertIn("run ", self.asks("evaluate", expression="script", context="repl", frameId=of)["result"])
            self.asks("disconnect")
            self.setUp()
            self.begins([14], session=file)
        self.assertEqual(self.stops(), ("entry", "shop.Till.pay", 17))
        self.asks("reverseContinue", threadId=self.at)
        self.assertEqual(self.stops(), ("breakpoint", "shop.Till.pay", 14))

    def test_a_thread_that_is_held_stays_there_when_the_program_goes_on(self):
        self.begins([15], memory="x86")
        self.stops()
        with_it = self.at
        self.asks("evaluate", expression="hold", context="repl", frameId=self.frames[0]["id"])
        self.asks("continue", threadId=self.at)
        self.assertEqual(self.until("stopped")["reason"], "pause")
        frames = self.asks("stackTrace", threadId=with_it)["stackFrames"]
        self.assertEqual((frames[0]["name"], frames[0]["line"]), ("shop.Till.pay", 15))

    def test_steps(self):
        self.begins([32])
        self.assertEqual(self.stops(), ("breakpoint", "shop.Till.main", 32))
        self.asks("stepIn", threadId=self.at)
        self.assertEqual(self.stops(), ("step", "shop.Till.pay", 14))
        self.asks("next", threadId=self.at)
        self.assertEqual(self.stops(), ("step", "shop.Till.pay", 15))
        self.asks("stepOut", threadId=self.at)
        self.assertEqual(self.stops()[1], "shop.Till.main")
        # Its breakpoint counts within a step too.
        self.asks("next", threadId=self.at)
        self.asks("setBreakpoints", source={"path": TILL}, breakpoints=[{"line": 14}])
        self.stops()
        self.asks("continue", threadId=self.at)
        self.assertEqual(self.stops(), ("breakpoint", "shop.Till.pay", 14))
        self.asks("next", threadId=self.at, granularity="instruction")
        self.assertEqual(self.stops(), ("step", "shop.Till.pay", 14))

    def test_a_breakpoint_with_a_condition_a_count_or_words(self):
        self.begins([{"line": 14, "condition": "amount >= 2", "hitCondition": "2"},
                     {"line": 17, "logMessage": "{who} paid {amount}"}])
        self.assertEqual(self.stops(), ("breakpoint", "shop.Till.pay", 14))
        # Those with 0 and 1 came by before.
        self.assertEqual(self.scope()["amount"]["value"], "2")
        self.asks("setBreakpoints", source={"path": TILL}, breakpoints=[{"line": 17, "logMessage": "{who} paid {amount}"}])
        self.asks("continue", threadId=self.at)
        self.until("terminated")
        self.assertIn('"main" paid 1\n', self.output)
        self.assertIn('"other" paid 10\n', self.output)

    def test_words_that_name_nothing_are_said_and_the_program_goes_on(self):
        self.begins([{"line": 17, "logMessage": "{who} paid {nothing}"}])
        self.until("terminated")
        self.assertIn('"main" paid <', self.output)

    def test_it_stops_before_a_field_is_written(self):
        self.begins([14])
        self.stops()
        this = self.scope()["this"]["variablesReference"]
        self.opened(this)
        told = self.asks("dataBreakpointInfo", variablesReference=this, name="balance")
        self.assertRegex(told["dataId"], r"shop.Till@\d+.balance")
        self.assertIsNone(self.asks("dataBreakpointInfo", name="amount")["dataId"])
        self.asks("setBreakpoints", source={"path": TILL}, breakpoints=[])
        self.asks("setDataBreakpoints", breakpoints=[{"dataId": told["dataId"], "accessType": "write"}])
        self.asks("continue", threadId=self.at)
        self.assertEqual(self.stops(), ("data breakpoint", "shop.Till.pay", 15))
        self.asks("setDataBreakpoints", breakpoints=[])
        self.asks("setFunctionBreakpoints", breakpoints=[{"name": "shop.Till.refuses"}])
        self.asks("continue", threadId=self.at)
        self.assertEqual(self.stops()[:2], ("function breakpoint", "shop.Till.refuses"))

    def test_exceptions_and_the_end(self):
        self.begins(filters=["uncaught"])
        self.assertEqual(self.stops(), ("exception", "shop.Till.main", 40))
        told = self.asks("exceptionInfo", threadId=self.at)
        self.assertEqual((told["exceptionId"], told["description"], told["breakMode"]),
                         ("java.lang.IllegalStateException", "closed", "unhandled"))
        self.asks("setExceptionBreakpoints", filters=[])
        self.asks("continue", threadId=self.at)
        self.assertEqual(self.until("exited")["exitCode"], 1)
        self.until("terminated")
        self.assertIn("negative: -1\n113\n", self.output)
        self.asks("disconnect")
        self.runs.join(10)
        self.assertFalse(self.runs.is_alive())

    def test_caught_exceptions_if_they_are_asked_for(self):
        self.begins(filters=["caught"])
        while self.stops()[1] != "shop.Till.refuses":
            self.asks("continue", threadId=self.at)
        self.assertEqual(self.frames[0]["line"], 22)

    def test_a_thread_goes_on_alone_and_the_console_has_the_debuggers_commands(self):
        self.begins([36])
        self.stops()
        names = [t["name"] for t in self.asks("threads")["threads"]]
        self.assertIn("other", names)
        self.asks("next", threadId=self.at, singleThread=True)
        self.assertEqual(self.stops(), ("step", "shop.Till.main", 37))
        of = self.frames[0]["id"]
        said = self.asks("evaluate", expression="threads", frameId=of, context="repl")["result"]
        self.assertIn("other", said)
        # A command that changes the world has the editor look again.
        self.asks("evaluate", expression="line all", frameId=of, context="repl")
        self.assertEqual(self.stops(), ("step", "shop.Till.main", 38))
        self.assertIn("has advanced", self.refused("scopes", frameId=1000))

    def test_what_is_asked_without_a_frame_is_about_the_thread_that_stopped_or_was_chosen(self):
        self.begins([36])
        self.stops()
        self.asks("setFunctionBreakpoints", breakpoints=[{"name": "shop.Till.pay"}])
        self.asks("continue", threadId=self.at)
        while self.stops()[1] != "shop.Till.pay" or self.asks("evaluate", expression="who", context="repl")["result"] != '"other"':
            self.asks("continue", threadId=self.at)
        # No frame is named: the thread that stopped, which isn't the first one.
        self.assertIn("*0/0/1 other", self.asks("evaluate", expression="threads", context="repl")["result"])
        there = {t["name"]: t["id"] for t in self.asks("threads")["threads"]}
        self.asks("worldSelect", threadId=there["main"])
        self.assertIn("*0/0/0 main", self.asks("evaluate", expression="threads", context="repl")["result"])
        self.assertIn("*0/0/0 main", self.asks("worldCommand", words="threads")["result"])
        # A frame that is looked at chooses its thread.
        self.scope()
        self.assertEqual(self.asks("evaluate", expression="who", context="repl")["result"], '"other"')

    def test_the_table_of_threads_and_the_steps_by_what_they_are_of(self):
        self.asks("initialize", adapterID="determino")
        self.asks("launch", mainClass="Embrace", classPath=str(CLASSES), stopOnEntry=True)
        self.asks("configurationDone")
        self.until("stopped")
        [step] = self.asks("worldSteps")["steps"]
        self.assertEqual((step["step"], step["thread"], step["name"]), ("0/0/0", "0/0/0", "main"))
        self.asks("continue", threadId=1)
        ended = self.until("stopped")
        self.assertEqual(ended["text"], 'deadlock: 0/0/1 "left-first", 0/0/2 "right-first" are waiting for each other')
        found = self.asks("worldThreads")
        left, right = [t for t in found["threads"] if t["name"].endswith("-first")]
        self.assertEqual(ended["threadId"], left["id"])
        self.assertEqual((left["state"], left["owner"], left["ownerName"], left["canGo"], left["stores"], left["held"]),
                         ("BLOCKED", right["who"], "right-first", False, 0, False))
        self.assertRegex(left["on"], r"java.lang.Object@\d+")
        self.assertRegex(left["at"], r"Embrace.lambda\$main\$1:\d+")
        self.assertRegex(left["next"], r"lock java.lang.Object@\d+")
        self.assertGreater(found["steps"], 1000)
        # The thread that left `main` waits for the two to end: as a thread dump of a JVM lists it.
        last = found["threads"][0]
        self.assertEqual((last["who"], last["name"], last["state"], last["on"], last["at"], last["canGo"]),
                         ("0/0/0", "DestroyJavaVM", "RUNNABLE", None, "the JVM's end", False))
        self.assertEqual(self.asks("threads")["threads"][0]["name"], "DestroyJavaVM")
        self.assertEqual(self.asks("worldThreads", before=True)["threads"][0]["name"], "main")
        self.assertEqual(self.asks("worldSteps")["steps"], [])
        self.asks("worldCommand", words="keep here")
        self.assertEqual(self.asks("worldPlaces")["places"], [{"name": "here", "steps": found["steps"]}])

    def test_what_the_last_move_changed_and_who_stored_it(self):
        self.begins([36])
        self.stops()
        self.assertEqual(self.asks("worldChanges")["rows"], [{"text": "no command has changed anything yet", "kind": "more"}])
        self.assertIsNone(self.asks("worldLook", components=["heap"], before=True)["texts"])
        self.assertIsNone(self.asks("worldThreads", before=True)["threads"])
        self.assertIsNone(self.asks("worldState", path="outside", before=True)["value"])
        self.asks("next", threadId=self.at)
        self.assertEqual(self.stops()[2], 37)
        timeline = self.asks("worldReport", name="timeline")
        self.assertEqual(timeline["steps"], self.asks("worldThreads")["steps"])
        self.assertEqual(self.asks("worldReport", name="findings", options={"kinds": ["data-race"]})["findings"], [])
        found = self.asks("worldChanges")
        self.assertEqual((found["back"], found["steps"] > 10), (False, True))
        kinds = [r["kind"] for r in found["rows"]]
        self.assertEqual((kinds[:2], kinds[-2:]), (["head", "memory"], ["head", "thread"]))
        balance = found["rows"][1]
        self.assertRegex(balance["text"], r'^  shop\.Till@\d+\.balance = 103 \(was 3\)  by 0/0/0 "main" at shop\.Till\.pay:15, step \d+$')
        where = {k: balance[k] for k in ("machine", "process", "address")}
        origin = self.asks("worldOrigin", **where)
        self.assertEqual((origin["thread"], origin["observed"]), ("0/0/0", True))
        self.assertRegex(origin["shown"], rf'^stored by 0/0/0 "main" at shop\.Till\.pay:15, step {origin["step"]}$')
        self.assertEqual(self.asks("worldOrigin", made=True, **where)["shown"], "allocated before tracing began")
        # The world before the move can be looked at as the world itself.
        before = self.asks("worldLook", components=["heap"], before=True)["texts"][0]
        self.assertEqual(before, self.asks("worldLook", components=["heap"])["texts"][0])
        memory = [self.asks("worldLook", components=["memory"], before=is_before)["texts"][0] for is_before in (True, False)]
        self.assertEqual([re.findall(r"shop\.Till@\d+\.balance = (\d+)", text) for text in memory], [["3"], ["103"]])
        self.assertLess(self.asks("worldState", path="outside", before=True)["value"][0], self.asks("worldThreads")["steps"])
        self.assertEqual(len(self.asks("worldThreads", before=True)["threads"]), 2)
        # Against a moment that was kept, and without observing.
        self.asks("worldCommand", words="keep here")
        self.assertEqual(self.asks("worldChanges", name="here")["rows"], [{"text": "nothing changed", "kind": "more"}])
        self.assertIn("no snapshot named her; near matches: here", self.refused("worldChanges", name="her"))
        self.asks("worldCommand", words="observe off")
        self.assertEqual(self.asks("worldOrigin", **where), {"shown": "not recorded: `trace on` records from now on", "observed": False})

    def test_the_faults_that_can_be_done_are_listed_and_one_is_done_by_a_command(self):
        self.begins([36])
        self.stops()
        faults = self.asks("worldFaults")["faults"]
        # A machine with Windows has no signal.
        found = [(f["part"], f["step"]) for f in faults if not f["step"].startswith("signal ")]
        self.assertEqual(found, [("process", "kill 0/0"), ("machine", "power 0")])
        self.assertEqual([f["number"] for f in faults], list(range(1, len(faults) + 1)))
        self.assertEqual(faults[-1]["about"], "power failure")
        # The list alone moves nothing.
        self.assertEqual(self.asks("worldCommand", words="faults")["changed"], False)
        done = self.asks("worldCommand", words="faults power 0")
        self.assertEqual((done["result"], done["changed"]), ("did: power 0 power failure", True))
        self.until("stopped")
        self.assertIn("cannot inject fault now", self.asks("worldCommand", words="faults lose 1")["result"])
        self.until("stopped")
        # The fault that was refused left already at the start of the session.
        self.asks("worldCommand", words="back")
        self.assertEqual(self.stops()[1:], ("shop.Till.main", 36))

    def test_a_step_that_is_refused_leaves_nothing_to_go_back_over(self):
        self.asks("initialize", adapterID="determino")
        self.until("initialized")
        self.asks("launch", mainClass="Embrace", classPath=str(DEBUGGED / "files"), stopOnEntry=True)
        self.asks("configurationDone")
        at = self.until("stopped")["threadId"]
        before = self.asks("worldThreads")["steps"]
        self.asks("continue", threadId=at)
        # Two threads wait for one another: neither has a step to do.
        waits = self.until("stopped")["threadId"]
        for _ in range(2):
            refused = self.refused("next", threadId=waits, granularity="instruction")
            self.assertRegex(refused, r"\bthread 0/0/\d+ .{1,2}\w+.{1,2} cannot continue: next step is lock")
        # One move back is before the run, not before the steps that never were.
        self.asks("worldCommand", words="back")
        self.until("stopped")
        self.assertEqual(self.asks("worldThreads")["steps"], before)

    def test_a_step_into_code_without_source_goes_on_to_the_programs_own(self):
        self.begins([17])
        self.assertEqual(self.stops(), ("breakpoint", "shop.Till.pay", 17))
        self.asks("stepIn", threadId=self.at)
        self.assertEqual(self.stops(), ("step", "shop.Till.pay", 18))
        self.asks("stepBack", threadId=self.at)
        self.stops()
        # With the JDK's sources it would stop there: by instructions it does.
        for _ in range(12):
            self.asks("stepIn", threadId=self.at, granularity="instruction")
            found = self.stops()
        self.assertTrue(found[1].startswith("java.util."), found)

    def test_the_programs_own_memory_and_the_objects_of_a_class(self):
        self.begins([36])
        self.stops()
        static, objects = self.asks("worldMemory")["parts"]
        self.assertEqual((static["heading"], static["text"]), ("STATIC FIELDS  of the program's classes", "shop.Till.opened = 1"))
        self.assertEqual(objects["heading"], "OBJECTS  that the locals of main and the static fields lead to")
        self.assertRegex(objects["text"], r"\nshop\.Till@\d+\.names = java\.util\.ArrayList@\d+\nshop\.Till@\d+\.balance = 3\n")
        self.assertRegex(objects["text"], r"\nint\[\]@\d+ = \[1, 2, 5\]")
        # The thread that `other` names has only the JVM's bookkeeping in its fields.
        self.assertNotIn("java.lang.Thread@", objects["text"].replace("= java.lang.Thread@", ""))
        self.assertLess(objects["text"].count("\n"), 40)
        self.assertEqual(self.asks("worldMemory", before=True)["parts"], None)
        self.asks("next", threadId=self.at)
        self.stops()
        self.assertIn(".balance = 103\n", self.asks("worldMemory")["parts"][1]["text"])
        self.assertIn(".balance = 3\n", self.asks("worldMemory", before=True)["parts"][1]["text"])
        found = self.asks("worldObjects", className="shop.Till")
        self.assertEqual((len(found["objects"]), found["more"]), (1, False))
        till = found["objects"][0]
        self.assertEqual(till["shown"], f"shop.Till@{till['address']}")
        self.assertRegex(till["made"], r'^0/0/0 "main" at shop\.Till\.main:30, step \d+$')
        lines = self.asks("worldObject", address=till["address"])["lines"]
        self.assertRegex("\n".join(lines), r"^<shop\.Till@\d+>\n +names = <java\.util\.ArrayList@\d+>\n +balance = 103\n +coins = <int\[\]@\d+>$")
        self.assertEqual(self.asks("worldObjects", className="shop.Nobody")["objects"], [])
        self.assertEqual(len(self.asks("worldObjects", className="int[]")["objects"]) > 3, True)

    def test_the_points_of_the_debuggers_commands_have_their_lines(self):
        self.begins([36])
        self.stops()
        for words in ("break Till.pay", "break shop.Till:17", "watch shop.Till.opened"):
            self.asks("worldCommand", words=words)
        self.assertEqual(self.asks("worldBreakpoints")["breakpoints"], [
            {"number": 0, "text": "Till.pay", "path": TILL, "line": 14}, {"number": 1, "text": "shop.Till:17", "path": TILL, "line": 17},
            {"number": 2, "text": "store shop.Till.opened"}, {"number": 3, "text": "swap shop.Till.opened"}])

    def test_a_program_that_goes_on_says_how_far_it_is(self):
        self.asks("initialize", adapterID="determino")
        self.until("initialized")
        self.asks("launch", mainClass="Waits", classPath=str(DEBUGGED / "files"), args="spins")
        self.asks("configurationDone")
        first, second = self.until("worldProgress")["steps"], self.until("worldProgress")["steps"]
        self.assertGreater(second, first)
        self.asks("pause", threadId=self.asks("threads")["threads"][0]["id"])
        self.assertEqual(self.until("stopped")["reason"], "pause")

    def test_changes_leave_out_the_jdks_own_unless_all_are_asked_for(self):
        self.begins([36])
        self.stops()
        self.asks("next", threadId=self.at)
        self.stops()
        rows = self.asks("worldChanges")["rows"]
        self.assertEqual([r["kind"] for r in rows], ["head", "memory", "more", "head", "thread"])
        self.assertIn("and 3 in the JDK's own classes", rows[2]["text"])
        every = self.asks("worldChanges", all=True)["rows"]
        self.assertEqual([r["kind"] for r in every], ["head", "memory", "memory", "memory", "memory", "head", "thread"])

    def test_every_request_is_on_the_page_of_the_protocol(self):
        page = (ROOT / "docs" / "reference" / "debug-protocol.md").read_text(encoding="utf-8")
        handlers = [name for name in vars(Adapter) if name.startswith("on_")]
        requests = [re.sub("_([a-z])", lambda m: m[1].upper(), name[3:]) for name in handlers]
        self.assertGreater(len([r for r in requests if r.startswith("world")]), 10)
        self.assertEqual([r for r in requests if f"`{r}`" not in page], [])
        # And the page names no request of the debugger's own that there isn't.
        self.assertEqual([r for r in set(re.findall(r"`(world[A-Z]\w*)`", page)) if r not in [*requests, "worldProgress", "worldFile"]], [])

    def test_a_source_file_of_the_program_is_given_as_text(self):
        self.begins([36])
        self.stops()
        self.assertIn("class Till", self.asks("source", source={"path": TILL})["content"])
        self.assertIn("no source code available", self.refused("source", source={"path": __file__}))

    def test_variables_that_the_last_move_changed_are_marked_and_a_tag_is_shown(self):
        self.begins([15])
        self.stops()
        self.assertEqual([v.get("changed") for v in self.scope().values()], [None] * 4)
        self.asks("next", threadId=self.at)
        self.stops()
        self.assertEqual({name for name, v in self.scope("Memory, as each thread has it").items() if v["changed"]}, set())
        self.asks("continue", threadId=self.at)
        self.stops()
        self.assertEqual({name: v.get("changed") for name, v in self.scope().items()},
                         {"this": None, "who": None, "amount": True, "before": None})
        self.asks("next", threadId=self.at)
        self.stops()
        self.assertEqual({name for name, v in self.scope("Memory, as each thread has it").items() if v["changed"]}, {"balance"})
        self.assertEqual([name for name, v in self.scope("Static fields").items() if v.get("changed")], [])
        said = self.asks("evaluate", expression="tag this first", context="repl", frameId=self.frames[0]["id"])["result"]
        self.assertRegex(said, r"^<shop\.Till@\d+ \(first\)>$")
        self.assertRegex(self.scope()["this"]["value"], r"^shop\.Till@\d+ \(first\)$")
        # `who` alone is the local of that name, and with words after it the command.
        self.assertEqual(self.asks("evaluate", expression="who", context="repl", frameId=self.frames[0]["id"])["result"], '"main"')
        said = self.asks("evaluate", expression="who this.balance", context="repl", frameId=self.frames[0]["id"])["result"]
        self.assertRegex(said, r'^this\.balance = 1: stored by 0/0/0 "main" at shop\.Till\.pay:15, step \d+$')

    def test_a_launch_can_leave_observing_off(self):
        self.begins([36], observe=False)
        self.stops()
        self.assertEqual(self.asks("worldCommand", words="observe")["result"], "tracing is off")

    def test_a_write_by_compare_and_set_stops_at_a_data_breakpoint_and_a_wrong_field_is_refused(self):
        self.begins()
        self.assertIn("shop.Till has no field opned; near matches: opened",
                      self.refused("setDataBreakpoints", breakpoints=[{"dataId": "shop.Till.opned", "accessType": "write"}]))
        [one] = self.asks("setDataBreakpoints", breakpoints=[{"dataId": "shop.Till.opened", "accessType": "write"}])["breakpoints"]
        self.assertTrue(one["verified"])

    def test_the_debuggers_own_points_stop_a_continue_and_back_goes_before_the_last_step(self):
        self.begins(stopOnEntry=True)
        self.stops()
        of = self.frames[0]["id"]
        self.asks("evaluate", expression="break shop.Till.pay", frameId=of, context="repl")
        self.asks("continue", threadId=self.at)
        stopped = self.until("stopped")
        self.assertEqual((stopped["reason"], stopped["text"]), ("breakpoint", "shop.Till.pay"))
        self.asks("next", threadId=self.at)
        self.assertEqual(self.stops(), ("step", "shop.Till.pay", 15))
        self.asks("evaluate", expression="back", frameId=self.frames[0]["id"], context="repl")
        self.assertEqual(self.stops(), ("step", "shop.Till.pay", 14))
        self.asks("evaluate", expression="back", frameId=self.frames[0]["id"], context="repl")
        self.assertEqual(self.stops(), ("step", "shop.Till.main", 29))

    def test_who_waits_for_ever_is_shown(self):
        self.asks("initialize", adapterID="determino")
        self.asks("launch", mainClass="Waits", classPath=str(DEBUGGED / "files"), sourcePaths=[str(DEBUGGED)])
        self.asks("configurationDone")
        self.assertEqual(self.until("stopped")["description"], "No more steps possible")
        there = {t["name"]: t["id"] for t in self.asks("threads")["threads"]}
        for name in ("main", "one"):
            [first, *_] = self.asks("stackTrace", threadId=there[name])["stackFrames"]
            self.assertEqual((first["name"], first["line"]), ("Waits.takes", 10))

    def test_a_program_that_goes_on_for_ever_can_be_paused(self):
        self.asks("initialize", adapterID="determino")
        self.asks("launch", mainClass="Waits", args="spins", classPath=str(DEBUGGED / "files"), sourcePaths=[str(DEBUGGED)])
        self.asks("configurationDone")
        self.asks("pause", threadId=1)
        self.assertEqual(self.stops(), ("pause", "Waits.main", 17))
        # And a breakpoint can come while it goes on.
        self.asks("continue", threadId=self.at)
        self.asks("setBreakpoints", source={"path": str(DEBUGGED / "Waits.java")}, breakpoints=[{"line": 17}])
        self.assertEqual(self.stops(), ("breakpoint", "Waits.main", 17))

    def test_it_goes_back_from_the_end(self):
        self.begins(stopAtEnd=True)
        self.assertEqual(self.until("stopped")["description"], "The program has ended")
        [main] = self.asks("threads")["threads"]
        self.asks("setBreakpoints", source={"path": TILL}, breakpoints=[{"line": 15, "condition": "amount < 50 && who.length() > 0"}])
        self.asks("reverseContinue", threadId=main["id"])
        self.assertEqual(self.stops(), ("breakpoint", "shop.Till.pay", 15))
        last = self.scope()["who"]["value"], self.scope()["amount"]["value"]
        self.assertIn(last, [('"other"', "10"), ('"main"', "2")])
        self.asks("stepBack", threadId=self.at)
        self.assertEqual(self.stops(), ("step", "shop.Till.pay", 14))
        self.asks("setBreakpoints", source={"path": TILL}, breakpoints=[])
        self.asks("reverseContinue", threadId=self.at)
        self.assertEqual(self.until("stopped")["description"], "At the beginning")
        # On again from there, to the same end.
        self.asks("continue", threadId=main["id"])
        self.assertEqual(self.until("stopped")["description"], "The program has ended")
        self.assertIn("negative: -1\n113\n", self.output)

    def test_a_field_opens_to_what_each_thread_has(self):
        self.begins([17], memory="x86")
        self.stops()
        fields = self.scope("Memory, as each thread has it")
        # The store of `balance` can still be on its way; then it comes first.
        self.assertEqual(set(fields), {"names", "balance", "coins", "opened"})
        threads = self.opened(fields["balance"]["variablesReference"])
        self.assertRegex(threads["main"]["value"], r"^0(; on its way: 0)?$")

    def test_the_view_of_the_world_shows_and_does_what_can_happen(self):
        self.asks("initialize", adapterID="determino")
        self.asks("launch", mainClass="Buffers", classPath=str(GUESTS / "classes"), sourcePaths=[str(GUESTS)], memory="x86",
                  stopOnEntry=True)
        self.asks("configurationDone")
        self.stops()
        for who, words in (None, "begin Thread-0"), (None, "hold Thread-0"), (None, "begin Thread-1"), ("Thread-1", "until load Buffers.x"), \
                (None, "free Thread-0"), ("Thread-0", "until load Buffers.y"):
            of = {t["name"]: t["step"] for t in self.asks("worldPicture")["threads"]}
            self.asks("worldCommand", words=words, thread=of.get(who))
        # Both threads have stored theirs and stand before the load of the other's.
        seen = self.asks("worldPicture", pinned=["Buffers.x", "Buffers.none"])
        threads = {t["name"]: t for t in seen["threads"]}
        places = {p["name"]: p for p in seen["places"]}
        self.assertEqual([p["name"] for p in seen["places"]][:3], ["Buffers.x", "Buffers.none", "Buffers.y"])
        self.assertIsNone(places["Buffers.none"]["memory"])
        x, one = places["Buffers.x"], threads["Thread-0"]["step"]
        self.assertEqual((x["memory"], x["differs"]), ("0", True))
        self.assertEqual({t["thread"]: (t["loads"], t["stores"]) for t in x["threads"]}[one], (["1"], ["1"]))
        [drain] = [s for s in seen["steps"] if s["about"].endswith("Buffers.x = 1")]
        self.assertEqual((drain["part"], drain["step"]), ("memory", f"drain {one}"))
        self.asks("worldCommand", words=f"do {drain['step']}")
        now = {p["name"]: p for p in self.asks("worldPicture")["places"]}
        self.assertEqual((now["Buffers.x"]["memory"], now["Buffers.x"]["differs"]), ("1", False))
        self.asks("worldCommand", words="back")
        self.asks("worldCommand", words=f"hold {one}")
        again = self.asks("worldPicture")
        self.assertEqual({t["name"]: t["state"] for t in again["threads"]}["Thread-0"], "held")
        self.assertEqual({p["name"]: p for p in again["places"]}["Buffers.x"]["memory"], "0")
        self.assertIn("unknown command", self.refused("worldCommand", words="nothing"))

    def test_the_view_shows_where_a_thread_stands_in_the_programs_own_code(self):
        self.asks("initialize", adapterID="determino")
        self.asks("launch", mainClass="shop.Kitchen", classPath=str(DEBUGGED / "files"), sourcePaths=[str(DEBUGGED)], memory="arm",
                  stopOnEntry=True)
        self.asks("setFunctionBreakpoints", breakpoints=[{"name": "shop.Kitchen.cook"}])
        self.asks("configurationDone")
        self.stops()
        self.asks("continue", threadId=self.at)
        self.assertEqual(self.stops(), ("function breakpoint", "shop.Kitchen.cook", 14))
        seen = self.asks("worldPicture")
        at = {t["name"]: (pathlib.Path(t["path"] or "").name, t["line"]) for t in seen["threads"]}
        self.assertEqual((at["main"], at["cook"]), (("Kitchen.java", 25), ("Kitchen.java", 14)))
        self.assertEqual({re.sub("@.*[.]", " ", p["name"]) for p in seen["places"]}, {"shop.Kitchen plates", "shop.Kitchen bell"})

    def test_as_a_program(self):
        body = json.dumps({"seq": 1, "type": "request", "command": "initialize"}).encode()
        end = json.dumps({"seq": 2, "type": "request", "command": "disconnect"}).encode()
        said = b"".join(b"Content-Length: %d\r\n\r\n%s" % (len(b), b) for b in (body, end))
        # The input stays open, as an editor leaves it.
        with subprocess.Popen([sys.executable, "-m", "determino.dap"], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                              env=environment()) as adapter:
            adapter.stdin.write(said)
            adapter.stdin.flush()
            told = list(Wire(adapter.stdout, io.BytesIO()))
            self.assertEqual(adapter.wait(), 0)
        self.assertEqual([m.get("command") or m["event"] for m in told], ["initialize", "initialized", "disconnect"])
        self.assertTrue(told[0]["body"]["supportsDataBreakpoints"])


if __name__ == "__main__":
    unittest.main()
