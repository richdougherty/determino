# Run a program as `java` does

`determino-java` takes the words of the `java` command and does what `java` does, with your files, network, clock, terminal and environment:

```sh
determino-java -Xmx512m -Dstage=test -cp target/classes:lib/* Main one two
determino-java -jar app.jar
determino-java -p mods -m app/app.Main
```

Without an installation it is `python3 -m determino.java`. It ends with the program's status. Ctrl-C and `kill` begin the program's shutdown, and Ctrl-\ prints where its threads stand.

What the program writes, sends and starts is real. It is slower than `java`: some hundred times where the program calculates, and not at all where it waits.

This is on Linux and macOS, with a JDK for that computer. [What differs from `java`](../reference/emulated/real-world.md) is a short list.

## In a world of its own

With `--isolated` the program touches nothing of yours, and the same command gives the same run each time, down to the random numbers and identity hashes. `--seed 2` gives another.

```sh
determino-java --isolated -cp target/classes Main
```

What is the program's stays in the world: files that it writes, sockets, processes. It sees none of your files but its class path, and no environment variables. What it writes to its error output is printed with the rest. Modules beside a class path can't be had there yet.

On Windows all runs need `--isolated`.

## When nothing goes on

If all threads wait for each other, `java` hangs. With `--isolated` this says where they stand and ends with 3:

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

`--save FILE` keeps the whole run, however it ended. It is always an isolated one:

```sh
determino-java --save crash -cp target/classes Main
python3 -m determino --load crash
```

There `rgo`, `rline` and the others [go back from the end](debugger.md#back-in-time) to where it went wrong. The file can be given to somebody else, too.

## Its own options

They come first, before those of `java`:

| | |
|---|---|
| `--memory arm` | which orders of loads and stores there can be: plain, x86, arm and [others](memory-order.md) |
| `--jdk DIR` | another JDK than `JAVA_HOME`'s, also one for [another system](../reference/emulated/README.md) |
| `--turn 50` | threads change places after so many steps, and not after 10,000 |
| `--most N` | stops it after so many steps |
| `--isolated` | in a world of its own, as with each of the next three |
| `--input FILE` | what is typed at its console |
| `--file FILE` | puts a file on its disk, by the same name |
| `--save FILE` | keeps the run |

One run is one order of the threads. To go to the order that breaks something, [write a test](tests.md) that says who goes when.

## The real world in a script

[`World.real_java`](../reference/python.md) is the same for a script, which can hold threads and look at them while the world outside goes on:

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
world.run("Server.main:12")       # it listens from here on, on this computer's port 8123
print([t.name for t in world.threads if t.name == "main"])
```

```text
['main']
```

There is no way back: what was sent is sent. So such a world has no history and can't be copied or saved, and for the order that breaks something the usual, isolated one is better.
