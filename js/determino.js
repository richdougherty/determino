// determino for JavaScript: emulated machines that run Java programs one step at a time, in the order that the script says.
// The names are those of the Python library, written as JavaScript has them. `README.md` has an example.
import load, { initSync, World as Native, Jdk, version, classFile } from "./pkg/determino_js.js";

export { load, initSync, Jdk, version, classFile };

const PARTS = ["disk", "network", "time"];
const isPattern = (name) => /[*?[]/.test(name);
const list = (x) => (x === undefined || x === null ? [] : Array.isArray(x) || x instanceof Set ? [...x] : [x]);

/** Emulated machines and the network between them. Nothing happens but by `run` and `step`, or by what uses them. */
export class World {
  #native;
  #threads = new Map();
  /** What plays the scripted processes, by "machine/process". */
  #servers = new Map();

  constructor(native = new Native()) {
    this.#native = native;
  }

  /** The WebAssembly object behind it. */
  get native() {
    return this.#native;
  }

  static load(bytes) {
    return new World(Native.load(bytes));
  }

  save() {
    return this.#native.save();
  }

  copy() {
    return new World(this.#native.copy());
  }

  stateEquals(other) {
    return this.#native.sameAs(other.native);
  }

  /** Gives its memory back. JavaScript's collector does so too, some time. */
  free() {
    this.#native.free();
  }

  /**
   * Adds a machine that runs a Java program, started up to its main class. `options`: `main`, `files` (`{"Till.class": bytes}`,
   * below /app), `classPath` (names among these; without it all of /app), `memory` (plain, x86, views, jam, arm, power...),
   * `jvm`, `arguments`, `options`, `environment`, `processors`, `seed`, `gc`, `disk`, `pace`, `heap`, `stack`, `bits`, `ipv6`,
   * `quirks`, `name`, `start`.
   */
  java(jdk, options) {
    return this.machine(this.#native.java(jdk, options));
  }

  /** The machine with this number, or a new one with this name and nothing running on it. */
  machine(numberOrName) {
    const n = typeof numberOrName === "number" ? numberOrName : this.#native.machine(numberOrName ?? "");
    return new Machine(this, n);
  }

  get machines() {
    return this.#native.machines().map((_, n) => new Machine(this, n));
  }

  /**
   * A server that the script plays, on a machine of its own (`machine` puts it on another). `handlers`: `onConnect(connection)`,
   * `onData(connection, bytes)`, `onClose(connection)`; they answer with `connection.send`. `server.address` is what the
   * program connects to. A copy of the world has the server's end as it is, and nobody who plays it.
   */
  server(port, handlers = {}) {
    const server = new Server(this, port, handlers);
    this.#servers.set(`${server.machine.number}/${server.process}`, server);
    return server;
  }

  /** The threads that live, on all machines. */
  get threads() {
    return this.#native.threads().map((t) => this.thread(t.id));
  }

  /** By its number, such as "0/0/1", or by its name. */
  thread(idOrName) {
    let id = idOrName;
    if (!/^\d+\/\d+\/\d+$/.test(id)) {
      const all = this.#native.threads();
      id = all.find((t) => t.name === idOrName)?.id;
      if (!id) throw new Error(`no thread is called ${idOrName}: there are ${all.map((t) => t.name).join(", ")}`);
    }
    if (!this.#threads.has(id)) this.#threads.set(id, new Thread(this, id));
    return this.#threads.get(id);
  }

  /**
   * Runs in a plain order until a thread stands at a point, or nothing else can happen.
   *
   * until: a point (`"Till.pay"`, `"Till.pay:12"`, `"store Till.balance"`...), several, or a Map from threads to points.
   * hold: threads, their names or patterns such as "pool-*", and "disk", "network" or "time".
   * holdAt: points as for `until`; a thread that reaches one of them stands still from then on, and `held` of the result lists them.
   * nextHit: true, or the threads that go on from a point where they stand already.
   * only, maxSteps, seconds, turn, chaos: as in Python.
   */
  run(options = {}) {
    if (typeof options === "string" || Array.isArray(options) || options instanceof Map) options = { until: options };
    const { until, hold, holdAt, only, maxSteps = 100_000_000, seconds, turn, chaos, nextHit = false } = options;
    // A point of `until` comes first where a thread stands at one of each.
    const asked = pointsOf(until), points = [...asked, ...pointsOf(holdAt)], stopped = [];
    const held = [], named = [], parts = new Set();
    for (const h of list(hold)) {
      if (h instanceof Thread) held.push(h.id);
      else if (PARTS.includes(h)) parts.add(h);
      else if (isPattern(h)) named.push(h);
      else {
        const alike = this.threads.filter((t) => t.name === h);
        if (!alike.length) throw new Error(`${h}: no live thread has this name; "${h}*" also holds threads that start later`);
        held.push(...alike.map((t) => t.id));
      }
    }
    let past = (nextHit === true ? this.threads : list(nextHit || null)).map((t) => t.id);
    // What single steps woke.
    for (const s of this.#servers.values()) s.serve();
    const tally = new Map();
    let steps = 0, gone = 0;
    for (;;) {
      const ended = this.#native.run({
        points, hold: held, holdNamed: named, only: list(only).map((t) => t.id), maxSteps: maxSteps - steps, turn, chaos,
        seconds: parts.has("time") ? 0 : seconds === undefined ? undefined : Math.max(0, seconds - gone),
        holdNetwork: parts.has("network"), holdDisk: parts.has("disk"), past,
      });
      steps += ended.steps;
      gone += ended.seconds;
      for (const t of ended.stepsByThread) tally.set(t.thread, (tally.get(t.thread) ?? 0) + t.steps);
      // Those that took steps have left where they stood.
      past = past.filter((t) => !tally.has(t));
      if (ended.reason === "reached" && ended.point >= asked.length) {
        stopped.push(ended.thread);
        held.push(ended.thread);
        if (steps < maxSteps) continue;
        ended.reason = "limit";
        ended.thread = ended.point = null;
      }
      const server = ended.reason === "scripted" && this.#servers.get(ended.thread.split("/", 2).join("/"));
      if (server) {
        server.serve();
        if (steps < maxSteps) continue;
        ended.reason = "limit";
      }
      const stepsByThread = [...tally].map(([thread, steps]) => ({ thread, steps }));
      return new Ended(this, { ...ended, steps, seconds: gone, stepsByThread, held: stopped }, asked);
    }
  }

  /** Everything that can happen next: `{step, about}` each. */
  possibleSteps() {
    return this.#native.possibleSteps();
  }

  step(step) {
    if (!this.#native.step(step)) throw new Error(`${step}: this can't happen now`);
  }

  describe(step) {
    return this.#native.describe(step);
  }

  /** Every fault that can be brought about now: `{part, step, about}` each. */
  faults() {
    return this.#native.faults();
  }

  /** Why nothing goes on, or that something does: `{kind, threads, steps, shown}`. */
  stopReason() {
    const rest = this.#native.rest();
    return { ...rest, threads: rest.threads.map((t) => this.thread(t)) };
  }

  /**
   * The threads that nothing can wake, as `[{thread, on}]`: each waits without a time limit for the object `on`, which no other
   * thread can reach, such as a future that the program lost.
   */
  leakedThreads() {
    return this.#native.leakedThreads().map((t) => ({ ...t, thread: this.thread(t.thread) }));
  }

  /** A line for each thread: its name, what it waits for, and where it is. */
  where() {
    return this.#native.threads().map((t) => {
      const call = this.#native.calls(t.id).find((c) => !isOfTheJdk(c.class));
      const at = call ? ` at ${call.class}.${call.method}${call.line ? ":" + call.line : ""}` : "";
      return `${t.name}: ${t.canGo ? "can go" : t.state ?? "waits"}${t.on ? " on " + t.on : ""}${at}`;
    }).join("\n");
  }

  /**
   * The world's own state at a path, as `machines/0/processes/0/threads`. Of a list or a map with more than `limit` entries the
   * first come, as `{"...": "5000 entries", first: [...]}`; `Infinity` gives all.
   */
  state(path = "", depth = 2, limit = 100) {
    return this.#native.state(path, depth, limit);
  }

  changesSince(before) {
    return this.#native.changesSince(before.native);
  }

  observe(on = true) {
    this.#native.observe(on);
  }

  /**
   * Looks for data races from now on. A world with a history doesn't need it. With packages or classes, such as `["org.example.cache"]`,
   * only accesses by their methods and accesses to their objects are noted, which takes much less memory.
   *
   * includePotential: also find the pairs that only the order of a lock kept apart: `potentialRaces` of `conflicts`.
   * exclusiveCalls: methods that only one thread at a time may call on an object, such as `["org.example.Ring.poll"]`, or a class for all
   * its methods. Two such calls that nothing orders are listed as a race of two calls. Methods in an array of their own exclude each other.
   */
  detectRaces(on = true, packages = [], { includePotential = false, exclusiveCalls = [] } = {}) {
    this.#native.detectRaces(on, packages, includePotential);
    for (const methods of exclusiveCalls) this.#native.addExclusiveCalls([methods].flat());
  }

  /**
   * The data races and the updates that can be lost: `{races: [{name, times, first, second}], potentialRaces, lostUpdates:
   * [{name, load, store, other}]}`, with each access as `{thread, name, op, location, step}`. With a history they are those of the whole run up to
   * now, which is done again for it, several times more slowly; without, those since `detectRaces`. `potentialRaces`
   * is empty unless this call or `detectRaces` asked for it.
   */
  conflicts({ includePotential = false } = {}) {
    return this.#native.conflicts(includePotential);
  }

  /**
   * What orders two accesses of this world, given as `accessLog`, `races` and `lostUpdates` have them, in either order: the locks,
   * volatile accesses, compare-and-swaps and thread starts by which the second thread came after the first access, as `[{thread, name,
   * event, location, step}]`. Empty if one thread did both. Null if nothing orders them: then they can be a data race. Needs
   * `history = true`; the run is done again for it.
   */
  happensBefore(first, second) {
    if (second.step < first.step) [first, second] = [second, first];
    return this.#native.happensBefore(first.thread, first.step, second.thread, second.step);
  }

  /**
   * Each load and store of these fields since the history began, such as `["Till.balance"]` or `["store Till.balance"]`: `[{place,
   * thread, name, kind, location, step, loaded, stored, isStale}]`. `loaded` and `stored` are text, or null. A stale load gave an
   * older value than the last store's. Needs `history = true`.
   */
  accessLog(places) {
    return this.#native.accessLog(places);
  }

  /**
   * What threads read from connections and wrote to them, the oldest first: `[{thread, name, location, step, local, remote, sent,
   * data}]`. Of the whole run up to now with a history, which is done again for it, without what servers of the script did; else since
   * `observe`.
   */
  traffic() {
    return this.#native.traffic();
  }

  /**
   * The sockets of all machines: `{machine, number, process, kind, state, local, remote, peer, acceptQueue, backlog, recvBuffered,
   * recvDatagrams, recvBufferFree, sendPending, finReceived, outputShutDown, blockedReaders, blockedWriters, selectedForRead,
   * selectedForWrite}`.
   */
  sockets() {
    const threads = (all) => all.map((id) => this.thread(id));
    return this.#native.sockets().map((s) => ({ ...s, blockedReaders: threads(s.blockedReaders), blockedWriters: threads(s.blockedWriters) }));
  }

  /** What was sent and has not arrived: `[{sender, receiver, protocol, flags, data, arrives, machine, socket}]`, `arrives` in nanoseconds. */
  inFlight() {
    return this.#native.inFlight();
  }

  /** The monitors that a thread owns, is blocked entering, or waits on. */
  monitors() {
    const thread = (who) => who && this.thread(who.join("/"));
    return this.#native.monitors().map((l) => ({
      process: this.machine(l.machine).process(l.process),
      object: l.object,
      owner: thread(l.owner),
      virtualOwner: l.virtual_owner,
      entryCount: l.entry_count,
      blocked: l.blocked.map(thread),
      waiting: l.waiting.map(thread),
    }));
  }

  races() {
    return this.conflicts().races;
  }

  /**
   * The pairs of accesses that would be data races if the threads had taken a lock in another order: it guards neither access, or only
   * one, but in this run one thread took it after the other. A thread can still wait for the other in a way that this doesn't
   * see, so check each pair. Without a history, those since `detectRaces(true, [], { includePotential: true })`.
   */
  potentialRaces() {
    return this.conflicts({ includePotential: true }).potentialRaces;
  }

  lostUpdates() {
    return this.conflicts().lostUpdates;
  }

  /** Whether what is done can be gone back over. */
  get history() {
    return this.#native.history;
  }

  set history(on) {
    this.#native.history = on;
  }

  undo() {
    return this.#native.undo();
  }

  /** Back by so many steps, or to where the history began. */
  reverseSteps(steps) {
    this.#native.reverseSteps(steps);
  }

  /** On by so many steps through what was gone back over, or to its end. */
  replaySteps(steps) {
    this.#native.replaySteps(steps);
  }

  /** How many steps there are to go back over. */
  get steps() {
    return this.#native.steps;
  }

  redo() {
    return this.#native.redo();
  }

  /** Back to the last time that a thread stood at one of the points: that thread, or null and nothing has changed. */
  reverseContinue(...points) {
    const id = this.#native.reverseContinue(points.flat());
    return id && this.thread(id);
  }

  /** On through what was gone back over, to the next time that a thread stands at one of the points; or to its end, and null. */
  replayContinue(...points) {
    const id = this.#native.replayContinue(points.flat());
    return id && this.thread(id);
  }

  /**
   * Each time from now to the end of the history that a thread stands at one of the points: `[{steps, thread, name, point, about,
   * calls}]`, up to `most`. The world stays where it is.
   */
  hits(points, { most = 10_000 } = {}) {
    points = list(points);
    return this.#native.hits(points, most).map((p) => ({ ...p, point: points[p.point] }));
  }

  /** What was done since the history began, a line for each. */
  script() {
    return this.#native.script();
  }

  replay(lines) {
    this.#native.follow(typeof lines === "string" ? lines.split("\n").filter((l) => l.trim()) : lines);
  }
}

export const isOfTheJdk = (name) => /^(java|javax|jdk|sun|com\.sun)\./.test(name);

function pointsOf(until) {
  if (until instanceof Map) return [...until].flatMap(([t, all]) => list(all).map((at) => ({ at, threads: [t.id] })));
  return list(until).map((at) => ({ at, threads: [] }));
}

/** One connection that a server has accepted. */
export class Connection {
  constructor(server, file, number) {
    Object.assign(this, { server, file, number, isOpen: true, holding: false, held: [], log: [] });
  }

  /** Sends bytes or a text, or keeps it back in `held` while `holding` is true. */
  send(data) {
    const bytes = typeof data === "string" ? new TextEncoder().encode(data) : data;
    if (this.holding) return void this.held.push(bytes);
    this.log.push(["out", bytes]);
    this.server.act("write", this.file, latin(bytes), "");
  }

  /** Sends the first of what was kept back, all of it without a count. */
  release(count = this.held.length) {
    const { holding } = this;
    this.holding = false;
    for (const bytes of this.held.splice(0, count)) this.send(bytes);
    this.holding = holding;
  }

  close() {
    if (this.isOpen) this.server.act("close", this.file);
    this.isOpen = false;
  }
}

const latin = (bytes) => Array.from(bytes, (b) => String.fromCharCode(b)).join("");

/** A server that the script plays: see `World.server`. */
export class Server {
  constructor(world, port, { machine, name = "server", onConnect, onData, onClose } = {}) {
    Object.assign(this, { world, port, onConnect, onData, onClose, connections: [] });
    this.machine = machine ?? world.machine(name);
    this.process = world.native.addScripted(this.machine.number, name);
    this.listener = this.act("socket");
    this.act("bind", this.listener, port);
    this.act("listen", this.listener);
    this.watcher = this.act("watcher");
    this.act("watch", this.watcher, this.listener);
    world.native.waitsOn(this.machine.number, this.process, this.watcher);
  }

  get address() {
    return this.machine.address;
  }

  /** A call of its process to the system. undefined: it would have to wait, and nothing has happened. */
  act(call, ...words) {
    const got = this.world.native.act(this.machine.number, this.process, call, words.map(String));
    if (!got) return undefined;
    const [first] = got.words;
    if (got.kind === "error") throw new Error(`${call}: ${first}`);
    if (got.kind === "bytes") return Uint8Array.from(first, (c) => c.charCodeAt(0));
    return got.kind === "nothing" ? null : Number(first);
  }

  /** Accepts who waits for it and reads what has arrived. Runs call it. */
  serve() {
    this.world.native.woken(this.machine.number, this.process);
    for (let file; (file = this.act("accept", this.listener)) !== undefined; ) {
      this.act("watch", this.watcher, file);
      const connection = new Connection(this, file, this.connections.length);
      this.connections.push(connection);
      this.onConnect?.(connection);
    }
    for (const c of [...this.connections]) {
      while (c.isOpen) {
        let data;
        try {
          data = this.act("read", c.file, 1 << 20, "");
        } catch {
          break;
        }
        if (data === undefined) break;
        if (!data.length) {
          c.close();
          this.onClose?.(c);
          break;
        }
        c.log.push(["in", data]);
        this.onData?.(c, data);
      }
    }
  }
}

/** How a run ended. `reason`: "reached" a point, "idle", "blocked", "limit", or "scripted" when a server without anybody who plays it
 * has something to do. */
export class Ended {
  constructor(world, ended, points) {
    this.reason = ended.reason;
    this.thread = ended.thread ? world.thread(ended.thread) : null;
    this.point = ended.point === null ? null : points[ended.point].at;
    this.steps = ended.steps;
    this.seconds = ended.seconds;
    this.stepsByThread = ended.stepsByThread.map((t) => ({ thread: world.thread(t.thread), steps: t.steps }));
    this.held = ended.held.map((t) => world.thread(t));
    this.diagnostics = ended.diagnostics;
  }

  toString() {
    const at = this.reason === "reached" ? ` ${this.point} (${this.thread.name})` : "";
    return `${this.reason}${at} after ${this.steps} steps` + this.diagnostics.map((d) => "; " + d).join("");
  }
}

/** One machine. What concerns a program is of its first process, or of the one that `process` gives. */
export class Machine {
  constructor(world, number, processNumber = 0) {
    Object.assign(this, { world, number, processNumber });
  }

  process(number) {
    return new Machine(this.world, this.number, number);
  }

  /** Starts another JVM on the machine. */
  java(options) {
    return this.process(this.world.native.javaOn(this.number, options));
  }

  get name() {
    return this.world.native.machines()[this.number].name;
  }

  get threads() {
    return this.world.threads.filter((t) => t.id.startsWith(`${this.number}/${this.processNumber}/`));
  }

  get main() {
    return this.world.thread(`${this.number}/${this.processNumber}/0`);
  }

  thread(name) {
    const found = this.threads.find((t) => t.name === name);
    if (!found) throw new Error(`no thread is called ${name}: there are ${this.threads.map((t) => t.name).join(", ")}`);
    return found;
  }

  /** The thread with this name at its very beginning; whoever isn't held runs until then. */
  begin(name, options = {}) {
    return this.beginAll([name], options)[0];
  }

  /** The threads with these names, each held at its very beginning until all have begun. */
  beginAll(names, { hold, maxSteps } = {}) {
    const begun = new Map();
    while (begun.size < names.length) {
      const until = names.filter((n) => !begun.has(n)).map((n) => `begins ${n}`);
      const ended = this.world.run({ until, hold: [...list(hold), ...begun.values()], maxSteps });
      if (ended.reason !== "reached") throw new Error(`${until.map((u) => u.slice(7)).join(", ")} didn't begin: ${ended}`);
      begun.set(ended.thread.name, ended.thread);
    }
    return names.map((n) => begun.get(n));
  }

  /** The exit status, or null while it runs. */
  get status() {
    return this.world.native.status(this.number, this.processNumber) ?? null;
  }

  get console() {
    return this.world.native.console(this.number);
  }

  sendInput(text) {
    this.world.native.typeText(this.number, text);
  }

  get address() {
    return this.world.native.address(this.number);
  }

  /** The power fails and the machine starts again, with what the disk had by then. */
  failPower() {
    this.world.step(`power ${this.number}`);
  }

  /** Bytes used, their peak, the limit (null: none), and `allocationStats`: [objects, bytes] allocated for each class since the start. */
  get heapUsage() {
    const { allocation_stats: allocationStats, ...usage } = this.world.native.heapUsage(this.number, this.processNumber);
    return { ...usage, allocationStats };
  }

  /** Processor cycles, and both clocks in nanoseconds. */
  get clock() {
    const c = this.world.native.clock(this.number);
    return { cycles: c.cycles, hertz: c.hertz, cyclesPerStep: c.cycles_per_step, monotonic: c.monotonic, wallClock: c.wall_clock };
  }

  /**
   * The files at and under a directory, sorted by path, as programs see them and as a power failure now would leave them: `[{path,
   * inode, type, mode, links, size, modified, dirtyPages, isDurable, durableSize, isUnlinked}]`. Not those of the JDK.
   */
  listFiles(directory = "/") {
    return this.world.native.listFiles(this.number, directory);
  }

  /** In nanoseconds. */
  get diskLatency() {
    return this.world.native.diskLatency(this.number);
  }

  look(component) {
    return this.world.native.look(component, this.number);
  }

  get files() {
    return this.world.native.files(this.number);
  }

  readFile(path) {
    return this.world.native.file(this.number, path) ?? null;
  }

  writeFile(path, contents) {
    this.world.native.put(this.number, path, typeof contents === "string" ? new TextEncoder().encode(contents) : contents);
  }

  staticField(name) {
    const v = this.world.native.staticField(this.number, this.processNumber, name);
    if (v === undefined) throw new Error(`${name}: no loaded class has this static field`);
    return this.valueOf(v);
  }

  staticFields(className) {
    const all = this.world.native.statics(this.number, this.processNumber, className);
    return Object.fromEntries(all.map((v) => [v.name, this.valueOf(v)]));
  }

  /** How each thread sees a static field ("Till.balance"), or an object's field or element: `{name, address, isVolatile, inMemory, threads}`. */
  views(of, part) {
    const [name, at] = this.#place(of, part);
    const v = this.world.native.views(this.number, this.processNumber, name, at);
    if (!v) throw new Error(`nothing is there: ${name}`);
    return this.#seen(v);
  }

  /** The same of what is at an address, such as those that `referencesTo` gives; null if no field and no element is there. */
  viewsAt(address) {
    const v = this.world.native.viewsAt(this.number, this.processNumber, address);
    return v && this.#seen(v);
  }

  /**
   * The views of every field and element that the threads may see differently at this moment, by address: some thread has a store
   * to it that others cannot see yet, or may still load an older value.
   */
  pendingViews() {
    return this.world.native.pendingViews(this.number, this.processNumber).map((v) => this.#seen(v));
  }

  /** The bytes at an address as they are in memory, as a `Uint8Array`. Stores that have not reached memory are not included. */
  readMemory(address, size) {
    return this.world.native.readMemory(this.number, this.processNumber, address, size);
  }

  /** The processor architecture as `os.arch` names it: "amd64". */
  get architecture() {
    return this.world.native.architecture(this.number, this.processNumber)[0];
  }

  /** The memory model: "plain", "x86", "arm" and so on. */
  get memoryModel() {
    return this.world.native.architecture(this.number, this.processNumber)[1];
  }

  /** The addresses of the static fields, fields and elements in memory that have a reference to an object, at the most so many. */
  referencesTo(object, most = 100) {
    return this.world.native.referencesTo(this.number, this.processNumber, object.address, most);
  }

  #seen(v) {
    const threads = v.threads.map((t) => ({
      thread: this.world.thread(t.id),
      mayLoad: t.mayLoad.map((x) => this.valueOf(x)),
      pendingStores: t.stores.map((x) => x && this.valueOf(x)),
    }));
    return { ...v, inMemory: this.valueOf(v.inMemory), threads };
  }

  /** `change("Till.balance", 3)`, `change(object, "name", "x")`. */
  change(of, ...rest) {
    const [name, at] = this.#place(of, rest.length > 1 ? rest[0] : undefined);
    this.world.native.change(this.number, this.processNumber, name, at, rest.at(-1));
  }

  /** Who stored it last, if the world was observed then. */
  lastWriter(of, part) {
    const [name, at] = this.#place(of, part);
    return this.world.native.lastWriter(this.number, this.processNumber, name, at) ?? null;
  }

  /**
   * `{bytecodeIndex, codeIndex, line, text}` for each instruction of a method. `bytecodeIndex` is its number as `javap -c` has
   * it, that of the point `Main.run@16`: several can have the same one. `codeIndex` counts the engine's own.
   */
  disassemble(method) {
    return this.world.native.disassemble(this.number, this.processNumber, method);
  }

  code(method) {
    return this.world.native.code(this.number, this.processNumber, method);
  }

  #place(of, part) {
    return typeof of === "string" ? [of, undefined] : [String(part), of.address];
  }

  /** A native value as JavaScript's: null, a number, a text, true or false, or a JavaObject. */
  valueOf(v) {
    if (v.kind !== "reference") return v.value;
    if (Number(v.value) === 0) return null;
    const o = this.world.native.objectAt(this.number, this.processNumber, Number(v.value));
    return o?.kind === "string" ? o.value : new JavaObject(this, Number(v.value));
  }

  toString() {
    return `machine ${this.number}`;
  }
}

/** An object of the program's, as it is now: `className`, `fields` by their names, or `elements` of an array. */
export class JavaObject {
  constructor(machine, address) {
    Object.assign(this, { machine, address });
  }

  #read() {
    const o = this.machine.world.native.objectAt(this.machine.number, this.machine.processNumber, this.address);
    if (!o) throw new Error(`no object is at ${this.address} any more`);
    return o;
  }

  get className() {
    return this.#read().class;
  }

  get fields() {
    const o = this.#read();
    return o.kind === "object" ? Object.fromEntries(o.value.map((v) => [v.name, this.machine.valueOf(v)])) : {};
  }

  get elements() {
    const o = this.#read();
    return o.kind === "array" ? o.value.map((v) => this.machine.valueOf(v)) : [];
  }

  get(part) {
    return typeof part === "number" ? this.elements[part] : this.fields[part];
  }

  toString() {
    return `${this.className}@${this.address}`;
  }
}

/** A thread, as it is now. */
export class Thread {
  constructor(world, id) {
    Object.assign(this, { world, id });
  }

  get #known() {
    return this.world.native.threads().find((t) => t.id === this.id);
  }

  get machine() {
    const [m, p] = this.id.split("/").map(Number);
    return new Machine(this.world, m, p);
  }

  get name() {
    return this.#known?.name ?? this.id;
  }

  get state() {
    return this.#known?.state ?? "TERMINATED";
  }

  get canGo() {
    return this.#known?.canGo ?? false;
  }

  get isGone() {
    return this.world.native.isGone(this.id);
  }

  get pendingStores() {
    return this.#known?.stores ?? 0;
  }

  /** The step that it is about to do, in words. */
  get nextStep() {
    return this.world.describe(this.id).replace(/^\S+ /, "");
  }

  /** What it is in, the innermost call first, each with `locals` by their names. */
  get calls() {
    const { machine } = this;
    return this.world.native.calls(this.id).map((c) => ({
      ...c, locals: Object.fromEntries(c.locals.map((v) => [v.name, machine.valueOf(v)])),
    }));
  }

  /**
   * The `{type, value}` of a Java expression in one of its active calls (0 is the innermost), such as `list.size() > 3`. The methods
   * that it calls run in a copy of the world, where all other threads stand still: this world does not change, and a returned object
   * belongs to the copy. `variables` provides more variables.
   */
  evaluate(expression, { call = 0, variables = {} } = {}) {
    const world = this.world.copy();
    const { type, ...v } = world.native.evaluate(this.id, call, expression, variables);
    return { type, value: world.thread(this.id).machine.valueOf(v) };
  }

  isAt(point) {
    return this.world.native.isAt(this.id, point);
  }

  /** Its next step, or so many. */
  step(times = 1) {
    for (let n = 0; n < times; n++) this.world.step(this.id);
    return this;
  }

  /**
   * Throws an exception where it stands, in place of the instruction it stands before. At the start of a method, the method throws it
   * and does nothing; of a `synchronized` one, after it has taken the lock. `exception` is the full name of a class that the method can
   * load, made by its constructor that takes a message, or by the one without parameters.
   */
  throwException(exception, message) {
    if (this.canGo && /^(try )?lock /.test(this.nextStep)) this.step();
    const { isGone, nextStep } = this, step = `throw ${this.id}/${exception}${message === undefined ? "" : `: ${message}`}`;
    if (!this.world.native.step(step)) throw new Error(`cannot throw ${exception} here: ${isGone ? "the thread is gone" : nextStep}`);
    return this;
  }

  /**
   * Returns from the method that it is in, without the rest of it: at the start of a method, the call does nothing. `value` is a number,
   * a BigInt, a boolean, a text or null; without one it is null, 0 or false. The lock of a `synchronized` method is released, or not
   * taken; `finally` blocks don't run, and it can't return from within a `synchronized` block.
   */
  forceReturn(value) {
    this.world.native.forceReturn(this.id, value);
    return this;
  }

  /**
   * At the start of a method: makes this call twice, with the same arguments, and goes on with what the second returns. If the first
   * throws, there is no second. Not for constructors.
   */
  repeatCall() {
    this.world.native.repeatCall(this.id);
    return this;
  }

  /** It alone, until it stands at one of the points. */
  until(points, { nextHit = false, maxSteps = 10_000_000 } = {}) {
    const ended = this.world.run({ until: points, only: [this], nextHit, maxSteps, seconds: 0 });
    if (ended.reason !== "reached") throw new Error(`${this.name} didn't come to ${list(points).join(" or ")}: ${ended}`);
    return this;
  }

  /** It alone, to its next line: "over" what it calls, "into" that, or "out" to its caller. False: it waits or is gone first. */
  nextLine(how = "over", { without = [] } = {}) {
    if (!this.world.native.calls(this.id).length && !this.isGone) this.step();
    return this.world.native.nextLine(this.id, how, without);
  }

  /** Back to where the line before began: "over" the calls in between, or "into" the last of them. False: there is none. */
  reverseNextLine(how = "over", { without = [] } = {}) {
    return this.world.native.lineBack(this.id, how, without);
  }

  /** Goes back to where the call that it is in was made. */
  reverseStepOut() {
    return this.world.native.callBack(this.id);
  }

  reverseStep() {
    return this.world.native.stepBack(this.id);
  }

  /**
   * On through what was gone back over, with all that other threads did there, to its next line, as `nextLine` has it. False: it
   * doesn't come to one, and the world is at the end of its history.
   */
  replayNextLine(how = "over", { without = [] } = {}) {
    return this.world.native.replayNextLine(this.id, how, without);
  }

  /** The same, to where it has returned from the call that it is in. */
  replayStepOut() {
    return this.replayNextLine("out");
  }

  /** The same, to where it stands before its next step. */
  replayStep() {
    return this.world.native.replayStep(this.id);
  }

  /** Defers the load or store that it stands before, as the machine's memory allows. */
  defer() {
    return this.#may(`later ${this.id}`, "can't defer");
  }

  /** Its load gives the value from so many writes ago, as the machine's memory allows. */
  loadOlder(back = 1) {
    return this.#may(`older ${this.id}/${back}`, "can't get an older value of");
  }

  /** The operation it stands before fails: a system call with an error such as "EIO". */
  fail(error = "") {
    return this.#may(`fail ${this.id}${error && "/" + error}`, "can't fail at");
  }

  /** Its read or write transfers at the most so many bytes. */
  shortIo(count) {
    return this.#may(`short ${this.id}/${count}`, `can't transfer only ${count} bytes in`);
  }

  /** Its system call takes this many seconds, and has its effect at the end of them. */
  delay(seconds) {
    return this.#may(`delay ${this.id}/${Math.round(seconds * 1e9)}`, "is not at a system call:");
  }

  /** Ends its park or `Object.wait` for no reason, as Java allows. */
  spuriousWakeup() {
    return this.#may(`wake ${this.id}`, "doesn't wait:");
  }

  get possibleErrors() {
    return this.world.native.possibleErrors(this.id);
  }

  #may(step, what) {
    if (!this.world.native.step(step)) throw new Error(`${this.name} ${what} ${this.nextStep}`);
    return this;
  }

  /** It alone, until it waits or is gone. */
  runAlone() {
    return this.world.run({ only: [this], seconds: 0 });
  }

  toString() {
    return `${this.name} (${this.id})`;
  }
}
