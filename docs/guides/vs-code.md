# In VS Code

VS Code can debug a Java program in a world using its own buttons, lists, and hovers. None of the program runs on your computer: determino runs the entire machine. While you inspect it, everything stands still.

## Setting it up

1. Install determino's [Python module](../../README.md) and verify that `python3 -m determino.dap --help` responds.
2. Copy `editors/vscode` from determino's repository to `~/.vscode/extensions/determino` and restart VS Code. If determino is in a virtual environment, set `determino.python` to that environment's Python executable.
3. Add this configuration to your project's `.vscode/launch.json`:

```json
{
  "version": "0.2.0",
  "configurations": [
    {
      "type": "determino",
      "request": "launch",
      "name": "Till, on ARM",
      "mainClass": "com.acme.Till",
      "classPath": ["${workspaceFolder}/target/classes"],
      "sourcePaths": ["${workspaceFolder}/src/main/java"],
      "memory": "arm"
    }
  ]
}
```

Build the project as you always do, with `-g` (which Maven and Gradle include by default), and press F5.

You can also pass `args`, `vmArgs`, `env`, `jdk`, `jvm`, `seed`, `processors`, and `stopOnEntry`.

## What you can do

- **Breakpoints**: Set on a line, optionally with a condition (`amount > 10`), a count (`5`, or `% 100`), or a message (`{who} paid {amount}`). A condition compares two values: a local variable, a field, `Class.field`, a number, a string, `true`, `false`, or `null`.
- **Data breakpoints**: Right-click a field and select "Break on Value Change". The thread stops before writing to the field.
- **Function breakpoints**: `com.acme.Till.pay`.
- **Exceptions**: Break on uncaught exceptions, or on caught exceptions too. Execution stops before the throw.
- **Steps**: Step by line, into, and out. All threads continue to run during a step unless one is told to run alone.
- **When nothing advances**: When all threads wait for each other, VS Code shows the program as paused and shows where each thread waits.

The debug console accepts an expression, such as `till.names[0]`, or a [command of determino's debugger](debugger.md): `threads`, `views com.acme.Till.balance`, `hold 1`, `drain 1`, `can`. After a command that changes state, VS Code updates to show the new state.

**Set Value**, on a local, a field, or an element, accepts a number, quoted text, `true`, `false`, `null`, or another variable. The program continues with that value, even though no step of the program set it.

Calling a method is not supported yet.

## Back in time

The **Step Back** and **Reverse** buttons move backward: **Step Back** goes back one line, and **Reverse** goes back to the previous breakpoint. Set a data breakpoint on a field that has the wrong value and press **Reverse** to jump to where the field was last written. With no earlier breakpoint, **Reverse** goes to the beginning of the program. In the console, `rgo store com.acme.Till.balance` does this without a breakpoint.

With `"stopAtEnd": true`, VS Code keeps the session open when the program ends so you can go back from there.

From an earlier point, the program can take a different path than before: let another thread run first, or drain a store.

## Save a session

"determino: Save This Debugging Session" in the command palette writes a file containing the program, its current state, and the execution path to that point. "Open a Saved Debugging Session" resumes from that file, forward or backward, including on a colleague's computer with the same version of determino and the same JDK.

## Memory, as each thread has it

Beside "Locals", each call has a list with this name. It lists the fields of its object and its class, and each field expands to show the threads: what that thread's next load of the field may return, and its own stores that other threads do not see yet. Fields that differ across threads appear first. With plain `memory`, all fields are the same across threads; see [memory order](memory-order.md).

## Other editors

`python3 -m determino.dap` speaks the [Debug Adapter Protocol](https://microsoft.github.io/debug-adapter-protocol/) on standard input and output, or on a port with `--port 4711`. Neovim, Emacs, Helix, and other editors can start it with the same fields listed above.
