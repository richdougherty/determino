# Run a program as `java` does

`determino-java` takes the words of the `java` command and runs the program in a world of its own:

```sh
determino-java -Xmx512m -Dstage=test -cp target/classes:lib/* Main one two
determino-java -jar app.jar
```

Without an installation it is `python3 -m determino.java`. It prints what the program prints and ends with the program's status. The same command gives the same run each time, down to the random numbers and identity hashes. `--seed 2` gives another.

What is the program's stays in the world: files that it writes, sockets, processes. It sees none of your files but its class path, and no environment variables.

## When nothing goes on

If all threads wait for each other, `java` hangs. This says where they stand and ends with 3:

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

`--save FILE` keeps the whole run, however it ended:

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
| `--input FILE` | what is typed at its console |
| `--file FILE` | puts a file on its disk, by the same name |
| `--most N` | stops it after so many steps |
| `--save FILE` | keeps the run |

One run is one order of the threads. To go to the order that breaks something, [write a test](tests.md) that says who goes when.

What the program writes to its error output is printed with the rest. A program that is a module is started with `-p mods -m app/app.Main`; modules beside a class path can't be had yet.
