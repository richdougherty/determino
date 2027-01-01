"""What an editor says to determino by the Debug Adapter Protocol, and what it is told."""
import io
import json
import pathlib
import queue
import re
import socket
import subprocess
import sys
import tempfile
import threading
import unittest

from support import GUESTS, ROOT, environment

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

    def test_a_request_that_comes_too_early_is_refused_and_the_next_one_is_answered(self):
        self.asks("initialize", adapterID="determino")
        for command in ("continue", "stepBack", "evaluate", "threads", "stackTrace", "pause"):
            self.assertIn("not started yet", self.refused(command, threadId=1, expression="1"))
        self.assertIn("unknown request: fly", self.refused("fly"))
        self.wire.send("request", arguments={})
        self.seq += 1
        answer = next(m for m in self.messages if m["type"] == "response")
        self.assertEqual((answer["success"], answer["request_seq"]), (False, self.seq))
        self.assertEqual(self.begins([14])[0]["line"], 14)
        self.stops()
        self.assertIn("'frameId' is missing", self.refused("scopes"))

    def test_a_number_from_before_a_step_finds_nothing_after_it(self):
        self.begins([14])
        self.stops()
        before, this = self.frames[0]["id"], self.scope()["this"]["variablesReference"]
        self.asks("next", threadId=self.at)
        self.stops()
        self.scope()
        self.assertIn("has advanced", self.refused("scopes", frameId=before))
        self.assertIn("has advanced", self.refused("setVariable", variablesReference=this, name="balance", value="7"))

    def test_while_the_program_runs_nothing_else_moves_it(self):
        self.asks("initialize", adapterID="determino")
        self.asks("launch", mainClass="SpinsOn", classPath=str(GUESTS / "classes"), stopOnEntry=True)
        self.asks("configurationDone")
        self.stops()
        self.asks("continue", threadId=self.at)
        for command in ("next", "stepBack", "continue", "stackTrace"):
            self.assertIn("is running", self.refused(command, threadId=self.at))
        for words in ("undo", "next", "reverse-next"):
            self.assertIn("is running", self.refused("evaluate", expression=words, context="repl"))
        self.assertIn("main", self.asks("evaluate", expression="threads", context="repl")["result"])
        self.asks("pause", threadId=self.at)
        self.assertEqual(self.until("stopped")["reason"], "pause")
        self.asks("evaluate", expression="undo", context="repl")

    def test_what_is_asked_without_a_frame_is_about_the_thread_that_stopped(self):
        self.begins([36])
        self.stops()
        self.asks("setFunctionBreakpoints", breakpoints=[{"name": "shop.Till.pay"}])
        self.asks("continue", threadId=self.at)
        while self.stops()[1] != "shop.Till.pay" or self.asks("evaluate", expression="who", context="repl")["result"] != '"other"':
            self.asks("continue", threadId=self.at)
        # No frame is named: the thread that stopped, which isn't the first one.
        self.assertIn("*0/0/1 other", self.asks("evaluate", expression="threads", context="repl")["result"])
        # A frame that is looked at chooses its thread.
        self.scope()
        self.assertEqual(self.asks("evaluate", expression="who", context="repl")["result"], '"other"')

    def test_a_step_that_is_refused_leaves_nothing_to_go_back_over(self):
        self.asks("initialize", adapterID="determino")
        self.until("initialized")
        self.asks("launch", mainClass="Embrace", classPath=str(DEBUGGED / "files"), stopOnEntry=True)
        self.asks("configurationDone")
        before = self.stops()
        at = self.at
        self.asks("continue", threadId=at)
        # Two threads wait for one another: neither has a step to do.
        waits = self.until("stopped")["threadId"]
        for _ in range(2):
            refused = self.refused("next", threadId=waits, granularity="instruction")
            self.assertRegex(refused, r"\bthread 0/0/\d+ .{1,2}\w+.{1,2} cannot continue: next step is lock")
        # One move back is before the run, not before the steps that never were.
        self.asks("evaluate", expression="back", context="repl")
        self.assertEqual(self.stops()[1:], before[1:])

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

    def test_every_request_is_on_the_page_of_the_protocol(self):
        page = (ROOT / "docs" / "reference" / "debug-protocol.md").read_text(encoding="utf-8")
        handlers = [name for name in vars(Adapter) if name.startswith("on_")]
        requests = [re.sub("_([a-z])", lambda m: m[1].upper(), name[3:]) for name in handlers]
        self.assertGreater(len(requests), 20)
        self.assertEqual([r for r in requests if f"`{r}`" not in page], [])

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
        self.assertEqual(self.asks("evaluate", expression="observe", context="repl")["result"], "tracing is off")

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

    def test_clients_come_one_after_the_other_to_a_program_that_is_kept(self):
        given = ["-cp", str(DEBUGGED / "files"), "--source", str(DEBUGGED), "shop.Till"]
        with subprocess.Popen([sys.executable, "-m", "determino", "--serve", "0", *given], stdout=subprocess.PIPE, text=True,
                              env=environment()) as served:
            self.addCleanup(served.kill)
            port = int(re.fullmatch(r"Listening at (\d+)\n", served.stdout.readline())[1])
            for line, ends in ((29, False), (30, True)):
                with socket.create_connection(("127.0.0.1", port)) as s, s.makefile("rb") as reader, s.makefile("wb") as writer:
                    self.wire, self.seq, self.events = Wire(reader, writer), 0, []
                    self.messages = iter(self.wire)
                    self.asks("initialize", adapterID="determino")
                    self.asks("attach")
                    self.asks("configurationDone")
                    self.assertEqual(self.stops()[1:], ("shop.Till.main", line))
                    self.asks("next", threadId=self.at)
                    self.assertEqual(self.stops()[2], line + 1)
                    self.asks("disconnect", terminateDebuggee=ends)
            self.assertEqual(served.wait(30), 0)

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


class Malformed(unittest.TestCase):
    def test_a_malformed_message_ends_the_session_with_the_reason(self):
        for sent, why in [
            (b"Content-Length: x\r\n\r\n{}", "malformed message: b'Content-Length: x'"),
            (b"Content-Length: -1\r\n\r\n{}", "malformed message"),
            (b"Content-Length: 3\r\n\r\n{a}", "malformed message: Expecting"),
            (b"Content-Length: 2\r\n\r\n[]", "malformed message: not an object"),
            (b"\xff\xfe: 1\r\n\r\n", None),
            (b"Content-Length: 30\r\n\r\n{", None),
        ]:
            out = io.BytesIO()
            Adapter(Wire(io.BytesIO(sent), out)).run()
            self.assertIn(why, out.getvalue().decode()) if why else self.assertEqual(out.getvalue(), b"")


if __name__ == "__main__":
    unittest.main()
