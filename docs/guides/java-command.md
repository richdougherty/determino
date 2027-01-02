# Run a program as `java` does

`determino-java` accepts the same arguments as `java` and runs your program with your host's files, network, clock, terminal, and environment. You can also isolate a run from your system, save a run for later debugging, or control a host-passthrough run from Python.

```sh
determino-java -Xmx512m -Dstage=test -cp target/classes:lib/* Main one two
determino-java -jar app.jar
determino-java -p mods -m app/app.Main
determino-java Hello.java
```

- **Run without installing:** Use `python3 -m determino.java` instead of `determino-java`.
- **Exit status and signals:** `determino-java` exits with the program's status. Ctrl-C and `kill` start the program's shutdown, and Ctrl-\ prints where its threads are.
- **Real effects:** What the program writes, sends, and starts is real.
- **Speed:** It runs about a hundred times slower than `java` when computing, and at the same speed when waiting.
- **Options:** It accepts the JVM options that programs are commonly started with. See [the list](../reference/emulated/jvm.md#options).
- **Platforms:** Host passthrough runs on Linux and macOS with a JDK for that OS. See [differences from `java`](../reference/emulated/host-passthrough.md) for the short list of differences.

## Isolate a run from your system

Pass `--isolated` to run the program in an isolated world where it touches nothing on your system. The same command produces the same run every time, down to random numbers and identity hashes. Use `--seed 2` to produce a different run.

```sh
determino-java --isolated -cp target/classes Main
```

- Files the program writes, sockets, and processes stay inside the isolated world.
- The program sees none of your files except its class path, and no environment variables.
- Error output is printed with the rest of the output.
- Modules alongside a class path are not supported in `--isolated` mode yet.
- On Windows, all runs require `--isolated`.

### Detect when all threads wait

If all threads wait on each other, `java` hangs. With `--isolated`, `determino-java` prints where the threads are and exits with status 3:

```text
determino: after 15615 steps, no more steps possible and the program has not ended
"one"
    at Embrace.takes:13
    at Embrace.lambda$main$0:22
    ...
"two"
    at Embrace.takes:13
    at Embrace.lambda$main$1:23
    ...
```

## Save a run to inspect afterwards

Pass `--save FILE` to save the entire run, however it ended, with or without `--isolated`, then load the file to inspect it:

```sh
determino-java --save crash -cp target/classes Main
python3 -m determino --load crash
```

In the debugger, `reverse-continue`, `reverse-next`, and the other commands [go back from the end](debugger.md#step-backwards-in-time) to where the program failed. [VS Code opens it](vs-code.md#save-and-share-a-session) as well, and you can share the file with someone else.

For a host-passthrough run, the saved file records all input from the host: data read from files, connections, and the terminal, as well as the clock. You can step through the recording anywhere with the same JDK without accessing the host.

**Warning:** Treat the file like a heap dump: it contains everything the program read, including environment variables and the names and contents of files. The recording stays in memory until the program exits.

## Options

Place `determino-java` options before `java` options:

| Option | Description |
|---|---|
| `--memory arm` | Allowed orders of loads and stores: `plain`, `x86`, `arm`, and [others](memory-order.md) |
| `--jdk DIR` | JDK to use instead of `JAVA_HOME`, including one for [another system](../reference/emulated/README.md) |
| `--chaos 1` | Run with a [legal but unusual](chaos.md) thread order, delays, and short reads and writes. The number is the seed |
| `--policy "quantum=50"` | Another [run policy](run-policy.md): here a thread switch after 50 steps instead of 10,000 |
| `--max-steps N` | Stop after `N` steps. By default, there is no limit. |
| `--save FILE` | Save the run |
| `--isolated` | Run in an isolated world (the next two options also enable this) |
| `--input FILE` | Input typed at the program's console |
| `--file FILE` | Put a file on the isolated disk under the same name |

One run shows one thread order. To reach an order that breaks something, [write a test](tests.md) that controls when each thread runs.

## Control a host-passthrough run in a script

[`World.java`](../reference/python.md) with `os="host-passthrough"` gives you the same behaviour from Python. You can pause and inspect threads while the host continues running. Consider this `Server` program:

```java
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;

public class Server {
    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(8123), 0);
        server.createContext("/", request -> {
            request.sendResponseHeaders(204, -1);
            request.close();
        });
        server.start();
    }
}
```

This script starts `Server`, pauses at line 12, and prints the `main` thread:

```python
import determino

world = determino.World()
server = world.java("classes", "Server", os="host-passthrough")
world.history = True
world.run("Server.main:12")       # it listens from here on, on the host's port 8123
print([t.name for t in world.threads if t.name == "main"])
```

```text
['main']
```

What the program sent cannot be undone, so this world cannot go back. If you set `world.history = True` before it runs, external inputs are recorded, and a copy can then go back while the real run continues:

```python
past = world.copy()
past.reverse_continue("Server.main")
print(past.machines[0].status, world.machines[0].status)
```

```text
None None
```

In the copy, `run` and `step` replay what happened up to its end. To reproduce an order that breaks something, the standard isolated world is better because the script controls when each thread runs.
