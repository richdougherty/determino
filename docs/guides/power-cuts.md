# Cut the power

What a program has written isn't on the disk until something makes it safe. Here is a program that saves its settings as many do, by a new file that is renamed over the old one:

```java
import java.io.IOException;
import java.nio.file.*;

public class Settings {
    public static void main(String[] args) throws IOException {
        Path now = Path.of("/data/settings"), next = Path.of("/data/settings.new");
        Files.writeString(next, "colour=blue");
        Files.move(next, now, StandardCopyOption.REPLACE_EXISTING);
        System.out.println("saved");
    }
}
```

## All that a cut could leave

Give the machine a disk with the rules of a file system, stop at the moment of interest, and ask:

```python
import determino

world = determino.World()
jvm = world.java("classes", "Settings", disk="ext4")
jvm.put("/data/settings", b"colour=red")               # was there before
world.run(until=jvm.says("saved"), hold=["disk"])
for files in jvm.after_power_cuts("/data"):
    print(files)
```

```text
{'/data/settings': b'colour=red'}
{'/data/settings': b'colour=red', '/data/settings.new': b''}
{'/data/settings.new': b''}
{'/data/settings': b''}
{'/data/settings': b'\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00'}
{'/data/settings': b'colour=blue'}
```

Old and new are fine. The others are lost settings, after the program said "saved". They have two causes:

- The contents were still on their way when the name was already new. `FileChannel.force` before the move mends that.
- With `REPLACE_EXISTING` alone the JDK deletes the old file and then renames, so for a moment there is none, and an empty file can be all that is left. `ATOMIC_MOVE` mends that.

With both, two states are left:

```java
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;

public class SafeSettings {
    public static void main(String[] args) throws IOException {
        Path now = Path.of("/data/settings"), next = Path.of("/data/settings.new");
        Files.writeString(next, "colour=blue");
        try (FileChannel file = FileChannel.open(next, StandardOpenOption.WRITE)) {
            file.force(true);
        }
        Files.move(next, now, StandardCopyOption.ATOMIC_MOVE);
        System.out.println("saved");
    }
}
```

```python
world = determino.World()
jvm = world.java("classes", "SafeSettings", disk="ext4")
jvm.put("/data/settings", b"colour=red")
world.run(until=jvm.says("saved"), hold=["disk"])
for files in jvm.after_power_cuts("/data"):
    print(files)
```

```text
{'/data/settings': b'colour=red', '/data/settings.new': b'colour=blue'}
{'/data/settings': b'colour=blue'}
```

The program said "saved" and the old colour may still be there: the new name isn't safe until its directory is.

`hold=["disk"]` matters. Without it the disk does what waits as soon as no thread can go on, and by the end little is left to lose.

## Does it start again?

Given one of these states, `fail_power` starts the machine again with it. Do that on a copy for each:

```python
def starts_again(files):
    after = world.copy()
    machine, = after.machines
    machine.fail_power("/data", files)
    after.run()
    return machine.status == 0

print(all(starts_again(files) for files in jvm.after_power_cuts("/data")))
```

```text
True
```

The machine's clock goes on over the cut. To see what the program makes of a clock that is wrong afterwards, `machine.shift_clock(-60)`.

The interesting cut is seldom at the end. Go from change to change with `world.run(until=...)`, and ask at each.

Without files, `jvm.fail_power()` takes the state where the disk did nothing more.

## Which disk

| | |
|---|---|
| none given | all is safe at once |
| `disk="ext4"` | ext4 as Linux mounts it by default |
| `disk="btrfs"` | btrfs with its defaults |
| `disk="apfs"` | macOS; only `FileChannel.force` reaches the drive itself there, `FileDescriptor.sync` doesn't |

Their rules, and what is simplified, are under [files and disks](../reference/emulated/files.md).
