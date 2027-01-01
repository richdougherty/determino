# The debugger's protocol

The debugger implements the [Debug Adapter Protocol](https://microsoft.github.io/debug-adapter-protocol/) (DAP). The [VS Code extension](../guides/vs-code.md) is a client of it, and any other client can do the same. This page lists the requests that the debugger answers.

For debuggers that use Java's own protocol, such as `jdb` and IntelliJ, see [Java's debugging protocol](debugging-protocol.md).

## Start the debugger

| Command | Behaviour |
|---|---|
| `python3 -m determino.dap` | Reads requests from standard input and writes to standard output. The client sends `launch` |
| `python3 -m determino.dap --port 4711` | Listens on the port for one client, which sends `launch`. Exits when the client disconnects |
| `python3 -m determino --serve 4711 -cp classes Till` | Starts with the program specified on its command line and listens on the port. A client sends `attach`. Clients connect sequentially, and each finds the program where the previous client left it |

Port 0 selects a free port. When ready, the debugger prints `Listening at PORT`. The port accepts connections only from the local machine, not over the network. There is no authentication, so any local user can connect. Do not use it on a machine shared with untrusted users.

`--serve` accepts the same options as the [debugger](../guides/debugger.md#command-line-options): `--source`, `--memory`, `--load FILE`, and the others. It exits when a client sends `terminate` or `disconnect` with `terminateDebuggee: true`, or on Ctrl-C.

## Messages

Each message consists of a length header followed by a JSON object, as defined by DAP:

```console
Content-Length: 68\r\n
\r\n
{"seq": 1, "type": "request", "command": "threads", "arguments": {}}
```

If a request fails, the response sets `success: false` with the reason in `message`. On a malformed message (such as one missing a length header), the debugger sends the reason in an `output` event and closes the connection.

While the program runs, the debugger accepts `pause`, `threads`, `source`, `evaluate`, and breakpoint requests. It refuses requests that inspect a stopped thread or advance the program.

Stack frame and variable IDs remain valid only until the program moves and are never reused. Requests carrying stale IDs are refused.

Threads have two identifiers. `threadId` is the integer used by DAP, numbered from 1 in the order the debugger encountered the threads. `who` is the thread identifier used elsewhere in determino: `machine/process/thread`, such as `0/0/1`.

## Requests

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

Supported events are `initialized`, `stopped`, `output`, `thread`, `breakpoint`, `exited`, and `terminated`. During a long run, the debugger answers a `pause` every two million steps. All threads stop together, so `stopped` always has `allThreadsStopped: true`. When nothing more can happen, `stopped` has reason `pause`, description `No more steps possible`, and `text` explaining [why](../guides/debugger.md#see-why-a-run-stops).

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
| `memory`, `jvm`, `jdk`, `seed`, `processors`, `user`, `workingDirectory`, `bits`, `gc`, `disk`, `ipv6`, `quirks`, `classPathWithin` | Same as the options of [`World.java`](python.md) |
| `observe` | Set to `false` to start without [observing](../guides/debugger.md#see-what-changed-and-who-changed-it) |

## Example session

This example starts `Till` from the [tutorial](../tutorial.md), lists the faults that can be injected, and cuts the power. The debugger's messages are shown without `seq` and `request_seq`.

```console
-> {"seq": 1, "type": "request", "command": "initialize", "arguments": {"adapterID": "example"}}
<- {"type": "response", "success": true, "command": "initialize", "body": {"supportsStepBack": true, ...}}
<- {"type": "event", "event": "initialized"}
-> {"seq": 2, "type": "request", "command": "launch", "arguments": {"classPath": "classes", "mainClass": "Till", "stopOnEntry": true}}
<- {"type": "response", "success": true, "command": "launch"}
-> {"seq": 3, "type": "request", "command": "configurationDone", "arguments": {}}
<- {"type": "response", "success": true, "command": "configurationDone"}
<- {"type": "event", "event": "stopped", "body": {"reason": "entry", "threadId": 1, "allThreadsStopped": true}}
-> {"seq": 4, "type": "request", "command": "evaluate", "arguments": {"expression": "faults", "context": "repl"}}
<- {"type": "response", "success": true, "command": "evaluate", "body": {"result": "...\n MACHINE\n  power 0  power failure", "variablesReference": 0, "changed": false}}
-> {"seq": 5, "type": "request", "command": "evaluate", "arguments": {"expression": "faults power 0", "context": "repl"}}
<- {"type": "response", "success": true, "command": "evaluate", "body": {"result": "did: power 0 power failure", "variablesReference": 0, "changed": true}}
<- {"type": "event", "event": "stopped", "body": {"reason": "step", "threadId": 1, "allThreadsStopped": true}}
-> {"seq": 6, "type": "request", "command": "disconnect", "arguments": {}}
<- {"type": "response", "success": true, "command": "disconnect"}
```

`->` marks messages sent by the client, and `<-` marks messages sent by the debugger. `output` and `thread` events are omitted.
