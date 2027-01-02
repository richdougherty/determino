# determino for JavaScript

Deterministic JVM for reproducible Java testing and debugging, as WebAssembly for browsers and Node.js.

determino runs compiled Java programs on an emulated JVM and machine, with its own operating system, memory model, disk, network, and clock. The same program takes the same steps on every run. Run it as you would with `java`, debug it forwards and backwards in time, or control threads, memory, and I/O from a test in Python, Java, or JavaScript. Use it to reproduce race conditions, weak-memory reorderings, and data loss after a crash, and keep them as regression tests.

This package runs the emulated machine and has the scripting interface; the debuggers are in the Python package. The names match the [Python library](https://github.com/richdougherty/determino/blob/main/docs/reference/python.md), using JavaScript naming conventions.

Each [release](https://github.com/richdougherty/determino/releases) has an npm package:

```sh
npm install https://github.com/richdougherty/determino/releases/download/vVERSION/determino-js-VERSION.tar.gz
```

This Node.js script steers two threads of a compiled `Till.class` in `classes`:

```js
import { load, readClasses, readJdk, World } from "determino";

await load();
const jdk = await readJdk();                  // the class library of the JDK in JAVA_HOME

const world = new World();
const machine = world.java(jdk, { main: "Till", files: await readClasses("classes"), memory: "arm" });
const [ann, bob] = machine.beginAll(["Ann", "Bob"]);
ann.until("Till.pay:6");                      // both have seen that there is enough
bob.until("Till.pay:6");
world.run();
console.log(machine.console);                 // left: -60
```

The package includes TypeScript types. The API may still change. `determino.js` documents each method with a comment. In short:

| | |
| --- | --- |
| `world.java(jdk, options)` | creates a machine with a JVM; `world.machine(name)` creates one without |
| `world.run({ until, hold, holdAt, maxSteps, seconds })` | runs using the default thread order; `ended.reason` gives the stop reason, and `ended.held` lists threads stopped at a `holdAt` point |
| `thread.until(point)`, `.step()`, `.nextLine()`, `.calls` | operates on a single thread |
| `machine.views("Till.balance")` | returns the value of the field in memory and the values that each thread can load |
| `world.monitors()`, `machine.heapUsage`, `machine.clock` | who owns, enters and waits on each monitor; heap usage by class; cycles and clocks |
| `thread.throwException(name, message)` | throws an exception where the thread stands |
| `thread.forceReturn(value)`, `.repeatCall()`, `.detachCall(value)` | returns from the method at once; makes the call that the thread is about to begin twice; has a new thread make it, which `detachCall` returns |
| `thread.evaluate(expression, {call, variables})` | `{type, value}` of a Java expression, such as `list.get(0).name`, in one of the thread's active calls. The methods it calls run in a copy of the world |
| `useExpressionCompiler(jar)` | compiles the expressions of `evaluate` with this copy of the Eclipse compiler for Java: the bytes of `org.eclipse.jdt:ecj`, version 3.47.0 |
| `machine.pendingViews({ limit, includeJdk })` | the same of every field and element that threads may see differently at this moment. With a large program, set a `limit`, and leave out the JDK's own with `includeJdk: false` |
| `machine.readMemory(address, size)`, `.architecture`, `.memoryModel` | bytes as they are in memory; the kind of processor and its memory model |
| `machine.viewsAt(address)`, `machine.referencesTo(object)` | the same of what is at an address; the addresses that have a reference to an object |
| `machine.lastWriter(object, "field")`, `machine.allocationSite(object)` | who stored the value last, and who created the object, as `{thread, step, shown}` |
| `machine.gcRootPath(object)` | what keeps an object from being collected, from a root to the object |
| `machine.nativeBlocks`, `.nativeMemoryErrors`, `.checkNativeMemory({ onError })` | memory outside the heap: its blocks and where they were allocated, and wrong uses such as a use after free |
| `machine.compile("Main.run", { branch: 1 })`, `.compileC1(method)`, `thread.compileLoop()` | compiles a method or loop as [HotSpot's C2 or C1](https://github.com/richdougherty/determino/blob/main/docs/guides/compiled-code.md) does; `codeVariants(method, about)` lists the code it can become |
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
| `world.unpairedCalls(acquire, release)` | lists the calls of one method without the other, such as a connection that is never given back to its pool |
| `world.unsyncedOutputs()` | lists what a thread sent or printed while a power failure would still have undone its last write to a file |
| `world.missedNotifications()` | lists the threads that wait for a notification that came before they waited |
| `world.lockOrderInversions()` | lists the threads that acquire the same locks in different orders, which can deadlock |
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

In Node.js, `readJdk(home)` reads a JDK 17, 21, or 25 and `readClasses(directory)` reads compiled classes. A browser has no file system, so the page provides the files itself:

```js
const jdk = new Jdk("/jdk", files);           // {"lib/modules": bytes, "release": bytes, "conf/...": bytes, ...}
const machine = world.java(jdk, { main: "Till", files: { "Till.class": bytes } });
```

The keys are paths in the JDK's directory. `lib/modules` is required, and programs may look for `release`, `conf/`, `lib/security/`, and `lib/tzdb.dat`. No code of the JDK runs on this computer; its classes are read.

## In a browser

Bundlers that follow `new URL(..., import.meta.url)`, such as Vite, include the WebAssembly file by themselves. A run keeps its thread busy. Run the module in a worker, and limit each call to a few million steps (`maxSteps`) if the page needs to stop it. The page's Content Security Policy (CSP) requires `'wasm-unsafe-eval'`.

## Build

    rustup target add wasm32-unknown-unknown
    cargo install wasm-bindgen-cli --version 0.2.131 --locked
    make js

This builds `js/pkg` and runs the tests using the JDK in `JAVA_HOME`. Run `PROFILE=wasm make js` to build the module that is published: smaller, and faster than the default build. `js/pack.sh` makes the npm package.
