# The debugger's protocol

The debugger implements the [Debug Adapter Protocol](https://microsoft.github.io/debug-adapter-protocol/) (DAP). Both the [full-screen view](../guides/debugger.md#full-screen-terminal-view) and the [VS Code extension](../guides/vs-code.md) are clients of it, and any other client can do the same. This page lists the standard requests that the debugger answers and its own requests, which begin with `world`.

For debuggers that use Java's own protocol, such as `jdb` and IntelliJ, see [Java's debugging protocol](debugging-protocol.md).

## Start the debugger

| Command | Behaviour |
|---|---|
| `python3 -m determino.dap` | Reads requests from standard input and writes to standard output. The client sends `launch` |
| `python3 -m determino.dap --port 4711` | Listens on the port for one client, which sends `launch`. Exits when the client disconnects |
| `python3 -m determino --serve 4711 -cp classes Till` | Starts with the program specified on its command line and listens on the port. A client sends `attach`. Clients connect sequentially, and each finds the program where the previous client left it |

Port 0 selects a free port. The debugger prints `Listening at PORT` when it is ready. The port is only accessible from this computer, not from other computers.

`--serve` accepts the same options as the full-screen view: `--source`, `--memory`, `--load FILE`, and the others. It exits when a client sends `terminate` or `disconnect` with `terminateDebuggee: true`, or on Ctrl-C.

To attach the full-screen view to a debugger started with `--serve`:

```sh
python3 -m determino --attach 4711
```

The view displays the program running in that debugger. Pressing `q` exits the view while keeping the program alive; attach again to resume from the same state. `--attach` also accepts `HOST:PORT`, as well as `--print`, `--keys`, `--size`, and `--frames`. If the view cannot read a source file locally, it requests the source text from the debugger.

## Messages

Each message consists of a length header followed by a JSON object, as defined by DAP:

```console
Content-Length: 72\r\n
\r\n
{"seq": 1, "type": "request", "command": "worldFaults", "arguments": {}}
```

If a request cannot be answered, the response has `success: false` and gives the reason in `message`.

Threads have two identifiers. `threadId` is the integer used by DAP, numbered from 1 in the order the debugger encountered the threads. `who` is the thread identifier used elsewhere in determino: `machine/process/thread`, such as `0/0/1`.

## Standard requests

| Request | Notes |
|---|---|
| `initialize` | Returns the debugger's capabilities, followed by the `initialized` event |
| `launch` | Starts a program: see [launch arguments](#launch-arguments) |
| `attach` | Attaches to the program started with `--serve`. Accepts `stopAtEnd`. The program stops where the previous client left it, or at the start of `main` |
| `configurationDone` | Starts the program once both `launch` or `attach` and this request have been received |
| `disconnect` | Ends the session. Under `--serve`, the program is kept unless `terminateDebuggee` is true |
| `terminate` | Ends the program, followed by the `terminated` event |
| `setBreakpoints` | Sets line breakpoints, supporting `condition`, `hitCondition`, and `logMessage`. A breakpoint on a line without code moves to the next line that has code |
| `breakpointLocations` | Returns the lines in a source file that have code |
| `setFunctionBreakpoints` | Sets function breakpoints; `name` is a method such as `Till.pay` |
| `setDataBreakpoints`, `dataBreakpointInfo` | Breakpoints on a field, for reads, writes, or both. A write is a store or a compare-and-set |
| `setExceptionBreakpoints` | Supports the `uncaught` and `caught` filters |
| `continue`, `next`, `stepIn`, `stepOut` | With `singleThread: true`, only the specified thread runs. `next` with `granularity: "instruction"` advances that thread by one step. `stepIn` skips JDK methods that have no source file under `sourcePaths` and continues to the next line of the program. A thread that has not yet started advances to its first line |
| `stepBack`, `reverseContinue` | `stepBack` moves back one line, or one step with `granularity: "instruction"`. `reverseContinue` moves back to the previous breakpoint, or to the start of `main` |
| `pause` | Stops a running program, emitting a `stopped` event with reason `pause` and description `Paused` |
| `threads` | Lists threads; each thread entry also includes `machine` and `who` |
| `stackTrace`, `scopes`, `variables` | The scopes are `Locals`, `Static fields`, and `Memory, as each thread has it`. Any variable modified by the last move has `changed: true` |
| `setVariable` | Accepts a number, quoted text, `true`, `false`, `null`, or another variable |
| `evaluate` | Evaluates an expression. With `context: "repl"`, it also accepts any [command of the debugger](../guides/debugger.md) and returns its output in `result`. If the command moved the program, the response includes `changed: true` and a `stopped` event follows |
| `exceptionInfo` | Returns the exception that a thread is about to throw |
| `source` | Returns the text of a program source file by `source.path` |

Supported events are `initialized`, `stopped`, `output`, `thread`, `breakpoint`, `exited`, `terminated`, and `worldProgress`. During a long run, a `worldProgress` event arrives every two million steps with `steps`, the number of steps the run has taken, and the debugger answers a `pause` between two of them. All threads stop together, so `stopped` always has `allThreadsStopped: true`. When nothing more can happen, `stopped` has reason `pause`, description `No more steps possible`, and `text` explaining [why](../guides/debugger.md#see-why-a-run-stops).

### Launch arguments

| Argument | Meaning |
|---|---|
| `classPath` | Class directories and JAR files, as a single string using the system's path separator or as a list |
| `mainClass` | The main class |
| `args`, `vmArgs`, `env` | Program arguments, JVM options, and environment variables |
| `sourcePaths`, `cwd` | Source file directories. Defaults to `cwd` if `sourcePaths` is omitted |
| `worldFile` | A [world file](world-file.md) with the main class, the class path and the machine's settings. The other attributes given override it |
| `session` | A file written by `save FILE`, used instead of launching a program |
| `stopOnEntry`, `stopAtEnd` | `stopOnEntry` stops at the start of `main`; `stopAtEnd` keeps the session stopped when the program ends so the client can go back |
| `memory`, `jvm`, `jdk`, `seed`, `processors`, `bits`, `gc`, `disk`, `ipv6`, `quirks`, `classPathWithin` | Same as the options of [`World.java`](python.md) |
| `observe` | Set to `false` to start without [observing](../guides/debugger.md#see-what-changed-and-who-changed-it) |

## Requests of the debugger's own

Requests that accept `before` take `before: true` to query the world as it was before the last move. The result is `null` if nothing has moved yet. A client can request both states to show what changed.

| Request | Arguments | Result |
|---|---|---|
| `worldMachines` | none | `machines`: each with `number` and `name` |
| `worldThreads` | `before` | `threads`: each with `id`, `who`, `machine`, `name`, `state` (as named by `Thread.State`), `canGo`, `held`, `on` (the monitor or lock it waits on), `owner` and `ownerName` (the thread that holds it), `stores` (buffered stores), `at` (method and line), and `next` (its next step). `steps`: how many steps the run has taken |
| `worldSelect` | `threadId` | None. Subsequent requests without a frame apply to this thread |
| `worldSteps` | none | `steps`: every step that can happen next, each with `step`, `about` (what it does), and either `thread` and `name` or `part` (`memory`, `network`, `disk`, `time`, or `other`) |
| `worldFaults` | none | `faults`: every fault that can be done now, each with `number` (its place in the list), `part` (`network`, `call`, `thread`, `process`, or `machine`), `step`, and `about` |
| `worldCommand` | `words`: a [command of the debugger](../guides/debugger.md); `thread`: a `who`, optional | `result`: output printed by the command. `changed`: whether it moved the program (if true, a `stopped` event follows) |
| `worldLook` | `components`: a list of names, as for `info`; `machine`; `before` | `texts`: one text for each component |
| `worldPage` | `page`: a name such as `DISK`; `machine` | `pages`: the names of all pages; `sections`: each heading with its `lines`, and whether the last move `changed` each line. A line of the page `FAULTS` has `words` for `worldCommand`, which inject the fault; a value or an object on the page `CHANGES` has `origin`, the arguments of `worldOrigin` |
| `worldState` | `path`, `depth`, `before` | `value`: the world's own state at the path, as for `state` |
| `worldReport` | `name`: `findings`, `timeline`, or `profile`; `options` | A [report](reports.md) of the whole history, which is replayed for it |
| `worldChanges` | `name`: a kept moment (optional); `all`: `true` to include JDK classes | `rows`: changes from the last move, or differences from the kept moment. Each row has `text` and `kind` (`head`, `memory`, `object`, `thread`, `console`, or `more`). Without `all`, values and objects of JDK classes are counted in a row of kind `more`. Rows of kind `memory` or `object` also have `machine`, `process`, and `address`. `back`: whether the last move went back. `steps`: how many steps it took |
| `worldOrigin` | `machine`, `process`, `address`; `made`: `true` for who made the object | `shown`: the answer in words. `observed`: whether recording is on. `thread` and `step`, if known; no `thread` for a change that no step of the program made, such as `set` |
| `worldMemory` | `machine`; `threadId`, optional; `before` | `parts`: program memory contents, each part with `heading` and `text`. The first part lists the static fields of non-JDK classes. The second lists the objects reachable from those static fields and the thread's locals, one line per field |
| `worldObjects` | `className`, as named in the heap's class list (`shop.Till`, `int[]`); `machine`; `process` | `objects`: instances of the class, oldest first, each with `address`, `shown` (such as `shop.Till@449696`, with its tag), and `made` (who made it and where, if observed). `more`: whether more than the 1000 returned objects exist |
| `worldObject` | `address`; `machine`; `process` | `lines`: the object and each of its fields or first elements, as `print` writes them |
| `worldBreakpoints` | none | `breakpoints`: the points set by `break` and `watch`, each with `number` (for `delete`) and `text`. If a point is at a line or method of a class whose source file is found, it also has `path` and `line` |
| `worldPlaces` | none | `places`: the kept moments, each with `name` and `steps` |
| `worldPicture` | `pinned`: a list of fields to include | `threads`, the memory they see differently, and what can happen next (the data shown by the World view of the VS Code extension) |

To execute a step or a fault, send `worldCommand` with `words` set to `execute STEP` or `faults STEP`. Sending `undo` undoes it.

## Example session

This example starts `Till` from the [tutorial](../tutorial.md), lists available faults, and cuts the power. The debugger's messages are shown without `seq` and `request_seq`.

```console
-> {"seq": 1, "type": "request", "command": "initialize", "arguments": {"adapterID": "example"}}
<- {"type": "response", "success": true, "command": "initialize", "body": {"supportsStepBack": true, ...}}
<- {"type": "event", "event": "initialized"}
-> {"seq": 2, "type": "request", "command": "launch", "arguments": {"classPath": "classes", "mainClass": "Till", "stopOnEntry": true}}
<- {"type": "response", "success": true, "command": "launch"}
-> {"seq": 3, "type": "request", "command": "configurationDone", "arguments": {}}
<- {"type": "response", "success": true, "command": "configurationDone"}
<- {"type": "event", "event": "stopped", "body": {"reason": "entry", "threadId": 1, "allThreadsStopped": true}}
-> {"seq": 4, "type": "request", "command": "worldFaults", "arguments": {}}
<- {"type": "response", "success": true, "command": "worldFaults", "body": {"faults": [
     {"number": 1, "part": "process", "step": "signal 0/0/15", "about": "the process receives the signal"},
     {"number": 2, "part": "process", "step": "kill 0/0", "about": "the process is killed (SIGKILL)"},
     {"number": 3, "part": "machine", "step": "power 0", "about": "power failure"}]}}
-> {"seq": 5, "type": "request", "command": "worldCommand", "arguments": {"words": "faults power 0"}}
<- {"type": "response", "success": true, "command": "worldCommand", "body": {"result": "did: power 0 power failure", "variablesReference": 0, "changed": true}}
<- {"type": "event", "event": "stopped", "body": {"reason": "step", "threadId": 1, "allThreadsStopped": true}}
-> {"seq": 6, "type": "request", "command": "disconnect", "arguments": {}}
<- {"type": "response", "success": true, "command": "disconnect"}
```

`->` marks messages sent by the client, and `<-` marks messages sent by the debugger. `output` and `thread` events are omitted.
