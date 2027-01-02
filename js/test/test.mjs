// Runs under Node: `node --test js/test/test.mjs`, after js/build.sh. DETERMINO_JDK or JAVA_HOME is a JDK with its javac, and
// DETERMINO_ECJ the Eclipse compiler's jar, for the expressions.
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import { classFile, initSync, Jdk, useExpressionCompiler, version, World } from "../determino.js";

const here = path.dirname(new URL(import.meta.url).pathname);
const home = process.env.DETERMINO_JDK ?? process.env.JAVA_HOME;
initSync({ module: fs.readFileSync(path.join(here, "../pkg/determino_js_bg.wasm")) });

const out = fs.mkdtempSync(path.join(os.tmpdir(), "determino-js-"));
const sources = fs.readdirSync(here).filter((f) => f.endsWith(".java")).map((f) => path.join(here, f));
sources.push(...["Forgotten", "Kitchen", "Letters", "Talks", "Tills", "Shares", "Announces", "Stale", "Fenced", "Races", "ThroughLocks", "CursorAsks", "LeftOpen", "LockOrder", "EarlyNotify", "SaysSaved", "Lending", "FarOffsets", "Huge", "Vast", "Turns", "Plugins", "OffHeap", "Nans", "FloatingPoint", "SleepsOnce", "SpinsOn"].map((name) => path.join(here, `../../tests/guests/${name}.java`)));
execFileSync(path.join(process.env.JAVA_HOME ?? home, "bin/javac"), ["--release", "17", "-g", "-d", out, ...sources]);
execFileSync(path.join(process.env.JAVA_HOME ?? home, "bin/javac"), ["--release", "21", "-g", "-d", out, ...["Virtuals", "Calculates"].map((name) => path.join(here, `../../tests/guests/${name}.java`))]);
const classes = Object.fromEntries(fs.readdirSync(out).map((f) => [f, new Uint8Array(fs.readFileSync(path.join(out, f)))]));
fs.rmSync(out, { recursive: true });

function jdkFiles(under = "", all = {}) {
  for (const f of fs.readdirSync(path.join(home, under), { withFileTypes: true })) {
    const at = under + f.name;
    if (f.isDirectory() && /^(conf|lib)$|^(conf|lib\/security)\b/.test(at)) jdkFiles(at + "/", all);
    else if (/^release$|^conf\/|^lib\/(modules|tzdb\.dat|security\/.*)$/.test(at)) all[at] = new Uint8Array(fs.readFileSync(path.join(home, at)));
  }
  return all;
}
const jdk = new Jdk("/jdk", jdkFiles());

const start = (main, options = {}) => {
  const world = new World();
  return { world, machine: world.java(jdk, { main, files: classes, ...options }) };
};

test("what a class file says", () => {
  const till = classFile(classes["Till.class"]);
  assert.equal(till.name, "Till");
  assert.equal(till.source, "Till.java");
  assert.ok(till.hasMain && till.lines.includes(5));
  assert.deepEqual(till.fields, ["balance"]);
  assert.match(version(), /^\d+\.\d+/);
  assert.throws(() => classFile(new Uint8Array(3)));
});

test("a script makes the till pay twice", () => {
  const { world, machine } = start("Till");
  const [ann, bob] = machine.beginAll(["Ann", "Bob"]);
  ann.until("Till.pay:6");
  bob.until("Till.pay:6");
  assert.equal(ann.calls[0].locals.amount, 80);
  assert.equal(machine.staticField("Till.balance"), 100);
  const ended = world.run();
  assert.equal(ended.reason, "idle");
  assert.equal(machine.console, "left: -60\n");
  assert.equal(machine.status, 0);
});

test("arrays of more than 4 GB, though this memory has no more itself", () => {
  const { world, machine } = start("Huge", { options: ["-Xmx31g"] });
  world.run();
  assert.equal(machine.console, fs.readFileSync(path.join(here, "../../tests/guests/Huge.expected"), "utf8"));
});

test("places in a file that take more than 32 bits", () => {
  const { world, machine } = start("FarOffsets");
  world.run();
  assert.equal(machine.console, fs.readFileSync(path.join(here, "../../tests/guests/FarOffsets.expected"), "utf8"));
  const writes = start("FarOffsets", { arguments: ["writes"] });
  assert.throws(() => writes.world.run(), /a file of more than 1 GiB in a 32-bit build/);
});

test("of an array, only what is asked for is read", () => {
  const { world, machine } = start("Vast", { options: ["-Xmx31g"] });
  world.run();
  const numbers = machine.staticField("Vast.numbers"), objects = machine.staticField("Vast.objects"), last = machine.staticField("Vast.LAST");
  assert.deepEqual([numbers.className, numbers.length, last.length], ["long[]", 2_000_000_000, 0]);
  assert.deepEqual([numbers.get(1_999_999_999), numbers.slice(1_999_999_998)], [42, [0, 42]]);
  assert.equal(objects.get(1_999_999_999).address, last.address);
  assert.equal(world.native.referencesTo(0, 0, last.address, 10).length, 2);
});

test("a program asks the terminal, whose screen can be read", () => {
  const { world, machine } = start("CursorAsks");
  assert.deepEqual([machine.terminal, machine.screen, machine.cursor], [null, null, null]);
  machine.setTerminal(20, 6);
  world.run();
  assert.deepEqual(machine.screen, ["", "  [2;3R", "", "", "", ""]);
  assert.deepEqual(machine.cursor, [2, 0]);
  const { columns, rows, modes } = machine.terminal;
  assert.deepEqual([columns, rows, modes.includes("icanon")], [20, 6, true]);
});

test("each thread that reaches a point is held there while the others go on", () => {
  const { world, machine } = start("Till");
  const ended = world.run({ holdAt: "Till.pay:6" });
  assert.deepEqual([ended.reason, ended.thread, ended.held.map((t) => t.name)], ["idle", null, ["Ann", "Bob"]]);
  world.run();
  assert.equal(machine.console, "left: -60\n");
});

test("both threads miss the other's store on x86, and not in plain memory", () => {
  const saw = (memory) => {
    const { world, machine } = start("Flags", { memory });
    const [a, b] = machine.beginAll(["a", "b"]);
    a.until("store Flags.x").step();
    b.until("store Flags.y").step();
    if (memory === "x86") {
      assert.equal(a.pendingStores, 1);
      const x = machine.views("Flags.x");
      assert.equal(x.inMemory, 0);
      assert.deepEqual(x.threads.find((t) => t.thread === a).pendingStores, [1]);
      const pending = machine.pendingViews().filter((v) => v.name.startsWith("Flags."));
      assert.deepEqual(machine.pendingViews({ includeJdk: false }).map((v) => v.name), pending.map((v) => v.name));
      assert.ok(machine.pendingViews({ limit: 1 }).length <= 1);
      assert.deepEqual(pending.map((v) => v.name).sort(), ["Flags.x", "Flags.y"]);
      assert.equal(pending.find((v) => v.name === "Flags.x").address, x.address);
      assert.deepEqual([...machine.readMemory(x.address, 4)], [0, 0, 0, 0]);
      assert.deepEqual([machine.architecture, machine.memoryModel], ["amd64", "x86"]);
    }
    a.until("load Flags.y").step();
    b.until("load Flags.x").step();
    world.run();
    return machine.console;
  };
  assert.equal(saw("x86"), "0 0\n");
  assert.equal(saw("plain"), "1 1\n");
});

test("who refers to an object, and what is at an address", () => {
  const { world, machine } = start("Flags");
  machine.beginAll(["a", "b"]);
  const at = world.native.objects(0, 0, "java.lang.ThreadGroup", 10).at(-1);
  const places = machine.referencesTo({ address: at }).map((x) => machine.viewsAt(x));
  assert.ok(places.some((v) => v.name.startsWith("java.lang.Thread$FieldHolder@")));
  assert.ok(places.every((v) => v.inMemory.address === at));
  assert.equal(machine.viewsAt(1), null);
  assert.equal(machine.referencesTo({ address: at }, 1).length, 1);
});

test("an expression is evaluated without anything happening", () => {
  const { world, machine } = start("Till");
  const [ann] = machine.beginAll(["Ann", "Bob"]);
  ann.until("Till.pay:6");
  const before = world.copy();
  assert.throws(() => ann.evaluate("balance / 7"), /need the Eclipse compiler for Java/);
  useExpressionCompiler(new Uint8Array(fs.readFileSync(process.env.DETERMINO_ECJ)));
  assert.deepEqual(ann.evaluate("balance / 7"), { type: "int", value: 14 });
  assert.deepEqual(ann.evaluate("Thread.currentThread().getName() + balance"), { type: "java.lang.String", value: "Ann100" });
  assert.deepEqual(ann.evaluate("hits > 2", { variables: { hits: 3 } }), { type: "boolean", value: true });
  const me = ann.evaluate("Thread.currentThread()").value;
  assert.deepEqual(ann.evaluate("me.getName()", { variables: { me } }), { type: "java.lang.String", value: "Ann" });
  const slot = (slot, descriptor) => ann.evaluate("x + 1", { variables: { x: { slot, descriptor } } });
  assert.deepEqual(slot(0, "I"), { type: "int", value: ann.calls[0].locals.amount + 1 });
  assert.throws(() => slot(9, "I"), /x: the call has \d slots, and no I in slot 9/);
  assert.throws(() => slot(-1, "I"), /-1 is not the number of a slot/);
  assert.throws(() => slot(0, "Ljava/lang/String;"), /x: slot 0 holds no Ljava\/lang\/String;/);
  const { type, value } = ann.evaluate("new StringBuilder(\"ab\").append(balance)");
  assert.deepEqual([type, value.className, value.fields.count], ["java.lang.StringBuilder", "java.lang.StringBuilder", 5]);
  assert.throws(() => ann.evaluate("balance.x"), /The primitive type int of balance does not have a field x/);
  assert.ok(world.stateEquals(before));
});

test("a whole number of the state is exact, however large", () => {
  const { world, machine } = start("Flags", { memory: "jam" });
  const threads = machine.beginAll(["a", "b"]);
  for (const f of ["x", "y", "sawX", "sawY"]) machine.change(`Flags.${f}`, -1);
  for (const t of threads) t.until("ends");
  const all = [];
  const walk = (v) => (v && typeof v === "object" ? Object.values(v).forEach(walk) : all.push(v));
  walk(world.state("machines/0/processes/0/memory/backend/Views/history", 4));
  assert.ok(all.some((v) => typeof v === "bigint" && v >> 32n === 0xffffffffn), all.join());
  assert.ok(all.every((v) => typeof v !== "number" || Number.isSafeInteger(v)));
});

test("back and on again", () => {
  const { world, machine } = start("Till");
  world.history = true;
  const before = world.copy();
  world.run();
  const end = world.copy();
  assert.equal(world.reverseContinue("store Till.balance").name, "Ann");
  assert.equal(machine.staticField("Till.balance"), 100);
  assert.equal(machine.console, "");
  while (world.redo());
  assert.ok(world.stateEquals(end));
  while (world.undo());
  assert.ok(world.stateEquals(before));
});

test("a saved world goes on as it would have", () => {
  const { world, machine } = start("Till");
  machine.begin("Ann");
  const loaded = World.load(world.save());
  loaded.run();
  world.run();
  assert.equal(loaded.machines[0].console, machine.console);
  assert.ok(loaded.stateEquals(world));
});

test("a policy for a run, and for a world", () => {
  const { world, machine } = start("Turns");
  world.policy = { quantum: 50, priorities: { main: 9, c: 2, b: 1 } };
  const other = world.copy();
  world.run();
  assert.equal(machine.console, "cccbbbaaa");
  other.run({ policy: { quantum: null } });
  assert.equal(other.machines[0].console, "aaabbbccc");
  other.policy = { chaos: 7, threads: "round-robin", priorities: { "my pool-*": 2 } };
  assert.equal(other.policy, "chaos=7 threads=round-robin priority=my%20;pool-*:2");
  other.policy = "";
  assert.equal(other.policy, "");
  assert.throws(() => other.run({ policy: { network: "slow" } }), /network is immediate, delayed or random/);
  assert.throws(() => other.run({ policy: "quantum=5", chaos: 1 }), /specify either policy or chaos/);
});

test("a world from a file", () => {
  const files = { "in.txt": "from outside", ...Object.fromEntries(Object.entries(classes).map(([name, bytes]) => [`classes/${name}`, bytes])) };
  const file = { format: 1, policy: "quantum=50", machines: [{ main: "Turns", class_path: ["./classes"], files: { "/data/a": { path: "in.txt" } } }] };
  const world = World.fromFile(JSON.stringify(file), jdk, files);
  assert.equal(world.policy, "quantum=50");
  assert.equal(Buffer.from(world.machines[0].readFile("/data/a")).toString(), "from outside");
  world.run({ policy: { quantum: null } });
  assert.equal(world.machines[0].console, "aaabbbccc");
  assert.equal(World.fromFile(file, jdk, files, { memory: "arm" }).machines.length, 1);
  assert.throws(() => World.fromFile(file, jdk, files, { memry: "arm" }), /unknown key machines\[0\]\.memry: did you mean memory\?/);
  assert.throws(() => World.fromFile(file, jdk, {}), /class_path: classes does not exist/);
  assert.throws(() => World.fromFile({ ...file, machines: [{ ...file.machines[0], jdk: { path: "/jdk" } }] }, jdk, files), /say its version/);
});

test("a server that the script plays", () => {
  const world = new World();
  const heard = [];
  const server = world.server(7000, {
    onData(connection, data) {
      heard.push(new TextDecoder().decode(data));
      connection.send("pong\n");
    },
  });
  world.history = true;
  const machine = world.java(jdk, { main: "Client", files: classes, arguments: [server.address] });
  world.run();
  assert.deepEqual(heard, ["ping\n"]);
  assert.equal(machine.console, "got pong\n");
  const said = world.traffic().map((t) => [t.name, t.location, t.sent, new TextDecoder().decode(t.data)]);
  assert.deepEqual(said, [["main", "Client.main:7", true, "ping\n"], ["main", "Client.main:8", false, "pong\n"]]);
  const { flows, text } = world.networkSummary();
  assert.deepEqual([flows.length, flows[0].written, flows[0].dropped], [2, 5, 0]);
  assert.match(text, /: 5 bytes written, .*\n.*: 5 bytes written, 5 read$/);
  assert.ok(!server.connections[0].isOpen);
});

test("a server's reply can be delayed", () => {
  const world = new World();
  const server = world.server(7000, { onData: (c) => c.send("pong\n", { delay: 0.5 }) });
  const machine = world.java(jdk, { main: "Client", files: classes, arguments: [server.address] });
  world.run({ hold: "time" });
  const [event] = world.pendingEvents();
  assert.deepEqual([event.machine.number, event.seconds], [server.machine.number, 0.5]);
  const copy = world.copy();
  world.advanceTime(0.4);
  assert.equal(machine.console, "");
  world.advanceTime(0.2);
  assert.equal(machine.console, "got pong\n");
  assert.equal(copy.pendingEvents()[0].seconds, 0.5);
  copy.run();
  assert.equal(copy.machines[machine.number].console, "got pong\n");
});

test("a copy of the world has a server of its own", () => {
  const world = new World();
  const server = world.server(7000, { onConnect: (c) => void (c.holding = true), onData: (c) => c.send("pong\n") });
  const machine = world.java(jdk, { main: "Client", files: classes, arguments: [server.address] });
  world.run({ hold: "time" });
  assert.equal(server.connections[0].held.length, 1);
  const copy = world.copy(), twin = server.on(copy);
  twin.connections[0].release();
  copy.run();
  assert.equal(copy.machines[machine.number].console, "got pong\n");
  assert.ok(!twin.connections[0].isOpen);
  assert.equal(machine.console, "");
  assert.deepEqual([server.connections[0].log.length, server.connections[0].held.length], [1, 1]);
});

test("when each thread ran, and what state it was in otherwise", () => {
  const { world } = start("Tills", { memory: "plain" });
  world.history = true;
  world.run();
  const { steps } = world;
  world.reverseSteps(3);
  const lanes = world.timeline();
  assert.equal(world.steps, steps - 3, "the world stays where it is");
  assert.equal(lanes[0].name, "main");
  assert.ok(lanes.length > 1);
  for (const { spans } of lanes) assert.ok(spans.every((s, i) => s.start < s.end && s.end <= steps && (!i || spans[i - 1].end === s.start)));
  assert.match(world.timelineText(40), /^steps 0 to .*\nmain +[#+.WT]{1,40}\n/);
  assert.ok(lanes[0].spans.some((s) => s.state === "RUNNING") && lanes[0].spans.some((s) => s.state === "WAITING"));
});

test("where the steps of a history went", () => {
  const { world } = start("Tills", { memory: "plain" });
  world.history = true;
  world.run();
  const { steps } = world;
  world.reverseSteps(3);
  const profile = world.profile(1);
  assert.equal(world.steps, steps - 3, "the world stays where it is");
  assert.ok(profile.steps <= steps && profile.steps > steps * 0.9, `${profile.steps} of ${steps}`);
  const [self, total] = [profile.by("self"), profile.by("total")];
  for (const [name, n] of self) assert.ok(total.get(name) >= n);
  assert.equal([...profile.by("thread").values()].reduce((a, b) => a + b), profile.steps);
  assert.ok(profile.by("thread").has("main") && !profile.by("thread").has("DestroyJavaVM"));
  assert.ok(total.get("Tills.main") > self.get("Tills.main") && profile.by("kind").get("store") > 0);
  assert.throws(() => profile.by("time"), TypeError);
});

test("the script as the client of a server", () => {
  const talks = () => {
    const { world } = start("Talks");
    world.run();
    return world.connectClient(7000);
  };
  let client = talks();
  assert.equal(client.requestText(), "hello\n");
  assert.equal(client.requestText("size é\n"), "6\n");
  assert.equal(client.requestText("size 1\nsize"), "6\n");
  assert.equal(client.requestText(new TextEncoder().encode(" 12\n")), "7\n");
  const copies = [1, 2].map(() => client.on(client.world.copy()));
  assert.deepEqual([copies[0].requestText("size\n"), copies[1].requestText("bye\n")], ["4\n", "bye\n"]);
  assert.deepEqual(copies.map((c) => c.ended), [null, "closed"]);
  assert.equal(client.world.connectClient(7000).requestText("size\n"), "hello\n4\n");
  // Time stands still unless it may go by.
  const time = () => client.world.machines[0].clock.monotonic, before = time();
  assert.equal(client.requestText("wait\n"), "");
  assert.equal(time(), before);
  assert.equal(client.requestText("", { seconds: 1 }), "");
  assert.equal(client.requestText("size\n", { seconds: 5 }), "now\n4\n");
  // More than the buffers hold, both ways.
  assert.equal(client.request("send 9000000\n").length, 9_000_000);
  assert.equal(client.requestText(`size ${"x".repeat(4_500_000)}\n`), "4500005\n");
  const [deaf, spins, resets] = [1, 2, 3].map(() => client.on(client.world.copy()));
  assert.deepEqual([resets.requestText("reset\n"), resets.ended], ["", "reset"]);
  assert.throws(() => deaf.request(`deaf\n${"x".repeat(8_000_000)}`), /^Error: the server does not read: \d+ bytes could not be sent$/);
  assert.throws(() => spins.request("spin\n", { maxSteps: 1_000_000 }), /the server is still busy: .*Talks\.talk/);
  assert.throws(() => client.world.connectClient(7001), /nothing listens on port 7001 of this machine; open: 7000$/);
  assert.throws(() => start("Talks").world.connectClient(7000), /the server opened port 7000 only after this/);
  const { world } = start("NoSuchProgram");
  world.run();
  assert.throws(() => world.connectClient(7000), /the program has ended with status 1; the console's last line: .*NoSuchProgram/);
});

test("every sequence of some messages to a server", () => {
  const { world } = start("Talks");
  world.run();
  const client = world.connectClient(7000);
  client.request();
  const tree = client.eachExchange({ half: "si", rest: "ze\n", bye: () => "bye\n", spin: "spin\n" }, { depth: 2, maxSteps: 3_000_000 });
  const text = (...path) => new TextDecoder().decode(tree.get(...path).reply);
  assert.deepEqual([text("half", "rest"), text("rest", "half"), text("half", "half"), text("bye")], ["4\n", "", "", "bye\n"]);
  assert.equal(tree.get("bye").ended, "closed");
  assert.match(tree.get("spin").unreached, /still busy/);
  assert.equal(tree.all.length, 4 + 2 * 4);
  assert.deepEqual(String(tree).split("\n").slice(0, 3), ['half: ""', '  half: ""', '  rest: "4\\n"']);
  assert.equal(tree.get("bye", "rest"), undefined);
  assert.equal(tree.clientAfter("half").requestText("ze 1\n"), "6\n");
  assert.equal(client.requestText("size\n"), "4\n", "the client itself stays where it was");
  const parts = client.eachExchange({ one: "size\n", two: "size\nsize\n", smuggled: "unknown\nsize 1\nsize 2\n" }, { depth: 2 });
  const extra = parts.extraReplies(/^\d+$/, { two: 2 });
  assert.deepEqual([extra.length, [...new Set(extra.map((e) => e.path.at(-1)))]], [4, ["smuggled"]]);
  const repeats = client.eachExchange((last) => [`size ${last ? new TextDecoder().decode(last.reply).trim().repeat(3) : ""}\n`], { depth: 3 });
  assert.deepEqual(repeats.all.map((e) => new TextDecoder().decode(e.reply)), ["5\n", "8\n", "8\n"]);
  assert.equal(repeats.clientAfter(...repeats.all[1].path).requestText("size\n"), "4\n");
  assert.throws(() => client.eachExchange(["a\n", "b\n"], { depth: 3, most: 5 }), /more than 5 exchanges/);
});

test("mistakes are errors with a reason", () => {
  assert.throws(() => start("Till", { memory: "none" }), /memory none/);
  const missing = start("Missing");
  missing.world.run();
  assert.match(missing.machine.console, /ClassNotFoundException: Missing/);
  assert.equal(missing.machine.status, 1);
  const { world, machine } = start("Till");
  assert.throws(() => world.run("Till"), Error);
  assert.throws(() => machine.main.until("Till.nothing"), /did not reach/);
  assert.throws(() => world.run({ hold: "Eve" }), /no live thread/);
});

test("lines: over, into, out, and back", () => {
  const { world, machine } = start("Till");
  world.history = true;
  const ann = machine.begin("Ann");
  const at = () => `${ann.calls[0].method}:${ann.calls[0].line}`;
  assert.ok(ann.nextLine("into", { without: ["java.*", "jdk.*"] }));
  const from = at();
  assert.match(from, /^lambda.*:11$/);
  assert.ok(ann.nextLine("into"));
  assert.equal(at(), "pay:5");
  assert.ok(ann.nextLine());
  assert.equal(at(), "pay:6");
  assert.ok(ann.nextLine("out"));
  assert.equal(at(), from);
  // It stands in the middle of that line: back is to where the line began, before the call.
  assert.ok(ann.reverseNextLine());
  assert.equal(at(), from);
  assert.equal(machine.staticField("Till.balance"), 100);
  const { steps } = world;
  world.reverseSteps(2);
  assert.equal(world.steps, steps - 2);
});

test("back into a call, and a method's instructions as points", () => {
  const { world, machine } = start("Till");
  world.history = true;
  const ann = machine.begin("Ann"), at = () => `${ann.calls[0].method}:${ann.calls[0].line}`;
  world.run({ until: "ends" });
  assert.ok(ann.isGone);
  assert.ok(world.reverseContinue("Till.pay"));
  ann.until("Till.pay:6").nextLine("out");
  assert.match(at(), /^lambda/);
  assert.ok(ann.reverseNextLine("into", { without: ["java.*", "jdk.*"] }));
  assert.equal(at(), "pay:8");
  assert.ok(ann.reverseNextLine("into", { without: ["java.*", "jdk.*"] }));
  assert.equal(at(), "pay:6");

  const all = machine.process(0).disassemble("Till.pay(I)V"), sub = all.find((i) => /^Do\(.*Sub/i.test(i.text));
  assert.ok(all.every((i) => i.line >= 5 && i.line <= 8) && all[0].bytecodeIndex === 0, JSON.stringify(all));
  assert.ok(sub, JSON.stringify(all));
  ann.until(`Till.pay@${sub.bytecodeIndex}`);
  assert.equal(ann.calls[0].bytecode, sub.bytecodeIndex);
});

test("on through what was gone back over, for one thread and with what the others did", () => {
  const { world, machine } = start("Till"), { main } = machine;
  world.history = true;
  main.until("Till.main:15");
  const { steps } = world;
  world.run();
  const end = world.steps, line = () => main.calls.find((c) => c.method === "main").line;
  world.reverseSteps(end - steps);
  assert.equal(line(), 15);
  // It waits for Ann there: what she and Bob did is done on the way.
  assert.ok(main.replayNextLine());
  assert.equal(line(), 16);
  assert.equal(machine.staticField("Till.balance"), 20);
  assert.ok(main.reverseStep());
  const before = world.steps;
  assert.ok(main.replayStep());
  assert.ok(world.steps > before && world.steps < end);
  world.reverseSteps(1);
  world.replaySteps(1);
  while (main.replayNextLine());
  assert.deepEqual([world.steps, machine.console], [end, "left: 20\n"]);
});

test("on from a point where a thread stands", () => {
  const { world, machine } = start("Till");
  const until = "store Till.balance";
  const names = [];
  for (let e = world.run({ until }); e.reason === "reached"; e = world.run({ until, nextHit: [e.thread] })) names.push(e.thread.name);
  assert.deepEqual(names, ["main", "Ann"]);
  assert.equal(machine.staticField("Till.balance"), 20);
});

test("each time that a field was used", () => {
  const { world, machine } = start("Till");
  world.history = true;
  world.run();
  const end = world.steps;
  world.reverseSteps(end);
  const stores = world.hits(["store Till.balance", "ends"]);
  assert.equal(world.steps, 0);
  assert.deepEqual(stores.filter((s) => s.point !== "ends").map((s) => [s.name, s.calls[0].line]), [["main", 2], ["Ann", 6]]);
  assert.ok(stores.every((s, i) => i === 0 || s.steps >= stores[i - 1].steps));
  assert.equal(machine.console, "");
});

test("the accesses to a field with their values", () => {
  const { world } = start("Till");
  world.history = true;
  world.run();
  const { steps } = world;
  const log = world.accessLog(["Till.balance"]);
  assert.equal(world.steps, steps);
  const stores = log.filter((a) => a.kind === "store");
  assert.deepEqual(stores.map((a) => [a.name, a.location, a.loaded]), [["main", "Till.<clinit>:2", null], ["Ann", "Till.pay:6", null]]);
  assert.equal(stores[1].stored, "20");
  assert.ok(log.every((a) => a.place === "Till.balance" && !a.isStale));
  assert.deepEqual(world.accessLog(["store Till.balance"]), stores);
  assert.throws(() => world.accessLog(["stores Till.balance"]), /unknown kind of step: "stores"/);
});

test("the loads that gave an older value, with the store that each missed", () => {
  const { world, machine } = start("Flags", { memory: "x86" });
  world.history = true;
  const [a, b] = machine.beginAll(["a", "b"]);
  a.until("store Flags.x").step();
  b.until("load Flags.x").step();
  const [stale, ...others] = world.staleLoads();
  assert.deepEqual(others, []);
  assert.deepEqual([stale.place, stale.load.name, stale.load.value, stale.store.name, stale.store.value, stale.times], ["Flags.x", "b", "0", "a", "1", 1]);
});

test("bookmarks are saved with the history", () => {
  const { world, machine } = start("Flags");
  world.history = true;
  const [a] = machine.beginAll(["a", "b"]);
  world.bookmark("begun", { note: "both threads have started", thread: a });
  a.until("store Flags.x").step();
  world.bookmark("stored");
  const loaded = World.load(world.save());
  assert.deepEqual(loaded.bookmarks.map((b) => [b.name, b.note, b.thread?.name]), [["begun", "both threads have started", "a"], ["stored", "", undefined]]);
  assert.ok(loaded.goToBookmark("begun") && !loaded.goToBookmark("other"));
  assert.equal(loaded.stepsDone, loaded.bookmarks[0].step);
  assert.ok(loaded.deleteBookmark("stored") && loaded.bookmarks.length === 1);
});

test("the threads that nothing can wake", () => {
  const { world } = start("Forgotten");
  assert.deepEqual(world.leakedThreads(), []);
  assert.equal(world.run().reason, "idle");
  const leaked = world.leakedThreads();
  assert.deepEqual(leaked.map((t) => t.thread.name), ["main", "asks", "pool-1-thread-1"]);
  assert.ok(leaked[0].on.startsWith("java.lang.Thread@"));
});

test("the data races of a run that was not watched", () => {
  const { world, machine } = start("Till");
  world.history = true;
  world.run();
  const { steps } = world;
  const [race] = world.races();
  assert.ok(race.name.endsWith(".balance") && race.first.thread !== race.second.thread && race.first.step < race.second.step);
  assert.equal(world.steps, steps);
  const other = start("Till").world;
  other.detectRaces();
  other.run();
  assert.deepEqual(world.conflicts(), other.conflicts());
  assert.equal(machine.status, 0);
});

test("an analysis in parts has what the single calls have, whatever the world does meanwhile", () => {
  const { world } = start("Till");
  assert.throws(() => world.analyze({ races: true }), /history/);
  world.history = true;
  world.run();
  assert.throws(() => world.analyze(), /name what to analyze/);
  const analysis = world.analyze({ races: true, staleLoads: true, accessLog: ["Till.balance"] });
  assert.ok(!analysis.advance(1) && !analysis.isDone && analysis.steps < analysis.totalSteps);
  const all = [world.conflicts(), world.staleLoads(), world.accessLog(["Till.balance"])], { steps } = world;
  world.history = false;
  assert.ok(analysis.advance() && analysis.isDone);
  assert.deepEqual([analysis.steps, analysis.totalSteps], [steps, steps]);
  const found = analysis.world;
  assert.deepEqual([found.conflicts(), found.staleLoads(), found.accessLog(["Till.balance"])], all);
  assert.ok(all[0].races.length);
  analysis.free();
});

test("who stored a value and who created an object", () => {
  const { world, machine } = start("Till");
  world.run({ until: "Till.pay" });
  assert.equal(machine.lastWriter("Till.balance"), null);
  world.observe();
  world.history = true;
  world.run();
  const writer = machine.lastWriter("Till.balance");
  assert.match(writer.shown, /^0\/0\/\d+ ".*" at Till\.\w+:\d+, step \d+$/);
  assert.ok(writer.shown.startsWith(writer.thread.id) && writer.shown.endsWith(` ${writer.step}`));
  const analysis = world.analyze({ origins: true });
  analysis.advance();
  assert.equal(analysis.world.machines[0].lastWriter("Till.balance").shown, writer.shown);
  analysis.free();
  machine.change("Till.balance", 5);
  const changed = machine.lastWriter("Till.balance");
  assert.deepEqual(changed, { thread: null, step: changed.step, shown: `the debugger or a script, after step ${changed.step}` });
});

test("where an object was created, found in the history", () => {
  const { world, machine } = start("Plugins");
  world.history = true;
  machine.main.until("java.lang.System.gc");
  const loader = machine.staticField("Plugins.last").get("referent"), site = machine.allocationSite(loader);
  assert.match(site.shown, /^0\/0\/0 "main" at Plugins\.load:\d+, step \d+$/);
  assert.equal(site.thread, machine.main);
});

test("memory outside the heap: its blocks and a use after free", () => {
  const { world, machine } = start("OffHeap", { arguments: ["load after free"] });
  machine.main.until("allocates memory 24");
  assert.ok(!machine.nativeBlocks.some((b) => b.size === 24));
  assert.throws(() => world.run(), /^NativeMemoryError: native memory error: use after free: load of 4 bytes at \d+, offset 4 in the block of 24 bytes/);
  const [found] = machine.nativeMemoryErrors;
  assert.deepEqual([found.error, found.access, found.size, found.count, found.site.thread], ["use after free", "load", 4, 1, "main"]);
  assert.deepEqual([found.block.size, found.block.isMapped, found.address - found.block.address], [24, false, 4]);
  assert.ok(found.block.freed.calls.some((c) => c.startsWith("OffHeap.free")) && found.text.startsWith("native memory error: "));

  const other = start("OffHeap", { arguments: ["double free"] });
  assert.throws(() => other.machine.checkNativeMemory({ onError: "ignore" }), /onError/);
  other.machine.checkNativeMemory({ onError: "report" });
  other.world.run();
  assert.equal(other.machine.console.trim(), "freed");
  assert.deepEqual(other.machine.nativeMemoryErrors.map((e) => e.error), ["double free"]);
});

test("reports as plain data", () => {
  const { world } = start("Till");
  assert.throws(() => world.report("findings"), /history/);
  world.history = true;
  world.run();
  const { findings } = world.report("findings", { kinds: ["data-race"] });
  const { races } = world.conflicts();
  assert.deepEqual(findings.map((f) => [f.subject, f.accesses.map((a) => a.step).sort()]), races.map((r) => [r.name, [r.first.step, r.second.step].sort()]));
  assert.ok(findings.length && findings.every((f) => f.kind === "data-race" && !f.is_jdk));
  assert.deepEqual(world.report("timeline").threads, world.timeline());
  assert.ok(Math.abs(world.report("profile").groups[0].steps - world.report("timeline").steps) < 5);
  const snapshot = world.report("snapshot", { places: ["Nowhere.x"] });
  assert.deepEqual([snapshot.step, snapshot.places[0].value, snapshot.output[0]], [world.stepsDone, null, world.machines[0].console]);
  assert.throws(() => world.report("findings", { kind: 1 }), /unknown field `kind`/);
});

test("output before the file is durable", () => {
  const { world } = start("SaysSaved", { arguments: ["unsynced"], disk: "ext4" });
  world.history = true;
  world.run();
  const [early] = world.unsyncedOutputs();
  assert.deepEqual([early.path, early.write.op, early.write.location, early.destination, early.output.location, early.times], ["/app/orders", "write", "SaysSaved.save:15", "console", "SaysSaved.main:31", 2]);
  const analysis = world.analyze({ unsyncedOutputs: true });
  analysis.advance();
  assert.deepEqual(analysis.world.unsyncedOutputs(), [early]);
  analysis.free();
});

test("calls of one method without the other", () => {
  const { world } = start("Lending");
  world.history = true;
  world.run();
  const [kept, twice] = world.unpairedCalls("Lending$Shelf.borrow", "Lending$Shelf.giveBack");
  assert.deepEqual([kept.isRelease, kept.call.threadName, kept.call.location, kept.earlier], [false, "reader", "Lending.forgets:31", null]);
  assert.deepEqual([twice.isRelease, twice.call.location, twice.earlier.location], [true, "Lending.returnsTwice:42", "Lending.returnsTwice:41"]);
});

test("a notification before the wait", () => {
  const { world } = start("EarlyNotify", { arguments: ["condition"] });
  world.history = true;
  world.run();
  const [missed] = world.missedNotifications();
  assert.deepEqual([missed.threadName, missed.location, missed.notification.op, missed.notification.threadName], ["main", "EarlyNotify.awaits:35", "signal", "signaller"]);
  const analysis = world.analyze({ missedNotifications: true });
  analysis.advance();
  assert.deepEqual(analysis.world.missedNotifications(), [missed]);
  analysis.free();
});

test("locks in opposite orders, though the run ends", () => {
  for (const how of ["monitors", "guarded"]) {
    const { world } = start("LockOrder", { arguments: [how] });
    world.history = true;
    world.run();
    const all = world.lockOrderInversions({ includeGuarded: true });
    assert.equal(all.length, 1);
    assert.deepEqual(world.lockOrderInversions(), how === "guarded" ? [] : all);
    assert.equal(all[0].guard !== null, how === "guarded");
    const [one, two] = all[0].acquisitions;
    assert.deepEqual([one.held.lock, one.acquired.lock], [two.acquired.lock, two.held.lock]);
    assert.deepEqual([one.held.threadName, one.held.location, two.acquired.location], ["one", "LockOrder.ledgerFirst:64", "LockOrder.journalFirst:73"]);
    const analysis = world.analyze({ lockOrderInversions: true });
    analysis.advance();
    assert.deepEqual(analysis.world.lockOrderInversions({ includeGuarded: true }), all);
    analysis.free();
  }
});

test("files and connections that the program can no longer close", () => {
  const { world } = start("LeftOpen", { arguments: ["leaks"] });
  world.history = true;
  world.run();
  const found = world.leakedFiles();
  assert.deepEqual(found.map((f) => [f.kind, f.name, f.threadName, f.location, f.hasEnded]), [
    ["file", "/app/empty", "main", "LeftOpen.leaky:30", true],
    ["socket", "127.0.0.1:32768 -> 127.0.0.1:7000", "main", "LeftOpen.leakyAsk:47", true],
  ]);
  assert.equal(found[0].stack.at(-1), "LeftOpen.main:21");
  assert.ok(world.leakedFiles({ all: true }).some((f) => f.name === "/app/log" && f.isReachable));
  const analysis = world.analyze({ leakedFiles: true });
  analysis.advance();
  assert.deepEqual(analysis.world.leakedFiles(), found);
  analysis.free();
});

test("the data races of a run with a history, as they were asked for", () => {
  const { world } = start("Till");
  world.history = true;
  world.detectRaces(true, ["Till"], { includePotential: true, exclusiveCalls: ["Till.nothing", ["Till.pay", "Till.run"]] });
  world.run();
  const { races, potentialRaces } = world.conflicts();
  assert.ok(races.every((race) => race.name.startsWith("Till")));
  assert.ok(Array.isArray(potentialRaces));
  assert.ok(races.some((race) => race.first.op === "call"), JSON.stringify(races));
});

test("what orders two accesses, or nothing", () => {
  const { world } = start("Races");
  world.history = true;
  world.run();
  const steps = world.steps;
  const order = (field) => {
    const log = world.accessLog([field]), store = log.find((a) => a.kind === "store" && /^(main|other)$/.test(a.name));
    const last = log.filter((a) => a.thread !== store.thread).at(-1), links = world.happensBefore(store, last);
    assert.deepEqual(world.happensBefore(last, store), links);
    return links?.map((l) => `${l.name} ${l.event.split(" ")[0]}`) ?? null;
  };
  assert.deepEqual(order("Races.beforeReady"), ["main store", "other load"]);
  assert.deepEqual(order("Races.beforeStart"), ["main start"]);
  assert.equal(order("Races.plain"), null);
  assert.throws(() => world.happensBefore({ thread: "0/0/1", step: 1 }, { thread: "0/0/1", step: steps + 1 }), /did not make the two accesses/);
  assert.equal(world.steps, steps);
});

test("pairs that only the order of a lock put in order", () => {
  const { world } = start("ThroughLocks");
  world.history = true;
  const noted = start("ThroughLocks").world;
  noted.detectRaces(true, [], { includePotential: true });
  for (const w of [world, noted]) {
    w.run({ hold: ["second*"] });
    assert.equal(w.run().reason, "idle");
    const own = (all) => [...new Set(all.map((r) => r.name).filter((n) => n.startsWith("ThroughLocks.")))].sort();
    assert.deepEqual(own(w.races()), []);
    assert.deepEqual(own(w.potentialRaces()), ["ThroughLocks.byChance", "ThroughLocks.byChanceOfReentrant", "ThroughLocks.halfGuarded"]);
  }
  assert.deepEqual(world.conflicts().potentialRaces, []);
});

test("an exception thrown where a thread stands", () => {
  const thrown = (point, name, message) => {
    const { world, machine } = start("Kitchen");
    machine.main.until(point).throwException(name, message);
    world.run();
    return machine.console.trim().split("\n");
  };
  const refused = "java.util.concurrent.RejectedExecutionException";
  assert.deepEqual(thrown("Kitchen.cook", refused, "no thread left: 0/0"), [`${refused}: no thread left: 0/0`, "0 served, 1 refused, 2 waiting"]);
  assert.deepEqual(thrown("Kitchen.washUp", "java.lang.IllegalStateException"), ["java.lang.IllegalStateException", "3 served, 0 refused, 0 waiting"]);
  const { world } = start("Forgotten");
  world.run();
  assert.throws(() => world.threads.find((t) => t.name === "main").throwException("java.lang.Error"), /cannot throw java\.lang\.Error here/);
});

const said = (world) => (world.run(), world.machines[0].console.trim().split(/\s+/).join(" "));
/** The races and lost updates of a plain run, by the field. */
const watched = (from) => {
  const copy = from.copy();
  copy.detectRaces();
  copy.run();
  return Object.fromEntries([...copy.races(), ...copy.lostUpdates()].map((r) => [r.name, r]));
};

test("the other orders of a race or a lost update are tried", () => {
  const { world } = start("Tills"), found = watched(world);
  let tried = world.tryRace(found["Tills.left"], said);
  assert.equal(tried.baseline, "4 8");
  assert.deepEqual([tried.runs.length, tried.different.length], [2, 2]);
  assert.ok(tried.runs.every((r) => /^between its load at Tills\.left:/.test(r.place) && r.outcome.endsWith("9")), JSON.stringify(tried.runs));
  tried = world.tryRace(found["Tills.name"], said);
  assert.deepEqual([...new Set(tried.different.map((r) => r.outcome))], ["no name 8"]);
  tried = world.tryRace(found["Tills.statistics"], said);
  assert.deepEqual([tried.runs.length, tried.different.length, tried.runs.some((r) => r.unreached)], [3, 0, false]);
  assert.equal(world.machines[0].console, "", "the world itself stays where it was");
  tried = world.tryRace(found["Tills.left"], (w) => {
    if (!said(w).endsWith("8")) throw new Error("a sale is lost");
  });
  assert.deepEqual([...new Set(tried.different.map((r) => r.outcome))], ["Error: a sale is lost"]);
  tried = world.tryRace(found["Tills.statistics"], said, { maxSteps: 3 });
  assert.match(tried.runs[1].unreached, /^the others still ran after 3 steps/);
  const late = world.copy();
  late.run();
  assert.match(late.tryRace(found["Tills.name"], said).runs[0].unreached, /take a copy before the run that you watch/);
});

test("a directed run with a history is tried from its end", () => {
  const { world } = start("Tills");
  world.history = true;
  const { thread } = world.run({ until: "Tills.setLeft:16" });
  assert.equal(thread.name, "ann");
  world.run({ hold: [thread] });
  world.run();
  const printed = world.machines[0].console, tried = world.tryRace(world.races().find((r) => r.name === "Tills.name"), said);
  assert.match(tried.baseline, /^no name/);
  assert.ok(tried.different.some((r) => r.outcome.startsWith("4 ")), JSON.stringify(tried.runs));
  assert.equal(world.machines[0].console, printed);
});

test("the orders that only ARM, POWER or 32 bits have", () => {
  const tried = (field, main, options) => {
    const { world } = start(main, options), race = Object.values(watched(world)).find((r) => r.name.startsWith(main) && r.name.endsWith(field));
    return Object.fromEntries(world.tryRace(race, said).runs.map((r) => [r.place.split(" at ")[0], r.outcome]));
  };
  for (const memory of ["arm", "power"]) assert.match(tried(".size", "Shares", { memory })["defers its store"], /box 0,/);
  assert.equal(tried(".size", "Shares", { memory: "x86" })["defers its store"], undefined);
  assert.equal(tried(".size", "Announces", { memory: "arm" })["defers its store"], "box 0");
  assert.match(tried(".wide", "Shares", { memory: "x86", bits: 32 })["between the two halves of its store"], /wide 4294967295/);
  const held = (main, field, options) => {
    const { world } = start(main, options);
    world.history = true;
    world.detectRaces(true, [main]);
    world.run({ hold: ["looks*"] });
    world.run();
    return world.tryRace(world.races().find((r) => r.name.endsWith(field)), said).runs;
  };
  const stale = (options) => held("Stale", "Stale.value", options).filter((r) => r.place.includes("stale value"));
  assert.deepEqual([...new Set(stale({ memory: "arm" }).map((r) => r.outcome))], ["value 0"]);
  assert.deepEqual(stale({ memory: "x86" }), []);
  assert.equal(stale({ memory: "arm", arguments: ["fence"] }).filter((r) => !r.unreached).length, 0);
  assert.match(held("Fenced", ".size", { memory: "arm" }).find((r) => r.place.startsWith("defers")).unreached,
    /^the processor does the store at the latest before .* at Fenced\.fill:\d+, and until then looks /);
});

test("a method returns at once, or is called twice", () => {
  const after = (point, does) => {
    const { world, machine } = start("Letters");
    world.history = true;
    does(world.run({ until: point }).thread);
    world.run();
    const said = machine.console.trim();
    world.reverseSteps(world.steps);
    assert.equal(world.machines[0].console, "");
    world.replaySteps(1_000_000_000);
    assert.equal(world.machines[0].console.trim(), said);
    return said;
  };
  const plain = "sum 111, 0 lost, weight 1.5, stamp 12 at 7";
  assert.equal(after("Letters.send", (t) => t.forceReturn()), "sum 110, 1 lost, weight 1.5, stamp 12 at 7");
  assert.equal(after("Letters.send", (t) => t.forceReturn(true)), "sum 110, 0 lost, weight 1.5, stamp 12 at 7");
  assert.equal(after("Letters.title", (t) => t.forceReturn("total")), plain.replace("sum", "total"));
  assert.equal(after("Letters.title", (t) => t.forceReturn(null)), plain.replace("sum", "null"));
  assert.equal(after("Letters.stamp", (t) => t.forceReturn(1n << 40n)), `sum 111, 0 lost, weight 1.5, stamp ${1n << 40n} at 0`);
  assert.equal(after("Letters.read", (t) => t.repeatCall()), plain.replace("111", "112"));
  // The other letters overtake the one whose call is late, and it is still in the queue at the end.
  const late = start("Letters");
  const begun = late.world.run({ until: "Letters.send" }).thread;
  const detached = begun.detachCall(true);
  assert.equal(detached.name, "detached call");
  late.world.run({ hold: [detached] });
  assert.equal(late.machine.console.trimEnd(), plain.replace("111", "110"));
  const { world } = start("Letters");
  const { thread } = world.run({ until: "Letters.read" });
  assert.throws(() => thread.forceReturn(3), /Letters\.read returns nothing/);
  assert.throws(() => thread.until("store Letters.sum").repeatCall(), /not at the beginning of a method/);
});

test("monitors, heap and clock as data", () => {
  const { world, machine } = start("Till");
  const lock = () => world.monitors().find((m) => m.owner);
  for (let i = 0; i < 100_000 && !lock(); i++) world.run({ maxSteps: 50 });
  assert.equal(lock().entryCount, 1);
  assert.ok(lock().owner.name);
  assert.ok(machine.heapUsage.used > 0 && machine.heapUsage.limit === null);
  const [objects, bytes] = machine.heapUsage.allocationStats["java.lang.Thread"];
  assert.ok(objects >= 1 && bytes > objects);
  assert.ok(machine.clock.cycles > 0);
  assert.equal(machine.diskLatency, 0);
});

test("each machine has its own clocks, and time stops at each pending event", () => {
  const startTime = "2028-02-29T23:59:50Z", at = BigInt(Date.parse(startTime)) * 1_000_000n;
  const { world, machine: a } = start("SleepsOnce", { arguments: ["3000"], startTime });
  const b = world.java(jdk, { main: "SleepsOnce", files: classes, arguments: ["1000"] });
  assert.equal(a.clock.wallClock, at);
  world.run({ hold: "time" });
  assert.deepEqual(world.pendingEvents().map((e) => [e.machine.number, e.kind, e.thread.name]), [[1, "thread", "main"], [0, "thread", "main"]]);
  assert.equal(world.advanceToNextEvent().machine.number, 1);
  assert.equal(b.console, "");
  world.run({ hold: "time" });
  assert.equal(b.console, "awake\n");
  const before = b.clock.monotonic;
  a.advanceClock(5);
  assert.deepEqual([b.clock.monotonic, a.console], [before, ""]);
  a.setWallClock(new Date(startTime));
  a.shiftWallClock(-1);
  assert.equal(a.clock.wallClock, at - 1_000_000_000n);
  world.run({ hold: "time" });
  assert.equal(a.console, "awake\n");
  assert.equal(world.advanceToNextEvent(), null);
});

test("time that passes is the same on every machine, apart from drift", () => {
  const { world, machine: busy } = start("SpinsOn", { pace: 1000 });
  const other = world.java(jdk, { main: "SleepsOnce", files: classes, arguments: ["60000"] });
  const [a, b] = [busy, other].map((m) => m.clock.monotonic);
  assert.equal(world.advanceTime(0.01, { drift: new Map([[other, 100]]) }).reason, "time");
  assert.equal(busy.clock.monotonic - a, 10_000_000);
  assert.equal(other.clock.monotonic - b, 10_001_000);
});

test("what keeps an object from being collected", () => {
  const { machine } = start("Plugins", { gc: true });
  machine.main.until("java.lang.System.gc");
  const loader = machine.staticField("Plugins.last").get("referent");
  const path = machine.gcRootPath(loader).map((line) => line.replace(/@\d+/, ""));
  assert.deepEqual(path, ["Plugins.atExit", "java.util.ArrayList.elementData", "java.lang.Object[][0]", "Plugins$Clock of loader 1: its class", "Plugins$PluginLoader"]);
  machine.change(machine.staticField("Plugins.atExit").get("elementData"), 0, null);
  assert.deepEqual(machine.gcRootPath(loader), []);
});

test("virtual threads that wait are told, with their calls", () => {
  const { world, machine } = start("Virtuals");
  world.run({ until: "outputs ends TERMINATED" });
  const all = machine.virtualThreads;
  assert.deepEqual(all.map((t) => [t.name, t.state]), [["parks", "WAITING"], ["sleeps", "TIMED_WAITING"], ["enters", "BLOCKED"], ["awaits", "WAITING"]]);
  const [parks, , enters] = all;
  assert.equal(parks.carrier, null);
  assert.ok(parks.on.includes("CountDownLatch$Sync"));
  assert.ok(parks.calls.some((c) => c.class === "Virtuals" && c.method === "await" && c.locals.how));
  assert.ok(machine.threads.includes(enters.carrier));
  world.run();
  assert.equal(machine.status, 0);
  assert.deepEqual(machine.virtualThreads, []);
});

test("compiled code, as the script has it", () => {
  const { machine } = start("Compiles", { arguments: ["pair"] }), writer = machine.begin("writer");
  assert.deepEqual(machine.codeVariants("Compiles.write", "next"), [0, 1]);
  const compiled = machine.compile("Compiles.write", { next: 1 });
  assert.equal(compiled.number, 1);
  // main has called it, so all that it names is resolved.
  assert.deepEqual(compiled.uncompiled, []);
  assert.ok(compiled.choices.some((c) => c.about === "next" && c.taken === 1 && c.of === 2 && c.what), JSON.stringify(compiled));
  writer.until("store Compiles.b").step();
  assert.deepEqual([machine.staticField("Compiles.a"), machine.staticField("Compiles.b")], [0, 1]);
  // The same code by its number, or none.
  assert.deepEqual(machine.compile("Compiles.write", { number: 1 }), compiled);
  assert.match(machine.code("Compiles.write"), /compiled from 0 with 1\n/);
  assert.deepEqual(machine.compile("Compiles.write").uncompiled, []);
  assert.deepEqual(machine.compileC1("Compiles.write").uncompiled, []);
  assert.match(machine.code("Compiles.write"), /compiled from 0 quickly\n/);
  machine.discardCode("Compiles.write");

  assert.throws(() => machine.compile("Compiles.write", { nothing: 1 }), /"nothing" is not one of .*next/);
  assert.throws(() => machine.compile("Compiles.write", { number: 0, next: 1 }), /omit the other options/);
  assert.throws(() => machine.compile("Compiles.count"), /there are 2 methods matching Compiles\.count\n {2}Compiles\.count\(/);
  assert.throws(() => machine.code(5), /expected the name of a method, .* not number/);
  assert.throws(() => machine.disassemble("Compiles.none"), /there are 0 methods matching/);
});

test("a run without a step limit ends as one with a limit that it does not come to", () => {
  const [one, other] = [Infinity, 1e9].map((maxSteps) => start("Counter").world.run({ maxSteps }));
  assert.deepEqual([one.reason, one.steps], [other.reason, other.steps]);
});

test("a loop that a thread is in, compiled", () => {
  const { world, machine } = start("Compiles", { arguments: ["stop"] }), [counter] = machine.beginAll(["counter", "stopper"]);
  counter.until("load Compiles.stop").step(200);
  const compiled = counter.compileLoop();
  assert.ok(compiled.choices.length >= 0 && typeof compiled.number === "number");
  // The compiler loads what isn't volatile once, before the loop.
  assert.equal(world.run({ maxSteps: 1_000_000 }).reason, "limit");
  assert.deepEqual([machine.staticField("Compiles.stop"), machine.console], [true, ""]);
});

// Nothing of a calculation is left to the computer that runs the machine: the files are what real JVMs on x86-64 printed.
test("floating point gives the same bits in WebAssembly as elsewhere", () => {
  for (const name of ["Nans", "Calculates", "FloatingPoint"]) {
    const { world, machine } = start(name);
    world.run();
    assert.equal(machine.console, fs.readFileSync(path.join(here, `../../tests/guests/${name}.expected`), "utf8"), name);
  }
});
