# World files

A world file describes a program and the machine it starts on, as JSON. The debugger and scripts read it, so that one setup does not have to be written down as command-line options in one place and as arguments in another. The usual name is `world.json`.

For this program, whose class file is in `classes`:

```java
import java.nio.file.*;

public class Till {
    public static void main(String[] args) throws Exception {
        System.out.println(Files.readString(Path.of("/etc/shop.conf")).strip() + ", port " + args[1]);
    }
}
```

it can be:

```json
{
  "format": 1,
  "machines": [
    {
      "main": "Till",
      "class_path": ["classes"],
      "memory": "arm",
      "arguments": ["--port", "80"],
      "environment": {"TZ": "Europe/Paris"},
      "files": {
        "/etc/shop.conf": {"text": "limit=3\n"}
      }
    }
  ]
}
```

Open it in the [debugger](../guides/debugger.md):

```text
determino --world world.json
```

Or load it in a script:

```python
import determino

world = determino.World.from_file("world.json")
world.run()
print(world.machines[0].console)
```

```text
limit=3, port 80
```

In Java, `World.fromFile(Path.of("world.json"))`. In JavaScript, where there may be no disk, `World.fromFile(text, jdk, files)` takes the contents of every file that the paths name: `{"classes/Till.class": bytes}`.

The file says only what the world is before its first step. What happens after that, such as holding threads or injecting failures, belongs in a [script](../guides/tests.md).

## Keys

| Key | Value |
|---|---|
| `format` | 1, the version of this format. Required |
| `machines` | The machines, at least one. Required |
| `policy` | The world's [run policy](../guides/run-policy.md) as text, such as `"quantum=100 network=delayed"` |
| `note` | Any text. It has no effect. A machine can have one too |

Each machine has these keys. `main` and `class_path` are required, except that a single JAR file with its own main class needs no `main`.

| Key | Value |
|---|---|
| `main` | The main class |
| `class_path` | A list of directories and JAR files |
| `files` | Files on the machine's disk, by their absolute path there: `{"text": "..."}` with the contents, or `{"path": "..."}` with a file to copy |
| `jdk` | A version such as `"21"`, which `JAVA_HOME` must then have, or `{"path": "/opt/jdk-21"}`. Without it, the JDK of `JAVA_HOME` |
| `memory`, `jvm`, `name`, `seed`, `stack`, `heap`, `gc`, `disk`, `pace`, `start_time`, `options`, `arguments`, `environment`, `user`, `working_directory`, `processors`, `bits`, `ipv6`, `quirks` | Same as the parameters of [`world.java`](python.md), with the same defaults |

- Relative paths start at the directory of the file, not at the current directory, so a directory with its world file can be moved.
- Nothing is ignored. An unknown key, a value of the wrong type, or a path that does not exist is an error that names the key: `unknown key machines[0].enviroment: did you mean environment?`
- Nothing is downloaded or compiled. The class path names class files and JARs that exist.

## Override a setting

Options of the debugger override the file, and the debugger lists the settings that it replaced:

```console
$ determino --world world.json --memory x86
world.json: overridden by options: memory
```

In a script, pass the parameters of `world.java` or `main`:

```python
for memory in "x86", "arm":
    world = determino.World.from_file("world.json", memory=memory)
```

In Java, `World.fromFile(file, Map.of("memory", "x86"))`, and in JavaScript, `World.fromFile(text, jdk, files, { memory: "x86" })`.

`class_path` is then a list as in the file. In Python, `jdk` is a directory; in Java and JavaScript it has the form it has in the file. Overrides need a file with a single machine.
