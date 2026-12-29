# The debugger's protocol

The debugger speaks the [Debug Adapter Protocol](https://microsoft.github.io/debug-adapter-protocol/) (DAP). The [full-screen view](../guides/debugger.md#full-screen-terminal-view) and the [VS Code extension](../guides/vs-code.md) are both clients of it, and any other client can do what they do. This page lists the standard requests that the debugger answers and the requests of its own, which begin with `world`.

For debuggers that speak Java's own protocol, such as `jdb` and IntelliJ, see [Java's debugging protocol](debugging-protocol.md).

## Start the debugger

| Command | The debugger |
|---|---|
| `python3 -m determino.dap` | Reads requests from standard input and writes to standard output. The client sends `launch` |
| `python3 -m determino.dap --port 4711` | Waits at the port for one client, which sends `launch`. It exits when the client disconnects |
| `python3 -m determino --serve 4711 -cp classes Till` | Has the program from its command line and waits at the port. A client sends `attach`. Clients come one after the other, and each finds the program where the one before left it |

Port 0 selects a free port. The debugger prints `Listening at PORT` when it is ready. The port is on this computer and cannot be reached from other computers.

`--serve` takes the options that the full-screen view takes: `--source`, `--memory`, `--load FILE`, and the others. It ends when a client sends `terminate` or `disconnect` with `terminateDebuggee: true`, or with Ctrl-C.

Attach the full-screen view to a debugger that was started with `--serve`:

```sh
python3 -m determino --attach 4711
```

The view shows the program of that debugger. `q` leaves the view and keeps the program: attach again to continue where you left. `--attach` also takes `HOST:PORT`, and `--print`, `--keys`, `--size`, and `--frames`. If the view cannot read a source file itself, it asks the debugger for the text.

## Messages

Each message is a JSON object after a header with its length, as DAP defines:

```console
Content-Length: 72\r\n
\r\n
{"seq": 1, "type": "request", "command": "worldFaults", "arguments": {}}
```

A request that cannot be answered gets a response with `success: false` and the reason in `message`.

Threads have two names. `threadId` is the number that DAP uses, counted from 1 in the order the debugger met the threads. `who` is the thread as determino writes it everywhere else: `machine/process/thread`, such as `0/0/1`.

## Standard requests

| Request | Notes |
|---|---|
| `initialize` | Returns the capabilities. The `initialized` event follows |
| `launch` | Starts a program: see [launch arguments](#launch-arguments) |
| `attach` | Takes the program that `--serve` was started with. It accepts `stopAtEnd`. The program stops where the client before left it, or at the start of `main` |
| `configurationDone` | The program starts once `launch` or `attach` and this request have arrived |
| `disconnect` | Ends the session. With `--serve` the program is kept unless `terminateDebuggee` is true |
| `terminate` | Ends the program. The `terminated` event follows |
| `setBreakpoints` | Line breakpoints, with `condition`, `hitCondition`, and `logMessage`. A line without code moves to the next line that has code |
| `breakpointLocations` | The lines of a source file that have code |
| `setFunctionBreakpoints` | `name` is a method, as `Till.pay` |
| `setDataBreakpoints`, `dataBreakpointInfo` | A field, for reads, writes, or both. A write is a store or a compare-and-set |
| `setExceptionBreakpoints` | The filters `uncaught` and `caught` |
| `continue`, `next`, `stepIn`, `stepOut` | With `singleThread: true`, only that thread runs. `next` with `granularity: "instruction"` does one step of the thread |
| `stepBack`, `reverseContinue` | Back one line, or one step with `granularity: "instruction"`; back to the last breakpoint, or to the beginning |
| `pause` | Stops a running program |
| `threads` | Each thread also has `machine` and `who` |
| `stackTrace`, `scopes`, `variables` | The scopes are `Locals`, `Static fields`, and `Memory, as each thread has it`. A variable that the last move changed has `changed: true` |
| `setVariable` | A number, quoted text, `true`, `false`, `null`, or another variable |
| `evaluate` | An expression. With `context: "repl"`, also any [command of the debugger](../guides/debugger.md), whose output is the `result`. `changed: true` in the response says that the command moved the program, and a `stopped` event follows |
| `exceptionInfo` | The exception that a thread is about to throw |
| `source` | The text of a source file of the program, by `source.path` |

Events: `initialized`, `stopped`, `output`, `thread`, `breakpoint`, `exited`, and `terminated`. All threads stop together, so `stopped` always has `allThreadsStopped: true`. When nothing more can happen, `stopped` has the reason `pause`, the description `Nothing more can happen`, and in `text` [why](../guides/debugger.md#see-why-a-run-stops).

### Launch arguments

| Argument | Meaning |
|---|---|
| `classPath` | Directories of classes and JAR files: one text with the system's path separator, or a list |
| `mainClass` | The main class |
| `args`, `vmArgs`, `env` | The program's arguments, the JVM's options, and the environment |
| `sourcePaths`, `cwd` | Where the source files are. Without `sourcePaths`, `cwd` |
| `session` | A file written by `save FILE`, instead of a program |
| `stopOnEntry`, `stopAtEnd` | Stop at the start of `main`; stay stopped when the program ends, so that the client can go back |
| `memory`, `jvm`, `jdk`, `seed`, `processors`, `bits`, `gc`, `disk`, `ipv6`, `quirks`, `classPathWithin` | As the options of [`World.java`](python.md) |
| `observe` | `false` starts without [observing](../guides/debugger.md#see-what-changed-and-who-changed-it) |

## Requests of the debugger's own

A request with `before` takes `before: true` to ask about the world as it was before the last move. The answer is then `null` if nothing has moved yet. A client asks for both to show what changed.

| Request | Arguments | Result |
|---|---|---|
| `worldMachines` | none | `machines`: each with `number` and `name` |
| `worldThreads` | `before` | `threads`: each with `id`, `who`, `machine`, `name`, `state` (as `Thread.State` names it), `canGo`, `held`, `on` (the monitor or lock it waits on), `owner` and `ownerName` (the thread that holds it), `stores` (buffered stores), `at` (method and line), and `next` (its next step). `steps`: how many steps the run has taken |
| `worldSelect` | `threadId` | Nothing. Requests without a frame are about this thread from now on |
| `worldSteps` | none | `steps`: every step that can happen next, each with `step`, `about` (what it does), and either `thread` and `name` or `part` (`memory`, `network`, `disk`, `time`, or `other`) |
| `worldFaults` | none | `faults`: every fault that can be done now, each with `number` (its place in the list), `part` (`network`, `call`, `thread`, `process`, or `machine`), `step`, and `about` |
| `worldCommand` | `words`: a [command of the debugger](../guides/debugger.md); `thread`: a `who`, optional | `result`: what the command printed. `changed`: whether it moved the program, in which case a `stopped` event follows |
| `worldLook` | `components`: a list of names, as for `look`; `machine`; `before` | `texts`: one text for each component |
| `worldState` | `path`, `depth`, `before` | `value`: the world's own state at the path, as for `state` |
| `worldChanges` | `name`: a kept moment, optional | `rows`: what the last move changed, or what differs from the kept moment. Each row has `text` and `kind` (`head`, `memory`, `object`, `thread`, `console`, or `more`). A row of kind `memory` or `object` also has `machine`, `process`, and `address`. `back`: whether the last move went back. `steps`: how many steps it took |
| `worldOrigin` | `machine`, `process`, `address`; `made`: `true` for who made the object | `shown`: the answer in words. `observed`: whether the world is observed. `thread` and `step`, if known |
| `worldPlaces` | none | `places`: the kept moments, each with `name` and `steps` |
| `worldPicture` | `pinned`: a list of fields to include | `threads`, the memory that they see differently, and what can happen next: what the World view of the VS Code extension shows |

To do a step or a fault, send `worldCommand` with the words `do STEP` or `faults STEP`. `back` undoes it.

## Example session

A client starts `Till` from the [tutorial](../tutorial.md), lists the faults, and cuts the power. The debugger's messages are shown without `seq` and `request_seq`.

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
     {"number": 1, "part": "process", "step": "signal 0/0/15", "about": "it gets a signal"},
     {"number": 2, "part": "process", "step": "kill 0/0", "about": "somebody kills it"},
     {"number": 3, "part": "machine", "step": "power 0", "about": "the power fails"}]}}
-> {"seq": 5, "type": "request", "command": "worldCommand", "arguments": {"words": "faults power 0"}}
<- {"type": "response", "success": true, "command": "worldCommand", "body": {"result": "did: power 0 the power fails", "variablesReference": 0, "changed": true}}
<- {"type": "event", "event": "stopped", "body": {"reason": "step", "threadId": 1, "allThreadsStopped": true}}
-> {"seq": 6, "type": "request", "command": "disconnect", "arguments": {}}
<- {"type": "response", "success": true, "command": "disconnect"}
```

`->` marks what the client sends and `<-` what the debugger sends. `output` and `thread` events are left out.
