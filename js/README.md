# determino for JavaScript

determino as WebAssembly, for browsers and Node: emulated machines that run Java programs one step at a time, in the thread order specified by a script. The names match the [Python library](https://github.com/richdougherty/determino/blob/main/docs/reference/python.md), using JavaScript naming conventions.

Download `determino-js-VERSION.tar.gz` from the [releases page](https://github.com/richdougherty/determino/releases) and unpack it, or build it with `js/build.sh`. The API may still change.

```js
import { load, Jdk, World } from "./determino.js";

await load();
const jdk = new Jdk("/jdk", files);           // {"lib/modules": bytes, "release": bytes, "conf/...": bytes, ...}

const world = new World();
const machine = world.java(jdk, { main: "Till", files: { "Till.class": bytes }, memory: "arm" });
const [ann, bob] = machine.beginAll(["Ann", "Bob"]);
ann.until("Till.pay:6");                      // both have seen that there is enough
bob.until("Till.pay:6");
world.run();
console.log(machine.console);                 // left: -60
```

`determino.js` documents each method with a comment. In short:

| | |
| --- | --- |
| `world.java(jdk, options)` | creates a machine with a JVM; `world.machine(name)` creates one without |
| `world.run({ until, hold, holdAt, maxSteps, seconds })` | continues in a plain thread order; `ended.reason` says why it ended, and `ended.held` lists the threads that reached a point of `holdAt` |
| `thread.until(point)`, `.step()`, `.nextLine()`, `.calls` | operates on a single thread |
| `machine.views("Till.balance")` | what memory has, and what each thread may load |
| `world.monitors()`, `machine.heapUsage`, `machine.clock` | who owns, enters and waits on each monitor; heap usage by class; cycles and clocks |
| `thread.throwException(name, message)` | throws an exception where the thread stands |
| `thread.forceReturn(value)`, `.repeatCall()` | returns from the method at once; makes the call that the thread is about to begin twice |
| `thread.evaluate(expression, {call, variables})` | `{type, value}` of a Java expression, such as `list.get(0).name`, in one of the thread's active calls. The methods it calls run in a copy of the world |
| `machine.pendingViews({ limit, includeJdk })` | the same of every field and element that threads may see differently at this moment. With a large program, set a `limit`, and leave out the JDK's own with `includeJdk: false` |
| `machine.readMemory(address, size)`, `.architecture`, `.memoryModel` | bytes as they are in memory; the kind of processor and its memory model |
| `machine.viewsAt(address)`, `machine.referencesTo(object)` | the same of what is at an address; the addresses that have a reference to an object |
| `world.history = true`, `.undo()`, `.redo()`, `.reverseContinue(point)`, `.replayContinue(point)`, `.reverseSteps(n)`, `.replaySteps(n)` | steps back and forward through execution |
| `world.timeline()` | when each thread ran, and the state it was in otherwise, over the history |
| `world.profile()` | where the steps of the history went: `by("self")`, `by("total")`, `by("thread")`, `by("kind")`, and the `samples` with their calls |
| `machine.virtualThreads` | list the virtual threads that were started and haven't ended, with their states, what they wait for and their calls |
| `world.leakedThreads()` | list the threads that nothing can wake, such as one that waits for a future the program lost |
| `world.bookmark(name, {note, thread})`, `.bookmarks`, `.goToBookmark(name)` | name moments of the run, saved with it, and return to them |
| `world.races()`, `.lostUpdates()` | list the data races of the run, and the updates that another thread's write can undo |
| `world.potentialRaces()` | lists the pairs that a lock put in order only by chance |
| `world.tryRace(race, outcome, {maxSteps})` | tries the other orders of a race or lost update in copies, and compares the outcomes |
| `world.happensBefore(first, second)` | what orders two accesses, such as `unlock` and `lock` of a monitor; null if nothing does |
| `world.leakedFiles()` | lists the files and sockets that the program can no longer close, each with the stack that opened it |
| `world.staleLoads()` | lists the loads that gave an older value than another thread had stored, each with the store it missed |
| `world.accessLog(places)` | lists each load and store of a field such as `Till.balance`: thread, line, value, and whether a load was stale |
| `world.analyze({ races: true })` | replays the history in parts, to show progress or cancel: `analysis.advance(steps)`, then `analysis.world.conflicts()` |
| `world.traffic()` | lists what threads read from connections and wrote to them |
| `world.sockets()`, `world.inFlight()` | each socket with its buffers, accept queue, and blocked threads; what was sent and has not arrived |
| `machine.listFiles(directory)` | each file with its links, dirty pages, and what a power failure would leave of it |
| `world.hits(points)` | lists each time from now to the end of the history that a thread stands at one of the points |
| `world.server(port, { onData })` | a server that the script plays |
| `world.connectClient(port)` | connects the script to a server under test, as its client |
| `client.request(data)`, `.requestText(data)` | sends a request, runs the world, and returns what came back |
| `client.eachExchange(messages, { depth })` | sends every sequence of some messages from one moment, and lists the replies |
| `world.copy()`, `.save()`, `World.load(bytes)` | copies, saves, and loads the world state; a copy costs next to nothing |

Points are written as in the debugger: `Till.pay`, `Till.pay:12`, `store Till.balance`, `begins Ann`, `throws IOException`.

## Files

There is no backing file system. Provide a JDK as its files, keyed by their paths in its directory: `lib/modules` is required, and programs may look for `release`, `conf/`, `lib/security/`, and `lib/tzdb.dat`. The JDK runs nothing; its classes are read.

## In a browser

A run keeps its thread busy. Run the module in a worker, and limit each call to a few million steps (`maxSteps`) if the page needs to stop it. The page's Content Security Policy (CSP) requires `'wasm-unsafe-eval'`.

## Build

    rustup target add wasm32-unknown-unknown
    cargo install wasm-bindgen-cli --version 0.2.131 --locked
    make js

This builds `js/pkg` and runs the tests using the JDK in `JAVA_HOME`. Run `PROFILE=release make js` to build a faster, smaller module.
