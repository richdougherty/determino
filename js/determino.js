// determino for JavaScript: emulated machines that run Java programs one step at a time, in the order that the script says.
// The names are those of the Python library, written as JavaScript has them. `README.md` has an example.
import load, { initSync, World as Native, Jdk, version, classFile, useExpressionCompiler } from "./pkg/determino_js.js";

export { load, initSync, Jdk, version, classFile, useExpressionCompiler };

/** A policy as text. A seed for everything comes first, so that it doesn't undo the others. */
const policyWords = (policy) => {
  if (typeof policy === "string") return policy;
  const { chaos, priorities = {}, ...parts } = policy, word = (name) => name.replace(/[\s%]/g, (c) => `%${c.charCodeAt(0).toString(16)};`);
  return [
    ...(chaos === undefined ? [] : [`chaos=${chaos}`]),
    ...Object.entries(parts).filter(([, value]) => value !== undefined).map(([name, value]) => `${name}=${value ?? "none"}`),
    ...Object.entries(priorities).map(([name, n]) => `priority=${word(name)}:${n}`),
  ].join(" ");
};

/** The way in which the method of this class is inlined; 0, which leaves the call a call, if there is none. */
const wayForClass = (name, what) => {
  const ways = what.slice(what.lastIndexOf(": 1 ") + 2).split(", ").map((way) => [parseInt(way), way.slice(way.indexOf(" ") + 1)]);
  // OpenJ9 always has a call for objects of other classes.
  for (const wanted of [name, `${name} or a call`]) {
    const found = ways.find(([, of]) => of === wanted || of.endsWith(`.${wanted}`));
    if (found) return found[0];
  }
  return 0;
};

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

  /**
   * @param {Uint8Array} bytes
   */
  static load(bytes) {
    return new World(Native.load(bytes));
  }

  /**
   * The world that a world file describes, such as `{"format": 1, "machines": [{"main": "Till", "class_path": ["classes"]}]}`. See
   * `docs/reference/world-file.md`. `files` has all that its paths lead to, each by its path from there: `{"classes/Till.class": bytes}`.
   * `settings` override those of the file's only machine, by the file's names: `{ memory: "x86" }`.
   * @param {string | object} file its text, or what is parsed from it
   * @param {Jdk} jdk
   * @param {Record<string, Uint8Array | string>} [files]
   * @param {Record<string, any>} [settings]
   */
  static fromFile(file, jdk, files = {}, settings = {}) {
    return new World(Native.fromFile(typeof file === "string" ? file : JSON.stringify(file), jdk, { files }, JSON.stringify(settings)));
  }

  save() {
    return this.#native.save();
  }

  /** An independent copy. It has the servers of the script, too: `server.on(copy)`. */
  copy() {
    const copy = new World(this.#native.copy());
    for (const [process, server] of this.#servers) copy.#servers.set(process, server.copied(copy));
    return copy;
  }

  /** The server of this world that runs in this process. */
  serverOf(process) {
    return this.#servers.get(process);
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
   * `jvm`, `arguments`, `options`, `environment`, `processors`, `user`, `workingDirectory`, `seed`, `gc`, `disk`, `pace`, `heap`, `stack`, `bits`, `ipv6`,
   * `quirks`, `name`, `start`, `startTime` (what the wall clock says at first, a `Date` or text such as "2028-02-29T23:59:50Z"; by default
   * 2026-01-01T00:00:00Z, never the real time).
   * @param {Jdk} jdk
   * @param {{main: string, files?: Record<string, Uint8Array>, [option: string]: any}} options
   */
  java(jdk, options) {
    return this.machine(this.#native.java(jdk, options?.startTime ? { ...options, startTime: timeText(options.startTime) } : options));
  }

  /** The machine with this number, or a new one with this name and nothing running on it. */
  machine(numberOrName) {
    const n = typeof numberOrName === "number" ? numberOrName : this.#native.machine(numberOrName ?? "");
    return new Machine(this, n);
  }

  /**
   * @returns {Machine[]}
   */
  get machines() {
    return this.#native.machines().map((_, n) => new Machine(this, n));
  }

  /**
   * A server that the script plays, on a machine of its own (`machine` puts it on another). `handlers`: `onConnect(connection)`,
   * `onData(connection, bytes)`, `onClose(connection)`; they answer with `connection.send`. `server.address` is what the
   * program connects to. A copy of the world has the server, too (`server.on(copy)`), with the same handlers: what they keep
   * outside of `connection` is shared by all copies.
   * @param {number} port
   * @param {{machine?: Machine, name?: string, onConnect?: (connection: Connection) => void, onData?: (connection: Connection, bytes: Uint8Array) => void, onClose?: (connection: Connection) => void}} [handlers]
   * @returns {Server}
   */
  server(port, handlers = {}) {
    const server = new Server(this, port, handlers);
    this.#servers.set(server.id, server);
    return server;
  }

  /**
   * Connects to a server in this world, with the script as the client: `world.connectClient(7000).requestText("PING\r\n")`. The server
   * has to listen already: run its program first. The client is a process on the server's own machine, so that a server that listens
   * only on 127.0.0.1 is reached too. `machine`: that of the server, if the world has several.
   * @param {number} port
   * @param {{machine?: Machine, name?: string}} [options]
   */
  connectClient(port, { machine, name = "client" } = {}) {
    const { machines } = this;
    if (!machine && machines.length !== 1) throw new Error(`the world has ${machines.length} machines; pass machine, the one with the server`);
    machine ??= machines[0];
    const process = this.#native.addScripted(machine.number, name), at = [machine.number, process];
    this.#native.leave(...at, "connect", [actOf(this, at, "socket"), "", port].map(String));
    this.run({ hold: "time", maxSteps: MOST_OF_A_REQUEST });
    const got = this.#native.answer(...at);
    if (!got) throw new Error(`connect: port ${port} has not answered`);
    if (got.kind === "error") throw new Error(`connect: ${got.words[0]}: ${whoListens(this, machine, port)}`);
    return new Client(this, at, Number(got.words[0]));
  }

  /**
   * The threads that live, on all machines.
   * @returns {Thread[]}
   */
  get threads() {
    return this.#native.threads().map((t) => this.thread(t.id));
  }

  /**
   * By its number, such as "0/0/1", or by its name.
   * @param {string} idOrName
   * @returns {Thread}
   */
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
   * Runs, by the world's `policy`, until a thread stands at a point, or nothing else can happen.
   *
   * until: a point (`"Till.pay"`, `"Till.pay:12"`, `"store Till.balance"`...), several, or a Map from threads to points.
   * hold: threads, their names or patterns such as "pool-*", and "disk", "network" or "time".
   * holdAt: points as for `until`; a thread that reaches one of them stands still from then on, and `held` of the result lists them.
   * nextHit: true, or the threads that go on from a point where they stand already.
   * policy: what this run does wherever nothing here says it, as `world.policy`. chaos: a seed, short for `{ policy: { chaos: seed } }`.
   * only, maxSteps, seconds: as in Python. `maxSteps: Infinity` for no limit, here and in the other methods with `maxSteps`.
   */
  run(options = {}) {
    return this.#run(options);
  }

  #run(options, passing = {}) {
    if (typeof options === "string" || Array.isArray(options) || options instanceof Map) options = { until: options };
    const { until, hold, holdAt, only, maxSteps = 1_000_000_000, seconds, policy, chaos, nextHit = false } = options;
    if (policy !== undefined && chaos !== undefined) throw new Error("specify either policy or chaos: { policy: { chaos: SEED, threads: \"round-robin\" } } changes single parts of chaos");
    const words = chaos === undefined ? policy === undefined ? undefined : policyWords(policy) : policyWords({ chaos });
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
    const since = this.machines.map((m) => m.clock.cycles);
    for (;;) {
      const ended = this.#native.run({
        points, hold: held, holdNamed: named, only: list(only).map((t) => t.id), maxSteps: maxSteps - steps, policy: words,
        seconds: parts.has("time") ? 0 : seconds, since, ...passing,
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

  /**
   * Lets this much time go by on all machines, and runs the program meanwhile. Time stops at each event on the way (`pendingEvents`): threads
   * run as in `run`, and time goes on when nothing else can happen. At the end, the clocks of all machines have advanced by this much, unless
   * the run ended early: see `Ended.reason`.
   * @param {number} seconds
   * @param {{hold?: any, maxSteps?: number, drift?: Map<Machine, number>}} [options] `drift`: machines whose clocks run fast meanwhile, each by
   * how many parts per million, or slow if negative. It holds for this call only.
   * @returns {Ended}
   */
  advanceTime(seconds, { hold, maxSteps, drift = new Map() } = {}) {
    const rates = this.machines.map(() => 0);
    for (const [machine, ppm] of drift) {
      if (!(ppm > -1_000_000 && ppm <= 1_000_000)) {
        throw new Error(`drift of ${machine.name}: ${ppm}: expected parts per million, above -1,000,000 and up to 1,000,000`);
      }
      rates[machine.number] = Math.round(ppm * 1000);
    }
    const ended = this.#run({ hold, seconds, maxSteps }, { drift: rates, usesUpTime: true });
    if (ended.reason === "idle" || ended.reason === "time") ended.seconds = seconds;
    return ended;
  }

  /**
   * Everything that waits for a clock, the next first: `{machine, seconds, kind, thread, description}` each. `seconds` is how long until it is
   * due, on its machine's clock. `kind` is "thread" if a wait, a sleep or a delayed call of `thread` ends; "data" or "datagram" if data
   * arrives; "reset" if a reset or a refusal of a connection arrives; "give-up" if the system stops sending again what gets no answer. What
   * is due already isn't included: `possibleSteps` has that.
   */
  pendingEvents() {
    return this.#native.pending().map((e) => ({
      machine: new Machine(this, e.machine), seconds: e.nanoseconds / 1e9, kind: e.kind, thread: e.thread && this.thread(e.thread),
      description: e.about,
    }));
  }

  /**
   * Moves the clocks of all machines forward by the same time, to when the first of `pendingEvents` is due, and returns that event; null if
   * nothing is pending. No thread runs: the event can happen from now on, by `run` or `step`.
   */
  advanceToNextEvent() {
    const [next = null] = this.pendingEvents();
    for (const step of this.#native.ticksToNext()) this.step(step);
    return next;
  }

  /** Everything that can happen next: `{step, about}` each. */
  possibleSteps() {
    return this.#native.possibleSteps();
  }

  /** The names of what a compile can choose, for `machine.compile`. */
  static get compileChoices() {
    return Native.choices();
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
   * @param {boolean} [on]
   * @param {string[]} [packages]
   * @param {{includePotential?: boolean, exclusiveCalls?: (string | string[])[]}} [options]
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
   * The loads since the history began that gave an older value than another thread had stored by then: `[{place, load, store, times}]`.
   * `load` and `store` are `{thread, name, kind, location, step, value}`: the load, and the last store before it, which it did not
   * see. Loads at one place that missed a store at one place are one entry. Needs `history = true`.
   */
  staleLoads() {
    return this.#native.staleLoads();
  }

  /**
   * The calls of a method that should be followed by a call of another and are not, such as a connection that is borrowed from a pool and
   * never given back, and the calls of the other that come once too often: `[{object, call, isRelease, earlier}]`. `call` is `{thread,
   * threadName, op, location, step}`, and so is `earlier`, the call that had released the object before, or null. The calls belong together
   * by the object that `acquire` returned, or else that it was called on. Needs `history = true`.
   */
  unpairedCalls(acquire, release) {
    return this.#native.unpairedCalls(acquire, release);
  }

  /**
   * The output of threads that had changed a file before, when a power failure would still have undone that change: `[{path, write,
   * destination, output, times}]`. `write` and `output` are `{thread, threadName, op, location, step}`; `destination` is `console` or the
   * addresses of a socket. Whether the output says anything about the file is for the reader to judge. The machine needs a file system
   * with rules for power failures. Needs `history = true`.
   */
  unsyncedOutputs() {
    return this.#native.unsyncedOutputs();
  }

  /**
   * The threads that wait for a notification that was already sent, when no thread was waiting: `[{thread, threadName, monitor, location,
   * notification}]`. `notification` is `{thread, threadName, op, location, step}`, with the op `notify`, also for `notifyAll`, or `signal`.
   * With `includeJdk`, also threads that wait inside a class of the JDK, such as a worker at an empty queue. Needs `history = true`.
   */
  missedNotifications({ includeJdk = false } = {}) {
    return this.#native.missedNotifications(includeJdk);
  }

  /**
   * The lock order inversions of the run: threads that acquire the same locks in different orders, which can end in a deadlock, also of a
   * run that did not: `[{acquisitions: [{held, acquired}], guard, times}]`, with one acquisition for each thread. `held` and
   * `acquired` are `{lock, thread, threadName, location, step, stack}`. With `includeGuarded`, also those that cannot deadlock
   * because the threads hold a common lock, `guard`. Needs `history = true`.
   */
  lockOrderInversions({ includeGuarded = false } = {}) {
    return this.#native.lockOrderInversions(includeGuarded);
  }

  /**
   * The files, sockets, selectors and pipes that the program can no longer close, since nothing that a thread or a static field can reach
   * has the object: `[{kind, name, thread, threadName, location, step, stack, machine, process, descriptor, hasEnded, isReachable,
   * isJdk}]`, with who opened each. After a process has ended, what was open at its end. With `all`, everything that is open, also for
   * the JDK itself. Needs `history = true`.
   */
  leakedFiles({ all = false } = {}) {
    return this.#native.leakedFiles(all);
  }

  /**
   * The history up to now, replayed in parts with `races`, `potentialRaces`, `staleLoads`, `leakedFiles`, `lockOrderInversions`, `missedNotifications`, `unsyncedOutputs`, `origins` (for `lastWriter` and `allocationSite`) or the `accessLog` of these places recorded.
   * So a page can show the progress, cancel, and use this world meanwhile, which does not change the result. Needs `history = true`.
   *
   *     const analysis = world.analyze({ races: true });
   *     while (!analysis.advance(1_000_000)) console.log(analysis.steps / analysis.totalSteps);
   *     console.log(analysis.world.conflicts());
   * @param {{races?: boolean, potentialRaces?: boolean, staleLoads?: boolean, leakedFiles?: boolean, lockOrderInversions?: boolean, missedNotifications?: boolean, unsyncedOutputs?: boolean, origins?: boolean, accessLog?: string | string[] | string[][]}} [options]
   */
  analyze({ races = false, potentialRaces = false, staleLoads = false, leakedFiles = false, lockOrderInversions = false, missedNotifications = false, unsyncedOutputs = false, origins = false, accessLog = [] } = {}) {
    const named = { races, "potential races": potentialRaces, "stale loads": staleLoads, "leaked files": leakedFiles, "lock order inversions": lockOrderInversions, "missed notifications": missedNotifications, "unsynced outputs": unsyncedOutputs, origins };
    const names = Object.keys(named).filter((name) => named[name]);
    if (!names.length && !list(accessLog).length) throw new Error("name what to analyze: races, potentialRaces, staleLoads, leakedFiles, lockOrderInversions, missedNotifications, unsyncedOutputs, origins or accessLog");
    return new Analysis(this.#native.analyze(names, list(accessLog)));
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
   * What became of all data that was sent, of the same time as `traffic`: `{flows, datagrams, text}`. `flows` has each direction of
   * each connection, `{sender, receiver, written, read, unread, inFlight, dropped}` in bytes. `datagrams` has each distinct one and how
   * often it was sent, failed to send, was received, and is pending: `{sender, receiver, data, sent, failed, received, pending,
   * isUndelivered}`. `text` is a report of both.
   */
  networkSummary() {
    return this.#native.networkSummary();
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

  /**
   * Tries the other orders of the two accesses of a race, a potential race or a lost update, and compares the outcomes: does it do harm?
   * Each order runs in a copy, in which one thread is held right before its access while the others go on; on ARM and POWER also with
   * the store deferred, and with an older value for the load. This world stays as it is.
   *
   *     world.history = true;
   *     world.run();
   *     const tried = world.tryRace(world.races()[0], (w) => (w.run(), w.machines[0].console));
   *
   * race: one of `races()`, `potentialRaces()` or `lostUpdates()`.
   * outcome: is given a copy, runs it on, and returns what is to be compared, as data. What it throws is an outcome as well.
   *
   * maxSteps: so many steps the others go on at the most while a thread is held.
   *
   * Call it on the world with a history that had the race. Or on a copy from before a plain `run()` in which it was found.
   *
   * Gives `{race, baseline, runs, different}`. Each of `runs` is `{thread, place, others, outcome, unreached}`: the thread that was held
   * and where, what the others did meanwhile, and what the run came to, or why the order was not reached. `different` has those
   * with another outcome than `baseline`, which is that without a thread held.
   */
  tryRace(race, outcome, { maxSteps = 1_000_000_000 } = {}) {
    return new Orders(this, race, outcome, maxSteps).tried();
  }

  /**
   * What runs do wherever the script leaves a choice, unless they are given a policy of their own. As text, such as
   * `quantum=100 network=delayed`; set it to that or to an object: `world.policy = { quantum: 100, network: "delayed" }`.
   *
   * chaos: a seed: each part at its last value below, but those that are given beside it.
   * threads: "round-robin", "random", "random-priority" or "random-quantum". quantum: the most steps of a turn; null: until the thread
   * blocks. With "random-priority", the average number of steps between two drops to the lowest priority.
   * priorities: numbers by name or pattern, `{ "pool-*": 2 }`: the highest that can run goes first; all others have 0.
   * memory: "per-round" or "random". network: "immediate", "delayed" or "random". disk: "on-idle" or "random".
   * transfers: "full" or "partial". wakeups: "normal" or "spurious". time: "on-idle" or "random". gc: "on-demand" or "random".
   * seed: of what is by chance.
   *
   * It goes with a copy and is saved with the world, but isn't part of the world's state.
   */
  get policy() {
    return this.#native.policy();
  }

  set policy(policy) {
    this.#native.setPolicy(policyWords(policy));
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

  /**
   * Names the current moment of the history, with a note and the thread to look at there. `save` saves the bookmarks with the history.
   * One that is ahead of the current moment is dropped when something else is done from here.
   * @param {string} name
   * @param {{note?: string, thread?: Thread | string}} [options]
   */
  bookmark(name, { note = "", thread } = {}) {
    this.#native.bookmark(name, note, thread && Uint32Array.from((thread.id ?? thread).split("/"), Number));
  }

  /** The bookmarks in the order of the history, including those ahead: `[{name, step, note, thread}]`. */
  get bookmarks() {
    return this.#native.bookmarks.map((b) => ({ ...b, thread: b.thread && this.thread(b.thread) }));
  }

  /** Rewinds or replays to a bookmark. False: there is none of this name. */
  goToBookmark(name) {
    return this.#native.goToBookmark(name);
  }

  deleteBookmark(name) {
    return this.#native.deleteBookmark(name);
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

  /** How many steps its threads have done since it began, as the `step` of an access counts them. */
  get stepsDone() {
    return this.#native.stepsDone;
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

  /**
   * When each thread ran, and what state it was in otherwise, from where the history began to its end:
   * `[{thread, name, spans: [{start, end, state}]}]`, with `start` and `end` in steps of the history. `state` is "RUNNING", or as
   * `Thread.State` names it.
   */
  timeline() {
    return this.#native.timeline();
  }

  /**
   * What a debugger shows of the whole history, as plain data that is the same in each language: "findings" (options `kinds`, and `calls`
   * for pairs of methods), "timeline", "profile" (option `every`), or "snapshot" (option `places`). `docs/reference/reports.md` has the
   * fields. Except for a snapshot, the history is replayed once. Findings can also come from the world of an `analyze` in parts.
   * @param {"findings" | "timeline" | "profile" | "snapshot"} name
   * @param {{kinds?: string[], calls?: [string, string][], every?: number, places?: string[]}} [options]
   */
  report(name, options = {}) {
    return JSON.parse(this.#native.report(name, JSON.stringify(options)));
  }

  /** The same as text: a chart with a line for each thread, `width` characters wide. */
  timelineText(width = 100) {
    return this.#native.timelineText(width);
  }

  /**
   * Where the steps of the whole history went, with one of every `every` steps looked at: see {@link Profile}. A step is not
   * time: code that takes many here may run quickly on a real JVM, whose compiler optimizes much of it out.
   */
  profile(every = 1009) {
    return new Profile(this.#native.profile(every));
  }

  /** What was done since the history began, a line for each. */
  script() {
    return this.#native.script();
  }

  replay(lines) {
    this.#native.follow(typeof lines === "string" ? lines.split("\n").filter((l) => l.trim()) : lines);
  }
}

/** Where the steps of a run went, made by `world.profile()`. */
export class Profile {
  /**
   * `[{thread, kind, calls, steps}]`, the most steps first. `calls` has the methods that the thread was in, the outermost
   * first; `kind` is "own", "load", "store", "swap", "fence", "lock", or "system".
   */
  samples;

  constructor(samples) {
    this.samples = samples;
  }

  /** How many steps there were, as far as the samples tell. */
  get steps() {
    return this.samples.reduce((n, s) => n + s.steps, 0);
  }

  /**
   * The steps for each key as a `Map`, the most first: by "self" (the steps of each method itself), "total" (with those of all
   * that it called), "thread", or "kind".
   */
  by(what = "self") {
    const keys = { self: (s) => s.calls.slice(-1), total: (s) => new Set(s.calls), thread: (s) => [s.thread], kind: (s) => [s.kind] }[what];
    if (!keys) throw new TypeError(`${JSON.stringify(what)} is not one of self, total, thread, kind`);
    const totals = new Map();
    for (const s of this.samples) for (const key of keys(s)) totals.set(key, (totals.get(key) ?? 0) + s.steps);
    return new Map([...totals].sort((a, b) => b[1] - a[1] || (a[0] < b[0] ? -1 : 1)));
  }
}

export const isOfTheJdk = (name) => /^(java|javax|jdk|sun|com\.sun)\./.test(name);

function pointsOf(until) {
  if (until instanceof Map) return [...until].flatMap(([t, all]) => list(all).map((at) => ({ at, threads: [t.id] })));
  return list(until).map((at) => ({ at, threads: [] }));
}

const PAST = "past the other access", FAR = "until they all wait";
/** So many steps of a thread between its load and its store are looked at. */
const MOST_BETWEEN = 100_000;

/** Brings about the other orders of two accesses, each in a copy of a world: for `World.tryRace`. */
class Orders {
  /** By the step of an access: the world right before it, and why its thread doesn't stand there, if so. */
  #before = new Map();
  #runs = [];

  constructor(world, race, outcome, maxSteps) {
    Object.assign(this, { world, race, outcome, maxSteps, name: race.name });
  }

  tried() {
    const { race } = this, { first, second } = race;
    if (first?.op === "call") throw new Error("tryRace takes races of fields and lost updates, not calls");
    try {
      const baseline = this.#using(this.world.copy(), (copy) => {
        copy.detectRaces(false);
        return this.#cameTo(copy);
      });
      if (race.load) {
        for (const how of [PAST, FAR]) this.#between(race, how);
      } else {
        // The run did `first` before `second`. The other way round needs `first` held. `second` held longer than it was lets what comes
        // after `first` happen before it, too.
        this.#held(first, second, PAST);
        this.#held(first, second, FAR);
        this.#held(second, first, FAR);
        this.#torn(first, second);
        this.#deferred(first, second);
        this.#older(first, second);
      }
      const plain = JSON.stringify(baseline), runs = this.#runs;
      return { race, baseline, runs, different: runs.filter((r) => !r.unreached && JSON.stringify(r.outcome) !== plain) };
    } finally {
      for (const { copy } of this.#before.values()) copy.free();
    }
  }

  #using(copy, does) {
    try {
      return does(copy);
    } finally {
      copy.free();
    }
  }

  #cameTo(copy) {
    try {
      return this.outcome(copy);
    } catch (e) {
      return String(e);
    }
  }

  #ran(held, place, others, copy, unreached = null) {
    this.#runs.push({ thread: held.name || held.thread, place, others, outcome: unreached ? null : this.#cameTo(copy), unreached });
  }

  /** In a copy of the world right before an access, with the thread that is to do it; nothing if it isn't reached. */
  #at(access, does) {
    const { copy, unreached } = this.#rightBefore(access);
    if (!unreached) this.#using(copy.copy(), (c) => does(c, c.thread(access.thread)));
  }

  #rightBefore(access) {
    if (!this.#before.has(access.step)) {
      const copy = this.world.copy();
      this.#before.set(access.step, { copy, unreached: this.#goesTo(copy, access) });
    }
    return this.#before.get(access.step);
  }

  #goesTo(copy, access) {
    // Nobody asks the copy for its races. With the notes for them it would take several times as long, and gigabytes.
    copy.detectRaces(false);
    const steps = access.step - 1 - copy.stepsDone;
    if (steps < 0) {
      if (!copy.history) {
        return "the world is already past the access; take a copy before the run that you watch, and call tryRace on that, or set history = true before that run";
      }
      copy.reverseSteps(-steps);
      if (copy.stepsDone !== access.step - 1) return "the access was before history = true";
    } else if (steps > 0) {
      // Up to here it is the run in which the race was seen, step for step, if that was a plain one.
      copy.run({ maxSteps: steps });
    }
    return isAboutTo(copy.thread(access.thread), this.name, access.op)
      ? null
      : "the thread is elsewhere at this step; the run that you watched wasn't a plain run() from this world; set history = true before it, and call tryRace on the world that ran";
  }

  #held(held, other, how) {
    const place = `before its ${held.op} at ${held.location}`, { copy, unreached } = this.#rightBefore(held);
    if (unreached) return this.#ran(held, place, how, copy, unreached);
    this.#at(held, (c, thread) => this.#ran(held, place, how, c, this.#othersGo(c, thread, other, how)));
  }

  #between({ load, store, other }, how) {
    const place = `between its load at ${load.location} and its store at ${store.location}`, { copy, unreached } = this.#rightBefore(load);
    if (unreached) return this.#ran(load, place, how, copy, unreached);
    // Between the load and the store the thread may still have the lock of the one, or already that of the other. It is held after the
    // load, or else after the first lock that it gives back with which the other gets past.
    this.#at(load, (c, thread) => {
      thread.step();
      for (let first; ; ) {
        const why = this.#using(c.copy(), (here) => {
          const why = this.#othersGo(here, here.thread(load.thread), other, PAST);
          if (!why && how === PAST) this.#ran(load, place, how, here);
          return why;
        });
        if (!why) return how === PAST ? undefined : this.#ran(load, place, how, c, this.#othersGo(c, thread, other, how));
        first ??= why;
        if (!this.#givesALockBack(thread, store)) return this.#ran(load, place, how, c, first);
      }
    });
  }

  /** On 32 bits, a half of a long is seen. */
  #torn(held, other) {
    this.#at(held, (c, thread) => {
      thread.step();
      // On x86 the half waits in the store buffer, behind the stores before it.
      while (canHappen(c, (s) => s === `drain ${thread.id}`)) c.step(`drain ${thread.id}`);
      if (!isAboutTo(thread, `${this.name}+4`, held.op)) return;
      this.#ran(held, `between the two halves of its ${held.op} at ${held.location}`, PAST, c, this.#othersGo(c, thread, other, PAST));
    });
  }

  /** ARM and POWER do a store after what follows it. */
  #deferred(held, other) {
    if (held.op !== "store") return;
    this.#at(held, (c, thread) => {
      if (!canHappen(c, (s) => s === `later ${thread.id}`)) return;
      thread.defer();
      const place = `defers its store at ${held.location}`;
      // The others see the store missing for as long as nothing forces it out, so the thread stops right before that. If it then has a
      // lock that the others need, they go on together with it.
      this.#using(asFarAsItIsLate(c, thread), (far) => {
        const late = far.thread(thread.id), why = this.#othersGo(far, late, other, PAST);
        if (why && !this.#othersGo(c, null, other, PAST) && isLate(c, thread)) return this.#ran(held, place, PAST, c);
        this.#ran(held, place, PAST, far, why && `the processor does the store at the latest before ${nextShown(late)}, and until then ${why}`);
      });
    });
  }

  /** The other side of what ARM and POWER do: the load, which came after the store, returns a value from before it. */
  #older(store, load) {
    if (store.op !== "store" || load.op !== "load") return;
    this.#at(load, (c, { id }) => {
      const steps = c.possibleSteps().map((s) => s.step), older = `older ${id}/`;
      const back = steps.filter((s) => s.startsWith(older)).map((s) => Number(s.slice(older.length))).sort((a, b) => a - b);
      if (!back.length && steps.includes(`later ${id}`)) {
        this.#ran(load, `loads a stale value at ${load.location}`, PAST, c, "no older value is available to it");
      }
      // The nearest one, and the one furthest back: a field that is stored in a loop has many.
      for (const n of new Set(back.length ? [back[0], back.at(-1)] : [])) {
        this.#at(load, (c, thread) => {
          thread.loadOlder(n);
          this.#ran(load, `loads a stale value (${n} store${n > 1 ? "s" : ""} older) at ${load.location}`, PAST, c);
        });
      }
    });
  }

  /** The others go on while the thread is held. Returns why they can't, or null. */
  #othersGo(copy, held, other, how) {
    if (how === FAR) {
      // Not on into the time: a program with a timer would never come to an end.
      const ended = copy.run({ hold: [...list(held), "time"], maxSteps: this.maxSteps });
      if (ended.reason === "limit") return `the others still ran after ${ended.steps} steps`;
      return ended.steps ? null : "nothing else can go on while it is held";
    }
    const passing = copy.thread(other.thread), who = other.name || "the other thread", line = other.location.split(" from ")[0];
    if (!/:\d+$/.test(line)) return `${who} has no line at ${other.location}`;
    const ended = copy.run({ until: new Map([[passing, line]]), hold: list(held), maxSteps: this.maxSteps });
    if (ended.reason !== "reached") return `${who} doesn't come to ${other.location}: ${ended}`;
    // The thread, which stands at the line, goes to the access itself and past it.
    for (let i = 0; i < 1000 && passing.canGo; i++) {
      const done = isAboutTo(passing, this.name, other.op);
      passing.step();
      if (!done) continue;
      if (isAboutTo(passing, `${this.name}+4`, other.op)) passing.step();
      return null;
    }
    return `${who} reached ${other.location} without accessing ${this.name}`;
  }

  /** Moves the thread on to right after the next lock that it gives back, unless its store comes first. */
  #givesALockBack(thread, store) {
    for (let i = 0; i < MOST_BETWEEN; i++) {
      if (!thread.canGo || isAboutTo(thread, this.name, store.op)) return false;
      const step = thread.nextStep;
      thread.step();
      if (step.startsWith("unlock ") || /^store .*Sync.*\.state = 0/.test(step)) return true;
    }
    return false;
  }
}

const canHappen = (world, which) => world.possibleSteps().some((s) => which(s.step));
const isLate = (world, thread) => canHappen(world, (s) => s.startsWith(`late ${thread.id}/`));

/** A copy in which the thread went on by itself, to right before the step that forces its deferred store out. */
function asFarAsItIsLate(world, thread) {
  const after = (steps) => {
    const copy = world.copy();
    if (steps) copy.run({ only: [copy.thread(thread.id)], maxSteps: steps });
    return copy;
  };
  const isLateAfter = (steps) => {
    const copy = after(steps), is = isLate(copy, thread);
    copy.free();
    return is;
  };
  let low = 0, high = 1;
  for (; high < MOST_BETWEEN && isLateAfter(high); high *= 2) low = high;
  while (high - low > 1) {
    const middle = Math.floor((low + high) / 2);
    if (isLateAfter(middle)) low = middle;
    else high = middle;
  }
  return after(low);
}

/** What a thread does next and where, such as `store Till.open = 1 at shop.Till.open:12`. */
function nextShown(thread) {
  if (thread.isGone) return "its end";
  const calls = thread.calls.filter((c) => c.line), shown = (c) => `${c.class}.${c.method}:${c.line}`;
  const own = calls.find((c) => !isOfTheJdk(c.class)), from = own && own !== calls[0] ? ` from ${shown(own)}` : "";
  return `${thread.nextStep}${calls.length ? ` at ${shown(calls[0])}` : ""}${from}`;
}

/** Whether a thread's next step is this access of this field or element. */
function isAboutTo(thread, name, op) {
  if (thread.isGone) return false;
  // A step says `store shop.Till@449696.left = 1`. A class of another loader than the program's has that in the race's name only.
  const plain = (s) => s.replace(/ of loader \d+/g, ""), step = plain(thread.nextStep), access = `${op} ${plain(name)}`;
  return step === access || step.startsWith(`${access} `) || step.startsWith(`${access},`);
}

/** One connection that a server has accepted. */
export class Connection {
  /** @type {Server} */
  server;
  /** @type {number} */
  number;
  /** @type {boolean} */
  isOpen;
  /** While it is true, `send` keeps in `held` what it is given, until `release`.
   * @type {boolean} */
  holding;
  /** @type {Uint8Array[]} */
  held;
  /** What went over the connection: `["in" or "out", bytes]` each.
   * @type {[string, Uint8Array][]} */
  log;
  /** Replies on their way out, each with its time on the server's monotonic clock in nanoseconds.
   * @type {{at: number, data: Uint8Array}[]} */
  delayed;
  constructor(server, file, number) {
    Object.assign(this, { server, file, number, isOpen: true, holding: false, held: [], delayed: [], log: [] });
  }

  /**
   * Sends bytes or a text, or keeps it back in `held` while `holding` is true.
   * @param {Uint8Array | string} data
   * @param {{delay?: number}} [options] `delay`: sends after this many seconds on the server's monotonic clock, as a server that takes that
   * long to answer. Meanwhile it is one of `World.pendingEvents`, and the server does whatever else comes. It is not sent if the connection
   * is closed by then.
   */
  send(data, { delay = 0 } = {}) {
    const bytes = typeof data === "string" ? new TextEncoder().encode(data) : data;
    if (!(delay >= 0)) throw new Error(`delay ${delay}: a reply cannot be sent in the past`);
    if (delay) {
      this.delayed.push({ at: this.server.now() + Math.round(delay * 1e9), data: bytes });
      return void this.server.wait();
    }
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

/** A call of a scripted process, `[machine, process]`, to the system. undefined: it would have to wait, and nothing has happened. */
function actOf(world, of, call, ...words) {
  const got = world.native.act(...of, call, words.map(String));
  if (!got) return undefined;
  const [first] = got.words;
  if (got.kind === "error") throw new Error(`${call}: ${first}`);
  if (got.kind === "bytes") return Uint8Array.from(first, (c) => c.charCodeAt(0));
  return got.kind === "nothing" ? null : Number(first);
}

/** Why nobody took a connection: the ports that are open, and a program that has ended, with the last line it printed. */
function whoListens(world, machine, port) {
  const listening = world.sockets().filter((s) => s.machine === machine.number && s.state === "listening");
  const ports = [...new Set(listening.map((s) => Number(s.local.split(":").at(-1))))].sort((a, b) => a - b);
  if (ports.includes(port)) return `the server opened port ${port} only after this; run the world until it listens, and then connect`;
  const last = machine.console.trim().split("\n").at(-1), { status } = machine;
  const ended = status === null ? "" : `; the program has ended with status ${status}${last ? `; the console's last line: ${last}` : ""}`;
  return `nothing listens on port ${port} of this machine; open: ${ports.join(", ") || "none"}${ended}`;
}

const MOST_OF_A_REQUEST = 1_000_000_000;
/** What is more than the buffers hold is sent in pieces of so many bytes. */
const PIECE = 16_384;
const bytesOf = (data) => (typeof data === "string" ? new TextEncoder().encode(data) : data);
const joined = (parts) => {
  const all = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
  parts.reduce((n, p) => (all.set(p, n), n + p.length), 0);
  return all;
};
/** The server didn't come to rest, or didn't read. */
class NotReached extends Error {}

/**
 * A connection to a server in the world, with the script as the client: see `World.connectClient`. `ended` says how the server ended
 * the connection, as far as the client has read: "closed", "reset", or null if it is still open.
 */
export class Client {
  /** @type {World} */
  world;
  /** @type {Ended | null} */
  ended;
  #of;
  #file;

  constructor(world, of, file, ended = null) {
    Object.assign(this, { world, ended });
    this.#of = of;
    this.#file = file;
  }

  /**
   * Sends the data, bytes or a text, runs the world until nothing more can happen, and returns all bytes that have arrived. Without data
   * it only returns what the server sends by itself, such as a greeting. Time stands still meanwhile, so that no timeout of the server
   * expires.
   *
   * seconds: then lets time advance by at most this much, for a server that replies after a delay, or to see a timeout.
   * maxSteps: the limit for each run of the world. An error if the server is still busy then, or doesn't read the data.
   * @param {string | Uint8Array} [data]
   * @param {{seconds?: number, maxSteps?: number}} [options]
   * @returns {Uint8Array}
   */
  request(data = "", { seconds = 0, maxSteps = MOST_OF_A_REQUEST } = {}) {
    let rest = bytesOf(data);
    const parts = [];
    for (;;) {
      const sent = this.#write(rest);
      rest = rest.subarray(sent);
      this.#run({ hold: "time", maxSteps });
      const part = this.#read();
      parts.push(part);
      if (this.ended || (!rest.length && !part.length)) break;
      if (!sent && !part.length) throw new NotReached(`the server does not read: ${rest.length} bytes could not be sent`);
    }
    if (seconds && !this.ended) {
      this.#run({ seconds, maxSteps });
      parts.push(this.#read());
      if (parts.at(-1).length && !this.ended) parts.push(this.request("", { maxSteps }));
    }
    return joined(parts);
  }

  /**
   * The same, with the reply as a text in UTF-8.
   * @param {string | Uint8Array} [data]
   * @param {{seconds?: number, maxSteps?: number}} [options]
   * @returns {string}
   */
  requestText(data, options) {
    return new TextDecoder().decode(this.request(data, options));
  }

  /** This connection in a copy of its world, to try several requests from the same moment. */
  on(world) {
    return new Client(world, this.#of, this.#file, this.ended);
  }

  /** Ends the connection. */
  close() {
    actOf(this.world, this.#of, "close", this.#file);
    this.ended ??= "closed";
  }

  /**
   * Sends each of the messages from this moment, each in its own copy of the world, and lists the replies. With a greater `depth`, each
   * message is sent again after each of these, and so on: all sequences of up to `depth` messages. What does the server allow
   * before a login, or after half of one? This client stays where it is.
   *
   *     const tree = client.eachExchange({ login: "PASS 1234\r\n", wrong: "PASS 0\r\n", read: "GET\r\n" }, { depth: 2 });
   *     print(tree);
   *
   * messages: by name, what to send: a text, bytes, or a function that is given the `Client` there and returns them. Or an array of
   * texts, which are then their own names. Or a function that is given the last exchange, null at first, and returns one of these.
   * most: an error if there are more exchanges. 10 messages with a depth of 3 are 1110.
   * seconds, maxSteps: as for `request`, for each message.
   * @param {any} messages
   * @param {{depth?: number, most?: number, seconds?: number, maxSteps?: number}} [options]
   */
  eachExchange(messages, { depth = 1, most = 1000, ...options } = {}) {
    if (!(depth >= 1)) throw new Error("depth must be at least 1");
    const named = (last) => {
      const found = typeof messages === "function" ? messages(last) : messages;
      return Array.isArray(found) ? Object.fromEntries(found.map((m) => [quoted(bytesOf(m)), m])) : found;
    };
    const all = [];
    const follow = (here, last) => {
      const path = last?.path ?? [];
      for (const [name, message] of Object.entries(named(last))) {
        if (all.length === most) throw new Error(`more than ${most} exchanges: pass fewer messages, less depth, or a greater most`);
        const copy = here.on(here.world.copy());
        try {
          let reply = new Uint8Array(), unreached = null;
          try {
            reply = copy.#sends(message, options);
          } catch (e) {
            if (!(e instanceof NotReached)) throw e;
            unreached = e.message;
          }
          all.push({ path: [...path, name], reply, ended: copy.ended, unreached });
          if (path.length + 1 < depth && !copy.ended && !unreached) follow(copy, all.at(-1));
        } finally {
          copy.world.free();
        }
      }
    };
    follow(this, null);
    return new Exchanges(all, (path) => {
      const client = this.on(this.world.copy());
      path.forEach((name, n) => client.#sends(named(n ? all.find((e) => e.path.length === n && e.path.every((name, i) => name === path[i])) : null)[name], options));
      return client;
    });
  }

  #sends(message, options) {
    return this.request(typeof message === "function" ? message(this) : message, options);
  }

  #run(options) {
    const ended = this.world.run(options);
    if (ended.reason === "limit") throw new NotReached(`the server is still busy: ${ended}`);
  }

  /** How much of it the connection took: all of it in one piece, or, if that doesn't fit, as many pieces as do. */
  #write(data) {
    let sent = 0;
    for (const size of [data.length, PIECE]) {
      while (sent < data.length) {
        const n = actOf(this.world, this.#of, "write", this.#file, latin(data.subarray(sent, sent + size)), "");
        if (n === undefined) break;
        sent += n;
      }
    }
    return sent;
  }

  /** What has arrived, without waiting. */
  #read() {
    const parts = [];
    while (!this.ended) {
      let part;
      try {
        part = actOf(this.world, this.#of, "read", this.#file, 1 << 20, "");
      } catch (e) {
        if (!/ECONNRESET/.test(e.message)) throw e;
        this.ended = "reset";
        break;
      }
      if (part === undefined) break;
      if (!part.length) this.ended = "closed";
      parts.push(part);
    }
    return joined(parts);
  }
}

const quoted = (bytes) => JSON.stringify(latin(bytes)).slice(1, -1);

/**
 * The results of `Client.eachExchange`, as a tree: `all` has a `{path, reply, ended, unreached}` for each message sent, and what followed
 * it right after it. `path` has the names of the messages sent on this connection, this one last. As a text, each has its reply, indented
 * under the one before it.
 */
export class Exchanges {
  #goesTo;

  constructor(all, goesTo) {
    this.all = all;
    this.#goesTo = goesTo;
  }

  [Symbol.iterator]() {
    return this.all[Symbol.iterator]();
  }

  /** The exchange at the end of this path, such as `tree.get("login", "read")`; undefined if there is none. */
  get(...path) {
    return this.all.find((e) => e.path.length === path.length && e.path.every((name, i) => name === path[i]));
  }

  /**
   * The exchanges in which one message got more replies than one: the server read a part of the message as messages of their own, such as
   * the rest of a request's body. `reply` is a regular expression that occurs once in each reply, such as `/HTTP\/1.1 [2-5]/`, and
   * `expected` has how many are right for messages that hold several, by name.
   */
  extraReplies(reply, expected = {}) {
    const each = new RegExp(reply.source, [...new Set(`${reply.flags}gm`)].join(""));
    return this.all.filter((e) => [...latin(e.reply).matchAll(each)].length > (expected[e.path.at(-1)] ?? 1));
  }

  /** The connection after these messages, in a copy of the world, to go on from there. They are sent again. */
  clientAfter(...path) {
    if (!this.get(...path)) throw new Error(`there is no exchange ${path.join(", ")}`);
    return this.#goesTo(path);
  }

  toString() {
    const shown = (e) => (e.unreached ? `not reached: ${e.unreached}` : `"${quoted(e.reply)}"${e.ended ? ` ${e.ended}` : ""}`);
    return this.all.map((e) => `${"  ".repeat(e.path.length - 1)}${e.path.at(-1)}: ${shown(e)}`).join("\n");
  }
}

const timeText = (time) => (time instanceof Date ? time.toISOString() : time);

/** A server that the script plays: see `World.server`. */
export class Server {
  /** @type {World} */
  world;
  /** @type {Machine} */
  machine;
  /** @type {number} */
  port;
  /** @type {Connection[]} */
  connections;
  /**
   * @param {World} world
   * @param {number} port
   * @param {{machine?: Machine, name?: string, onConnect?: (connection: Connection) => void, onData?: (connection: Connection, bytes: Uint8Array) => void, onClose?: (connection: Connection) => void}} [options]
   */
  constructor(world, port, { machine, name = "server", onConnect, onData, onClose } = {}) {
    Object.assign(this, { world, port, onConnect, onData, onClose, connections: [] });
    this.machine = machine ?? world.machine(name);
    this.process = world.native.addScripted(this.machine.number, name);
    this.listener = this.act("socket");
    this.act("bind", this.listener, port);
    this.act("listen", this.listener);
    this.watcher = this.act("watcher");
    this.act("watch", this.watcher, this.listener);
    this.wait();
  }

  get address() {
    return this.machine.address;
  }

  /** Machine and process: "1/0". */
  get id() {
    return `${this.machine.number}/${this.process}`;
  }

  /** This server in a copy of its world, with connections and logs of its own. */
  on(world) {
    return world.serverOf(this.id);
  }

  /** Makes it for a new copy: see `World.copy`. */
  copied(world) {
    const twin = Object.assign(Object.create(Server.prototype), this, { world, machine: new Machine(world, this.machine.number) });
    twin.connections = this.connections.map((c) =>
      Object.assign(Object.create(Connection.prototype), c, { server: twin, held: [...c.held], log: [...c.log], delayed: [...c.delayed] }));
    return twin;
  }

  /** A call of its process to the system. undefined: it would have to wait, and nothing has happened. */
  act(call, ...words) {
    return actOf(this.world, [this.machine.number, this.process], call, ...words);
  }

  /** Accepts who waits for it and reads what has arrived. Runs call it. */
  serve() {
    this.world.native.woken(this.machine.number, this.process);
    this.sendDue();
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
    this.wait();
  }

  /** Sends the delayed replies whose time has come, the earliest first. */
  sendDue() {
    const now = this.now();
    const due = this.connections.flatMap((c) => c.delayed.filter((d) => d.at <= now).map((d) => ({ c, ...d })));
    for (const { c, data } of due.sort((a, b) => a.at - b.at)) if (c.isOpen) c.send(data);
    for (const c of this.connections) c.delayed = c.delayed.filter((d) => d.at > now);
  }

  /** Waits for the program, and at most until the next delayed reply is due. */
  wait() {
    const ends = this.connections.filter((c) => c.isOpen).flatMap((c) => c.delayed.map((d) => d.at));
    const left = ends.length ? Math.max(Math.min(...ends) - this.now(), 0) : undefined;
    this.world.native.waitsOn(this.machine.number, this.process, this.watcher, left);
  }

  /** Nanoseconds on its machine's monotonic clock. */
  now() {
    return this.world.native.clock(this.machine.number).monotonic;
  }
}

/** How a run ended. `reason`: "reached" a point, "idle", "blocked", "limit", "time" when its `seconds` were over while a thread was still running, or "scripted" when a server without anybody who plays it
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
  /** @type {World} */
  world;
  /** @type {number} */
  number;
  /** @type {number} */
  processNumber;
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

  /**
   * @returns {Thread[]}
   */
  get threads() {
    return this.world.threads.filter((t) => t.id.startsWith(`${this.number}/${this.processNumber}/`));
  }

  get main() {
    return this.world.thread(`${this.number}/${this.processNumber}/0`);
  }

  /**
   * The virtual threads that were started and haven't ended, the oldest first, as `[{address, name, state, on, carrier, calls}]`:
   * `state` is what `getState` returns, `on` the object that it waits for, `carrier` the thread that runs it now, or null, and
   * `calls` its own calls as a thread has them. `threads` has only their carriers.
   */
  get virtualThreads() {
    const machine = this;
    return this.world.native.virtualThreads(this.number, this.processNumber).map((t) => ({
      ...t,
      carrier: t.carrier && this.world.thread(t.carrier),
      get calls() {
        return callsOf(machine, machine.world.native.virtualThreadCalls(machine.number, machine.processNumber, t.address));
      },
    }));
  }

  /**
   * @param {string} name
   * @returns {Thread}
   */
  thread(name) {
    const found = this.threads.find((t) => t.name === name);
    if (!found) throw new Error(`no thread is called ${name}: there are ${this.threads.map((t) => t.name).join(", ")}`);
    return found;
  }

  /**
   * The thread with this name at its very beginning; whoever isn't held runs until then.
   * @param {string} name
   * @param {{hold?: any, maxSteps?: number}} [options]
   * @returns {Thread}
   */
  begin(name, options = {}) {
    return this.beginAll([name], options)[0];
  }

  /**
   * The threads with these names, each held at its very beginning until all have begun.
   * @param {string[]} names
   * @param {{hold?: any, maxSteps?: number}} [options]
   * @returns {Thread[]}
   */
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

  /**
   * Makes the console a terminal of this size, on Linux. A program can then read single keys, set the terminal's modes with
   * `stty`, and open `/dev/tty`, and `sendInput` goes through those modes: typed text is echoed, and "\x03" is Ctrl+C.
   * If the console is a terminal already, this changes its size and sends the signal SIGWINCH.
   */
  setTerminal(columns, rows) {
    this.world.native.setTerminal(this.number, columns, rows);
  }

  /**
   * `{columns, rows, modes}`, with the names of the modes that are on as `stty` has them: "icanon" where the program gets
   * whole lines, "echo" where typed text is shown. Null if the console is no terminal.
   */
  get terminal() {
    return this.world.native.terminal(this.number);
  }

  /** The lines that the terminal shows, without colours; null if the console is none. */
  get screen() {
    return this.world.native.screen(this.number)?.lines ?? null;
  }

  /** Where the terminal's cursor is: its row and its column, from 0. */
  get cursor() {
    return this.world.native.screen(this.number)?.cursor ?? null;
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
   * Moves this machine's clocks forward, the monotonic clock and the wall clock. No thread runs and no other machine's clocks move.
   * Everything that falls due in between is due at once, as after a pause of a virtual machine; `World.advanceTime` stops at each instead.
   * @param {number} seconds
   */
  advanceClock(seconds) {
    if (!(seconds >= 0)) throw new Error("the monotonic clock never goes back; shiftWallClock moves the wall clock alone");
    this.world.native.tick(this.number, Math.round(seconds * 1e9));
  }

  /** Moves the machine's wall clock alone, forward or back. */
  shiftWallClock(seconds) {
    this.world.step(`set ${this.number}/${Math.round(seconds * 1e9)}`);
  }

  /**
   * Sets the machine's wall clock to a time.
   * @param {Date | string} time a `Date`, or text such as "2028-02-29T23:59:50Z"
   */
  setWallClock(time) {
    this.world.native.setWallClock(this.number, timeText(time));
  }

  /**
   * The files at and under a directory, sorted by path, as programs see them and as a power failure now would leave them: `[{path,
   * inode, type, mode, links, user, group, size, modified, dirtyPages, isDurable, durableSize, isUnlinked}]`. Not those of the JDK.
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

  /**
   * How each thread sees a static field ("Till.balance"), or an object's field or element: `{name, address, isVolatile, inMemory, threads}`.
   * @param {string | JavaObject} of
   * @param {string | number} [part]
   */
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
   *
   * A large program has hundreds of thousands of them, since the JVM's own threads have loaded little. `limit` keeps only
   * those with the highest addresses, which belong to the newest objects. `includeJdk: false` leaves out fields of the JDK's classes, and
   * elements of byte arrays and of arrays of those classes.
   * @param {{limit?: number, includeJdk?: boolean}} [options]
   */
  pendingViews({ limit, includeJdk = true } = {}) {
    return this.world.native.pendingViews(this.number, this.processNumber, limit, includeJdk).map((v) => this.#seen(v));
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

  /**
   * Sets what happens from now on with the memory outside the heap of the machine's JVMs. A call replaces the whole setting.
   *
   * onError: with `"stop"`, a run throws an error whose name is `NativeMemoryError` when a thread is about to use memory after it was freed or unmapped, to access memory beside a
   * block, or to free what is no block. With `"report"`, the run goes on with the old bytes, and `nativeMemoryErrors` has the error.
   * reuseAddresses: an allocation gets the block of about the same size that was freed last, with its old bytes, as from a usual `malloc`.
   * uninitializedReads: reading a byte that nobody has written is an error, too, in blocks allocated from now on.
   * @param {{onError?: "stop" | "report", reuseAddresses?: boolean, uninitializedReads?: boolean}} [options]
   */
  checkNativeMemory({ onError = "stop", reuseAddresses = false, uninitializedReads = false } = {}) {
    if (onError !== "stop" && onError !== "report") throw new Error(`onError is "stop" or "report", not ${JSON.stringify(onError)}`);
    this.world.step(`native-memory ${this.number}/${Number(onError === "report") + 2 * Number(reuseAddresses) + 4 * Number(uninitializedReads)}`);
  }

  /**
   * The live blocks of memory outside the heap, by address, and then the mapped files: `[{address, size, isMapped, allocated, freed}]`.
   * `allocated` is `{thread, calls}`, with the innermost call first. The JDK has some of its own.
   */
  get nativeBlocks() {
    return this.world.native.nativeBlocks(this.number, this.processNumber);
  }

  /**
   * What the program did wrong with native memory so far, oldest first: `[{error, access, address, size, site, block, count, text}]`.
   * `error` is `use after free`, `out of bounds`, `double free`, `invalid free`, `use after unmap` or `uninitialized read`; `text` is the
   * message that a stopped run has; `count` is how often a loop did the same.
   */
  get nativeMemoryErrors() {
    return this.world.native.nativeErrors(this.number, this.processNumber);
  }

  /**
   * What keeps an object from being collected: the shortest chain of references from a root to it. Each line is one holder, such
   * as a static field, a local, a field, an array element or a class loader; the last line is the object. Empty if a collection can
   * take it. Weak references do not count; soft references do.
   * @returns {string[]}
   */
  gcRootPath(object) {
    return this.world.native.gcRootPath(this.number, this.processNumber, object.address);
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

  /**
   * Who last stored a static field, or an object's field or element: `{thread, step, shown}`, such as `0/0/1 "other" at Till.pay:15, step
   * 350102`. `thread` is null if no step of the program did it, but `change`. Null if it is not known. With `history = true` the history is
   * replayed for it, and a later call goes on from there; else the world must have been observed (`observe`) then.
   */
  lastWriter(of, part) {
    const [name, at] = this.#place(of, part);
    return this.#origin(this.world.native.lastWriter(this.number, this.processNumber, name, at));
  }

  /** The same of who created an object. */
  allocationSite(object) {
    return this.#origin(this.world.native.allocationSite(this.number, this.processNumber, object.address));
  }

  #origin(found) {
    return found && { ...found, thread: found.thread && this.world.thread(found.thread) };
  }

  /**
   * Compiles a method with HotSpot's C2, named as `Main.run`, or `Main.run(I)V` when overloaded. Later calls run that code, whose loads and
   * stores may be fewer and in another order. As on a real JVM, paths that the method has never reached are left to the interpreter,
   * so run it once beforehand.
   *
   * Each option is a compilation choice by its name in `World.compileChoices`, and the way to take, or a function that gets the
   * description of a choice and returns the way: `compile("Main.run", { branch: 1 })`. Other choices take way 0. `receiver:
   * "DirectByteBuffer"` inlines the virtual methods of that class where several classes have the method; `"DirectByteBuffer or a call"`
   * keeps a call for objects of other classes. `number` sets all choices at once, and compiles the same code again.
   *
   * `uncompiled` lists the instructions left without code. `unresolved`: the compiler does not know the class, field, or method it names (C2 if
   * it has not run yet, C1 if the class is not loaded). `branch never taken`: a `branch` choice said so. A thread that reaches one continues in the interpreter.
   * @returns {{number: number | bigint, choices: {about: string, taken: number, of: number, what: string}[], uncompiled: {method: string, bytecodeIndex: number, line: number | null, text: string, reason: string}[]}}
   */
  compile(method, options = {}) {
    return this._compile(this.#method(method), 0, options);
  }

  /** @internal */
  _compile(method, entry, { number, ...ways }) {
    const { native } = this.world, named = Object.keys(ways), names = World.compileChoices;
    for (const about of named) {
      if (!names.includes(about)) throw new Error(`${JSON.stringify(about)} is not one of ${names.join(", ")}`);
      if (typeof ways[about] === "string" && about !== "receiver") throw new Error(`${about} takes a number or a function: only receiver takes the name of a class`);
    }
    let isInlined = false;
    const choose = (about, what) => {
      const way = ways[about] ?? 0;
      if (typeof way !== "string") return typeof way === "function" ? way(what) : way;
      const found = wayForClass(way, what);
      isInlined ||= found > 0;
      return found;
    };
    if (number === undefined) {
      number = native.numberFor(this.number, this.processNumber, method, entry, choose);
      if (typeof ways.receiver === "string" && !isInlined) throw new Error(`no call here can have the method of ${ways.receiver} inlined: see the choices that compile returns`);
    } else if (named.length) throw new Error("a number already sets all choices: omit the other options");
    this.world.step(`compile ${this.number}/${this.processNumber}/${method}/${entry}/${number}`);
    return native.compiled(this.number, this.processNumber, method);
  }

  /**
   * Compiles a method with C1, HotSpot's quick compiler. It preserves the order of loads and stores and leaves no choices. However, a load can
   * return a value that the thread itself stored to that field before, even if a volatile load in between shows that another thread stored
   * something newer (JDK-8391181). Returns the same as `compile`, without choices.
   */
  compileC1(method) {
    const found = this.#method(method);
    this.world.step(`quick ${this.number}/${this.processNumber}/${found}/0`);
    return this.world.native.compiled(this.number, this.processNumber, found);
  }

  /**
   * The numbers of all distinct code variants that C2 can produce when it chooses freely in these matters, by their names in
   * `World.compileChoices`, and takes way 0 in others. An error if there are more than `maxVariants`.
   * @param {string} method
   * @param {string | string[]} about
   */
  codeVariants(method, about, { maxVariants = 1000 } = {}) {
    const free = list(about), wrong = free.find((a) => !World.compileChoices.includes(a));
    if (wrong !== undefined) throw new Error(`${JSON.stringify(wrong)} is not one of ${World.compileChoices.join(", ")}`);
    return this.world.native.compileVariants(this.number, this.processNumber, this.#method(method), free, maxVariants);
  }

  /** Discards the method's compiled code. Threads that run it leave it at their next poll or return. */
  discardCode(method) {
    this.world.step(`discard ${this.number}/${this.processNumber}/${this.#method(method)}`);
  }

  /** The number of the one method of this name. */
  #method(name) {
    return this.#found(name)[0];
  }

  #found(name) {
    if (typeof name !== "string") throw new TypeError(`expected the name of a method, such as "Main.run", not ${typeof name}`);
    const found = this.world.native.methods(this.number, this.processNumber, name);
    if (found.length !== 1) throw new Error(`there are ${found.length} methods matching ${name}${found.map(([, n]) => `\n  ${n}`).join("")}`);
    return found[0];
  }

  /**
   * `{bytecodeIndex, codeIndex, line, text}` for each instruction of a method. `bytecodeIndex` is its number as `javap -c` has
   * it, that of the point `Main.run@16`: several can have the same one. `codeIndex` counts the engine's own.
   */
  disassemble(method) {
    return this.world.native.disassemble(this.number, this.processNumber, this.#found(method)[1]);
  }

  /** A method's instructions as text, and those of all compiled versions of it. */
  code(method) {
    return this.world.native.code(this.number, this.processNumber, this.#found(method)[1]);
  }

  #place(of, part) {
    return typeof of === "string" ? [of, undefined] : [String(part), of.address];
  }

  /** A native value as JavaScript's: null, a number, a text, true or false, or a JavaObject. */
  valueOf(v) {
    if (v.kind !== "reference") return v.value;
    if (Number(v.value) === 0) return null;
    const o = this.world.native.objectAt(this.number, this.processNumber, Number(v.value), 0, 0);
    return o?.kind === "string" ? o.value : new JavaObject(this, Number(v.value));
  }

  toString() {
    return `machine ${this.number}`;
  }
}

/** An object of the program's, as it is now: `className`, `fields` by their names, or `length` and `elements` of an array. */
export class JavaObject {
  /** @type {Machine} */
  machine;
  /** @type {number} */
  address;
  constructor(machine, address) {
    Object.assign(this, { machine, address });
  }

  #read(start = 0, end = 0) {
    const o = this.machine.world.native.objectAt(this.machine.number, this.machine.processNumber, this.address, start, end);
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

  /** How many elements an array has; 0 of an object that is none. */
  get length() {
    return this.#read().length;
  }

  get elements() {
    return this.slice(0, this.length);
  }

  /**
   * An array's elements from `start` up to `end`. An array can have more of them than there is room for here, if the program
   * stored to few.
   */
  slice(start = 0, end = this.length) {
    const o = this.#read(start, end);
    return o.kind === "array" ? o.value.map((v) => this.machine.valueOf(v)) : [];
  }

  get(part) {
    return typeof part === "number" ? this.slice(part, part + 1)[0] : this.fields[part];
  }

  toString() {
    return `${this.className}@${this.address}`;
  }
}

/** Calls with their locals as values. */
const callsOf = (machine, all) => all.map((c) => ({ ...c, locals: Object.fromEntries(c.locals.map((v) => [v.name, machine.valueOf(v)])) }));

/** A thread, as it is now. */
export class Thread {
  /** @type {World} */
  world;
  /** @type {string} */
  id;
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
    return callsOf(this.machine, this.world.native.calls(this.id));
  }

  /**
   * The `{type, value}` of a Java expression in one of its active calls (0 is the innermost), such as `list.size() > 3`. The methods
   * that it calls run in a copy of the world, where all other threads stand still: this world does not change, and a returned object
   * belongs to the copy. `variables` provides more variables: values, objects of the program, or `{slot: 1, descriptor: "Ljava/lang/String;"}` for what
   * the call has in a slot, which its class file need not name. The expression is compiled by the Eclipse compiler for Java, which
   * `useExpressionCompiler(jar)` needs to have been given; only the name of a variable alone needs no compiler.
   */
  evaluate(expression, { call = 0, variables = {} } = {}) {
    const world = this.world.copy();
    const { type, ...v } = world.native.evaluate(this.id, call, expression, variables);
    return { type, value: world.thread(this.id).machine.valueOf(v) };
  }

  isAt(point) {
    return this.world.native.isAt(this.id, point);
  }

  /**
   * Runs this thread alone until the loop that it is in begins again. HotSpot's C2 then compiles the loop and what follows it, and the thread
   * switches to that code. The options are those of `machine.compile`.
   */
  compileLoop(options = {}) {
    const loop = this.world.native.untilALoop(this.id);
    if (!loop) throw new Error(`${this.id}: the thread left the method or blocked before the next loop iteration`);
    const compiled = this.machine._compile(...loop, options);
    this.world.step(`over ${this.id}`);
    return compiled;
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
   * @param {string} exception
   * @param {string} [message]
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

  /**
   * At the start of a method: a new thread makes this call, and this one returns from it at once, as if the call were done. Returns the
   * new thread, which stands before the call. `value`: what this thread's call returns, as for `forceReturn`.
   */
  detachCall(value) {
    return this.world.thread(this.world.native.detachCall(this.id, value));
  }

  /**
   * It alone, until it stands at one of the points.
   * @param {string | string[]} points
   * @param {{nextHit?: boolean, maxSteps?: number}} [options]
   */
  until(points, { nextHit = false, maxSteps = 10_000_000 } = {}) {
    // Its name at the start: a main thread that ends has another one.
    const { name } = this, ended = this.world.run({ until: points, only: [this], nextHit, maxSteps, seconds: 0 });
    if (ended.reason !== "reached") throw new Error(`${name} did not reach ${list(points).join(" or ")}: ${ended}`);
    return this;
  }

  /**
   * It alone, to its next line: "over" what it calls, "into" that, or "out" to its caller. False: it waits or is gone first.
   * @param {"into" | "over" | "out"} [how]
   * @param {{without?: string[]}} [options]
   */
  nextLine(how = "over", { without = [] } = {}) {
    if (!this.world.native.calls(this.id).length && !this.isGone) this.step();
    return this.world.native.nextLine(this.id, how, without);
  }

  /**
   * Back to where the line before began: "over" the calls in between, or "into" the last of them. False: there is none.
   * @param {"into" | "over" | "out"} [how]
   * @param {{without?: string[]}} [options]
   */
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
   * @param {"into" | "over" | "out"} [how]
   * @param {{without?: string[]}} [options]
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

/** A replay in parts of a world's history: see `World.analyze`. */
export class Analysis {
  #native;
  #world = null;

  constructor(native) {
    this.#native = native;
  }

  /** Replays about so many more steps, to where all threads had a turn. True: the replay is complete. */
  advance(steps = Number.MAX_SAFE_INTEGER) {
    this.#world = null;
    return this.#native.advance(steps);
  }

  /** How many steps have been replayed. */
  get steps() {
    return this.#native.steps;
  }

  get totalSteps() {
    return this.#native.totalSteps;
  }

  get isDone() {
    return this.#native.isDone;
  }

  /**
   * The world as far as the replay is, without a history: its `conflicts`, `staleLoads` and `accessLog` (of the same places) have what
   * was recorded.
   */
  get world() {
    return (this.#world ??= new World(this.#native.world()));
  }

  /** Gives its memory back. */
  free() {
    this.#native.free();
  }
}
