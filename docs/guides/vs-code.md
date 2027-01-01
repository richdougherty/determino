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

- **Line breakpoints**: Set on a line, optionally with a condition (`amount > 10`), a count (`5`, or `% 100`), or a message (`{who} paid {amount}`). A condition is a comparison such as `who == "main"`, which compares strings by their text, or any other [Java expression](debugger.md#evaluate-a-java-expression) with a boolean value, such as `list.size() > 3 && !isClosed()`.
- **Data breakpoints**: Right-click a field and select **Break on Value Change**. The thread stops before writing to the field.
- **Function breakpoints**: Break on a method such as `com.acme.Till.pay`.
- **Exceptions**: Break on uncaught exceptions, or on caught exceptions too. Execution stops before the throw.

### Stepping and deadlocks

- **Steps**: Step by line, into, and out. All threads continue to run during a step unless you tell one to run alone.
- **When nothing advances**: When all threads wait for each other, VS Code shows the program as paused and shows where each thread waits.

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

Beside **Locals**, each call has a **Memory, as each thread has it** list. It lists the fields of its object and its class, and each field expands to show the threads: what that thread's next load of the field may return, and its own stores that other threads do not see yet.

Fields that differ across threads appear first. With plain `memory`, all fields are the same across threads; see [memory order](memory-order.md).

## The World view

Run **determino: Show the World**, or open the **determino** tab beside the Debug Console, to see all threads side by side with the memory each one sees.

![The World view: the waiter has written 12 plates and rung the bell, and the cook's next load of plates may return 12 or 0](world-view.png)

- **Columns** are threads: where each one stands, and the next load, store, lock, or system call it performs. Click the place to open the source.
- **Rows** are fields: the value in memory, then what each thread's next load may return. Cells that differ from memory are highlighted, and a thread's own stores that other threads do not see yet appear in a dashed box. Fields of the objects and classes in the program's current calls are listed automatically; **Show a field…** adds any other field or element and keeps it at the top.
- **Buttons** control what happens next. Every action is also a command in the [debug console](debugger.md).

| Button | |
|---|---|
| **Step**, **Next** | Only this thread advances, by one step or to its next line |
| **Suspend**, **Resume** | Stop running this thread with the others, or run it again |
| **Load an older value**, **Put off** | On ARM and POWER: the load returns an older value, or the thread continues without it |
| **Fail: EIO** | The system call that the thread stands before fails with this error |
| **Store reaches memory**, **Data arrives**, **Write page** | A waiting store, network packet, or disk write goes ahead |
| **Settle memory** | All stores reach memory, and all threads see them |
| **Let time pass…**, **Cut the power** | Time advances, or the machine restarts with what its disk kept |
| **Undo** | Goes back to before the last button or console command |

The tabs above the table show one component of a machine each, as the [terminal debugger](debugger.md) does: **HEAP**, **COMPILER**, **OS**, **DISK**, **NETWORK**, **CLASSES**, **CLOCK** and others. **CHANGES** lists what the last command changed; click a value or an object to see who stored or created it. **FAULTS** has a button for each fault that can be injected now, such as a signal, a lost packet or a power failure. **FINDINGS**, **TIMELINE** and **PROFILE** are about the run so far: its data races and other findings, when each thread ran, and where the steps went. Lines that the last move changed are highlighted. With several machines, choose one in the list beside the tabs.

The source editor marks every line where a thread stands with the thread's name and its next step.

To make the thread in the picture read an old value: set breakpoints on the first line of both methods, press **Next** in the waiter's column until it has written both fields, press **Step** in the cook's column until it is about to load `plates`, and press **Load an older value**. The program prints `cooks 0`.

## Save and share a session

- Run **determino: Save This Debugging Session** in the command palette to write a file containing the program, its current state, and the execution path to that point.
- Run **Open a Saved Debugging Session** to resume from that file, forward or backward, including on a colleague's computer with the same version of determino and the same JDK.

## Other editors

`python3 -m determino.dap` speaks the [Debug Adapter Protocol](https://microsoft.github.io/debug-adapter-protocol/) on standard input and output, or on a port with `--port 4711`. Neovim, Emacs, Helix, and other editors can start it with the same configuration fields listed above. [The debugger's protocol](../reference/debug-protocol.md) lists every request.
