# Debugging in VS Code

Debug a Java program inside a determino world using VS Code's buttons, lists, and hovers. None of the program runs on your computer: determino runs the entire machine, and everything stands still while you inspect it.

## Set up VS Code

1. Install determino's [Python module](../../README.md) and check that `python3 -m determino.dap --help` responds.
2. Copy `editors/vscode` from determino's repository to `~/.vscode/extensions/determino` and restart VS Code.
   If determino is in a virtual environment, set `determino.python` to that environment's Python executable.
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

4. Build your project as usual with `-g` (Maven and Gradle include `-g` by default) and press `F5`.

You can also pass `args`, `vmArgs`, `env`, `jdk`, `jvm`, `seed`, `processors`, and `stopOnEntry` in your launch configuration.

## Run, break, and inspect

### Breakpoints

- **Line breakpoints**: Set on a line, optionally with a condition (`amount > 10`), a count of the times that the line was reached (`5`, or `% 100`), or a message (`{who} paid {amount}`). A condition is a comparison such as `who == "main"`, which compares strings by their text, or any other [Java expression](debugger.md#evaluate-a-java-expression) with a boolean value, such as `list.size() > 3 && !isClosed()`.
- **Data breakpoints**: Right-click a field and select **Break on Value Change**. The thread stops before writing to the field.
- **Function breakpoints**: Break on a method such as `com.acme.Till.pay`.
- **Exceptions**: Break on uncaught exceptions, or on caught exceptions too. Execution stops before the throw.

### Stepping and deadlocks

- **Steps**: Step by line, into, and out. All threads continue to run during a step unless you tell one to run alone.
- **When nothing advances**: When all threads are waiting on each other, VS Code shows the program as paused and shows where each thread is waiting.

### Debug console and changing values

- **Debug console**: Enter an expression such as `till.names[0]` or `list.size() + 1`, or a [command of determino's debugger](debugger.md) such as `threads`, `visibility com.acme.Till.balance`, `suspend 1`, `drain 1`, or `steps`. After a command that changes state, VS Code updates to show the new state.
- **Set Value**: Change a local, a field, or an element to a number, quoted text, `true`, `false`, `null`, or another variable. The program continues with that value, even though no step of the program set it.

## Step back in time

- **Step Back** goes back one line.
- **Reverse** goes back to the previous breakpoint, or to the beginning of the program if there is no earlier breakpoint.

To jump to where a field with a wrong value was last written, set a data breakpoint on that field and press **Reverse**. You can also run `reverse-continue store com.acme.Till.balance` in the console without setting a breakpoint.

Set `"stopAtEnd": true` in `.vscode/launch.json` to keep the session open when the program ends so you can go back from there.

From an earlier point, the program can take a different path than before: let another thread run first, or drain a store.

## Per-thread memory

Beside **Locals**, each call has a **Memory, as each thread has it** list. It lists the fields of its object and its class, and each field expands to show each thread: what its next load of the field may return, and its own stores that other threads do not see yet.

Fields that differ across threads appear first. With plain `memory`, all fields are the same across threads; see [memory order](memory-order.md).

## Save and share a session

- Enter `save FILE` in the debug console to write a file containing the program, its current state, and the execution path to that point.
- Set `"session": "FILE"` instead of `mainClass` in `.vscode/launch.json` to resume from that file, forward or backward, including on a colleague's computer with the same version of determino and the same JDK.

## Other editors

`python3 -m determino.dap` speaks the [Debug Adapter Protocol](https://microsoft.github.io/debug-adapter-protocol/) on standard input and output, or on a port with `--port 4711`. Neovim, Emacs, Helix, and other editors can start it with the same configuration fields listed above. [The debugger's protocol](../reference/debug-protocol.md) lists every request.
