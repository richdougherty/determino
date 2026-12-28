# In VS Code

VS Code can debug a Java program in a world, with its own buttons, lists and hovers. Nothing of the program runs on your computer: the whole machine is determino's. While you look, all of it stands still.

## Setting it up

1. Install determino's [Python module](../../README.md), and see that `python3 -m determino.dap --help` answers.
2. Copy the folder `editors/vscode` of determino's repository to `~/.vscode/extensions/determino`, and start VS Code again. If determino is in a virtual environment, give that one's Python in the setting `determino.python`.
3. Put this into your project's `.vscode/launch.json`:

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

Build the project as you always do, with `-g` as Maven and Gradle do it anyway, and press F5.

`args`, `vmArgs`, `env`, `jdk`, `jvm`, `seed`, `processors` and `stopOnEntry` can be given too.

## What you can do

- **Breakpoints**: on a line, with a condition (`amount > 10`), a count (`5`, or `% 100`) or a message (`{who} paid {amount}`). A condition compares two things: a local, a field, `Class.field`, a number, a text, `true`, `false` or `null`.
- **Data breakpoints**: right-click a field, "Break on Value Change". The thread stops before it writes.
- **Function breakpoints**: `com.acme.Till.pay`.
- **Exceptions**: those that nobody catches, or those that are caught too. It stops before the throw.
- **Steps**: by line, into and out. All threads go on meanwhile, unless one is told to go alone.
- **When nothing goes on**, because all threads wait for each other, VS Code shows the program as paused, and each thread where it waits.

The debug console takes an expression, such as `till.names[0]`, or a [command of determino's own debugger](debugger.md): `threads`, `views com.acme.Till.balance`, `hold 1`, `drain 1`, `can`. After a command that changes something, VS Code shows what is there then.

**Set Value**, on a local, a field or an element, takes a number, a text in quotes, `true`, `false`, `null`, or another variable. The program goes on with it, though no step of it did this.

Not there yet: to call a method.

## Back in time

The buttons **Step Back** and **Reverse** go back: by a line, and to the last breakpoint before. So put a data breakpoint on a field that has the wrong value, and press Reverse: the program is where the field was last written. With no breakpoint before, Reverse goes to the program's beginning. In the console, `rgo store com.acme.Till.balance` does it without a breakpoint.

With `"stopAtEnd": true` VS Code stays when the program has ended, so that you can go back from there.

From an earlier place the program can go on another way than before: let another thread go first, or drain a store.

## Save a session

"determino: Save This Debugging Session" in the command palette writes a file with the program, where it stands, and the way there. "Open a Saved Debugging Session" goes on from it, or back, also on a colleague's computer with the same version of determino and the same JDK.

## Memory, as each thread has it

Beside "Locals" each call has a list with this name. It has the fields of its object and its class, and each opens to the threads: what its next load of the field may give, and its own stores that others don't see yet. Fields that aren't the same for all threads come first. With `memory` plain they all are; see [memory order](memory-order.md).

## Other editors

`python3 -m determino.dap` speaks the [Debug Adapter Protocol](https://microsoft.github.io/debug-adapter-protocol/) at its input and output, or with `--port 4711` there. Neovim, Emacs, Helix and others can start it with the same fields as above.
