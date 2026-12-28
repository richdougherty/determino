# Run a program as `java` does

`determino-java` takes the same arguments as `java` and runs the program with your files, network, clock, terminal, and environment:

```sh
determino-java -Xmx512m -Dstage=test -cp target/classes:lib/* Main one two
determino-java -jar app.jar
determino-java -p mods -m app/app.Main
```

Without an installation, run `python3 -m determino.java`. It exits with the program's status. Ctrl-C and `kill` start the program's shutdown, and Ctrl-\ prints where its threads are.

What the program writes, sends, and starts is real. It runs about a hundred times slower than `java` when computing, and at the same speed when waiting.

This works on Linux and macOS, using a JDK for that computer. [What differs from `java`](../reference/emulated/real-world.md) is a short list.

## In a world of its own

With `--isolated`, the program touches nothing on your system. The same command produces the same run every time, down to random numbers and identity hashes. `--seed 2` produces a different run.

```sh
determino-java --isolated -cp target/classes Main
```

Files the program writes, sockets, and processes stay inside the isolated world. It sees none of your files except its class path, and no environment variables. Error output is printed with the rest of the output. Modules alongside a class path are not supported there yet.

On Windows, all runs require `--isolated`.

## When nothing goes on

If all threads wait on each other, `java` hangs. With `--isolated`, `determino-java` prints where the threads are and exits with status 3:

```text
determino: after 15615 steps nothing more can happen, and the program hasn't ended
"one"
    at Embrace.takes:13
    at Embrace.lambda$main$0:22
    ...
"two"
    at Embrace.takes:13
    at Embrace.lambda$main$1:23
    ...
```

## Look at a run afterwards

`--save FILE` saves the entire run, however it ended, with or without `--isolated`:

```sh
determino-java --save crash -cp target/classes Main
python3 -m determino --load crash
```

In the debugger, `rgo`, `rline`, and the other commands [go back from the end](debugger.md#back-in-time) to where it failed. [VS Code opens it](vs-code.md#save-a-session) as well, and you can share the file with someone else.

For a real-world run, the file stores everything that came from outside: data read from files, connections, and the terminal, plus the time. You can step through it anywhere with the same JDK, without touching anything on that machine. Treat it like a heap dump: it contains everything the program read. The recording stays in memory until the program exits.

## Its own options

Place these before `java` options:

| | |
|---|---|
| `--memory arm` | allowed orders of loads and stores: plain, x86, arm, and [others](memory-order.md) |
| `--jdk DIR` | JDK to use instead of `JAVA_HOME`, including one for [another system](../reference/emulated/README.md) |
| `--turn 50` | switch threads after this many steps instead of 10,000 |
| `--most N` | stop after this many steps |
| `--save FILE` | save the run |
| `--isolated` | run in an isolated world (the next two options also enable this) |
| `--input FILE` | input typed at its console |
| `--file FILE` | put a file on its disk under the same name |

One run covers one thread order. To reach an order that breaks something, [write a test](tests.md) that controls when each thread runs.

## The real world in a script

[`World.real_java`](../reference/python.md) provides the same behaviour in a script. It can pause and inspect threads while the outside world continues:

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

```python
import determino

world = determino.World()
server = world.real_java("classes", "Server")
world.history = True
world.run("Server.main:12")       # it listens from here on, on this computer's port 8123
print([t.name for t in world.threads if t.name == "main"])
```

```text
['main']
```

What was sent cannot be undone, so this world cannot go back. If you set `world.history = True` before it runs, external inputs are recorded. A copy can then go back while the real run continues:

```python
past = world.copy()
past.back_to("Server.main")
print(past.machines[0].status, world.machines[0].status)
```

```text
None None
```

In the copy, `run` and `step` replay what happened up to its end. To reproduce an order that breaks something, the standard isolated world is better because the script controls when each thread runs.
